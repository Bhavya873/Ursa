package ca.uwaterloo.ursa.server

import ca.uwaterloo.ursa.common.Version
import org.scalatest.funsuite.AnyFunSuite

class SmokeSpec extends AnyFunSuite {
  test("server module sees the common module") {
    assert(Version.name.nonEmpty)
  }
}
