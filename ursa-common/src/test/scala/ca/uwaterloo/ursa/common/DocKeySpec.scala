package ca.uwaterloo.ursa.common

import org.scalatest.funsuite.AnyFunSuite

class DocKeySpec extends AnyFunSuite {

  test("fnv1a64 matches published test vectors") {
    assert(DocKey.fnv1a64("".getBytes("UTF-8")) == 0xcbf29ce484222325L)
    assert(DocKey.fnv1a64("a".getBytes("UTF-8")) == 0xaf63dc4c8601ec8cL)
    assert(DocKey.fnv1a64("foobar".getBytes("UTF-8")) == 0x85944171f73967e8L)
  }

  test("key is the hash of repo slash path with the sign bit cleared") {
    val expected = DocKey.fnv1a64("spark/core/Main.scala".getBytes("UTF-8")) & Long.MaxValue
    assert(DocKey.of("spark", "core/Main.scala") == expected)
  }

  test("key is stable between calls") {
    assert(DocKey.of("kafka", "a/B.java") == DocKey.of("kafka", "a/B.java"))
  }

  test("different files get different keys") {
    assert(DocKey.of("kafka", "a/B.java") != DocKey.of("kafka", "a/C.java"))
    assert(DocKey.of("kafka", "a/B.java") != DocKey.of("spark", "a/B.java"))
  }

  test("key is never negative") {
    for (i <- 1 to 1000) {
      assert(DocKey.of("repo", "file" + i) >= 0L)
    }
  }
}
