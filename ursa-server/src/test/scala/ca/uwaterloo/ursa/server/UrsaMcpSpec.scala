package ca.uwaterloo.ursa.server

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.charset.StandardCharsets

import ca.uwaterloo.ursa.common.ImportCodec
import ca.uwaterloo.ursa.common.ImportDecl
import org.scalatest.BeforeAndAfterAll
import org.scalatest.funsuite.AnyFunSuite

class UrsaMcpSpec extends AnyFunSuite with BeforeAndAfterAll with ServerStubs {

  private type Obj = Map[String, Any]

  private val config = ServerConfig.fromEnv(Map("PORT" -> "0", "HOST" -> "127.0.0.1", "URSA_RATE_PER_MIN" -> "1000"))
  private val parser = FixtureIndex.docs.find(_.path == "tools/Parser.java").get
  private val server = new QueryServer(config, IndexStore.load(FixtureIndex.create(FixtureIndex.tempDir(),
    imports = Some(Seq((parser, ImportDecl(ImportCodec.exact, "x.Token", "Token", 1, 1)))))))
  private var address = ""

  override def beforeAll(): Unit = {
    address = "http://127.0.0.1:" + server.start()
  }

  override def afterAll(): Unit = server.stop()

  //sends the lines to one server process and reads every line it writes
  private def send(lines: Seq[String], at: String = address, readTimeout: Int = 15000): Seq[Obj] = {
    val in = new ByteArrayInputStream(lines.map(_ + "\n").mkString.getBytes(StandardCharsets.UTF_8))
    val out = new ByteArrayOutputStream()
    UrsaMcp.run(in, new PrintStream(out, true, "UTF-8"), at, readTimeout)
    out.toString("UTF-8").split("\n").toSeq.filter(_.nonEmpty).map(obj)
  }

  private def obj(line: String): Obj = Json.parse(line).asInstanceOf[Obj]

  private def child(parent: Obj, key: String): Obj = parent(key).asInstanceOf[Obj]

  private def list(parent: Obj, key: String): Seq[Obj] = parent(key).asInstanceOf[Seq[Obj]]

  private def request(method: String, params: Obj = Map.empty, id: Any = 1): String =
    Json.write(Map("jsonrpc" -> "2.0", "id" -> id, "method" -> method, "params" -> params))

  private def callLine(tool: String, arguments: Obj): String =
    request("tools/call", Map("name" -> tool, "arguments" -> arguments))

  private case class ToolText(text: String, isError: Boolean)

  private def toolText(reply: Obj): ToolText = {
    val result = child(reply, "result")
    val content = list(result, "content")
    assert(content.size == 1 && content.head("type") == "text")
    ToolText(content.head("text").asInstanceOf[String], result("isError").asInstanceOf[Boolean])
  }

  private def tool(name: String, arguments: Obj, at: String = address, readTimeout: Int = 15000): ToolText =
    toolText(send(Seq(callLine(name, arguments)), at, readTimeout).head)

  private def search(query: String, at: String = address): ToolText = tool("search", Map("query" -> query), at)

  private def usages(cls: String, at: String = address): ToolText = tool("usages", Map("class" -> cls), at)

  private def errorCode(reply: Obj): Int = child(reply, "error")("code").asInstanceOf[Double].toInt

  private def assertTwoReadOnlyTools(tools: Seq[Obj]): Unit = {
    assert(tools.map(_("name")) == Seq("search", "usages"))
    assert(tools.forall(t => child(t, "annotations")("readOnlyHint") == true))
    assert(tools.map(t => child(t, "inputSchema")("required")) == Seq(Seq("query"), Seq("class")))
  }

  test("a message nested too deeply is a parse error and the next one is still answered") {
    val replies = send(Seq("[" * 200000, request("ping", id = 7)))
    assert(replies.map(_.contains("error")) == Seq(true, false))
    assert(errorCode(replies.head) == -32700)
    assert(replies(1)("id") == 7.0)
  }

  test("the json reader takes ordinary nesting and refuses extreme nesting") {
    def nested(depth: Int): String = "[" * depth + "]" * depth
    Json.parse(nested(100))
    Json.parse("{\"a\":[{\"b\":{}}]," * 1 + "\"c\":1}")
    intercept[IllegalArgumentException](Json.parse(nested(101)))
    intercept[IllegalArgumentException](Json.parse("{\"a\":" * 101 + "1" + "}" * 101))
  }

