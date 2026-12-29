package ca.uwaterloo.ursa.server

import ca.uwaterloo.ursa.common.ImportCodec
import ca.uwaterloo.ursa.common.ImportDecl
import org.scalatest.funsuite.AnyFunSuite

class UsageFinderSpec extends AnyFunSuite {

  private def exact(name: String, line: Int, local: String = null): ImportDecl =
    ImportDecl(ImportCodec.exact, name, if (local == null) name.substring(name.lastIndexOf('.') + 1) else local, line, line)
  private def wild(prefix: String, line: Int): ImportDecl = ImportDecl(ImportCodec.wildcard, prefix, "", line, line)
  private def excluded(prefix: String, name: String, line: Int): ImportDecl =
    ImportDecl(ImportCodec.excluded, prefix, name, line, line)
  private def pkg(name: String): ImportDecl = ImportDecl(ImportCodec.packageKind, name, "", 1, 1)

  //one file per case, each with the rows the index step would write for it
  private def file(repo: String, path: String, lines: Seq[String], rows: ImportDecl*): (FixtureDoc, Seq[ImportDecl]) =
    (FixtureDoc(repo, path, "java", lines.mkString("\n") + "\n"), rows)

  private val files = Seq(
    //the two same named classes
    file("r/lib", "a/x/Token.java", Seq("package a.x;", "public class Token {}"), pkg("a.x")),
    file("r/lib", "b/y/Token.java", Seq("package b.y;", "public class Token {}"), pkg("b.y")),
    file("r/one", "Direct.java", Seq("package p;", "import a.x.Token;", "// Token in a comment", "class Direct {",
      "  Token t; Tokens other;", "}"), pkg("p"), exact("a.x.Token", 2)),
    file("r/two", "Other.java", Seq("package q;", "import b.y.Token;", "class Other { Token t; }"),
      pkg("q"), exact("b.y.Token", 2)),
    file("r/two", "Renamed.scala", Seq("import a.x.{Token => Tk}", "class Renamed(t: Tk)"), exact("a.x.Token", 1, "Tk")),
    file("r/two", "Static.java", Seq("import static a.x.Token.of;", "class Static { Object o = of(1); }"),
      exact("a.x.Token.of", 1)),
    file("r/one", "Wild.java", Seq("package p;", "import a.x.*;", "class Wild { Token a; Token b; Token c; Token d; }"),
      pkg("p"), wild("a.x", 2)),
    //each of these has a wildcard on a.x and must not be credited
    file("r/one", "NoName.java", Seq("import a.x.*;", "class NoName { Tokens t; }"), wild("a.x", 1)),
    file("r/one", "ImportsAnother.java", Seq("import a.x.*;", "import c.z.Token;", "class ImportsAnother { Token t; }"),
      wild("a.x", 1), exact("c.z.Token", 2)),
    file("r/one", "Declares.java", Seq("import a.x.*;", "class Declares { static class Token {} Token t; }"), wild("a.x", 1)),
    file("r/one", "s/Token.java", Seq("package s;", "class Token {}"), pkg("s")),
    file("r/one", "s/SamePackage.java", Seq("package s;", "import a.x.*;", "class SamePackage { Token t; }"),
      pkg("s"), wild("a.x", 2)),
    file("r/one", "TwoWildcards.java", Seq("import a.x.*;", "import b.y.*;", "class TwoWildcards { Token t; }"),
      wild("a.x", 1), wild("b.y", 2))
  )

  private val store = {
    val rows = files.flatMap { case (doc, decls) => decls.map(d => (doc, d)) }
    IndexStore.load(FixtureIndex.create(FixtureIndex.tempDir(), docs = files.map(_._1), imports = Some(rows)))
  }
  private val finder = new UsageFinder(store)

  private def paths(usages: Usages): Set[String] = usages.files.map(_.path).toSet

