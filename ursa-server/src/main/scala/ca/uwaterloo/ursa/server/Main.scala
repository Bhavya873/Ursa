package ca.uwaterloo.ursa.server

import java.io.File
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
    val config = ServerConfig.fromEnv(System.getenv().asScala.toMap)
    log.info("index dir: " + config.indexDir)
    log.info("rank weight: " + config.rankWeight + ", rate limit: " + config.ratePerMinute + "/min, timeout: " +
      config.timeoutMillis + " ms, max body: " + config.maxBodyBytes + " bytes")
    //load the index, then listen
    val store = IndexStore.load(new File(config.indexDir))
    val server = new QueryServer(config, store)
    val port = server.start()
    log.info("ursa server listening on " + config.host + ":" + port)
  }
}
