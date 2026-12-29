package ca.uwaterloo.ursa.server

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.PrintStream

import scala.util.control.NonFatal

//an mcp server that gives an ai assistant two read-only tools, search and usages, over a running ursa server
//one json-rpc message per line on stdin and stdout, nothing else is written to stdout
//speaks the stateless protocol (server/discover, _meta on every request) and the older initialize handshake
//run: scripts/ursa mcp
object UrsaMcp {

  //longest tool text, the note about a cut answer included
  val maxTextChars = 20000
  val cutNote = "\n[Answer cut to fit the size limit. Ask something narrower.]"

  private val statelessVersion = "2026-07-28"
  //newest first
  private val handshakeVersions = Seq("2025-11-25", "2025-06-18", "2024-11-05")

  private val versionKey = "io.modelcontextprotocol/protocolVersion"
  private val capabilitiesKey = "io.modelcontextprotocol/clientCapabilities"
  private val serverInfoKey = "io.modelcontextprotocol/serverInfo"
  private val serverInfo = Map("name" -> "ursa", "version" -> "1.0")
  private val cacheHints = Map("ttlMs" -> 3600000, "cacheScope" -> "public")

  private type Obj = Map[String, Any]

  private case class Tool(name: String, argument: String, description: String, argumentDescription: String,
                          ask: (UrsaClient, String) => UrsaClient.Answer)

  private val tools = Seq(
    Tool("search", "query",
      "Search the Java and Scala code of the indexed projects. Use it to find real code by words, such as how " +
        "a method or an error message is used. Returns repository, path, line numbers and code.",
      "Words to find. A \"quoted phrase\" must appear as written. Filters: lang:java, lang:scala, repo:, path:.",
      _.search(_)),
    Tool("usages", "class",
      "Show how the indexed projects use a Java or Scala class. Use it before writing code against an " +
        "unfamiliar API. Returns how many files and repositories import the class, with example code from some.",
      "A simple or full class name, like Splitter or com.google.common.base.Splitter. Capital letters matter.",
      _.usages(_))
  )

  private class RpcError(val code: Int, message: String, val data: Option[Any] = None) extends Exception(message)

  def main(argv: Array[String]): Unit = {
    if (argv.nonEmpty) {
      System.err.println("ursa: mcp takes no arguments, set URSA_URL to choose the server")
      sys.exit(2)
    }
    run(System.in, new PrintStream(System.out, true, "UTF-8"), UrsaClient.serverFrom(sys.env))
  }

  //answers messages until the input ends
  def run(in: InputStream, out: PrintStream, server: String,
          readTimeout: Int = UrsaClient.readTimeoutMillis): Unit = {
    val client = new UrsaClient(server, readTimeout)
    val reader = new BufferedReader(new InputStreamReader(in, "UTF-8"))
    Iterator.continually(reader.readLine()).takeWhile(_ != null).filter(_.trim.nonEmpty).foreach { line =>
      reply(line, client).foreach(message => out.print(message + "\n"))
      out.flush()
    }
  }

  //none for a notification, which gets no reply
  private def reply(line: String, client: UrsaClient): Option[String] = {
    val message = try Right(Json.parse(line)) catch {
      case NonFatal(_) => Left(new RpcError(-32700, "parse error: not a json message"))
    }
    message match {
      case Left(error) => Some(errorReply(null, error))
      case Right(value) => answer(value, client)
    }
  }

  private def answer(message: Any, client: UrsaClient): Option[String] = {
    val fields = asObject(message)
    val id = fields.get("id").filter(i => i.isInstanceOf[String] || i.isInstanceOf[Double])
    val badId = fields.contains("id") && id.isEmpty
    fields.get("method") match {
      case Some(method: String) if fields.get("jsonrpc").contains("2.0") && !badId =>
        id.map { requestId =>
          try {
            val result = handle(method, asObject(fields.getOrElse("params", null)), client)
            Json.write(Map("jsonrpc" -> "2.0", "id" -> requestId, "result" -> result))
          } catch {
            case e: RpcError => errorReply(requestId, e)
          }
        }
      case _ => Some(errorReply(id.orNull, new RpcError(-32600, "invalid request")))
    }
  }

  private def errorReply(id: Any, error: RpcError): String = {
    val body = Map("code" -> error.code, "message" -> error.getMessage) ++ error.data.map("data" -> _)
    Json.write(Map("jsonrpc" -> "2.0", "id" -> id, "error" -> body))
  }

