package ca.uwaterloo.ursa.index

import scala.util.Random

import org.apache.hadoop.fs.Path
import org.apache.log4j._
import org.apache.spark.SparkConf
import org.apache.spark.sql.SparkSession
import org.rogach.scallop._

//one row of corpus.parquet
case class CorpusFile(repo: String, path: String, sha: String, lang: String, sizeBytes: Long, content: String)

//deterministic synthetic corpus for tests and for scripts/measure-index.sh
object ToyCorpus {
  val log = Logger.getLogger(getClass().getName())

  class Conf(args: Seq[String]) extends ScallopConf(args) {
    mainOptions = Seq(output, files)
    val output = opt[String](descr = "output directory, corpus.parquet is written inside", required = true)
    val files = opt[Int](descr = "number of files", required = false, default = Some(2000))
    val seed = opt[Long](descr = "random seed", required = false, default = Some(42L))
    verify()
  }

  private val words = Vector("get", "http", "response", "request", "user", "name", "list", "map", "index", "token",
    "parse", "build", "value", "key", "node", "tree", "stream", "buffer", "reader", "writer", "file", "path",
    "error", "result", "option", "future", "spark", "kafka", "config", "server", "client", "cache", "queue")
  private val kinds = Vector("class", "interface", "trait", "object", "enum")

  //makes n files, the same seed always gives the same files
  def files(n: Int, seed: Long): Seq[CorpusFile] = {
    val random = new Random(seed)
    (0 until n).map(i => makeFile(i, random))
  }

  private def makeFile(i: Int, random: Random): CorpusFile = {
    val repo = "org/repo" + (i % 5)
    val lang = if (i % 3 == 0) "scala" else "java"
    val extension = if (lang == "scala") ".scala" else ".java"
    val className = pick(random) .capitalize + pick(random).capitalize + i
    val path = "src/main/" + pick(random) + "/" + className + extension
    val lines = (0 until 3 + random.nextInt(12)).map(_ => makeLine(random))
    val header = kinds(random.nextInt(kinds.size)) + " " + className + " {"
    val content = (header +: lines :+ "}").mkString("\n")
    CorpusFile(repo, path, "sha" + i, lang, content.getBytes("UTF-8").length.toLong, content)
  }

  //a line mixes camelCase identifiers, snake_case names and repeated words
  private def makeLine(random: Random): String = {
    val count = 2 + random.nextInt(6)
    (0 until count).map(_ => makeIdentifier(random)).mkString(" ")
  }

  private def makeIdentifier(random: Random): String = {
    random.nextInt(3) match {
      case 0 => pick(random)
      case 1 => pick(random) + pick(random).capitalize
      case _ => pick(random) + "_" + pick(random)
    }
  }

  //skewed pick so some words are common and some are rare
  private def pick(random: Random): String = {
    val index = math.min(random.nextInt(words.size), random.nextInt(words.size))
    words(index)
  }

  //writes <dir>/corpus.parquet
  def writeParquet(spark: SparkSession, dir: String, corpus: Seq[CorpusFile], partitions: Int = 2): Unit = {
    import spark.implicits._
    val frame = spark.createDataset(corpus).toDF()
    frame.repartition(partitions).write.mode("overwrite").parquet(new Path(dir, "corpus.parquet").toString)
  }

  def main(argv: Array[String]): Unit = {
    val args = new Conf(argv)
    log.info("Output: " + args.output())
    log.info("Files: " + args.files())
    log.info("Seed: " + args.seed())

    val conf = new SparkConf().setAppName("ToyCorpus")
    if (!conf.contains("spark.master")) {
      conf.setMaster("local[2]")
    }
    val spark = SparkSession.builder().config(conf).getOrCreate()
    spark.sparkContext.setLogLevel("warn")
    writeParquet(spark, args.output(), files(args.files(), args.seed()))
    spark.stop()
  }
}