  test("the handshake, then two read-only tools, with no reply to the notification") {
    val replies = send(Seq(
      request("initialize", Map("protocolVersion" -> "2025-06-18", "capabilities" -> Map.empty[String, Any])),
      """{"jsonrpc":"2.0","method":"notifications/initialized"}""",
      request("tools/list", id = 2),
      request("ping", id = 3)))
    assert(replies.map(_("id")) == Seq(1.0, 2.0, 3.0))
    val init = child(replies.head, "result")
    assert(init("protocolVersion") == "2025-06-18")
    assert(child(init, "capabilities").contains("tools") && child(init, "serverInfo")("name") == "ursa")
    assertTwoReadOnlyTools(list(child(replies(1), "result"), "tools"))
    assert(child(replies(2), "result").isEmpty)
  }

  test("an unknown handshake version gets the newest one supported") {
    val reply = send(Seq(request("initialize", Map("protocolVersion" -> "1999-01-01")))).head
    assert(child(reply, "result")("protocolVersion") == "2025-11-25")
  }

  private def meta(version: String = "2026-07-28"): Obj = Map("io.modelcontextprotocol/protocolVersion" -> version,
    "io.modelcontextprotocol/clientCapabilities" -> Map.empty[String, Any])

  test("stateless requests are served without a handshake") {
    val replies = send(Seq(
      request("server/discover", Map("_meta" -> meta())),
      request("tools/list", Map("_meta" -> meta())),
      request("tools/call", Map("_meta" -> meta(), "name" -> "search", "arguments" -> Map("query" -> "response")))))
    val results = replies.map(child(_, "result"))
    assert(results.forall(r => r("resultType") == "complete" &&
      child(child(r, "_meta"), "io.modelcontextprotocol/serverInfo")("name") == "ursa"))
    assert(results.head("supportedVersions") == Seq("2026-07-28"))
    assertTwoReadOnlyTools(list(results(1), "tools"))
    assert(results.take(2).forall(r => r.contains("ttlMs") && r("cacheScope") == "public"))
    assert(toolText(replies(2)).text.contains("apache/commons src/Http.java:3"))
  }

  test("a stateless request with a bad version or no capabilities is refused") {
    val replies = send(Seq(
      request("tools/list", Map("_meta" -> meta("1900-01-01"))),
      request("tools/list", Map("_meta" -> Map("io.modelcontextprotocol/protocolVersion" -> "2026-07-28"))),
      request("initialize", Map("_meta" -> meta()))))
    assert(replies.map(errorCode) == Seq(-32022, -32602, -32601))
    val data = child(child(replies.head, "error"), "data")
    assert(data("supported") == Seq("2026-07-28") && data("requested") == "1900-01-01")
  }

  test("search and usages return the repository, path, line and code") {
    val found = search("response")
    assert(!found.isError)
    assert(found.text.startsWith("1 file matches.\n\napache/commons src/Http.java:3\n"), found.text)
    assert(found.text.contains("\n  3:   Response getHttpResponse(Request r) {"), found.text)
    val used = usages("Token")
    assert(!used.isError)
    assert(used.text.startsWith("x.Token: imported by 1 file in 1 repository.\n\nmit/tools tools/Parser.java:2\n"))
    assert(used.text.contains("\n  2:   Token parseToken(String s) { return new Token(s); }"), used.text)
  }

  test("a typo returns the close names") {
    assert(usages("Tokn") == ToolText("No indexed file imports or declares Tokn.\nDid you mean:\n  Token (1 file)", false))
    assert(search("respnse") == ToolText("No files match.\nDid you mean:\n  response (1 file)", false))
  }

  test("ids come back unchanged, as a string or a number") {
    val replies = send(Seq(request("ping", id = "a-1"), request("ping", id = 42), request("nope", id = "x")))
    assert(replies.map(_("id")) == Seq("a-1", 42.0, "x"))
  }

  test("protocol errors are reported and later calls still work") {
    val replies = send(Seq(
      "{not json",
      "[1,2]",
      """{"jsonrpc":"1.0","id":7,"method":"ping"}""",
      """{"jsonrpc":"2.0","id":null,"method":"ping"}""",
      """{"jsonrpc":"2.0","id":8}""",
      request("resources/list", id = 9),
      request("tools/call", Map("name" -> "delete", "arguments" -> Map.empty[String, Any]), id = 10),
      "",
      callLine("search", Map("query" -> "response"))))
    assert(replies.init.map(errorCode) == Seq(-32700, -32600, -32600, -32600, -32600, -32601, -32602))
    assert(replies.init.map(_("id")) == Seq(null, null, 7.0, null, 8.0, 9.0, 10.0))
    assert(!toolText(replies.last).isError)
  }

