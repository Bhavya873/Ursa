package ca.uwaterloo.ursa.mapreduce

import org.apache.hadoop.conf.Configuration
import org.apache.hadoop.util.ToolRunner
import org.apache.spark.{SparkConf, SparkContext}
import org.scalatest.BeforeAndAfterAll
import org.scalatest.funsuite.AnyFunSuite

import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import scala.collection.JavaConverters._
import scala.io.Source

/*
 hand-computed expectation for the tiny input below (7 lines, one source file per line):
   1: a b c    2: a b    3: a b d    4: a c    5: b c    6: a a b b    7: d e
 lines containing each token: a=5 (lines 1,2,3,4,6), b=5 (1,2,3,5,6), c=3 (1,4,5), d=2 (3,7), e=1 (7); N = 7
 lines containing both: ab=4 (1,2,3,6), ac=2 (1,4), bc=2 (1,5), ad=1, bd=1, de=1
 pmi(x,y) = log10( (n_xy / N) / ((n_x / N) * (n_y / N)) ) = log10( n_xy * N / (n_x * n_y) )
   pmi(a,b) = log10(4 * 7 / (5 * 5)) = log10(1.12)
   pmi(a,c) = log10(2 * 7 / (5 * 3)) = log10(14 / 15)
   pmi(b,c) = log10(2 * 7 / (5 * 3)) = log10(14 / 15)
 with threshold 2 only ab, ac and bc survive, each in both directions (6 ordered pairs)
 */
class PmiSpec extends AnyFunSuite with BeforeAndAfterAll {
  private val tinyLines = Seq("a b c", "a b", "a b d", "a c", "b c", "a a b b", "d e")
  private val workDir: Path = Files.createTempDirectory("ursa-pmi-test")
  private var sc: SparkContext = _

  override def beforeAll(): Unit = {
    sc = new SparkContext(new SparkConf().setMaster("local[2]").setAppName("pmi-test").set("spark.ui.enabled", "false"))
    sc.setLogLevel("warn")
  }

  override def afterAll(): Unit = {
    sc.stop()
  }

  private def writeInput(name: String, lines: Seq[String]): String = {
    val file = workDir.resolve(name)
    Files.write(file, lines.mkString("\n").getBytes(StandardCharsets.UTF_8))
    file.toString
  }

  //runs a Hadoop tool with the local runner, returns (x, y) -> (pmi, count)
  private def runHadoop(tool: org.apache.hadoop.util.Tool, name: String, input: String, extraArgs: Seq[String]): Map[(String, String), (Double, Long)] = {
    val conf = new Configuration()
    conf.set("mapreduce.framework.name", "local")
    conf.set("fs.defaultFS", "file:///")
    val output = workDir.resolve(name + "-out").toString
    val temp = workDir.resolve(name + "-temp").toString
    val argv = Seq("--input", input, "--output", output, "--tempdir", temp) ++ extraArgs
    val exitCode = ToolRunner.run(conf, tool, argv.toArray)
    assert(exitCode == 0)
    readOutput(new File(output))
  }

  private def readOutput(dir: File): Map[(String, String), (Double, Long)] = {
    dir.listFiles().filter(_.getName.startsWith("part-")).flatMap { file =>
      val source = Source.fromFile(file, "UTF-8")
      try {
        source.getLines().toList.map { line =>
          val parts = line.split("\t")
          ((parts(0), parts(1)), (parts(2).toDouble, parts(3).toLong))
        }
      } finally {
        source.close()
      }
    }.toMap
  }

  private def runSpark(input: String, threshold: Int, maxTokens: Int = 40): Map[(String, String), (Double, Long)] = {
    StripesPMISpark.getPmi(sc, input, threshold, maxTokens).collect().map { case (x, y, pmi, count) => ((x, y), (pmi, count)) }.toMap
  }

  private def assertSameResults(left: Map[(String, String), (Double, Long)], right: Map[(String, String), (Double, Long)]): Unit = {
    assert(left.keySet == right.keySet)
    for (pair <- left.keys) {
      assert(math.abs(left(pair)._1 - right(pair)._1) < 1e-6, "pmi differs for " + pair)
      assert(left(pair)._2 == right(pair)._2, "count differs for " + pair)
    }
  }

  private val expected: Map[(String, String), (Double, Long)] = {
    val ab = (math.log10(4.0 * 7 / (5 * 5)), 4L)
    val ac = (math.log10(2.0 * 7 / (5 * 3)), 2L)
    val bc = (math.log10(2.0 * 7 / (5 * 3)), 2L)
    Map(("a", "b") -> ab, ("b", "a") -> ab, ("a", "c") -> ac, ("c", "a") -> ac, ("b", "c") -> bc, ("c", "b") -> bc)
  }

