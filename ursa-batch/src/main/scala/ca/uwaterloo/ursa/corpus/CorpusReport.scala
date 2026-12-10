package ca.uwaterloo.ursa.corpus

import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files

import org.apache.log4j._
import org.apache.spark.sql.SparkSession
import org.rogach.scallop._

//writes the corpus report (results/corpus-stats.json) from the merged corpus: the repo rows of repos.parquet plus the merged stats json
//every number is read from the files the build wrote; repos failed is the number of lines in failed.txt
object CorpusReport {
  val log = Logger.getLogger(getClass().getName())

  class Conf(args: Seq[String]) extends ScallopConf(args) {
    val input = opt[String](descr = "merged corpus directory holding repos.parquet and corpus-stats.json", required = true)
    val output = opt[String](descr = "local path of the report json", required = false, default = Some("results/corpus-stats.json"))
    val stats = opt[String](descr = "merged stats json (default: <input>/corpus-stats.json)", required = false)
    val label = opt[String](descr = "value of the \"input\" field", required = true)
    val repoList = opt[String](descr = "repo list file the corpus was built from, recorded as repoList", required = false)
    val failed = opt[String](descr = "failed.txt of the batched build, one repo per line; a missing file counts as 0 failed", required = false)
    val licenses = opt[String](descr = "also write a tab separated repo/licence file here", required = false)
    verify()
  }

  def quote(s: String): String = {
    "\"" + s.flatMap {
      case '"' => "\\\""
      case '\\' => "\\\\"
      case '\n' => "\\n"
      case '\t' => "\\t"
      case c if c < ' ' => "\\u%04x".format(c.toInt)
      case c => c.toString
    } + "\""
  }

  //licence and number of repos, the most common first
  def licenseCounts(repos: Seq[RepoRow]): Seq[(String, Int)] = {
    repos.groupBy(_.license).map { case (license, rs) => (license, rs.size) }.toSeq.sortBy { case (license, n) => (-n, license) }
  }

  //non empty lines of failed.txt, 0 when the file does not exist
  def countFailed(file: Option[File]): Int = {
    file.filter(_.isFile).map { f =>
      new String(Files.readAllBytes(f.toPath), StandardCharsets.UTF_8).split("\n").count(_.trim.nonEmpty)
    }.getOrElse(0)
  }

  //the report as json; mergedStats is the merged stats json text, embedded as it is
  def toJson(label: String, repoList: Option[String], failed: Int, mergedStats: String, repos: Seq[RepoRow]): String = {
    val merged = mergedStats.trim.replace("\n", "\n ")
    val lic = licenseCounts(repos).map { case (license, n) => "\n  " + quote(license) + ": " + n }.mkString(",")
    val rows = repos.map { r =>
      "\n  {\n   \"repo\": " + quote(r.repo) + ",\n   \"license\": " + quote(r.license) + ",\n   \"fileCount\": " + r.fileCount +
        ",\n   \"totalBytes\": " + r.totalBytes + ",\n   \"headSha\": " + quote(r.headSha) + ",\n   \"lastCommit\": " + quote(r.lastCommit) + "\n  }"
    }.mkString(",")
    "{\n \"input\": " + quote(label) + ",\n" +
      repoList.map(l => " \"repoList\": " + quote(l) + ",\n").getOrElse("") +
      " \"reposCloned\": " + repos.size + ",\n \"reposFailed\": " + failed + ",\n \"merged\": " + merged +
      ",\n \"licenseCounts\": {" + lic + "\n },\n \"repos\": [" + rows + "\n ]\n}\n"
  }

  def writeFile(path: String, text: String): Unit = {
    val file = new File(path).getAbsoluteFile
    file.getParentFile.mkdirs()
    Files.write(file.toPath, text.getBytes(StandardCharsets.UTF_8))
  }

  def main(argv: Array[String]): Unit = {
    val args = new Conf(argv)

    log.info("Input: " + args.input())
    log.info("Output: " + args.output())

    val spark = SparkSession.builder().appName("CorpusReport").getOrCreate()
    spark.sparkContext.setLogLevel("warn")
    import spark.implicits._

    val repos = spark.read.parquet(args.input() + "/repos.parquet").as[RepoRow].collect().sortBy(_.repo).toSeq
    val statsPath = args.stats.getOrElse(args.input() + "/corpus-stats.json")
    val merged = new String(Files.readAllBytes(new File(statsPath).toPath), StandardCharsets.UTF_8)
    val failed = countFailed(args.failed.toOption.map(new File(_)))
    writeFile(args.output(), toJson(args.label(), args.repoList.toOption, failed, merged, repos))
    if (args.licenses.isSupplied) {
      writeFile(args.licenses(), repos.map(r => r.repo + "\t" + r.license + "\n").mkString)
    }
    log.info("Repos: " + repos.size + ", failed: " + failed)
    spark.stop()
  }
}
