package ca.uwaterloo.ursa.mapreduce

import org.apache.hadoop.fs.Path
import org.apache.log4j.Logger
import org.apache.spark.{SparkConf, SparkContext}
import org.apache.spark.rdd.RDD
import org.rogach.scallop.ScallopConf
import tl.lin.data.map.HMapStFW

import scala.collection.JavaConverters._

//adapted from course A2 Config.scala
class PmiSparkConf(args: Seq[String]) extends ScallopConf(args) {
  mainOptions = Seq(input, output, threshold)
  val input = opt[String](descr = "input path", required = true)
  val output = opt[String](descr = "output path", required = true)
  val threshold = opt[Int](descr = "minimum co-occurrence count", required = false, default = Some(10))
  val maxTokens = opt[Int](descr = "only the first N tokens of each line are used", required = false, default = Some(40))
  verify()
}

//adapted from course A2 StripesPMI, used as a cross-check of the Hadoop jobs
object StripesPMISpark {
  val log = Logger.getLogger(getClass().getName())

  //generates one stripe per distinct token in the line
  def getWordStripes(line: String, maxTokens: Int): List[(String, HMapStFW)] = {
    val uniqueWords = PmiSupport.uniqueLeadingTokens(line, maxTokens).asScala.toArray

    if (uniqueWords.length > 1) {
      uniqueWords.indices.map { i =>
        val stripe = new HMapStFW()
        for (j <- uniqueWords.indices) {
          if (i != j) {
            stripe.increment(uniqueWords(j), 1.0f)
          }
        }
        (uniqueWords(i), stripe)
      }.toList
    } else {
      List()
    }
  }

  //counts how many lines each token is in
  def getWordCount(lines: RDD[String], maxTokens: Int): scala.collection.Map[String, Long] = {
    val preCombinedCount = lines.flatMap(line => PmiSupport.uniqueLeadingTokens(line, maxTokens).asScala.map(word => (word, 1L)))
    preCombinedCount.reduceByKey((leftCount, rightCount) => leftCount + rightCount).collectAsMap()
  }

  //returns (x, y, pmi, count) for every ordered pair whose count meets the threshold
  def getPmi(sc: SparkContext, inputPath: String, threshold: Int, maxTokens: Int): RDD[(String, String, Double, Long)] = {
    val lines = sc.textFile(inputPath)

    //first pass - total lines and lines per token
    val totalLines = lines.count()
    val globalTotalLines = sc.broadcast(totalLines)
    val globalWordCount = sc.broadcast(getWordCount(lines, maxTokens))

    //second pass - combined stripes
    val combinedStripes = lines.flatMap(line => getWordStripes(line, maxTokens)).reduceByKey((leftStripe, rightStripe) => {
      leftStripe.plus(rightStripe)
      leftStripe
    })

    combinedStripes.flatMap {
      case (leftWord, stripe) =>
        val leftWordCountOption = globalWordCount.value.get(leftWord)
        val total = globalTotalLines.value

        if (leftWordCountOption.isDefined && total > 0) {
          var output = List[(String, String, Double, Long)]()
          val iteratorStripe = stripe.entrySet().iterator()

          while (iteratorStripe.hasNext()) {
            val entry = iteratorStripe.next()
            val rightWord: String = entry.getKey()
            val coOccurrenceCount: Long = entry.getValue().toLong
            val rightWordCountOption = globalWordCount.value.get(rightWord)

            if (coOccurrenceCount >= threshold && rightWordCountOption.isDefined) {
              val pmi = PmiSupport.pmi(coOccurrenceCount, leftWordCountOption.get, rightWordCountOption.get, total)
              output = (leftWord, rightWord, pmi, coOccurrenceCount) :: output
            }
          }
          output
        } else {
          List()
        }
    }
  }

  def main(argv: Array[String]): Unit = {
    val args = new PmiSparkConf(argv)

    log.info("Input: " + args.input())
    log.info("Output: " + args.output())
    log.info("Threshold: " + args.threshold())
    log.info("Max tokens: " + args.maxTokens())

    val conf = new SparkConf().setAppName("PMI Stripes Spark")
    val sc = new SparkContext(conf)
    sc.setLogLevel("warn")

    val outputDir = new Path(args.output())
    outputDir.getFileSystem(sc.hadoopConfiguration).delete(outputDir, true)

    //same line format as the Hadoop jobs: x TAB y TAB pmi TAB count
    getPmi(sc, args.input(), args.threshold(), args.maxTokens())
      .map { case (x, y, pmi, count) => x + "\t" + y + "\t" + pmi + "\t" + count }
      .saveAsTextFile(args.output())

    sc.stop()
  }
}
