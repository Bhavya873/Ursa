package ca.uwaterloo.ursa.server

import java.io.IOException
import java.io.InputStream
import java.io.PrintStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder

import org.rogach.scallop.ScallopConf
import org.rogach.scallop.Subcommand
import org.rogach.scallop.exceptions.Help
import org.rogach.scallop.exceptions.ScallopException

import scala.util.control.NonFatal

//the ursa terminal command, a client of the http api that never opens an index
//run: scripts/ursa search <words...> or scripts/ursa usages <class>
//scripts/ursa open <folder> is handled by the launcher script and only listed here
object UrsaCli {

  val defaultServer = "http://localhost:8080"

  private val connectTimeoutMillis = 3000
  //above the server's own request limit, so its "request timed out" answer is seen first
  private val readTimeoutMillis = 15000

  //the message is shown to the user as it is
  private class Failure(message: String, val exitCode: Int = 1) extends Exception(message)

  private class Conf(args: Seq[String]) extends ScallopConf(args) {
    banner("Usage: ursa search <words...> | ursa usages <class>\n       ursa open <folder>   index a local folder and serve Ursa on it\nThe server is URSA_URL, default " + defaultServer)

    val search = new Subcommand("search") {
      descr("search the indexed code")
      val json = opt[Boolean](descr = "print the server's JSON answer")
      val words = trailArg[List[String]](descr = "words to search for")
    }
    val usages = new Subcommand("usages") {
      descr("show how projects use a class")
      val json = opt[Boolean](descr = "print the server's JSON answer")
      val name = trailArg[String](descr = "class name, like Splitter or com.google.common.base.Splitter")
    }
    addSubcommand(search)
    addSubcommand(usages)

    override def onError(e: Throwable): Unit = throw e
  }

  //what to ask the server, and how to show the answer
  private case class Request(path: String, json: Boolean, show: Map[String, Any] => Seq[String])

  def main(argv: Array[String]): Unit = {
    val out = new PrintStream(System.out, true, "UTF-8")
    val err = new PrintStream(System.err, true, "UTF-8")
    val server = sys.env.get("URSA_URL").filter(_.nonEmpty).getOrElse(defaultServer)
    sys.exit(run(argv, server, out, err))
  }

  //returns the exit code: 0 for an answer, 1 when the server gave none, 2 for bad input
  def run(args: Seq[String], server: String, out: PrintStream, err: PrintStream,
          readTimeout: Int = readTimeoutMillis): Int = {
    val conf = new Conf(args)
    try {
      conf.verify()
      val request = requestFor(conf)
      val address = checkAddress(server)
      val body = get(address, request.path, readTimeout)
      //read the answer even for --json, so another kind of server is reported
      val lines = try request.show(parse(body)) catch {
        case NonFatal(_) => throw notUrsa(address)
      }
      if (request.json) out.println(body) else lines.foreach(line => out.println(line))
      0
    } catch {
      case Help(command) =>
        Console.withOut(out) {
          command match {
            case "search" => conf.search.printHelp()
            case "usages" => conf.usages.printHelp()
            case _ => conf.printHelp()
          }
        }
        0
      case e: ScallopException => fail(err, e.getMessage + " (see ursa --help)", 2)
      case e: Failure => fail(err, e.getMessage, e.exitCode)
    }
  }

  private def fail(err: PrintStream, message: String, exitCode: Int): Int = {
    err.println("ursa: " + CliText.clean(message))
    exitCode
  }

  private def requestFor(conf: Conf): Request = conf.subcommand match {
    case Some(conf.search) =>
      val query = required(conf.search.words().mkString(" "), "the words to search for")
      Request("/api/search?q=" + encode(query), conf.search.json(), CliText.search)
    case Some(conf.usages) =>
      val name = required(conf.usages.name(), "a class name")
      Request("/api/usages?class=" + encode(name), conf.usages.json(), CliText.usages(_, name))
    case _ => throw new Failure("give a command: open, search or usages (see ursa --help)", 2)
  }

  private def required(input: String, what: String): String = {
    val trimmed = input.trim
    if (trimmed.isEmpty) throw new Failure("type " + what + " (see ursa --help)", 2)
    trimmed
  }

  private def encode(value: String): String = URLEncoder.encode(value, "UTF-8")

  //the address without a trailing slash
  private def checkAddress(server: String): String = {
    val valid = try {
      val url = new URL(server)
      (url.getProtocol == "http" || url.getProtocol == "https") && url.getHost.nonEmpty && url.getPort <= 65535
    } catch {
      case _: IOException => false
    }
    if (!valid) throw new Failure("URSA_URL must be an address like " + defaultServer + ", not " + server, 2)
    server.replaceAll("/+$", "")
  }

  //the body of a successful answer
  private def get(address: String, path: String, readTimeout: Int): String = {
    try {
      val connection = new URL(address + path).openConnection().asInstanceOf[HttpURLConnection]
      connection.setConnectTimeout(connectTimeoutMillis)
      connection.setReadTimeout(readTimeout)
      val status = connection.getResponseCode
      if (status == 200) {
        read(connection.getInputStream)
      } else {
        throw serverError(address, read(connection.getErrorStream))
      }
    } catch {
      case _: SocketTimeoutException => throw new Failure("the server at " + address + " took too long to answer")
      case _: IOException =>
        throw new Failure("cannot reach an Ursa server at " + address +
          ". Start it with scripts/start-server.sh or set URSA_URL.")
    }
  }

  //the stream is null when an error answer has no body
  private def read(stream: InputStream): String = {
    if (stream == null) {
      ""
    } else {
      val source = scala.io.Source.fromInputStream(stream, "UTF-8")
      try source.mkString finally source.close()
    }
  }

  private def parse(body: String): Map[String, Any] = Json.parse(body).asInstanceOf[Map[String, Any]]

  private def serverError(address: String, body: String): Failure = {
    try new Failure(parse(body)("error").asInstanceOf[String]) catch {
      case NonFatal(_) => notUrsa(address)
    }
  }

  private def notUrsa(address: String): Failure =
    new Failure(address + " does not look like an Ursa server. Check URSA_URL.")
}
