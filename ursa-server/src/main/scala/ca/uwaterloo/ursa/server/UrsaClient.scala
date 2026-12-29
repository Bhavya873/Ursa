package ca.uwaterloo.ursa.server

import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder

import scala.util.control.NonFatal

//asks a running ursa server over its http api, for the terminal command and the mcp server
object UrsaClient {

  val defaultServer = "http://localhost:8080"

  private val connectTimeoutMillis = 3000
  //above the server's own request limit, so its "request timed out" answer is seen first
  val readTimeoutMillis = 15000

  //the message is shown to the user as it is, the exit code is the terminal command's
  class Failure(message: String, val exitCode: Int = 1) extends Exception(message)

  //the server's body unchanged, and the same answer as text lines
  case class Answer(body: String, lines: Seq[String])

  def serverFrom(env: Map[String, String]): String = env.get("URSA_URL").filter(_.nonEmpty).getOrElse(defaultServer)
}

//every call either answers or throws a Failure
class UrsaClient(server: String, readTimeout: Int) {

  import UrsaClient._

  def search(query: String): Answer = ask("/api/search?q=" + encode(query), CliText.search)

  def usages(cls: String): Answer = ask("/api/usages?class=" + encode(cls), CliText.usages(_, cls))

  private def ask(path: String, show: Map[String, Any] => Seq[String]): Answer = {
    val address = checkAddress()
    val body = get(address, path)
    //the answer is read even when only the body is wanted, so another kind of server is reported
    val lines = try show(parse(body)) catch {
      case NonFatal(_) => throw notUrsa(address)
    }
    Answer(body, lines)
  }

  private def encode(value: String): String = URLEncoder.encode(value, "UTF-8")

  //the address without a trailing slash
  private def checkAddress(): String = {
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
  private def get(address: String, path: String): String = {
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
