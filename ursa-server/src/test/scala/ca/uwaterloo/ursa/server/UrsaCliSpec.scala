package ca.uwaterloo.ursa.server

import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets

import ca.uwaterloo.ursa.common.ImportCodec
import ca.uwaterloo.ursa.common.ImportDecl
import com.sun.net.httpserver.HttpServer
import org.scalatest.BeforeAndAfterAll
import org.scalatest.funsuite.AnyFunSuite

class UrsaCliSpec extends AnyFunSuite with BeforeAndAfterAll {

  private val config = ServerConfig.fromEnv(Map("PORT" -> "0", "HOST" -> "127.0.0.1", "URSA_RATE_PER_MIN" -> "1000"))
  private val parser = FixtureIndex.docs.find(_.path == "tools/Parser.java").get
  private val server = new QueryServer(config, IndexStore.load(FixtureIndex.create(FixtureIndex.tempDir(),
    imports = Some(Seq((parser, ImportDecl(ImportCodec.exact, "x.Token", "Token", 1, 1)))))))
  private var address = ""

  override def beforeAll(): Unit = {
    address = "http://127.0.0.1:" + server.start()
  }

  override def afterAll(): Unit = server.stop()

  private case class Run(code: Int, out: String, err: String)

  private def ursa(args: Seq[String], at: String = address, readTimeout: Int = 15000): Run = {
    val out = new ByteArrayOutputStream()
    val err = new ByteArrayOutputStream()
    val code = UrsaCli.run(args, at, new PrintStream(out, true, "UTF-8"), new PrintStream(err, true, "UTF-8"), readTimeout)
    Run(code, out.toString("UTF-8"), err.toString("UTF-8"))
  }

