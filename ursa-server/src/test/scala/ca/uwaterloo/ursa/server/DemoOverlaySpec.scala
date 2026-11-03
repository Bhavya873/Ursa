package ca.uwaterloo.ursa.server

import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

import org.scalatest.funsuite.AnyFunSuite

class DemoOverlaySpec extends AnyFunSuite {

  private val dir = FixtureIndex.create(FixtureIndex.tempDir())
  private val store = IndexStore.load(dir)

  private def newSearcher(max: Int = 50) = new Searcher(store, 1.0, new DemoOverlay(Searcher.nextFreeDocId(store), max))

  test("name validation") {
    assert(DemoOverlay.isValidName("ursaDemoab12cd"))
    assert(DemoOverlay.isValidName("abc"))
    assert(DemoOverlay.isValidName("a_b"))
    assert(DemoOverlay.isValidName("a" * 41))
    Seq("", "ab", "1abc", "_abc", "a" * 42, "has space", "a-b-c", "abc\n", "naïve", "a.b.c").foreach(bad =>
      assert(!DemoOverlay.isValidName(bad), bad))
  }

  test("an unknown identifier is not found before it is added, and found after in and or mode") {
    val s = newSearcher()
    assert(s.search("ursaDemoQ1x2y3", 10, "and").hits.isEmpty)
    val id = s.overlay.add("ursaDemoQ1x2y3").get
    assert(id == Searcher.nextFreeDocId(store))
    Seq("and", "or").foreach(mode => {
      val hits = s.search("ursaDemoQ1x2y3", 10, mode).hits
      assert(hits.map(_.docId) == Seq(id), mode)
      val hit = hits.head
      assert(hit.demo && hit.repo == "ursa/demo-example" && hit.path == "demo/ursaDemoQ1x2y3.java")
      assert(hit.lang == "java" && hit.license == Some("demo") && hit.repoRank == 0.0)
      assert(hit.snippet.exists(_.text.contains("ursaDemoQ1x2y3")))
      assert(hit.snippet.exists(_.matches.nonEmpty))
    })
    //the lowercase form alone does not: lowercasing loses the camelCase split points, so the UI queries the name as typed
    assert(s.search("ursademoq1x2y3").hits.isEmpty)
    //filters apply to overlay documents
    assert(s.search("ursaDemoQ1x2y3 lang:scala").hits.isEmpty)
    assert(s.search("ursaDemoQ1x2y3 repo:ursa/demo-example").hits.size == 1)
    assert(s.search("ursaDemoQ1x2y3 path:demo/").hits.size == 1)
  }

  test("overlay and base documents are merged in one result list") {
    val s = newSearcher()
    s.overlay.add("tokenHelper")
    val hits = s.search("token", 10, "or").hits
    assert(hits.exists(_.demo) && hits.exists(!_.demo))
  }

  test("termStats report the document count per query term, including overlay documents") {
    val s = newSearcher()
    val before = s.search("token http", 10, "or").termStats
    assert(before == Seq(("token", store.lookup("token").size), ("http", store.lookup("http").size)))
    s.overlay.add("tokenHelper")
    val after = s.search("token http", 10, "or").termStats
    assert(after == Seq(("token", before.head._2 + 1), ("http", before(1)._2)))
    assert(s.search("zzzznothing").termStats == Seq(("zzzznothing", 0)))
  }

  test("duplicate names are refused") {
    val d = new DemoOverlay(100)
    assert(d.add("sameName").isDefined)
    assert(d.add("sameName").isEmpty)
    assert(d.size == 1)
  }

  test("the cap drops the oldest example first") {
    val s = newSearcher(max = 3)
    Seq("nameOne", "nameTwo", "nameThree", "nameFour").foreach(n => s.overlay.add(n))
    assert(s.overlay.size == 3)
    assert(s.search("nameone").hits.isEmpty)
    assert(s.search("namefour").hits.size == 1)
    //an evicted name can be added again
    assert(s.overlay.add("nameOne").isDefined)
  }

  test("results are identical to a searcher without overlay when nothing matches an overlay doc") {
    val plain = newSearcher()
    val withOverlay = newSearcher()
    //empty overlay
    val queries = Seq("token", "http response", "getHttpResponse", "token http", "zzzznothing", "http lang:java")
    def snapshot(s: Searcher, q: String, mode: String) =
      s.search(q, 10, mode).hits.map(h => (h.docId, h.bm25, h.repoRank, h.score, h.matchedTerms, h.snippet))
    val before = for (q <- queries; m <- Seq("and", "or")) yield snapshot(plain, q, m)
    withOverlay.overlay.add("ursaDemoUnrelated9")
    val after = for (q <- queries; m <- Seq("and", "or")) yield snapshot(withOverlay, q, m)
    assert(before == after)
    assert(withOverlay.search("token", 10, "or").total == plain.search("token", 10, "or").total)
  }

  test("concurrent adds do not lose or corrupt documents") {
    val d = new DemoOverlay(1000, max = 1000)
    val threads = (0 until 8).map(t => new Thread(new Runnable {
      override def run(): Unit = (0 until 25).foreach(i => d.add("thread" + t + "name" + i))
    }))
    threads.foreach(_.start())
    threads.foreach(_.join())
    assert(d.size == 200)
    val ids = d.snapshot.docs.map(_.info.docId)
    assert(ids.distinct.size == 200)
    assert(ids.min == 1000 && ids.max == 1199)
    assert(d.snapshot.lookup("thread3name7").size == 1)
  }

