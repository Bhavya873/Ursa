package ca.uwaterloo.ursa.common

import org.scalatest.funsuite.AnyFunSuite

class ImportCodecSpec extends AnyFunSuite {
  test("a line round trips, with and without a local name") {
    val exact = ImportDecl(ImportCodec.exact, "a.b.C", "D", 3, 4)
    val wildcard = ImportDecl(ImportCodec.wildcard, "a.b", "", 5, 5)
    assert(ImportCodec.parseLine(ImportCodec.line(7L, exact)) == Some((7L, exact)))
    assert(ImportCodec.parseLine(ImportCodec.line(8L, wildcard)) == Some((8L, wildcard)))
  }

  test("malformed lines give none") {
    Seq("", "1\texact\ta.b\tb\t1", "x\texact\ta.b\tb\t1\t1", "1\tother\ta.b\tb\t1\t1",
      "1\texact\t\tb\t1\t1", "1\texact\ta.b\tb\tone\t1").foreach(line => assert(ImportCodec.parseLine(line).isEmpty, line))
  }
}
