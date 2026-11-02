package ca.uwaterloo.ursa.server

import ca.uwaterloo.ursa.common.Bm25
import ca.uwaterloo.ursa.common.PostingsCodec
import ca.uwaterloo.ursa.common.Tokenizer
import org.scalatest.funsuite.AnyFunSuite

class SearcherSpec extends AnyFunSuite {

  private val store = IndexStore.load(FixtureIndex.create(FixtureIndex.tempDir()))
  private val searcher = new Searcher(store, 1.0)

  //scores straight from the fixture text with no index at all
  private def naive(query: String, conjunctive: Boolean, weight: Double = 1.0,
                    keep: FixtureDoc => Boolean = _ => true): Seq[(Long, Double)] = {
    val tokenized = FixtureIndex.docs.map(d => (d, Tokenizer.tokenize(d.content)))
    val n = tokenized.size
    val avg = tokenized.map(_._2.size).sum.toDouble / n
    val terms = Tokenizer.tokenize(query).distinct
    val scored = tokenized.flatMap { case (d, tokens) =>
      val tfs = terms.map(t => tokens.count(_ == t))
      val ok = if (conjunctive) tfs.forall(_ > 0) else tfs.exists(_ > 0)
      if (!ok || !keep(d)) {
        None
      } else {
        val bm25 = terms.zip(tfs).filter(_._2 > 0).map { case (t, tf) =>
          val df = tokenized.count(_._2.contains(t))
          Bm25.score(tf, tokens.size, avg, Bm25.idf(n, df))
        }.sum
        Some((d.docId, bm25 * (1 + weight * FixtureIndex.repoRank(d.repo))))
      }
    }
    scored.sortBy { case (id, s) => (-s, id) }
  }

  private def check(query: String, mode: String, keep: FixtureDoc => Boolean = _ => true): Unit = {
    val expected = naive(query, mode == "and", 1.0, keep)
    val actual = searcher.search(query, 10, mode).hits.map(h => (h.docId, h.score))
    assert(actual.map(_._1) == expected.map(_._1))
    actual.zip(expected).foreach { case ((_, a), (_, e)) => assert(math.abs(a - e) < 1e-9) }
  }

  test("single term matches the naive scorer") {
    check("token", "and")
    assert(searcher.search("token").hits.nonEmpty)
  }

  test("and mode requires every term") {
    check("http response", "and")
    val ids = searcher.search("http response").hits.map(_.docId)
    assert(ids == Seq(FixtureIndex.docs.head.docId))
  }

  test("or mode matches the naive scorer and returns more than and") {
    check("http response", "or")
    assert(searcher.search("http response", 10, "or").total > searcher.search("http response", 10, "and").total)
  }

  test("camel case query is tokenized like the index") {
    check("getHttpResponse", "and")
    assert(searcher.search("getHttpResponse").hits.size == 1)
  }

  test("lang filter in the query and as a parameter") {
    check("token lang:scala", "or", _.lang == "scala")
    val viaParam = searcher.search("token", 10, "or", Some("scala")).hits
    assert(viaParam.nonEmpty && viaParam.forall(_.lang == "scala"))
  }

  test("repo and path filters") {
    check("token repo:mit/tools", "or", _.repo == "mit/tools")
    val byPath = searcher.search("token path:lexer", 10, "or").hits
    assert(byPath.map(_.path) == Seq("tools/Lexer.scala"))
  }

  test("score breakdown multiplies bm25 by repo rank") {
    val hit = searcher.search("http", 10, "or").hits.head
    assert(math.abs(hit.score - hit.bm25 * (1 + hit.repoRank)) < 1e-9)
    assert(hit.license.isDefined)
  }

  test("rank weight zero gives pure bm25 order") {
    val plain = new Searcher(store, 0.0).search("http", 10, "or").hits
    assert(plain.forall(h => math.abs(h.score - h.bm25) < 1e-9))
    assert(plain.map(_.bm25) == plain.map(_.bm25).sorted.reverse)
  }

  test("k limits hits but total counts all matches") {
    val result = searcher.search("token http", 1, "or")
    assert(result.hits.size == 1)
    assert(result.total > 1)
  }

  test("matched terms and snippet with offsets") {
    val hit = searcher.search("getHttpResponse").hits.head
    assert(hit.matchedTerms.contains("response"))
    val matched = hit.snippet.filter(_.matches.nonEmpty)
    assert(matched.nonEmpty)
    //the line with the most distinct query terms is line 3 and the window is two lines either side
    val line = hit.snippet.find(_.number == 3).get
    assert(line.matches.map { case (s, e) => line.text.substring(s, e) } == Seq("Response", "getHttpResponse"))
    assert(hit.snippet.size <= 5)
  }

  test("unknown term and empty query give no hits") {
    assert(searcher.search("zzzznothing").hits.isEmpty)
    assert(searcher.search("lang:java").hits.isEmpty)
  }

  test("query parsing") {
    val p = Searcher.parseQuery("getHttp lang:Java repo:a/b path:src/x Foo")
    assert(p.lang == Some("java"))
    assert(p.repo == Some("a/b"))
    assert(p.path == Some("src/x"))
    assert(p.terms == Tokenizer.tokenize("getHttp Foo").distinct)
    //a key with no value is plain text
    assert(Searcher.parseQuery("lang:").lang.isEmpty)
    assert(Searcher.parseQuery("foo:bar").terms.nonEmpty)
  }

  test("index store loads postings, optional files and content") {
    assert(store.stats.numDocs == FixtureIndex.docs.size)
    assert(PostingsCodec.decode(store.postings("token")).nonEmpty)
    assert(store.relatedTo("http").map(_.term) == Seq("response", "client"))
    assert(store.content(FixtureIndex.docs(1).docId).contains(FixtureIndex.docs(1).content))
  }

  test("index store works without optional files") {
    val bare = IndexStore.load(FixtureIndex.create(FixtureIndex.tempDir(), withOptional = false))
    val result = new Searcher(bare).search("token", 10, "or")
    assert(result.hits.nonEmpty)
    assert(result.hits.forall(h => h.repoRank == 0.0 && h.license.isEmpty))
  }
}
