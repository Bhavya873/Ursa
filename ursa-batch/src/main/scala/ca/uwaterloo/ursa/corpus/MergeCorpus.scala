package ca.uwaterloo.ursa.corpus

import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files

import ca.uwaterloo.ursa.{Conf, Config}
import com.fasterxml.jackson.core.{JsonFactory, JsonParser, JsonToken}
import org.apache.hadoop.fs.Path
import org.apache.log4j._
import org.apache.spark.SparkContext
import org.apache.spark.sql.SparkSession

//counts one CorpusBuilder run wrote to its stats json
//excluded lists the repos that run left out because of their licence (CorpusBuilder --permissive-only)
case class BatchStats(seen: Long, kept: Long, seenBytes: Long, keptBytes: Long, dropped: Map[String, Long], excluded: Seq[ExcludedRepo] = Seq())

//merges the batch outputs of scripts/build-corpus-batched.sh into one corpus
//input is the directory that holds one directory per batch, each with corpus.parquet, repos.parquet and stats.json
object MergeCorpus {
  val log = Logger.getLogger(getClass().getName())

  //batch directories that finished, in name order
  def listBatches(input: String): Seq[File] = {
    val dirs = Option(new File(input).listFiles()).getOrElse(Array[File]()).filter(_.isDirectory).sortBy(_.getName)
    dirs.filter(dir => new File(dir, "corpus.parquet").isDirectory && new File(dir, "stats.json").isFile).toSeq
  }

  //reads the excludedRepos array, the parser is on its field name
  def readExcluded(parser: JsonParser): Seq[ExcludedRepo] = {
    val out = new scala.collection.mutable.ArrayBuffer[ExcludedRepo]()
    parser.nextToken() //START_ARRAY
    var token = parser.nextToken()
    while (token != JsonToken.END_ARRAY) {
      var repo = ""
      var license = ""
      var files = 0L
      token = parser.nextToken()
      while (token != JsonToken.END_OBJECT) {
        val field = parser.getCurrentName
        parser.nextToken()
        field match {
          case "repo" => repo = parser.getText
          case "license" => license = parser.getText
          case "files" => files = parser.getLongValue
          case _ => parser.skipChildren()
        }
        token = parser.nextToken()
      }
      out += ExcludedRepo(repo, license, files)
      token = parser.nextToken()
    }
    out.toSeq
  }

  //reads the json CorpusBuilder.writeStats wrote with jackson's streaming parser: four totals, then one count per drop reason,
  //then the excluded repos if there are any
  //(streaming only, because jackson-databind and jackson-core do not match on the classpath)
  def readBatchStats(file: File): BatchStats = {
    val parser = new JsonFactory().createParser(file)
    val totals = new scala.collection.mutable.HashMap[String, Long]()
    val reasons = new scala.collection.mutable.HashMap[String, Long]()
    var excluded = Seq[ExcludedRepo]()
    try {
      var depth = 0
      var name = ""
      var token = parser.nextToken()
      while (token != null) {
        if (token == JsonToken.START_OBJECT) {
          depth += 1
        } else if (token == JsonToken.END_OBJECT) {
          depth -= 1
        } else if (token == JsonToken.FIELD_NAME) {
          name = parser.getCurrentName
          if (depth == 1 && name == "excludedRepos") excluded = readExcluded(parser)
        } else if (token == JsonToken.VALUE_NUMBER_INT) {
          if (depth == 1) totals(name) = parser.getLongValue else reasons(name) = parser.getLongValue
        }
        token = parser.nextToken()
      }
    } finally {
      parser.close()
    }
    BatchStats(totals("filesSeen"), totals("filesKept"), totals("bytesSeen"), totals("bytesKept"), reasons.toMap, excluded)
  }

  //adds the counts of two batches, drop reasons are summed by name
  def addStats(a: BatchStats, b: BatchStats): BatchStats = {
    val reasons = (a.dropped.keySet ++ b.dropped.keySet).map(reason => (reason, a.dropped.getOrElse(reason, 0L) + b.dropped.getOrElse(reason, 0L))).toMap
    BatchStats(a.seen + b.seen, a.kept + b.kept, a.seenBytes + b.seenBytes, a.keptBytes + b.keptBytes, reasons, a.excluded ++ b.excluded)
  }

  //keeps the copy with the smallest repo name, then smallest path (same rule as CorpusBuilder)
  def pickRow(a: CorpusRow, b: CorpusRow): CorpusRow = {
    if (Ordering[(String, String)].lteq((a.repo, a.path), (b.repo, b.path))) a else b
  }

  //a repo listed twice keeps one row: the one with a head sha, then the later commit
  def pickRepo(a: RepoRow, b: RepoRow): RepoRow = {
    if (a.headSha.isEmpty != b.headSha.isEmpty) {
      if (a.headSha.nonEmpty) a else b
    } else if (a.lastCommit != b.lastCommit) {
      if (a.lastCommit > b.lastCommit) a else b
    } else if (a.headSha <= b.headSha) {
      a
    } else {
      b
    }
  }

  val permissiveLicenses = Set("Apache-2.0", "MIT", "BSD")

