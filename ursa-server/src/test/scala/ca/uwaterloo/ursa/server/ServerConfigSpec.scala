package ca.uwaterloo.ursa.server

import org.scalatest.funsuite.AnyFunSuite

class ServerConfigSpec extends AnyFunSuite {

  test("default rate limit is 120 per minute (one UI search makes up to 3 requests)") {
    assert(ServerConfig.fromEnv(Map.empty).ratePerMinute == 120)
  }

  test("the index is a public subset unless URSA_OWN_FOLDER says it is the user's folder") {
    assert(!ServerConfig.fromEnv(Map.empty).ownFolder)
    assert(ServerConfig.fromEnv(Map("URSA_OWN_FOLDER" -> "true")).ownFolder)
  }

  test("URSA_RATE_PER_MIN overrides the default") {
    assert(ServerConfig.fromEnv(Map("URSA_RATE_PER_MIN" -> "7")).ratePerMinute == 7)
  }
}
