package ca.uwaterloo.ursa.server

import org.scalatest.funsuite.AnyFunSuite

class CloseNamesSpec extends AnyFunSuite {

  test("one edit or one swap of neighbours costs one, capitals cost nothing") {
    assert(CloseNames.distance("token", "token") == 0)
    assert(CloseNames.distance("splitter", "Splitter") == 0)
    assert(CloseNames.distance("tokne", "token") == 1)
    assert(CloseNames.distance("parsr", "parser") == 1)
    assert(CloseNames.distance("parserr", "parser") == 1)
    assert(CloseNames.distance("parzer", "parser") == 1)
    assert(CloseNames.distance("respnse", "response") == 1)
    assert(CloseNames.distance("abcd", "badc") == 2)
    assert(CloseNames.distance("", "abc") == 3)
  }

  test("longer names may be further off and very short ones get nothing") {
    assert(CloseNames.allowed("io") == 0)
    assert(CloseNames.allowed("map") == 1)
    assert(CloseNames.allowed("token") == 1)
    assert(CloseNames.allowed("parser") == 2)
    assert(CloseNames.allowed("12345678") == 0)
  }

  test("within keeps only the names close enough, with their distance") {
    val names = Seq("parser", "parse", "parsers", "lexer", "p", "pareses")
    assert(CloseNames.within("parsr", names).toSet == Set(("parser", 1), ("parse", 1)))
    assert(CloseNames.within("parserz", names).toMap.apply("parser") == 1)
    assert(CloseNames.within("io", Seq("is", "io2")).isEmpty)
    assert(CloseNames.within("zzzznothing", names).isEmpty)
  }
}