  //writes the merged counts by hand as json; filesDropped.duplicate includes the cross batch copies
  def writeStats(path: String, total: BatchStats, crossBatchDuplicates: Long, batches: Int, excluded: Seq[ExcludedRepo] = Seq()): Unit = {
    val reasons = total.dropped.toSeq.sortBy(_._1).map { case (reason, count) => "    \"" + reason + "\": " + count }.mkString(",\n")
    val json = "{\n  \"batches\": " + batches + ",\n  \"filesSeen\": " + total.seen + ",\n  \"filesKept\": " + total.kept +
      ",\n  \"bytesSeen\": " + total.seenBytes + ",\n  \"bytesKept\": " + total.keptBytes +
      ",\n  \"crossBatchDuplicates\": " + crossBatchDuplicates + ",\n  \"filesDropped\": {\n" + reasons + "\n  },\n  \"excludedRepos\": [" +
      CorpusBuilder.excludedJson(excluded) +
      (if (excluded.isEmpty) "" else "\n  ") + "]\n}\n"
    val file = new File(path)
    if (file.getAbsoluteFile.getParentFile != null) {
      file.getAbsoluteFile.getParentFile.mkdirs()
    }
    Files.write(file.toPath, json.getBytes(StandardCharsets.UTF_8))
  }

  //runs the whole merge on a spark context
  def mergeCorpus(sc: SparkContext, input: String, output: String, statsPath: String, permissiveOnly: Boolean = false): Unit = {
    //check the input first, so a wrong path does not delete a good output
    val batches = listBatches(input)
    if (batches.isEmpty) {
      throw new IllegalArgumentException("no finished batch in " + input)
    }
    val outputDir = new Path(output)
    outputDir.getFileSystem(sc.hadoopConfiguration).delete(outputDir, true)

    val spark = SparkSession.builder().config(sc.getConf).getOrCreate()
    import spark.implicits._

    //every batch already dropped its own duplicates, so what is left is shared between batches
    val allRows = spark.read.parquet(batches.map(b => new File(b, "corpus.parquet").getPath): _*).as[CorpusRow].rdd
    val repoMeta = spark.read.parquet(batches.map(b => new File(b, "repos.parquet").getPath): _*).as[RepoRow].rdd
      .map(repo => (repo.repo, repo)).reduceByKey(pickRepo).values.collect().sortBy(_.repo).toSeq

    //with permissiveOnly the files of repos under another licence are dropped before the duplicate check,
    //so a file shared with a permissive repo stays in that repo
    val excludedLicense = if (permissiveOnly) repoMeta.filterNot(r => permissiveLicenses.contains(r.license)).map(r => (r.repo, r.license)).toMap else Map[String, String]()
    val rows = if (excludedLicense.isEmpty) allRows else allRows.filter(row => !excludedLicense.contains(row.repo))
    val excludedFiles = if (excludedLicense.isEmpty) Map[String, Long]() else allRows.filter(row => excludedLicense.contains(row.repo)).map(row => (row.repo, 1L)).reduceByKey(_ + _).collectAsMap().toMap
    val excludedHere = excludedLicense.toSeq.map { case (repo, license) => ExcludedRepo(repo, license, excludedFiles.getOrElse(repo, 0L)) }
    val unique = rows.map(row => (row.sha, row)).reduceByKey(pickRow).values.cache()
    val rowsRead = rows.count()
    val kept = unique.count()
    val keptBytes = unique.map(_.sizeBytes).fold(0L)(_ + _)
    val crossBatchDuplicates = rowsRead - kept

    //repo metadata of every batch, with the file counts of the merged corpus
    val keptByRepo = unique.map(row => (row.repo, (1L, row.sizeBytes))).reduceByKey((a, b) => (a._1 + b._1, a._2 + b._2)).collectAsMap()
    val repoRows = repoMeta.filterNot(r => excludedLicense.contains(r.repo)).map { repo =>
      val (count, bytes) = keptByRepo.getOrElse(repo.repo, (0L, 0L))
      repo.copy(fileCount = count, totalBytes = bytes)
    }

    //parquet output
    unique.toDF().write.parquet(new Path(output, "corpus.parquet").toString)
    repoRows.toDF().write.parquet(new Path(output, "repos.parquet").toString)

    //counts are the sums over the batches, the cross batch copies are one more kind of duplicate
    val summed = batches.map(b => readBatchStats(new File(b, "stats.json"))).reduce(addStats)
    //repos the batch builds already excluded (CorpusBuilder --permissive-only) plus the ones excluded here; a repo listed twice counts once
    val excluded = (summed.excluded ++ excludedHere).groupBy(_.repo).values.map(es => es.head.copy(files = es.map(_.files).sum)).toSeq
    val duplicates = summed.dropped.getOrElse("duplicate", 0L) + crossBatchDuplicates
    val withDuplicates = summed.dropped + ("duplicate" -> duplicates)
    //files of excluded repos are one more drop reason, so seen = kept + dropped still holds (the batch builds counted theirs already)
    val dropped = if (excludedHere.isEmpty) withDuplicates else withDuplicates + ("excludedLicense" -> (withDuplicates.getOrElse("excludedLicense", 0L) + excludedHere.map(_.files).sum))
    val total = summed.copy(kept = kept, keptBytes = keptBytes, dropped = dropped, excluded = Seq())
    writeStats(statsPath, total, crossBatchDuplicates, batches.size, excluded)
    excluded.foreach(e => log.warn("Excluded repo " + e.repo + " (licence " + e.license + "), " + e.files + " files"))
    log.info("Batches: " + batches.size + ", files seen: " + total.seen + ", kept: " + kept + ", cross batch duplicates: " + crossBatchDuplicates)
  }

  def main(argv: Array[String]): Unit = {
    val args = new Conf(argv)

    log.info("Input: " + args.input())
    log.info("Output: " + args.output())
    log.info("Stats: " + args.stats())

    val conf = Config.sparkConf("MergeCorpus", args)
    val sc = new SparkContext(conf)
    sc.setLogLevel("warn")

    mergeCorpus(sc, args.input(), args.output(), args.stats(), args.permissiveOnly())
    sc.stop()
  }
}
