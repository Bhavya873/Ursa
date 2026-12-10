package ca.uwaterloo.ursa.server

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

import org.scalatest.BeforeAndAfterAll
import org.scalatest.funsuite.AnyFunSuite

class HttpSmokeSpec extends AnyFunSuite with BeforeAndAfterAll {

  private val config = ServerConfig.fromEnv(Map("PORT" -> "0", "HOST" -> "127.0.0.1", "URSA_RATE_PER_MIN" -> "1000",
    "URSA_MAX_BODY_BYTES" -> "2048"))
  private val dir = FixtureIndex.create(FixtureIndex.tempDir())
  private val server = new QueryServer(config, IndexStore.load(dir))
  private var base = ""

  override def beforeAll(): Unit = {
    base = "http://127.0.0.1:" + server.start()
  }

  override def afterAll(): Unit = server.stop()

  private def request(method: String, path: String, body: String = null): (Int, String) = {
    val conn = new URL(base + path).openConnection().asInstanceOf[HttpURLConnection]
    conn.setRequestMethod(method)
    if (body != null) {
      conn.setDoOutput(true)
      conn.getOutputStream.write(body.getBytes(StandardCharsets.UTF_8))
    }
    val code = conn.getResponseCode
    val stream = if (code >= 400) conn.getErrorStream else conn.getInputStream
    val text = if (stream == null) "" else scala.io.Source.fromInputStream(stream, "UTF-8").mkString
    (code, text)
  }

  private def json(text: String): Map[String, Any] = Json.parse(text).asInstanceOf[Map[String, Any]]

  test("health") {
    val (code, body) = request("GET", "/api/health")
    assert(code == 200)
    assert(json(body)("status") == "ok")
    assert(json(body)("numDocs") == 5.0)
    assert(json(body)("numRepos") == 3.0)
    assert(json(body)("rankWeight") == config.rankWeight)
  }

  test("search returns scored hits with snippets") {
    val (code, body) = request("GET", "/api/search?q=" + URLEncoder.encode("http response", "UTF-8") + "&k=3")
    assert(code == 200)
    val hits = json(body)("hits").asInstanceOf[Seq[Map[String, Any]]]
    assert(hits.size == 1)
    assert(hits.head("path") == "src/Http.java")
    assert(hits.head("score").asInstanceOf[Map[String, Any]].contains("bm25"))
    assert(hits.head("license") == "Apache-2.0")
  }

  test("search without q is a 400 json error") {
    val (code, body) = request("GET", "/api/search")
    assert(code == 400)
    assert(json(body).contains("error"))
  }

  test("related and results") {
    val (c1, b1) = request("GET", "/api/related?term=http")
    assert(c1 == 200)
    assert(json(b1)("related").asInstanceOf[Seq[_]].size == 2)
    val (c2, b2) = request("GET", "/api/results")
    assert(c2 == 200)
    val items = Json.parse(b2).asInstanceOf[Seq[Map[String, Any]]]
    assert(items.size == 2)
    assert(items.map(_("file")).toSet == Set("compression.json", "top.csv"))
    val csv = items.find(_("file") == "top.csv").get
    assert(csv("name") == "top.csv")
    assert(csv("data").asInstanceOf[Map[String, Any]]("csv").asInstanceOf[String].startsWith("rank,name"))
  }

  test("explain") {
    val (code, body) = request("POST", "/api/explain", "int getHttpResponse() { return http; }")
    assert(code == 200)
    assert(json(body).contains("terms"))
  }

  test("explain rejects large bodies") {
    val (code, _) = request("POST", "/api/explain", "x" * 5000)
    assert(code == 413)
  }

  test("root serves html and unknown paths 404") {
    val (code, body) = request("GET", "/")
    assert(code == 200)
    assert(body.toLowerCase.contains("<html"))
    assert(request("GET", "/nope.html")._1 == 404)
    assert(request("GET", "/..%2f..%2fetc/passwd")._1 == 404)
    assert(request("GET", "/api/nope")._1 == 404)
    assert(request("POST", "/api/search")._1 == 405)
  }
}
