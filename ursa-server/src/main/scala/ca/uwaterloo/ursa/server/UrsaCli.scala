package ca.uwaterloo.ursa.server

import java.io.PrintStream

import ca.uwaterloo.ursa.server.UrsaClient.Failure
import org.rogach.scallop.ScallopConf
import org.rogach.scallop.Subcommand
import org.rogach.scallop.exceptions.Help
import org.rogach.scallop.exceptions.ScallopException

//the ursa terminal command, a client of the http api that never opens an index
//run: scripts/ursa search <words...> or scripts/ursa usages <class>
//scripts/ursa open and scripts/ursa mcp are handled by the launcher script and only listed here
object UrsaCli {

  private class Conf(args: Seq[String]) extends ScallopConf(args) {
    banner("Usage: ursa search <words...> | ursa usages <class>\n       ursa open <folder>   index a local folder and serve Ursa on it\n       ursa mcp             serve search and usages to an AI assistant (MCP over stdio)\nThe server is URSA_URL, default " + UrsaClient.defaultServer)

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

  //what to ask the server, and whether to print its json
  private case class Request(ask: UrsaClient => UrsaClient.Answer, json: Boolean)

  def main(argv: Array[String]): Unit = {
    val out = new PrintStream(System.out, true, "UTF-8")
    val err = new PrintStream(System.err, true, "UTF-8")
    val server = UrsaClient.serverFrom(sys.env)
    sys.exit(run(argv, server, out, err))
  }

  //returns the exit code: 0 for an answer, 1 when the server gave none, 2 for bad input
  def run(args: Seq[String], server: String, out: PrintStream, err: PrintStream,
          readTimeout: Int = UrsaClient.readTimeoutMillis): Int = {
    val conf = new Conf(args)
    try {
      conf.verify()
      val request = requestFor(conf)
      val answer = request.ask(new UrsaClient(server, readTimeout))
      if (request.json) out.println(answer.body) else answer.lines.foreach(line => out.println(line))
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
      Request(_.search(query), conf.search.json())
    case Some(conf.usages) =>
      val name = required(conf.usages.name(), "a class name")
      Request(_.usages(name), conf.usages.json())
    case _ => throw new Failure("give a command: open, mcp, search or usages (see ursa --help)", 2)
  }

  private def required(input: String, what: String): String = {
    val trimmed = input.trim
    if (trimmed.isEmpty) throw new Failure("type " + what + " (see ursa --help)", 2)
    trimmed
  }
}