  test("a cancelled request stops before reading files") {
    //a.x has wildcard importers, so their texts would be read
    Thread.currentThread().interrupt()
    try {
      intercept[InterruptedException](new UsageFinder(store).find("a.x.Token", 50))
    } finally {
      Thread.interrupted()
    }
  }

  test("same named classes in different packages are kept apart") {
    val first = finder.find("a.x.Token", 50)
    assert(paths(first) == Set("Direct.java", "Renamed.scala", "Static.java", "Wild.java"))
    assert(first.totalFiles == 4)
    assert(first.repos == Seq(("r/one", 2), ("r/two", 2)))
    assert(first.matches == Seq(NameCount("a.x.Token", 4, 2)))

    val second = finder.find("b.y.Token", 50)
    assert(paths(second) == Set("Other.java"))
    assert(second.repos == Seq(("r/two", 1)))
    assert(second.files.head.lines.map(_.number) == Seq(3))
  }

  test("a simple name lists every full name but returns the files of one") {
    val usages = finder.find("Token", 50)
    assert(usages.name == Some("a.x.Token"))
    assert(usages.matches.map(m => (m.name, m.files)) ==
      Seq(("a.x.Token", 4), ("b.y.Token", 1), ("c.z.Token", 1), ("s.Token", 0)))
    assert(paths(usages) == paths(finder.find("a.x.Token", 50)))
    assert(usages.totalFiles == 4)
  }

  test("a misspelled class gets the close names that some file imports") {
    assert(finder.closeTo("Tokn") == Seq(NameCount("Token", 4, 2)))
    assert(finder.closeTo("token") == Seq(NameCount("Token", 4, 2)))
    //closest full name first, and s.Token is left out because no file imports it
    assert(finder.closeTo("a.x.Tokn").map(_.name) == Seq("a.x.Token", "b.y.Token", "c.z.Token"))
    //the class is right and the package wrong, c.z is one character from z.z
    assert(finder.closeTo("z.z.Token").map(_.name).head == "c.z.Token")
    finder.closeTo("a.x.Tokn").foreach(s => assert(finder.find(s.name, 0).totalFiles == s.files, s.name))
  }

  test("no close name is offered for a short or far off query, one no file imports, or itself") {
    //p.Direct is declared but never imported
    Seq("Dirct", "Tk", "Zzzznothing", "Token", "a.x.Token").foreach(q => {
      assert(!finder.closeTo(q).map(_.name).contains(q), q)
    })
    Seq("Dirct", "Tk", "Zzzznothing").foreach(q => assert(finder.closeTo(q).isEmpty, q))
  }

  test("use lines follow the local name and skip comments, imports and longer words") {
    val byPath = finder.find("a.x.Token", 50).files.map(f => (f.path, f)).toMap
    assert(byPath("Direct.java").lines == Seq(UsageLine(5, "  Token t; Tokens other;", Seq((2, 7)))))
    assert(byPath("Direct.java").importLine == 2 && !byPath("Direct.java").wildcard)
    assert(byPath("Renamed.scala").lines.map(_.number) == Seq(2))
    assert(byPath("Static.java").lines.map(_.number) == Seq(2))
    assert(byPath("Wild.java").wildcard)
  }

  test("repos take turns in rank order and k cuts the files, not the counts") {
    val usages = finder.find("a.x.Token", 3)
    //Wild has the higher class token count in r/one, but is the longer file, so r/two's turn comes first
    assert(usages.files.map(_.path) == Seq("Renamed.scala", "Wild.java", "Direct.java"))
    assert(usages.totalFiles == 4)
  }

  //its own index, so the counts above stay as they are
  private def finderFor(cases: (FixtureDoc, Seq[ImportDecl])*): UsageFinder = {
    val rows = cases.flatMap { case (doc, decls) => decls.map(d => (doc, d)) }
    new UsageFinder(IndexStore.load(FixtureIndex.create(FixtureIndex.tempDir(), docs = cases.map(_._1), imports = Some(rows))))
  }