  test("tokenizer splits on non-alphanumerics and lowercases") {
    assert(PmiSupport.tokenize("getHttpResponse_v2(Foo, bar)").asScala == Seq("gethttpresponse", "v2", "foo", "bar"))
  }

  test("PairsPMI matches the hand-computed PMI") {
    val input = writeInput("tiny-pairs.txt", tinyLines)
    assertSameResults(runHadoop(new PairsPMI(), "pairs", input, Seq("--threshold", "2")), expected)
  }

  test("StripesPMI matches the hand-computed PMI") {
    val input = writeInput("tiny-stripes.txt", tinyLines)
    assertSameResults(runHadoop(new StripesPMI(), "stripes", input, Seq("--threshold", "2")), expected)
  }

  test("StripesPMI --label is the input field of the metrics file and the field is absent without it") {
    val input = writeInput("tiny-label.txt", tinyLines)
    val labelled = workDir.resolve("metrics-labelled.json").toString
    val plain = workDir.resolve("metrics-plain.json").toString
    runHadoop(new StripesPMI(), "label-on", input, Seq("--threshold", "2", "--metrics", labelled, "--label", "corpus-x"))
    runHadoop(new StripesPMI(), "label-off", input, Seq("--threshold", "2", "--metrics", plain))
    val withLabel = new String(Files.readAllBytes(new File(labelled).toPath), StandardCharsets.UTF_8)
    val without = new String(Files.readAllBytes(new File(plain).toPath), StandardCharsets.UTF_8)
    assert(withLabel.startsWith("{\"input\":\"corpus-x\",\"tool\":\"stripes\""))
    assert(without.startsWith("{\"tool\":\"stripes\"") && !without.contains("\"input\""))
  }

  test("Spark StripesPMI matches the hand-computed PMI") {
    val input = writeInput("tiny-spark.txt", tinyLines)
    assertSameResults(runSpark(input, 2), expected)
  }

  test("Pairs, Stripes and Spark agree on a random input with threshold 1") {
    val random = new scala.util.Random(7)
    val vocabulary = (0 until 30).map("w" + _)
    val lines = (0 until 200).map(_ => (0 until (1 + random.nextInt(12))).map(_ => vocabulary(random.nextInt(vocabulary.size))).mkString(" "))
    val input = writeInput("random.txt", lines)
    val pairs = runHadoop(new PairsPMI(), "random-pairs", input, Seq("--threshold", "1"))
    val stripes = runHadoop(new StripesPMI(), "random-stripes", input, Seq("--threshold", "1"))
    val spark = runSpark(input, 1)
    assert(pairs.nonEmpty)
    assertSameResults(pairs, stripes)
    assertSameResults(pairs, spark)
  }

  test("maxTokens keeps only the leading tokens of a line") {
    val lines = Seq("a b c d", "a b c d", "a b c d")
    val input = writeInput("max-tokens.txt", lines)
    val pairs = runHadoop(new PairsPMI(), "maxtokens-pairs", input, Seq("--threshold", "1", "--maxTokens", "2"))
    assert(pairs.keySet == Set(("a", "b"), ("b", "a")))
    assert(pairs(("a", "b"))._2 == 3)
    assertSameResults(pairs, runSpark(input, 1, 2))
  }

  test("window limits pairs to tokens that are close together") {
    val lines = Seq("a b c d", "a b c d")
    val input = writeInput("window.txt", lines)
    val stripes = runHadoop(new StripesPMI(), "window-stripes", input, Seq("--threshold", "1", "--window", "1"))
    val pairs = runHadoop(new PairsPMI(), "window-pairs", input, Seq("--threshold", "1", "--window", "1"))
    val adjacent = Set("a", "b", "c", "d").subsets(2).map(_.toList.sorted).filter(p => math.abs(p(0).head - p(1).head) == 1).toList
    val expectedKeys = adjacent.flatMap(p => Seq((p(0), p(1)), (p(1), p(0)))).toSet
    assert(stripes.keySet == expectedKeys)
    assertSameResults(pairs, stripes)
  }

  test("RelatedTerms keeps the top K by pmi above the threshold and writes json lines") {
    val pairs = Iterator(
      RelatedTerms.parseLine("a\tb\t1.5\t10", 5),
      RelatedTerms.parseLine("a\tc\t2.5\t6", 5),
      RelatedTerms.parseLine("a\td\t3.5\t4", 5),
      RelatedTerms.parseLine("a\te\t0.5\t20", 5)
    ).flatten
    val top = RelatedTerms.topRelated(pairs, 2)
    assert(top("a").map(_.term) == List("c", "b"))
    assert(RelatedTerms.toJsonLine("a", top("a")) ==
      "{\"term\":\"a\",\"related\":[{\"term\":\"c\",\"pmi\":2.5,\"count\":6},{\"term\":\"b\",\"pmi\":1.5,\"count\":10}]}")
  }
}