  test("a bad argument is a tool error that says what is wanted") {
    Seq(Map.empty[String, Any], Map[String, Any]("query" -> "  "), Map[String, Any]("query" -> 3)).foreach { args =>
      assert(tool("search", args) == ToolText("search needs a non-empty string argument query", true), args)
    }
    assert(tool("usages", Map("class" -> "Token", "limit" -> 3)) ==
      ToolText("usages takes only the argument class", true))
  }

  test("server failures are tool errors with a useful message") {
    val invalid = usages("a b")
    assert(invalid.isError && invalid.text.startsWith("class must be a name like Splitter"), invalid.text)

    val noImports = new QueryServer(config, IndexStore.load(FixtureIndex.create(FixtureIndex.tempDir())))
    val at = "http://127.0.0.1:" + noImports.start()
    try {
      val answer = usages("Token", at)
      assert(answer.isError && answer.text.contains("no import data"), answer.text)
    } finally {
      noImports.stop()
    }

    val off = closedAddress()
    val replies = send(Seq(callLine("search", Map("query" -> "x")), request("ping", id = 2)), off)
    val down = toolText(replies.head)
    assert(down.isError && down.text.contains("cannot reach an Ursa server at " + off), down.text)
    assert(replies.last("id") == 2.0)

    val badAddress = search("x", "localhost:8080")
    assert(badAddress.isError && badAddress.text.contains("URSA_URL must be an address"), badAddress.text)

    withStub(200, "<html>hello</html>") { at =>
      val other = search("x", at)
      assert(other.isError && other.text.contains("does not look like an Ursa server"), other.text)
    }
    withStub(200, "{}", delayMillis = 1000) { at =>
      val slow = tool("search", Map("query" -> "x"), at, readTimeout = 100)
      assert(slow.isError && slow.text.contains("took too long"), slow.text)
    }
  }

  private def searchBody(snippet: Seq[String]): String = {
    val lines = snippet.zipWithIndex.map { case (text, i) =>
      Map("line" -> (i + 1), "text" -> text, "matches" -> Seq.empty[Any])
    }
    Json.write(Map("total" -> 1, "hits" -> Seq(Map("repo" -> "r/r", "path" -> "B.java", "snippet" -> lines))))
  }

  private def assertCut(answer: ToolText): String = {
    assert(answer.text.length <= UrsaMcp.maxTextChars, answer.text.length)
    assert(answer.text.endsWith(UrsaMcp.cutNote), answer.text.takeRight(100))
    answer.text.stripSuffix(UrsaMcp.cutNote)
  }

  test("a long search answer is cut at a line end, within the limit") {
    withStub(200, searchBody(Seq.fill(1000)("y" * 100))) { at =>
      val kept = assertCut(search("y", at))
      assert(kept.endsWith(": " + "y" * 100), kept.takeRight(120))
    }
  }

  test("a long usages answer is cut within the limit") {
    val names = (1 to 2000).map(i => Map("name" -> ("pkg" + i + ".B"), "files" -> 1))
    val body = Json.write(Map("name" -> null, "totalFiles" -> 0, "matches" -> names, "suggestions" -> Seq.empty[Any]))
    withStub(200, body) { at =>
      assert(assertCut(usages("B", at)).endsWith(".B (1 file)"))
    }
  }

  test("a single line that is too long is cut inside, without splitting a character") {
    //an error message is one line of 40,000 chars made of surrogate pairs
    val smile = new String(Character.toChars(0x1F600))
    Seq("", "x").foreach { start =>
      withStub(400, Json.write(Map("error" -> (start + smile * 20000)))) { at =>
        val answer = search("y", at)
        assert(answer.isError)
        val kept = assertCut(answer)
        assert(kept.length >= UrsaMcp.maxTextChars - UrsaMcp.cutNote.length - 1)
        assert(Character.isLowSurrogate(kept.last))
      }
    }
  }

  test("an answer under the limit is unchanged") {
    withStub(200, searchBody(Seq("short"))) { at =>
      assert(search("short", at) == ToolText("1 file matches.\n\nr/r B.java:1\n  1: short", false))
    }
  }
}
