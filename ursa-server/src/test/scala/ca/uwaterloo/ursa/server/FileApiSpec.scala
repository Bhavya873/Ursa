package ca.uwaterloo.ursa.server

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

import org.scalatest.BeforeAndAfterAll
import org.scalatest.funsuite.AnyFunSuite

class FileApiSpec extends AnyFunSuite with BeforeAndAfterAll {

  private val config = ServerConfig.fromEnv(Map("PORT" -> "0", "HOST" -> "127.0.0.1", "URSA_RATE_PER_MIN" -> "1000"))
  private val server = new QueryServer(config, IndexStore.load(FixtureIndex.create(FixtureIndex.tempDir())))
  private var base = ""

  override def beforeAll(): Unit = {
    base = "http://127.0.0.1:" + server.start()
  }

  override def afterAll(): Unit = server.stop()

  private def get(repo: String, path: String, q: String = ""): (Int, String, String) = {
    def enc(s: String) = URLEncoder.encode(s, "UTF-8")
    val conn = new URL(base + "/api/file?repo=" + enc(repo) + "&path=" + enc(path) + "&q=" + enc(q))
      .openConnection().asInstanceOf[HttpURLConnection]
    val code = conn.getResponseCode
    val stream = if (code >= 400) conn.getErrorStream else conn.getInputStream
    (code, scala.io.Source.fromInputStream(stream, "UTF-8").mkString, conn.getContentType)
  }

  private def json(text: String): Map[String, Any] = Json.parse(text).asInstanceOf[Map[String, Any]]

  test("returns every line and the offsets of the query matches") {
    val (code, body, _) = get("apache/commons", "src/Http.java", "response")
    assert(code == 200)
    val file = json(body)
    val lines = file("lines").asInstanceOf[Seq[String]]
    assert(lines == FixtureIndex.docs.head.content.stripSuffix("\n").split("\n").toSeq)
    val matches = file("matches").asInstanceOf[Seq[Seq[Any]]]
    assert(matches.map(_.head) == Seq(3.0))
    val Seq(start, end) = matches.head(1).asInstanceOf[Seq[Seq[Double]]].head
    assert(lines(2).substring(start.toInt, end.toInt) == "Response")
    assert(file("license") == "Apache-2.0")
    assert(file.contains("commit") && file("commit") == null)
  }

  private def commitAndLicense(commits: Map[String, String]): (Any, Any) = {
    val dir = FixtureIndex.create(FixtureIndex.tempDir(), commits = commits)
    val other = new QueryServer(config, IndexStore.load(dir))
    val previous = base
    base = "http://127.0.0.1:" + other.start()
    try {
      val file = json(get("apache/commons", "src/Http.java")._2)
      (file("commit"), file("license"))
    } finally {
      base = previous
      other.stop()
    }
  }

  test("a recorded commit is returned, an empty or malformed one is null") {
    assert(commitAndLicense(FixtureIndex.commits) == (("a" * 40, "Apache-2.0")))
    for (bad <- Seq("", "abc123", "A" * 40, "g" * 40, "a" * 41, "main")) {
      assert(commitAndLicense(Map("apache/commons" -> bad)) == ((null, "Apache-2.0")), bad)
    }
  }

  test("a phrase is marked as a whole, words beside it as before") {
    val body = json(get("apache/commons", "src/Http.java", "\"getHttpResponse(Request r) {\" send")._2)
    val lines = body("lines").asInstanceOf[Seq[String]]
    val marked = body("matches").asInstanceOf[Seq[Seq[Any]]].flatMap { entry =>
      val number = entry.head.asInstanceOf[Double].toInt
      entry(1).asInstanceOf[Seq[Seq[Double]]].map { case Seq(s, e) => (number, lines(number - 1).substring(s.toInt, e.toInt)) }
    }
    assert(marked == Seq((3, "getHttpResponse(Request r) {"), (4, "send")))
  }

  test("no query gives no matches") {
    assert(json(get("apache/commons", "src/Http.java")._2)("matches") == Seq.empty)
  }

  test("files that are not in the index are 404, paths are never read from disk") {
    assert(get("apache/commons", "nope.java")._1 == 404)
    assert(get("apache/commons", "../../../../etc/passwd")._1 == 404)
    assert(get("", "")._1 == 400)
  }

  test("hostile file content stays data inside a json response") {
    val hostile = "</script><img src=x onerror=alert(1)> \"q\" \\ \t & \u0000\u2028"
    val lines = Searcher.fileLines(hostile + "\r\nsecond\n", Set.empty[String]).map(_._1)
    assert(lines == Seq(hostile, "second"))
    assert(Json.parse(Json.write(lines)) == lines)
    val (_, _, contentType) = get("apache/commons", "src/Http.java")
    assert(contentType.startsWith("application/json"))
  }

  test("demo overlay files open too") {
    val conn = new URL(base + "/api/demo/add").openConnection().asInstanceOf[HttpURLConnection]
    conn.setDoOutput(true)
    conn.getOutputStream.write("{\"name\":\"fileDemo\"}".getBytes("UTF-8"))
    assert(conn.getResponseCode == 200)
    val (code, body, _) = get(DemoOverlay.repo, DemoOverlay.pathOf("fileDemo"))
    assert(code == 200)
    assert(json(body)("demo") == true)
  }
}
