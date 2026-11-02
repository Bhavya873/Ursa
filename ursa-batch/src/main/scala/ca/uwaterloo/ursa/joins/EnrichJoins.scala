package ca.uwaterloo.ursa.joins

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Paths}

import org.apache.log4j._
import org.apache.spark.{SparkConf, SparkContext}
import org.apache.spark.sql.SparkSession
import org.rogach.scallop._

import scala.collection.mutable.ArrayBuffer

//one timed measurement: the median of several runs of one strategy on one input format
case class Timing(question: String, strategy: String, format: String, medianMs: Long, runsMs: Seq[Long], rows: Int)

object EnrichJoins {
  val log = Logger.getLogger(getClass().getName())

  class Conf(args: Seq[String]) extends ScallopConf(args) {
    mainOptions = Seq(input, output, results)
    val input = opt[String](descr = "input path with corpus.parquet, repos.parquet, repo_rank.tsv", required = true)
    val output = opt[String](descr = "output path for enriched.parquet and repo_stats.tsv", required = true)
    val results = opt[String](descr = "local directory for joins.json and join-plans/", required = false, default = Some("results"))
    val formats = opt[String](descr = "comma separated input formats: parquet, text", required = false, default = Some("parquet,text"))
    val runs = opt[Int](descr = "runs per measurement (median is recorded)", required = false, default = Some(3))
    val sizeThreshold = opt[Long](descr = "file size threshold in bytes for Q-D", required = false, default = Some(10000L))
    val top = opt[Int](descr = "rows of the top lists", required = false, default = Some(20))
    val shufflePartitions = opt[Int](descr = "spark.sql.shuffle.partitions", required = false, default = Some(8))
    val inputLabel = opt[String](descr = "what the input is, written to joins.json", required = false, default = Some("unlabeled"))
    val exportText = opt[Boolean](descr = "force a new text export of the corpus", required = false, default = Some(false))
    val numExecutors = opt[Int](descr = "number of executors", required = false)
    val executorCores = opt[Int](descr = "number of executor cores", required = false)
    val executorMemory = opt[String](descr = "executor memory", required = false)
    verify()
  }

  def median(values: Seq[Long]): Long = {
    val sorted = values.sorted
    if (sorted.size % 2 == 1) sorted(sorted.size / 2)
    else (sorted(sorted.size / 2 - 1) + sorted(sorted.size / 2)) / 2
  }

  //fails loudly when strategies disagree; the message shows the first difference
  def assertIdentical(label: String, results: Seq[(String, Seq[Any])]) {
    val (referenceName, reference) = results.head
    for ((name, answer) <- results.tail) {
      if (answer != reference) {
        val position = answer.zip(reference).indexWhere { case (a, b) => a != b }
        throw new IllegalStateException(label + ": " + name + " (" + answer.size + " rows) differs from " +
          referenceName + " (" + reference.size + " rows), first difference at row " + position + ": " +
          answer.lift(position) + " vs " + reference.lift(position))
      }
    }
  }

  def timeRuns(strategy: Strategy, tables: Tables, runs: Int): (Seq[Long], Seq[Seq[Any]]) = {
    val times = new ArrayBuffer[Long]()
    val answers = new ArrayBuffer[Seq[Any]]()
    for (run <- 1 to runs) {
      val start = System.nanoTime()
      val answer = strategy.run(tables)
      times += (System.nanoTime() - start) / 1000000
      answers += answer
    }
    (times.toSeq, answers.toSeq)
  }

  //runs every question with every strategy on one input format, checks the answers agree
  def benchmark(questions: Seq[Question], tables: Tables, format: String, runs: Int,
                plansDir: String, reference: scala.collection.mutable.Map[String, Seq[Any]]): Seq[Timing] = {
    val timings = new ArrayBuffer[Timing]()
    for (question <- questions) {
      val firstAnswers = new ArrayBuffer[(String, Seq[Any])]()
      for (strategy <- question.strategies) {
        val (times, answers) = timeRuns(strategy, tables, runs)
        //every run of a strategy must give the same answer
        assertIdentical(question.id + "/" + strategy.name + "/" + format + " across runs",
          answers.zipWithIndex.map { case (a, i) => ("run" + i, a) })
        firstAnswers += ((strategy.name, answers.head))
        timings += Timing(question.id, strategy.name, format, median(times), times, answers.head.size)
        log.info(question.id + " " + strategy.name + " " + format + ": median " + median(times) +
          " ms, " + answers.head.size + " rows, runs " + times.mkString(","))
      }
      assertIdentical(question.id + "/" + format + " strategies", firstAnswers.toSeq)

      //answers must also not depend on the input format
      reference.get(question.id) match {
        case Some(expected) => assertIdentical(question.id + " formats",
          Seq(("first format", expected), (format, firstAnswers.head._2)))
        case None => reference(question.id) = firstAnswers.head._2
      }

      val planFile = Paths.get(plansDir, question.id + "-sql-" + format + ".txt")
      Files.write(planFile, Joins.explain(question, tables).getBytes(StandardCharsets.UTF_8))
    }
    timings.toSeq
  }

