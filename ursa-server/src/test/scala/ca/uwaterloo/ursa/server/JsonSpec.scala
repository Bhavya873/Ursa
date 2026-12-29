package ca.uwaterloo.ursa.server

import org.scalatest.funsuite.AnyFunSuite

class JsonSpec extends AnyFunSuite {

  test("ordinary nesting is read and extreme nesting is refused") {
    def nested(depth: Int): String = "[" * depth + "]" * depth
    Json.parse(nested(100))
    Json.parse("{\"a\":[{\"b\":{}}],\"c\":1}")
    intercept[IllegalArgumentException](Json.parse(nested(101)))
    intercept[IllegalArgumentException](Json.parse("{\"a\":" * 101 + "1" + "}" * 101))
  }
}
