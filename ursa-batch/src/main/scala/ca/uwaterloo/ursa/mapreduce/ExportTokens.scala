package ca.uwaterloo.ursa.mapreduce

import ca.uwaterloo.ursa.common.Tokenizer
import org.apache.hadoop.fs._
import org.apache.log4j._
import org.apache.spark.sql.SparkSession
import org.rogach.scallop._

//exports one line per source file holding its distinct identifier tokens, the input of the PMI mapreduce jobs
object ExportTokens {
  val log = Logger.getLogger(getClass().getName())

  class Conf(args: Seq[String]) extends ScallopConf(args) {
    mainOptions = Seq(input, output)
    val input = opt[String](descr = "directory holding corpus.parquet", required = true)
    val output = opt[String](descr = "output path for the token lines", required = true)
    val maxTokens = opt[Int](descr = "most tokens kept per file", required = false, default = Some(200))
    verify()
  }

  //removes the licence header: the block comment and the line comments at the start of the file
  def stripHeader(content: String): String = {
    val withoutBlock = content.replaceFirst("(?s)\\A\\s*/\\*.*?\\*/", "")
    withoutBlock.replaceFirst("\\A(\\s*//[^\\n]*\\n)+", "")
  }

  //removes comment lines that name an author, they put people's names next to the words of the code
  def stripAuthorLines(content: String): String = {
    content.split("\n", -1).filterNot { line =>
      val trimmed = line.trim
      line.contains("@author") && (trimmed.startsWith("*") || trimmed.startsWith("//") || trimmed.startsWith("/*"))
    }.mkString("\n")
  }

  //gets the distinct tokens of a file in first seen order and keeps the first maxTokens of them
  def distinctTokens(content: String, maxTokens: Int): Seq[String] = {
    val tokens = Tokenizer.tokenize(stripAuthorLines(stripHeader(content)))
    tokens.distinct.take(maxTokens)
  }

  def main(argv: Array[String]) {
    val args = new Conf(argv)
    log.info("Input: " + args.input())
    log.info("Output: " + args.output())
    log.info("Max tokens: " + args.maxTokens())

    val spark = SparkSession.builder().appName("ExportTokens").getOrCreate()
    spark.sparkContext.setLogLevel("warn")

    //delete the output if it already exists
    val outputDir = new Path(args.output())
    outputDir.getFileSystem(spark.sparkContext.hadoopConfiguration).delete(outputDir, true)

    //read the corpus and write one line of tokens per file, skipping files with fewer than two tokens
    val maxTokens = args.maxTokens()
    val corpus = spark.read.parquet(args.input() + "/corpus.parquet")
    val lines = corpus.select("content").rdd
      .map(row => distinctTokens(row.getString(0), maxTokens))
      .filter(tokens => tokens.size >= 2)
      .map(tokens => tokens.mkString(" "))

    lines.saveAsTextFile(args.output())
    spark.stop()
  }
}
