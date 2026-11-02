package ca.uwaterloo.ursa.server

import java.util.ArrayDeque

import scala.collection.mutable

//sliding window limiter, at most maxPerWindow requests per key in windowMillis
//the clock is a parameter so tests can move time
class RateLimiter(maxPerWindow: Int, windowMillis: Long = 60000L, clock: () => Long = () => System.currentTimeMillis()) {

  private val hits = new mutable.HashMap[String, ArrayDeque[java.lang.Long]]()
  private var calls = 0

  def allow(key: String): Boolean = synchronized {
    val now = clock()
    calls += 1
    if (calls % 1000 == 0) {
      evictIdle(now)
    }
    val queue = hits.getOrElseUpdate(key, new ArrayDeque[java.lang.Long]())
    while (!queue.isEmpty && now - queue.peekFirst() >= windowMillis) {
      queue.pollFirst()
    }
    if (queue.size >= maxPerWindow) {
      false
    } else {
      queue.addLast(now)
      true
    }
  }

  //drops keys with no request inside the window so the map cannot grow forever
  private def evictIdle(now: Long): Unit = {
    val idle = hits.filter { case (_, q) => q.isEmpty || now - q.peekLast() >= windowMillis }.keys.toList
    idle.foreach(hits.remove)
  }
}