  //empty for a value that is not an object
  private def asObject(value: Any): Obj = value match {
    case fields: Map[_, _] => fields.asInstanceOf[Obj]
    case _ => Map.empty
  }

  //a request that names its protocol version in _meta is stateless, any other follows the handshake
  private def handle(method: String, params: Obj, client: UrsaClient): Obj = {
    val meta = asObject(params.getOrElse("_meta", null))
    meta.get(versionKey) match {
      case Some(version) => handleStateless(method, params, meta, version, client)
      case None => handleHandshake(method, params, client)
    }
  }

  private def handleStateless(method: String, params: Obj, meta: Obj, version: Any, client: UrsaClient): Obj = {
    if (version != statelessVersion) {
      throw new RpcError(-32022, "Unsupported protocol version",
        Some(Map("supported" -> Seq(statelessVersion), "requested" -> version)))
    }
    if (!meta.get(capabilitiesKey).exists(_.isInstanceOf[Map[_, _]])) {
      throw new RpcError(-32602, "_meta is missing " + capabilitiesKey)
    }
    val result = method match {
      case "server/discover" =>
        cacheHints ++ Map("supportedVersions" -> Seq(statelessVersion), "capabilities" -> capabilities)
      case "tools/list" => cacheHints + ("tools" -> tools.map(describe))
      case "tools/call" => call(params, client)
      case _ => throw unknownMethod
    }
    result ++ Map("resultType" -> "complete", "_meta" -> Map(serverInfoKey -> serverInfo))
  }

  private def handleHandshake(method: String, params: Obj, client: UrsaClient): Obj = method match {
    case "initialize" =>
      val asked = params.get("protocolVersion").collect { case v: String => v }
      Map("protocolVersion" -> asked.filter(handshakeVersions.contains).getOrElse(handshakeVersions.head),
        "capabilities" -> capabilities, "serverInfo" -> serverInfo)
    case "ping" => Map.empty
    case "tools/list" => Map("tools" -> tools.map(describe))
    case "tools/call" => call(params, client)
    case _ => throw unknownMethod
  }

  private def capabilities: Obj = Map("tools" -> Map.empty[String, Any])

  private def unknownMethod: RpcError = new RpcError(-32601, "method not found")

  private def describe(tool: Tool): Obj = Map(
    "name" -> tool.name,
    "description" -> tool.description,
    "inputSchema" -> Map(
      "type" -> "object",
      "properties" -> Map(tool.argument -> Map("type" -> "string", "description" -> tool.argumentDescription)),
      "required" -> Seq(tool.argument),
      "additionalProperties" -> false),
    "annotations" -> Map("readOnlyHint" -> true)
  )

  private def call(params: Obj, client: UrsaClient): Obj = {
    val tool = tools.find(t => params.get("name").contains(t.name))
      .getOrElse(throw new RpcError(-32602, "unknown tool, the tools are " + tools.map(_.name).mkString(" and ")))
    val arguments = asObject(params.getOrElse("arguments", null))
    val value = arguments.get(tool.argument).collect { case s: String if s.trim.nonEmpty => s.trim }
    value match {
      case _ if arguments.keys.exists(_ != tool.argument) =>
        toolResult(tool.name + " takes only the argument " + tool.argument, isError = true)
      case None => toolResult(tool.name + " needs a non-empty string argument " + tool.argument, isError = true)
      case Some(input) =>
        try toolResult(tool.ask(client, input).lines.mkString("\n"), isError = false) catch {
          case e: UrsaClient.Failure => toolResult(CliText.clean(e.getMessage), isError = true)
        }
    }
  }

  private def toolResult(text: String, isError: Boolean): Obj =
    Map("content" -> Seq(Map("type" -> "text", "text" -> limit(text))), "isError" -> isError)

  //cuts at a line end, or inside the line when the first line alone is too long
  private def limit(text: String): String = {
    if (text.length <= maxTextChars) {
      text
    } else {
      val room = maxTextChars - cutNote.length
      val lineEnd = text.lastIndexOf('\n', room)
      var end = if (lineEnd > 0) lineEnd else room
      //never split a surrogate pair
      if (Character.isHighSurrogate(text.charAt(end - 1))) end -= 1
      text.substring(0, end) + cutNote
    }
  }
}