  private def http(base: String, method: String, path: String, body: String = null): (Int, String) = {
    val conn = new URL(base + path).openConnection().asInstanceOf[HttpURLConnection]
    conn.setRequestMethod(method)
    if (body != null) {
      conn.setDoOutput(true)
      conn.getOutputStream.write(body.getBytes(StandardCharsets.UTF_8))
    }
    val code = conn.getResponseCode
    val stream = if (code >= 400) conn.getErrorStream else conn.getInputStream
    (code, if (stream == null) "" else scala.io.Source.fromInputStream(stream, "UTF-8").mkString)
  }

  private def withServer(env: Map[String, String])(test: String => Unit): Unit = {
    val config = ServerConfig.fromEnv(Map("PORT" -> "0", "HOST" -> "127.0.0.1") ++ env)
    val server = new QueryServer(config, IndexStore.load(dir))
    val base = "http://127.0.0.1:" + server.start()
    try test(base) finally server.stop()
  }

  private def json(text: String) = Json.parse(text).asInstanceOf[Map[String, Any]]

  test("http: add, search, status") {
    withServer(Map("URSA_RATE_PER_MIN" -> "1000")) { base =>
      assert(json(http(base, "GET", "/api/demo/status")._2) ==
        Map("enabled" -> true, "overlayDocs" -> 0.0, "max" -> 50.0))
      assert(json(http(base, "GET", "/api/search?q=ursaDemoHttp1")._2)("total") == 0.0)
      val (code, body) = http(base, "POST", "/api/demo/add", "{\"name\":\"ursaDemoHttp1\"}")
      assert(code == 200)
      assert(json(body)("added") == true)
      assert(json(body).contains("docId") && json(body).contains("tookMs"))
      assert(json(body)("nameTokens") == Seq("ursa", "demo", "http", "1", "ursademohttp1"))
      val toks = json(body)("tokens").asInstanceOf[Seq[Map[String, Any]]]
      assert(toks.exists(t => t("term") == "ursademohttp1" && t("count") == 1.0))
      val found = json(http(base, "GET", "/api/search?q=ursaDemoHttp1")._2)
      val hit = found("hits").asInstanceOf[Seq[Map[String, Any]]].head
      assert(found("termStats").asInstanceOf[Seq[Map[String, Any]]].last == Map("term" -> "ursademohttp1", "df" -> 1.0))
      assert(found("total") == 1.0 && hit("demo") == true && hit("repo") == "ursa/demo-example")
      assert(json(http(base, "GET", "/api/demo/status")._2)("overlayDocs") == 1.0)
      //duplicates are a 409
      assert(http(base, "POST", "/api/demo/add", "{\"name\":\"ursaDemoHttp1\"}")._1 == 409)
      //base hits carry demo:false
      val base1 = json(http(base, "GET", "/api/search?q=token")._2)("hits").asInstanceOf[Seq[Map[String, Any]]]
      assert(base1.nonEmpty && base1.forall(_("demo") == false))
    }
  }

  test("http: bad input is a 400, wrong method a 405") {
    withServer(Map("URSA_RATE_PER_MIN" -> "1000")) { base =>
      Seq("{\"name\":\"\"}", "{\"name\":\"ab\"}", "{\"name\":\"" + "a" * 42 + "\"}", "{\"name\":\"1abc\"}",
        "{\"name\":\"has space\"}", "{\"name\":5}", "{}", "not json", "[]").foreach(bad =>
        assert(http(base, "POST", "/api/demo/add", bad)._1 == 400, bad))
      assert(http(base, "GET", "/api/demo/add")._1 == 405)
      assert(json(http(base, "GET", "/api/demo/status")._2)("overlayDocs") == 0.0)
    }
  }

  test("http: 404 when the overlay is disabled") {
    withServer(Map("URSA_DEMO_OVERLAY" -> "false", "URSA_RATE_PER_MIN" -> "1000")) { base =>
      assert(http(base, "POST", "/api/demo/add", "{\"name\":\"ursaDemoOff\"}")._1 == 404)
      assert(http(base, "GET", "/api/demo/status")._1 == 404)
      assert(http(base, "GET", "/api/health")._1 == 200)
    }
  }

  test("http: body limit and rate limit still apply") {
    withServer(Map("URSA_MAX_BODY_BYTES" -> "100", "URSA_RATE_PER_MIN" -> "4")) { base =>
      assert(http(base, "POST", "/api/demo/add", "{\"name\":\"" + "a" * 500 + "\"}")._1 == 413)
      assert(http(base, "POST", "/api/demo/add", "{\"name\":\"ursaDemoRl1\"}")._1 == 200)
      assert(http(base, "GET", "/api/demo/status")._1 == 200)
      assert(http(base, "GET", "/api/demo/status")._1 == 200)
      assert(http(base, "POST", "/api/demo/add", "{\"name\":\"ursaDemoRl2\"}")._1 == 429)
    }
  }
}
