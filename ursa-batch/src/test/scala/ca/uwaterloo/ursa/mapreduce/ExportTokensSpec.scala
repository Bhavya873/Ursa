package ca.uwaterloo.ursa.mapreduce

import org.scalatest.funsuite.AnyFunSuite

class ExportTokensSpec extends AnyFunSuite {

  private val source =
    "/* Licence header by Someone */\n" +
      "package a;\n" +
      "/**\n * A cache of values.\n * @author Charles Fry\n */\n" +
      "// @author Kevin Bourrillion\n" +
      "class Cache { int size; }\n"

  test("comment lines with @author are dropped before tokenizing") {
    val tokens = ExportTokens.distinctTokens(source, 200)
    assert(!tokens.contains("charles") && !tokens.contains("fry") && !tokens.contains("kevin") && !tokens.contains("author"))
    assert(tokens.contains("cache") && tokens.contains("values") && tokens.contains("size"))
  }

  test("a code line that only mentions @author in a string is kept") {
    val kept = ExportTokens.stripAuthorLines("String s = \"@author\";\n * @author X\n")
    assert(kept.contains("String s"))
    assert(!kept.contains("X"))
  }
}
