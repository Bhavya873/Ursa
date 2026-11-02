package ca.uwaterloo.ursa.server

import org.scalatest.funsuite.AnyFunSuite

class RateLimiterSpec extends AnyFunSuite {

  test("allows up to the limit then blocks") {
    var now = 0L
    val limiter = new RateLimiter(3, 60000L, () => now)
    assert(Seq.fill(3)(limiter.allow("a")).forall(identity))
    assert(!limiter.allow("a"))
  }

  test("keys are independent") {
    val limiter = new RateLimiter(1, 60000L, () => 0L)
    assert(limiter.allow("a"))
    assert(limiter.allow("b"))
    assert(!limiter.allow("a"))
  }

  test("window slides so requests are allowed again later") {
    var now = 0L
    val limiter = new RateLimiter(2, 1000L, () => now)
    assert(limiter.allow("a"))
    now = 500L
    assert(limiter.allow("a"))
    assert(!limiter.allow("a"))
    now = 1001L
    assert(limiter.allow("a"))
    assert(!limiter.allow("a"))
    now = 1600L
    assert(limiter.allow("a"))
  }
}
