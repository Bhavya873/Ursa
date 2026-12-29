package ca.uwaterloo.ursa.server

import ca.uwaterloo.ursa.common.PostingsCodec
import ca.uwaterloo.ursa.common.PostingsFormats
import ca.uwaterloo.ursa.common.Tokenizer
import org.scalatest.funsuite.AnyFunSuite

class ExplainerSpec extends AnyFunSuite {

  private val snippet = "int getHttpResponse() {\n  return http;\n}\nhttp http"
  private val out = Explainer.explain(snippet)

  private def terms: Seq[Map[String, Any]] = out("terms").asInstanceOf[Seq[Map[String, Any]]]

  test("tokens come from the shared tokenizer") {
    assert(out("tokens") == Tokenizer.tokenize(snippet))
    assert(out("tokenCount") == Tokenizer.tokenize(snippet).size)
  }

  test("term frequencies are counts of the tokens") {
    val tfs = out("termFrequencies").asInstanceOf[Seq[Map[String, Any]]]
    val http = tfs.find(_("term") == "http").get
    assert(http("tf") == Tokenizer.tokenize(snippet).count(_ == "http"))
    assert(tfs.map(_("tf").asInstanceOf[Int]) == tfs.map(_("tf").asInstanceOf[Int]).sorted.reverse)
  }

  test("hex bytes decode back to the postings") {
    assert(terms.nonEmpty)
    terms.foreach(t => {
      val bytes = t("hex").asInstanceOf[String].split(" ").map(h => Integer.parseInt(h, 16).toByte)
      val expected = t("postings").asInstanceOf[Seq[Map[String, Any]]]
        .map(p => (p("docId").asInstanceOf[Long], p("tf").asInstanceOf[Int]))
      assert(PostingsCodec.decode(bytes).toSeq == expected)
      assert(t("sizes").asInstanceOf[Map[String, Any]]("gapVariable") == bytes.length)
    })
  }

  test("http appears on lines 2 and 4 with gap 2 after the first") {
    val http = terms.find(_("term") == "http").get
    val postings = http("postings").asInstanceOf[Seq[Map[String, Any]]]
    assert(postings.map(_("docId")) == Seq(1L, 2L, 4L))
    assert(http("gaps") == Seq(1L, 1L, 2L))
    assert(http("df") == 3)
  }

  test("per posting hex joins to the whole encoding") {
    terms.foreach(t => {
      assert(t("postingHex").asInstanceOf[Seq[String]].mkString(" ") == t("hex"))
    })
  }

  test("sizes match PostingsFormats and variable is smallest") {
    val http = terms.find(_("term") == "http").get
    val postings = Seq((1L, 1), (2L, 1), (4L, 2))
    val sizes = http("sizes").asInstanceOf[Map[String, Any]]
    assert(sizes("rawLongs") == PostingsFormats.sizeOfRawLongs(postings))
    assert(sizes("gapFixed") == PostingsFormats.sizeOfGapFixed(postings))
    assert(sizes("gapVariable") == PostingsFormats.sizeOfGapVariable(postings))
    val totals = out("totals").asInstanceOf[Map[String, Any]]
    assert(totals("gapVariable").asInstanceOf[Int] <= totals("gapFixed").asInstanceOf[Int])
    assert(totals("gapFixed").asInstanceOf[Int] <= totals("rawLongs").asInstanceOf[Int])
  }

  //one term on very many lines took about half a minute when each posting re-encoded all before it
  test("a long postings list is explained in linear time") {
    val started = System.nanoTime()
    val result = Explainer.explain("aa\n" * 40000)
    val seconds = (System.nanoTime() - started) / 1e9
    assert(result("terms").asInstanceOf[Seq[Map[String, Any]]].head("postingHex").asInstanceOf[Seq[String]].size == 40000)
    assert(seconds < 10.0, "took " + seconds + " s")
  }

  test("empty text explains to empty stages") {
    val empty = Explainer.explain("")
    assert(empty("tokenCount") == 0)
    assert(empty("terms").asInstanceOf[Seq[_]].isEmpty)
  }

  test("output is writable as json and parses back") {
    val parsed = Json.parse(Json.write(out)).asInstanceOf[Map[String, Any]]
    assert(parsed("tokenCount") == Tokenizer.tokenize(snippet).size.toDouble)
  }
}
