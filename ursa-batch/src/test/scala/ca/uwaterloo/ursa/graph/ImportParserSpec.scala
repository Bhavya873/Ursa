package ca.uwaterloo.ursa.graph

import org.scalatest.funsuite.AnyFunSuite

import ca.uwaterloo.ursa.common.ImportDecl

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

  test("import rows keep wildcard prefixes, local names and line numbers") {
    val src =
      """// header
        |package x.y;
        |import static a.b.C.m;
        |import static a.b.C.*;
        |import _root_.a.d._
        |import a.b.{C, D => E, // why
        |  G => _, _}
        |""".stripMargin
    assert(ImportParser.importRows(src) == Seq(
      ImportDecl("package", "x.y", "", 2, 2),
      ImportDecl("exact", "a.b.C.m", "m", 3, 3),
      ImportDecl("wildcard", "a.b.C", "", 4, 4),
      ImportDecl("wildcard", "a.d", "", 5, 5),
      ImportDecl("exact", "a.b.C", "C", 6, 7),
      ImportDecl("excluded", "a.b", "D", 6, 7),
      ImportDecl("exact", "a.b.D", "E", 6, 7),
      ImportDecl("excluded", "a.b", "G", 6, 7),
      ImportDecl("wildcard", "a.b", "", 6, 7)))
    assert(ImportParser.importRows("package object foo {}\nclass A") == Seq.empty)
  }

  test("package and qualified name, with path fallback") {
    assert(ImportParser.packageOf("// c\npackage a.b.c;\nclass X") == Some("a.b.c"))
    assert(ImportParser.qualifiedName("src/main/java/a/b/X.java", "package a.b;\nclass X") == "a.b.X")
    assert(ImportParser.qualifiedName("src/main/java/a/b/X.java", "class X") == "a.b.X")
    assert(ImportParser.qualifiedName("X.scala", "object X") == "X")
  }
}
