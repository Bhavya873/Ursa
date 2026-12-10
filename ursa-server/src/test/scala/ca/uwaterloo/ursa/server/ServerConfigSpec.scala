package ca.uwaterloo.ursa.server

import org.scalatest.funsuite.AnyFunSuite

class ServerConfigSpec extends AnyFunSuite {

  test("default rate limit is 120 per minute (one UI search makes up to 3 requests)") {
    assert(ServerConfig.fromEnv(Map.empty).ratePerMinute == 120)
  }

  test("URSA_RATE_PER_MIN overrides the default") {
    assert(ServerConfig.fromEnv(Map("URSA_RATE_PER_MIN" -> "7")).ratePerMinute == 7)
  }
}
