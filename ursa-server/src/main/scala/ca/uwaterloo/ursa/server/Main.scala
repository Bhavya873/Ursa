package ca.uwaterloo.ursa.server

import java.io.File
import java.io.IOException
import java.util.logging.Logger

import scala.collection.JavaConverters._

//run: java -cp ursa-server/target/ursa-server-1.0.jar ca.uwaterloo.ursa.server.Main
object Main {

  val log: Logger = Logger.getLogger(getClass.getName)

  //the jdk server waits for ever for a request unless told otherwise, and a waiting request holds an http thread
  private val requestSecondsProperty = "sun.net.httpserver.maxReqTime"
  private val requestSeconds = "10"

  def main(args: Array[String]): Unit = {
    //read once by the jdk, so it is set before the server is created; -D on the command line wins
    if (System.getProperty(requestSecondsProperty) == null) System.setProperty(requestSecondsProperty, requestSeconds)
    val config = orExit("bad setting")(ServerConfig.fromEnv(System.getenv().asScala.toMap))
    log.info("index dir: " + config.indexDir)
    log.info("rank weight: " + config.rankWeight + ", rate limit: " + config.ratePerMinute + "/min, timeout: " +
      config.timeoutMillis + " ms, max body: " + config.maxBodyBytes + " bytes")
    //load the index, then listen
    val store = orExit("cannot load the index in " + config.indexDir + " (set URSA_INDEX_DIR)")(
      IndexStore.load(new File(config.indexDir)))
    val port = orExit("cannot listen on " + config.host + ":" + config.port + " (set HOST or PORT)")(
      new QueryServer(config, store).start())
    log.info("ursa server listening on " + config.host + ":" + port)
  }

  //a mistake in the setup ends in one line, anything else keeps its stack trace
  private def orExit[T](problem: String)(step: => T): T = {
    try {
      step
    } catch {
      case e @ (_: IllegalArgumentException | _: IOException) =>
        System.err.println("ursa: " + problem + ": " + e.getMessage)
        sys.exit(1)
    }
  }
}
