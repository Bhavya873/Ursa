package ca.uwaterloo.ursa.index

import org.apache.hadoop.conf.Configuration
import org.apache.hadoop.fs.Path
import org.apache.log4j._
import org.rogach.scallop._

import ca.uwaterloo.ursa.common.PostingsFormats

//measured sizes of one set of postings in the three formats
case class CompressionResult(numTerms: Long, numPostings: Long, rawLongsBytes: Long,
                             gapFixedBytes: Long, gapVariableBytes: Long)

//encodes every term of an index three ways and adds up the bytes
//streams over the index one term at a time, so it needs no spark and little memory
object CompressionStudy {
  val log = Logger.getLogger(getClass().getName())

  class Conf(args: Seq[String]) extends ScallopConf(args) {
    mainOptions = Seq(input, output)
    val input = opt[String](descr = "index directory written by BuildIndex", required = true)
    val output = opt[String](descr = "output json file", required = false, default = Some("results/compression.json"))
    val label = opt[String](descr = "value of the \"input\" field in the json (default: the index directory)", required = false)
    verify()
  }

  //adds up the encoded sizes of every term
  def study(postings: Iterator[(String, Seq[(Long, Int)])]): CompressionResult = {
    var numTerms = 0L
    var numPostings = 0L
    var raw = 0L
    var fixed = 0L
    var variable = 0L
    postings.foreach { case (_, termPostings) =>
      numTerms += 1
      numPostings += termPostings.size
      raw += PostingsFormats.sizeOfRawLongs(termPostings)
      fixed += PostingsFormats.sizeOfGapFixed(termPostings)
      variable += PostingsFormats.sizeOfGapVariable(termPostings)
    }
    CompressionResult(numTerms, numPostings, raw, fixed, variable)
  }

  def toJson(input: String, result: CompressionResult): String = {
    "{\"input\":\"" + BuildIndex.escapeJson(input) + "\"" +
      ",\"numTerms\":" + result.numTerms +
      ",\"numPostings\":" + result.numPostings +
      ",\"formats\":{" +
      formatJson("rawLongs", result.rawLongsBytes, result) + "," +
      formatJson("gapFixed", result.gapFixedBytes, result) + "," +
      formatJson("gapVariable", result.gapVariableBytes, result) + "}}\n"
  }

  //ratioVsRaw is raw bytes divided by this format's bytes
  private def formatJson(name: String, bytes: Long, result: CompressionResult): String = {
    val ratio = if (bytes == 0L) 0.0 else result.rawLongsBytes.toDouble / bytes.toDouble
    val perPosting = if (result.numPostings == 0L) 0.0 else bytes.toDouble / result.numPostings.toDouble
    "\"" + name + "\":{\"bytes\":" + bytes + ",\"bytesPerPosting\":" + perPosting + ",\"ratioVsRaw\":" + ratio + "}"
  }

  def main(argv: Array[String]): Unit = {
    val args = new Conf(argv)
    log.info("Input: " + args.input())
    log.info("Output: " + args.output())

    val result = study(IndexReader.readPostings(args.input()))
    val hadoopConf = new Configuration()
    val outputPath = new Path(args.output())
    val fs = outputPath.getFileSystem(hadoopConf)
    fs.delete(outputPath, true)
    BuildIndex.writeText(fs, outputPath, toJson(args.label.getOrElse(args.input()), result))
  }
}
