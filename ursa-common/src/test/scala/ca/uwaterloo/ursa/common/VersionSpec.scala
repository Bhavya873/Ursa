package ca.uwaterloo.ursa.common

import org.scalatest.funsuite.AnyFunSuite

class VersionSpec extends AnyFunSuite {
  test("version name is set") {
    assert(Version.name.startsWith("ursa"))
  }
}
