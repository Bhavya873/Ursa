package ca.uwaterloo.ursa.graph

import org.scalatest.funsuite.AnyFunSuite

class ImportParserSpec extends AnyFunSuite {
  test("Java exact import") {
    val r = ImportParser.parseImports("package p;\nimport com.google.common.base.Joiner;\nclass A {}")
    assert(r == Seq(ParsedImport(Seq("com.google.common.base.Joiner"), wildcard = false)))
  }

  test("Java wildcard and static imports") {
    val src = "import java.util.*;\nimport static org.junit.Assert.assertEquals;\nimport static a.b.C.*;\n"
    val r = ImportParser.parseImports(src)
    assert(r == Seq(
      ParsedImport(Nil, wildcard = true),
      ParsedImport(Seq("org.junit.Assert.assertEquals"), wildcard = false),
      ParsedImport(Nil, wildcard = true)))
    // a static member import falls back to its class
    assert(ImportParser.candidates("org.junit.Assert.assertEquals") ==
      Seq("org.junit.Assert.assertEquals", "org.junit.Assert", "org.junit"))
  }

  test("Scala exact, brace-list, rename, hiding and wildcard imports") {
    val src =
      """package x
        |import scala.collection.mutable.Map
        |import a.b.{C, D => E,
        |  F}
        |import a.b.{G => _, H}
        |import a.b._
        |import a.c.{_}
        |""".stripMargin
    val r = ImportParser.parseImports(src)
    assert(r == Seq(
      ParsedImport(Seq("scala.collection.mutable.Map"), wildcard = false),
      ParsedImport(Seq("a.b.C"), wildcard = false),
      ParsedImport(Seq("a.b.D"), wildcard = false),
      ParsedImport(Seq("a.b.F"), wildcard = false),
      ParsedImport(Seq("a.b.H"), wildcard = false),
      ParsedImport(Nil, wildcard = true),
      ParsedImport(Nil, wildcard = true)))
  }

  test("package and qualified name, with path fallback") {
    assert(ImportParser.packageOf("// c\npackage a.b.c;\nclass X") == Some("a.b.c"))
    assert(ImportParser.qualifiedName("src/main/java/a/b/X.java", "package a.b;\nclass X") == "a.b.X")
    assert(ImportParser.qualifiedName("src/main/java/a/b/X.java", "class X") == "a.b.X")
    assert(ImportParser.qualifiedName("X.scala", "object X") == "X")
  }
}
