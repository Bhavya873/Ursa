package ca.uwaterloo.ursa.server

import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets

import com.sun.net.httpserver.HttpServer

//stand-ins for an ursa server that answers oddly or is off
trait ServerStubs {

  //a server that answers every request the same way
  def withStub(status: Int, body: String, delayMillis: Int = 0)(check: String => Unit): Unit = {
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

  def closedAddress(): String = {
    val socket = new ServerSocket(0)
    val port = socket.getLocalPort
    socket.close()
    "http://127.0.0.1:" + port
  }
}