  //a file of repo that imports a.x.Token and then holds the given lines
  private def user(repo: String, path: String, lines: String*): (FixtureDoc, Seq[ImportDecl]) =
    file(repo, path, "import a.x.Token;" +: lines, exact("a.x.Token", 1))

  private def ordered(found: UsageFinder, testsOnly: Boolean = false): Seq[(String, String)] =
    found.find("a.x.Token", 50, testsOnly).files.map(f => (f.repo, f.path))

  test("a class used only in tests still returns files, and tests only keeps the totals") {
    val onlyTests = finderFor(user("r/one", "test/Uses.java", "Token a;"))
    assert(ordered(onlyTests) == Seq(("r/one", "test/Uses.java")))

    val found = finderFor(user("r/one", "Main.java", "Token a;"), user("r/two", "tests/Uses.java", "Token a;"))
    val all = found.find("a.x.Token", 50)
    val tests = found.find("a.x.Token", 50, testsOnly = true)
    assert(tests.files.map(_.path) == Seq("tests/Uses.java"))
    assert((tests.matches, tests.totalFiles, tests.repos) == ((all.matches, all.totalFiles, all.repos)))
  }

  test("inside a turn code goes before tests and short files before long ones") {
    val filler = (1 to 200).map(i => "int filler" + i + ";")
    //repos go by name, so without the two rules the order would be a-test, b-long, c-short
    val found = finderFor(user("r/a-test", "test/Uses.java", "Token a;"), user("r/b-long", "Long.java", ("Token a;" +: filler): _*),
      user("r/c-short", "Short.java", "Token a;"), user("r/c-short", "Second.java", "Token a;"))
    //the second file of a repo waits for every first file, even a long test
    assert(ordered(found) == Seq(("r/c-short", "Second.java"), ("r/b-long", "Long.java"), ("r/a-test", "test/Uses.java"),
      ("r/c-short", "Short.java")))
  }

  test("with one repo, code goes before tests and short files before long ones, ahead of the count") {
    val filler = (1 to 200).map(i => "int filler" + i + ";")
    val many = Seq("Token a;", "Token b;", "Token c;")
    //by count then path alone the order would be the long test, the long file, then the short ones
    val found = finderFor(user("r/one", "test/Uses.java", (many ++ filler): _*), user("r/one", "Long.java", (many ++ filler): _*),
      user("r/one", "test/Small.java", "Token a;"), user("r/one", "Short.java", "Token a;"))
    assert(ordered(found).map(_._2) == Seq("Short.java", "Long.java", "test/Small.java", "test/Uses.java"))
    assert(ordered(found, testsOnly = true).map(_._2) == Seq("test/Small.java", "test/Uses.java"))
  }

  test("test files are told apart by directory and by file name") {
    Seq("guava-tests/test/com/google/common/io/MoreFilesTest.java", "core/shared/src/test/scala/fs2/BracketSuite.scala",
      "integration-test/Run.java", "Tests/Run.java", "src/main/java/FooTests.java")
      .foreach(path => assert(UsageFinder.isTest(path), path))
    Seq("src/main/java/com/squareup/javapoet/TypeSpec.java", "src/main/java/Latest.java", "testing/Fake.java",
      "src/test.java").foreach(path => assert(!UsageFinder.isTest(path), path))
  }