  //a server that answers every request the same way
  private def withStub(status: Int, body: String, delayMillis: Int = 0)(check: String => Unit): Unit = {
    val stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0)
    stub.createContext("/", exchange => {
      Thread.sleep(delayMillis)
      val bytes = body.getBytes(StandardCharsets.UTF_8)
      exchange.sendResponseHeaders(status, if (bytes.isEmpty) -1 else bytes.length)
      exchange.getResponseBody.write(bytes)
      exchange.close()
    })
    stub.start()
    try check("http://127.0.0.1:" + stub.getAddress.getPort) finally stub.stop(0)
  }

  private def closedAddress(): String = {
    val socket = new ServerSocket(0)
    val port = socket.getLocalPort
    socket.close()
    "http://127.0.0.1:" + port
  }

  private def assertFailed(run: Run, message: String): Unit = {
    assert(run.code != 0)
    assert(run.out == "")
    assert(run.err.contains(message), run.err)
    //one line, so no stack trace
    assert(run.err.trim.linesIterator.size == 1, run.err)
  }

  test("search prints repo, path, line and snippet") {
    val run = ursa(Seq("search", "http", "response"))
    assert(run.code == 0 && run.err == "")
    assert(run.out.startsWith("1 file matches.\n\napache/commons src/Http.java:2\n"), run.out)
    assert(run.out.contains("\n  3:   Response getHttpResponse(Request r) {\n"), run.out)
  }

  test("usages prints the full name, counts and first use line") {
    val run = ursa(Seq("usages", "Token"), address + "/")
    assert(run.code == 0 && run.err == "")
    assert(run.out.startsWith("x.Token: imported by 1 file in 1 repository.\n\nmit/tools tools/Parser.java:2\n"), run.out)
    assert(run.out.contains("\n  2:   Token parseToken(String s) { return new Token(s); }\n"), run.out)
  }

  test("--json prints the server's answer") {
    val search = ursa(Seq("search", "--json", "response"))
    val usages = ursa(Seq("usages", "Token", "--json"))
    assert(search.code == 0 && usages.code == 0)
    val hits = Json.parse(search.out).asInstanceOf[Map[String, Any]]("hits").asInstanceOf[Seq[Map[String, Any]]]
    assert(hits.head("path") == "src/Http.java")
    val answer = Json.parse(usages.out).asInstanceOf[Map[String, Any]]
    assert(answer("name") == "x.Token" && answer("totalFiles") == 1.0 && answer.contains("files"))
  }

  test("a typo shows what to try instead") {
    val usages = ursa(Seq("usages", "Tokn"))
    assert(usages.code == 0)
    assert(usages.out == "No indexed file imports or declares Tokn.\nDid you mean:\n  Token (1 file)\n", usages.out)
    val search = ursa(Seq("search", "respnse"))
    assert(search.code == 0)
    assert(search.out == "No files match.\nDid you mean:\n  response (1 file)\n", search.out)
  }

  test("a quoted phrase and special characters reach the server intact") {
    val found = ursa(Seq("search", "\"new Token(s)\""))
    assert(found.out.contains("tools/Parser.java:2"), found.out)
    //the same words out of order match no file as a phrase
    assert(ursa(Seq("search", "\"Token new\"")).out.startsWith("No files match."))
    val special = "a > b && helper #1 + 100%"
    val answer = Json.parse(ursa(Seq("search", special, "--json")).out).asInstanceOf[Map[String, Any]]
    assert(answer("query") == special)
  }

  test("a filter that hides every file is named") {
    val run = ursa(Seq("search", "response", "lang:scala"))
    assert(run.out == "No files match.\nWithout lang:scala:\n  response (1 file)\n", run.out)
  }

  test("the server's error message is shown") {
    assertFailed(ursa(Seq("usages", "a b")), "class must be a name like Splitter")
    val noImports = new QueryServer(config, IndexStore.load(FixtureIndex.create(FixtureIndex.tempDir())))
    val at = "http://127.0.0.1:" + noImports.start()
    try {
      assertFailed(ursa(Seq("usages", "Token"), at), "no import data")
      assertFailed(ursa(Seq("usages", "Token", "--json"), at), "no import data")
    } finally {
      noImports.stop()
    }
  }

  test("a server that is off gives the address and how to start it") {
    val off = closedAddress()
    Seq(Seq("search", "token"), Seq("usages", "Token")).flatMap(args => Seq(args, args :+ "--json")).foreach { args =>
      val run = ursa(args, off)
      assertFailed(run, "cannot reach an Ursa server at " + off)
      assert(run.err.contains("scripts/start-server.sh") && run.err.contains("URSA_URL"))
    }
  }

  test("an answer that is not Ursa's is reported") {
    Seq((200, "<html>hello</html>"), (200, "{\"status\":\"ok\"}"), (404, "not found"), (500, "")).foreach {
      case (status, body) => withStub(status, body) { at =>
        assertFailed(ursa(Seq("search", "token"), at), "does not look like an Ursa server")
        assertFailed(ursa(Seq("usages", "Token", "--json"), at), "does not look like an Ursa server")
      }
    }
  }

  test("a slow server is reported") {
    withStub(200, "{}", delayMillis = 1000) { at =>
      assertFailed(ursa(Seq("search", "token"), at, readTimeout = 100), "took too long")
    }
  }

  test("bad input is rejected before any request") {
    val off = closedAddress()
    assertFailed(ursa(Seq.empty, off), "give a command")
    assertFailed(ursa(Seq("search", "  "), off), "type the words")
    assertFailed(ursa(Seq("usages", ""), off), "type a class name")
    Seq(Seq("find", "x"), Seq("search"), Seq("usages", "a", "b"), Seq("search", "x", "--nope")).foreach { args =>
      val run = ursa(args, off)
      assert(run.code == 2 && run.out == "" && run.err.startsWith("ursa: "), args.toString + run.err)
    }
    Seq("localhost:8080", "ftp://host", "http://", "http://localhost:99999").foreach { at =>
      assertFailed(ursa(Seq("search", "x"), at), "URSA_URL must be an address")
    }
  }

  test("--help lists the commands") {
    val all = ursa(Seq("--help"))
    assert(all.code == 0 && all.out.contains("usages") && all.out.contains("ursa open <folder>") && all.out.contains("URSA_URL"), all.out)
    val one = ursa(Seq("usages", "--help"))
    assert(one.code == 0 && one.out.contains("--json"), one.out)
  }

  private def line(number: Int, text: String, matched: Boolean): Map[String, Any] =
    Map("line" -> number.toDouble, "text" -> text, "matches" -> (if (matched) Seq(Seq(0.0, 1.0)) else Seq.empty))

  private def usagesAnswer(example: Any): Map[String, Any] = Map(
    "name" -> "a.B", "totalFiles" -> 1200.0, "repos" -> Seq(Map.empty[String, Any], Map.empty[String, Any]),
    "matches" -> Seq(Map("name" -> "a.B", "files" -> 1200.0), Map("name" -> "c.B", "files" -> 2.0),
      Map("name" -> "d.B", "files" -> 0.0)),
    "files" -> Seq(Map("repo" -> "r/r", "path" -> "B.java", "importLine" -> 3.0, "example" -> example)))

  test("a file without an example shows its import line, with other names and how many are shown") {
    assert(CliText.usages(usagesAnswer(null), "B") == Seq(
      "a.B: imported by 1,200 files in 2 repositories. Showing 1.",
      "", "r/r B.java:3",
      "", "Other classes with this name (ask by full name):", "  c.B (2 files)"))
  }

  test("control characters from indexed code are dropped, tabs stay") {
    val example = Map("lines" -> Seq(line(7, "\tx\u001b[31m\u0007\u009b y", matched = true)))
    assert(CliText.usages(usagesAnswer(example), "B").contains("  7: \tx[31m y"))
  }

  test("a hit with no snippet has no line number") {
    val answer = Map("total" -> 1.0, "hits" -> Seq(Map("repo" -> "r/r", "path" -> "B.java", "snippet" -> Seq.empty)))
    assert(CliText.search(answer) == Seq("1 file matches.", "", "r/r B.java"))
  }

  test("the header line of a hit is its first matching line") {
    val snippet = Seq(line(4, "before", matched = false), line(5, "hit", matched = true))
    val answer = Map("total" -> 1.0, "hits" -> Seq(Map("repo" -> "r/r", "path" -> "B.java", "snippet" -> snippet)))
    assert(CliText.search(answer) == Seq("1 file matches.", "", "r/r B.java:5", "  4: before", "  5: hit"))
  }

  test("a known class that no file imports is told apart from an unknown one") {
    val answer = Map[String, Any]("name" -> "a.B", "totalFiles" -> 0.0, "matches" -> Seq.empty,
      "suggestions" -> Seq.empty)
    assert(CliText.usages(answer, "B") == Seq("a.B is in the index, but no indexed file imports it."))
    val close = Seq(Map("name" -> "a.Bs", "files" -> 2.0))
    assert(CliText.usages(answer + ("suggestions" -> close), "B") == Seq(
      "a.B is in the index, but no indexed file imports it.", "Close names:", "  a.Bs (2 files)"))
    assert(CliText.usages(answer + ("name" -> null), "B") == Seq(
      "No indexed file imports or declares B. Check the capital letters, or type the full name with its package."))
  }
}
