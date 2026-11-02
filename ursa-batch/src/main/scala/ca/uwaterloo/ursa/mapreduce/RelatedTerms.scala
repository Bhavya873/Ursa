package ca.uwaterloo.ursa.mapreduce

import org.apache.hadoop.conf.Configuration
import org.apache.hadoop.fs.{FileSystem, Path}
import org.apache.log4j.Logger
import org.rogach.scallop.ScallopConf

import java.io.{BufferedReader, InputStreamReader, OutputStreamWriter, PrintWriter}
import scala.collection.mutable

//turns PairsPMI / StripesPMI output (x TAB y TAB pmi TAB count) into the top related terms per token as json lines
object RelatedTerms {
  val log = Logger.getLogger(getClass().getName())

  class Conf(args: Seq[String]) extends ScallopConf(args) {
    mainOptions = Seq(input, output, topK, threshold)
    val input = opt[String](descr = "directory with PMI job output (part-r-* files)", required = true)
    val output = opt[String](descr = "output file, e.g. related-terms.jsonl", required = true)
    val topK = opt[Int](descr = "related terms kept per token", required = false, default = Some(20))
    val threshold = opt[Int](descr = "minimum co-occurrence count", required = false, default = Some(10))
    verify()
  }

  case class Related(term: String, pmi: Double, count: Long)

  //parses one output line, None if malformed or below the threshold
  def parseLine(line: String, threshold: Int): Option[(String, Related)] = {
    val parts = line.split("\t")
    if (parts.length != 4) {
      None
    } else {
      val count = parts(3).toLong
      if (count < threshold) None else Some((parts(0), Related(parts(1), parts(2).toDouble, count)))
    }
  }

  //keeps the topK highest pmi per token, ties broken by count then term so the output is deterministic
  def topRelated(pairs: Iterator[(String, Related)], topK: Int): Map[String, List[Related]] = {
    val byToken = mutable.Map[String, List[Related]]()
    for ((token, related) <- pairs) {
      byToken(token) = related :: byToken.getOrElse(token, List())
    }
    byToken.map { case (token, all) =>
      val sorted = all.sortBy(r => (-r.pmi, -r.count, r.term)).take(topK)
      (token, sorted)
    }.toMap
  }

  def escapeJson(text: String): String = {
    text.flatMap {
      case '"' => "\\\""
      case '\\' => "\\\\"
      case c if c < ' ' => "\\u%04x".format(c.toInt)
      case c => c.toString
    }
  }

  def toJsonLine(token: String, related: List[Related]): String = {
    val items = related.map(r => "{\"term\":\"" + escapeJson(r.term) + "\",\"pmi\":" + r.pmi + ",\"count\":" + r.count + "}")
    "{\"term\":\"" + escapeJson(token) + "\",\"related\":[" + items.mkString(",") + "]}"
  }

  def readLines(fs: FileSystem, inputDir: Path): Iterator[String] = {
    fs.listStatus(inputDir).filter(_.getPath.getName.startsWith("part-")).sortBy(_.getPath.getName).iterator.flatMap { file =>
      val reader = new BufferedReader(new InputStreamReader(fs.open(file.getPath), "UTF-8"))
      Iterator.continually(reader.readLine()).takeWhile(_ != null)
    }
  }

  def main(argv: Array[String]): Unit = {
    val args = new Conf(argv)

    log.info("Input: " + args.input())
    log.info("Output: " + args.output())
    log.info("Top K: " + args.topK())
    log.info("Threshold: " + args.threshold())

    val inputDir = new Path(args.input())
    val fs = inputDir.getFileSystem(new Configuration())

    val pairs = readLines(fs, inputDir).flatMap(line => parseLine(line, args.threshold()))
    val related = topRelated(pairs, args.topK())

    val writer = new PrintWriter(new OutputStreamWriter(fs.create(new Path(args.output()), true), "UTF-8"))
    for (token <- related.keys.toList.sorted) {
      writer.println(toJsonLine(token, related(token)))
    }
    writer.close()
  }
}
