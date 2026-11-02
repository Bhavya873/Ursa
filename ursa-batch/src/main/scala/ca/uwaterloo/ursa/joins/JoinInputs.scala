package ca.uwaterloo.ursa.joins

import org.apache.log4j._
import org.apache.spark.sql.{Row, SparkSession}

//reads the three input tables from parquet or from a tab separated text export (as A6 compared)
object JoinInputs {
  val log = Logger.getLogger(getClass().getName())

  val FilesSchema = "repo string, path string, sha string, lang string, sizeBytes long"
  val ReposSchema = "repo string, license string, fileCount long, totalBytes long"
  val RanksSchema = "repo string, pagerank double"

  def textDir(input: String): String = input + "/text"

  //text export of the corpus without the content column: one line per file, fields separated by a tab
  def exportText(spark: SparkSession, input: String) {
    val sc = spark.sparkContext
    FsUtil.deleteIfExists(sc.hadoopConfiguration, textDir(input))

    val files = spark.read.parquet(input + "/corpus.parquet").
      select("repo", "path", "sha", "lang", "sizeBytes").rdd.
      map(row => List(clean(row.getAs[String]("repo")), clean(row.getAs[String]("path")),
        clean(row.getAs[String]("sha")), clean(row.getAs[String]("lang")),
        row.getAs[Long]("sizeBytes").toString).mkString("\t"))
    files.saveAsTextFile(textDir(input) + "/corpus.tsv")

    val repos = spark.read.parquet(input + "/repos.parquet").rdd.
      map(row => List(clean(row.getAs[String]("repo")), clean(row.getAs[String]("license")),
        row.getAs[Long]("fileCount").toString, row.getAs[Long]("totalBytes").toString).mkString("\t"))
    repos.saveAsTextFile(textDir(input) + "/repos.tsv")
  }

  //null becomes the empty string; tabs and line breaks inside a value would break the format
  def clean(value: String): String = {
    if (value == null) "" else value.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')
  }

  def textExists(spark: SparkSession, input: String): Boolean = {
    val path = new org.apache.hadoop.fs.Path(textDir(input) + "/corpus.tsv")
    path.getFileSystem(spark.sparkContext.hadoopConfiguration).exists(path)
  }

  def load(spark: SparkSession, input: String, format: String): Tables = {
    if (format == "parquet") {
      loadParquet(spark, input)
    } else if (format == "text") {
      loadText(spark, input)
    } else {
      throw new IllegalArgumentException("unknown input format: " + format)
    }
  }

  //the rank file is text in both formats (it comes from the PageRank job)
  def ranksDf(spark: SparkSession, input: String) = {
    spark.read.schema(RanksSchema).option("sep", "\t").option("mode", "FAILFAST").csv(input + "/repo_rank.tsv")
  }

  def loadParquet(spark: SparkSession, input: String): Tables = {
    //only the needed columns are read, parquet skips the big content column
    val filesDf = spark.read.parquet(input + "/corpus.parquet").select("repo", "path", "sha", "lang", "sizeBytes")
    val reposDf = spark.read.parquet(input + "/repos.parquet").select("repo", "license", "fileCount", "totalBytes")
    val ranks = ranksDf(spark, input)

    val filesRdd = filesDf.rdd.map(row => FileRec(row.getAs[String]("repo"), row.getAs[String]("path"),
      row.getAs[String]("sha"), row.getAs[String]("lang"), row.getAs[Long]("sizeBytes")))
    val reposRdd = reposDf.rdd.map(row => RepoRec(row.getAs[String]("repo"), row.getAs[String]("license"),
      row.getAs[Long]("fileCount"), row.getAs[Long]("totalBytes")))
    val ranksRdd = ranks.rdd.map(row => (row.getAs[String]("repo"), row.getAs[Double]("pagerank")))
    Tables(filesRdd, reposRdd, ranksRdd, filesDf, reposDf, ranks)
  }

  def csv(spark: SparkSession, schema: String, path: String) = {
    //quote and escape are switched off because the export does not quote values
    spark.read.schema(schema).option("sep", "\t").option("quote", "").option("escape", "").
      option("mode", "FAILFAST").csv(path)
  }

  def loadText(spark: SparkSession, input: String): Tables = {
    val sc = spark.sparkContext
    val filesPath = textDir(input) + "/corpus.tsv"
    val reposPath = textDir(input) + "/repos.tsv"

    val filesRdd = sc.textFile(filesPath).map { line =>
      val column = line.split("\t", -1)
      FileRec(column(0), column(1), column(2), column(3), column(4).toLong)
    }
    val reposRdd = sc.textFile(reposPath).map { line =>
      val column = line.split("\t", -1)
      RepoRec(column(0), column(1), column(2).toLong, column(3).toLong)
    }
    val ranksRdd = sc.textFile(input + "/repo_rank.tsv").map { line =>
      val column = line.split("\t", -1)
      (column(0), column(1).toDouble)
    }
    Tables(filesRdd, reposRdd, ranksRdd, csv(spark, FilesSchema, filesPath),
      csv(spark, ReposSchema, reposPath), ranksDf(spark, input))
  }
}
