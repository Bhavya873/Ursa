package ca.uwaterloo.ursa.joins

import org.apache.log4j._
import org.apache.spark.{SparkConf, SparkContext}
import org.apache.spark.sql.SparkSession
import org.rogach.scallop._

import scala.util.Random

case class CorpusRow(repo: String, path: String, sha: String, lang: String, sizeBytes: Long, content: String)
case class RepoRow(repo: String, license: String, fileCount: Long, totalBytes: Long)

//generated stand-in for the real corpus, with the awkward cases the joins must survive:
//repos without a license, repos without a rank, files of repos missing from the repos table,
//files without a language, tied ranks, and quote/backslash characters in paths
case class JoinFixtureData(files: Seq[CorpusRow], repos: Seq[RepoRow], ranks: Seq[(String, Double)])

object JoinFixture {
  val log = Logger.getLogger(getClass().getName())

  class Conf(args: Seq[String]) extends ScallopConf(args) {
    mainOptions = Seq(output, repos, files)
    val output = opt[String](descr = "directory to write corpus.parquet, repos.parquet, repo_rank.tsv, text/", required = true)
    val repos = opt[Int](descr = "number of repos", required = false, default = Some(100))
    val files = opt[Int](descr = "number of files", required = false, default = Some(20000))
    val seed = opt[Int](descr = "random seed", required = false, default = Some(451))
    verify()
  }

  def build(numRepos: Int, numFiles: Int, seed: Int): JoinFixtureData = {
    val random = new Random(seed)
    val licenses = Array("Apache-2.0", "MIT", "BSD-3-Clause", "EPL-2.0")

    //every 7th repo has no license, every 11th repo has no rank row
    val repos = (0 until numRepos).map { i =>
      val license = if (i % 7 == 3) null else licenses(i % licenses.length)
      RepoRow("org/repo" + i, license, 0L, 0L)
    }
    //ranks repeat every 13 repos so there are ties
    val ranks = (0 until numRepos).filter(i => i % 11 != 5).
      map(i => ("org/repo" + i, ((i % 13) + 1) / 100.0))

    val files = (0 until numFiles).map { i =>
      //skewed: low repo numbers get more files; every 50th file belongs to a repo with no metadata
      val repo = if (i % 50 == 7) "orphan/repo" + (i % 5)
        else "org/repo" + (random.nextDouble() * random.nextDouble() * numRepos).toInt
      val lang = if (i % 40 == 9) null else if (i % 3 == 0) "scala" else "java"
      val path = if (i % 97 == 0) "src/we\"ird\\name" + i + ".java" else "src/main/pkg" + (i % 17) + "/File" + i + ".java"
      CorpusRow(repo, path, "%040x".format(i), lang, 100L + random.nextInt(50000), "class File" + i + " {}")
    }

    //repo table totals match the files, as the corpus job would write them
    val perRepo = files.groupBy(_.repo).map { case (repo, rows) => (repo, (rows.size.toLong, rows.map(_.sizeBytes).sum)) }
    val repoRows = repos.map(r => perRepo.get(r.repo) match {
      case Some((count, bytes)) => r.copy(fileCount = count, totalBytes = bytes)
      case None => r
    })
    JoinFixtureData(files, repoRows, ranks)
  }

  def write(spark: SparkSession, data: JoinFixtureData, output: String) {
    import spark.implicits._
    val sc = spark.sparkContext
    FsUtil.deleteIfExists(sc.hadoopConfiguration, output)

    data.files.toDF().write.parquet(output + "/corpus.parquet")
    data.repos.toDF().write.parquet(output + "/repos.parquet")
    sc.parallelize(data.ranks.map { case (repo, rank) => repo + "\t" + rank }, 1).
      saveAsTextFile(output + "/repo_rank.tsv")
    JoinInputs.exportText(spark, output)
  }

  def main(argv: Array[String]) {
    val args = new Conf(argv)
    log.info("Output: " + args.output())
    log.info("Repos: " + args.repos())
    log.info("Files: " + args.files())

    val conf = new SparkConf().setAppName("JoinFixture")
    if (!conf.contains("spark.master")) {
      conf.setMaster("local[*]")
    }
    val spark = SparkSession.builder.config(conf).getOrCreate()
    spark.sparkContext.setLogLevel("warn")

    write(spark, build(args.repos(), args.files(), args.seed()), args.output())
    spark.stop()
  }
}