  //writes the file level enriched dataset and the per repo stats
  def writeOutputs(spark: SparkSession, tables: Tables, output: String) {
    val sc = spark.sparkContext
    FsUtil.deleteIfExists(sc.hadoopConfiguration, output)

    tables.filesDf.createOrReplaceTempView("files")
    tables.reposDf.createOrReplaceTempView("repos")
    tables.ranksDf.createOrReplaceTempView("ranks")

    //left join: every file is kept, license UNKNOWN and rank 0.0 when the repo has no row
    val enriched = spark.sql(SqlQueries.enriched)
    enriched.write.parquet(output + "/enriched.parquet")
    val enrichedCount = spark.read.parquet(output + "/enriched.parquet").count()
    val fileCount = tables.filesDf.count()
    if (enrichedCount != fileCount) {
      throw new IllegalStateException("enriched has " + enrichedCount + " rows but the corpus has " + fileCount)
    }
    log.info("enriched.parquet rows: " + enrichedCount)

    //repo<TAB>license<TAB>files<TAB>bytes<TAB>rank, no header, sorted by rank
    spark.sql(SqlQueries.repoStatsFull).coalesce(1).rdd.
      map(row => List(row.getString(0), row.getString(1), row.getLong(2), row.getLong(3), row.getDouble(4)).mkString("\t")).
      saveAsTextFile(output + "/repo_stats.tsv")
  }

  def quote(text: String): String = {
    "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
  }

  def toJson(args: Conf, spark: SparkSession, counts: Seq[(String, Long)], timings: Seq[Timing]): String = {
    val countText = counts.map { case (name, count) => quote(name) + ": " + count }.mkString(", ")
    val timingText = timings.map { t =>
      "    {\"question\": " + quote(t.question) + ", \"strategy\": " + quote(t.strategy) +
        ", \"format\": " + quote(t.format) + ", \"medianMs\": " + t.medianMs +
        ", \"runsMs\": [" + t.runsMs.mkString(", ") + "], \"resultRows\": " + t.rows + "}"
    }.mkString(",\n")
    "{\n" +
      "  \"input\": " + quote(args.inputLabel()) + ",\n" +
      "  \"inputPath\": " + quote(args.input()) + ",\n" +
      "  \"master\": " + quote(spark.sparkContext.master) + ",\n" +
      "  \"sparkVersion\": " + quote(spark.version) + ",\n" +
      "  \"cores\": " + spark.sparkContext.defaultParallelism + ",\n" +
      "  \"runsPerMeasurement\": " + args.runs() + ",\n" +
      "  \"sizeThresholdBytes\": " + args.sizeThreshold() + ",\n" +
      "  \"shufflePartitions\": " + args.shufflePartitions() + ",\n" +
      "  \"generatedAt\": " + quote(java.time.Instant.now().toString) + ",\n" +
      "  \"rowCounts\": {" + countText + "},\n" +
      "  \"results\": [\n" + timingText + "\n  ]\n}\n"
  }

  def main(argv: Array[String]) {
    val args = new Conf(argv)
    log.info("Input: " + args.input())
    log.info("Output: " + args.output())
    log.info("Results: " + args.results())
    log.info("Formats: " + args.formats())
    log.info("Runs: " + args.runs())
    log.info("Size threshold: " + args.sizeThreshold())

    val conf = new SparkConf().setAppName("EnrichJoins")
    if (args.numExecutors.isSupplied) {
      conf.set("spark.executor.instances", args.numExecutors().toString)
    }
    if (args.executorCores.isSupplied) {
      conf.set("spark.executor.cores", args.executorCores().toString)
    }
    if (args.executorMemory.isSupplied) {
      conf.set("spark.executor.memory", args.executorMemory())
    }
    //spark-submit sets the master; running the class directly means local mode
    if (!conf.contains("spark.master")) {
      conf.setMaster("local[*]")
    }
    conf.set("spark.sql.shuffle.partitions", args.shufflePartitions().toString)
    val spark = SparkSession.builder.config(conf).getOrCreate()
    spark.sparkContext.setLogLevel("warn")

    val formats = args.formats().split(",").map(_.trim).filter(_.nonEmpty).toSeq
    if (formats.contains("text") && (args.exportText() || !JoinInputs.textExists(spark, args.input()))) {
      log.info("Exporting text copy of the corpus to " + JoinInputs.textDir(args.input()))
      JoinInputs.exportText(spark, args.input())
    }

    val plansDir = Paths.get(args.results(), "join-plans")
    Files.createDirectories(plansDir)
    val questions = Joins.questions(args.sizeThreshold(), args.top())

    val reference = scala.collection.mutable.Map[String, Seq[Any]]()
    val timings = new ArrayBuffer[Timing]()
    var counts = Seq[(String, Long)]()
    var firstTables: Option[Tables] = None
    for (format <- formats) {
      val tables = JoinInputs.load(spark, args.input(), format)
      if (firstTables.isEmpty) {
        firstTables = Some(tables)
        counts = Seq(("files", tables.filesDf.count()), ("repos", tables.reposDf.count()),
          ("ranks", tables.ranksDf.count()))
        log.info("Row counts: " + counts.map { case (n, c) => n + "=" + c }.mkString(" "))
      }
      timings ++= benchmark(questions, tables, format, args.runs(), plansDir.toString, reference)
    }

    writeOutputs(spark, firstTables.get, args.output())

    Files.write(Paths.get(args.results(), "joins.json"),
      toJson(args, spark, counts, timings.toSeq).getBytes(StandardCharsets.UTF_8))
    log.info("All strategies and formats agree; wrote " + args.results() + "/joins.json")
    spark.stop()
  }
}