  test("a name hidden or renamed in a wildcard import is not credited through it") {
    val declared = file("r/lib", "a/x/Token.java", Seq("package a.x;", "public class Token {}"), pkg("a.x"))
    val hidden = file("r/one", "Hidden.scala", Seq("import a.x.{Token => _, _}", "class Hidden(t: Token)"),
      excluded("a.x", "Token", 1), wild("a.x", 1))
    val renamed = file("r/one", "Renamed.scala", Seq("import a.x.{Token => Tk, _}", "class Renamed(t: Tk)", "class Own(t: Token)"),
      exact("a.x.Token", 1, "Tk"), excluded("a.x", "Token", 1), wild("a.x", 1))
    //the excluding wildcard cannot supply the name, so the other one is not ambiguous
    val other = file("r/two", "Other.scala", Seq("import a.x.{Token => _, _}", "import b.y._", "class Other(t: Token)"),
      excluded("a.x", "Token", 1), wild("a.x", 1), wild("b.y", 2))
    val second = file("r/lib", "b/y/Token.java", Seq("package b.y;", "public class Token {}"), pkg("b.y"))
    val found = finderFor(declared, second, hidden, renamed, other)

    val first = found.find("a.x.Token", 50)
    assert(paths(first) == Set("Renamed.scala"))
    assert(first.files.head.lines.map(_.number) == Seq(2))
    assert(!first.files.head.wildcard)
    assert(paths(found.find("b.y.Token", 50)) == Set("Other.scala"))
  }

  test("an unknown class gives empty lists") {
    assert(finder.find("Nope", 10) == Usages("Nope", None, Seq.empty, 0, Seq.empty, Seq.empty))
    assert(finder.find("z.Nope", 10).matches.isEmpty)
  }

  test("long files are capped and the total is kept") {
    val long = file("r/one", "Long.java", "import a.x.Token;" +: Seq.fill(25)("Token t;" + "x" * 400),
      exact("a.x.Token", 1))
    val dir = FixtureIndex.create(FixtureIndex.tempDir(), docs = Seq(long._1), imports = Some(long._2.map(d => (long._1, d))))
    val shown = new UsageFinder(IndexStore.load(dir)).find("a.x.Token", 10).files.head
    assert(shown.totalLines == 25 && shown.lines.size == UsageFinder.maxLinesPerFile)
    assert(shown.lines.head.text.length == Searcher.maxLineLength)
  }

  //the example of the one file that holds these lines after an import on line 1
  private def exampleOf(lines: String*): Option[UsageExample] =
    finderFor(user("r/one", "Main.java", lines: _*)).find("a.x.Token", 10).files.head.example

  private def numbers(example: Option[UsageExample]): Seq[Int] = example.get.lines.map(_.number)

  private def filler(n: Int): Seq[String] = (1 to n).map(i => "int f" + i + ";")

  test("the example is the window with the most use lines, from two lines before its first use") {
    //one use on line 4, three from line 24
    val found = exampleOf((filler(2) ++ Seq("Token a;") ++ filler(19) ++ Seq("Token b;", "Token c;", "Token d;") ++ filler(20)): _*)
    assert(numbers(found) == (22 to 33))
    assert(found.get.complete)
    val first = found.get.lines.find(_.number == 24).get
    assert((first.text, first.matches) == (("Token b;", Seq((0, 5)))))
    assert(found.get.lines.head.matches.isEmpty)
  }

  test("on a tie the earliest window wins") {
    assert(numbers(exampleOf((Seq("Token a;") ++ filler(30) ++ Seq("Token b;")): _*)) == (2 to 13))
  }

  test("blank lines are trimmed from both ends and import and package lines are left out") {
    assert(numbers(exampleOf("", "", "Token a;", "", "x();", "", "")) == (4 to 6))
    assert(numbers(exampleOf("package p;", "import c.D;", "Token a;", "x();", "import c.E;", "y();")) == Seq(4, 5))
  }

  test("a long neighbouring line ends the window and a long use line is cut") {
    val long = "x" * 301
    assert(numbers(exampleOf("a();", long, "b();", "Token a;", "c();", long, "d();")) == Seq(4, 5, 6))
    //a short use line is preferred over a long one
    assert(numbers(exampleOf("Token a; " + long, "Token b;")) == Seq(3))
    val cut = exampleOf("a();", "Token a; " + long, "b();").get
    assert(!cut.complete && cut.lines.map(_.number) == Seq(3))
    assert(cut.lines.head.text.length == Searcher.maxLineLength && cut.lines.head.matches == Seq((0, 5)))
  }

  test("a file that never uses the class has no example") {
    assert(exampleOf("int x;").isEmpty)
  }
}
