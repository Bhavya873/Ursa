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

  test("a bad value is refused with the name of its variable") {
    Seq("PORT" -> "abc", "PORT" -> "70000", "URSA_RANK_WEIGHT" -> "high", "URSA_RANK_WEIGHT" -> "-1",
      "URSA_MAX_BODY_BYTES" -> "20k", "URSA_TIMEOUT_MS" -> "0", "URSA_RATE_PER_MIN" -> "-5", "URSA_MAX_K" -> "0",
      "URSA_TRUST_PROXY" -> "yes", "URSA_DEMO_OVERLAY" -> "off", "URSA_OWN_FOLDER" -> "1").foreach { case (key, value) =>
      val error = intercept[IllegalArgumentException](ServerConfig.fromEnv(Map(key -> value)))
      assert(error.getMessage.startsWith(key + " must be") && error.getMessage.endsWith("not " + value), error.getMessage)
    }
  }

  test("a timeout longer than an Int holds is accepted") {
    assert(ServerConfig.fromEnv(Map("URSA_TIMEOUT_MS" -> "3000000000")).timeoutMillis == 3000000000L)
  }

  test("URSA_RATE_PER_MIN overrides the default") {
    assert(ServerConfig.fromEnv(Map("URSA_RATE_PER_MIN" -> "7")).ratePerMinute == 7)
  }
}
