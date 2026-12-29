package ca.uwaterloo.ursa.server

import java.util.Locale
import java.util.regex.Pattern

import ca.uwaterloo.ursa.common.ImportCodec
import ca.uwaterloo.ursa.common.ImportDecl
import ca.uwaterloo.ursa.common.Tokenizer

import scala.collection.mutable
import scala.util.matching.Regex

case class UsageLine(number: Int, text: String, matches: Seq[(Int, Int)])

//consecutive lines to copy, complete is false when a line had to be cut
case class UsageExample(lines: Seq[UsageLine], complete: Boolean)

//totalLines counts every use line, lines holds only the first few
case class UsageFile(repo: String, path: String, lang: String, license: Option[String],
                     importLine: Int, wildcard: Boolean, totalLines: Int, lines: Seq[UsageLine], example: Option[UsageExample])

//one full class name and how many files and repos import it
case class NameCount(name: String, files: Int, repos: Int)

//name is the full name the totals and files belong to
case class Usages(cls: String, name: Option[String], matches: Seq[NameCount], totalFiles: Int,
                  repos: Seq[(String, Int)], files: Seq[UsageFile])

//finds the files that import a class and the lines that use it
//two classes with the same simple name in different packages are never merged
//the matching and order rules are written down in docs/DECISIONS.md
class UsageFinder(store: IndexStore) {

  private val imports: Map[Long, Seq[ImportDecl]] = store.imports.getOrElse(Map.empty)

  private val rows: Seq[(Long, ImportDecl)] =
    imports.toSeq.flatMap { case (docId, decls) => decls.map(d => (docId, d)) }.filter(r => store.docs.contains(r._1))

  private val exactRows = rows.filter(_._2.kind == ImportCodec.exact)

  //every dotted prefix of an exactly imported name, so a.b.C also finds the import of its member a.b.C.m
  private lazy val exactByPrefix: Map[String, Seq[(Long, ImportDecl)]] =
    exactRows.flatMap(row => UsageFinder.prefixes(row._2.name).map(p => (p, row)))
      .groupBy(_._1).map { case (p, list) => (p, list.map(_._2)) }

  private lazy val wildcardRows: Map[String, Seq[(Long, ImportDecl)]] =
    rows.filter(_._2.kind == ImportCodec.wildcard).groupBy(_._2.name)

  private lazy val packageOf: Map[Long, String] =
    rows.filter(_._2.kind == ImportCodec.packageKind).map { case (docId, d) => (docId, d.name) }.toMap

  //(repo, package, class) for every indexed file with a package line, the class is the file base name
  private lazy val packageClasses: Set[(String, String, String)] = packageOf.toSeq.map { case (docId, pkg) =>
    val doc = store.docs(docId)
    (doc.repo, pkg, UsageFinder.baseName(doc.path))
  }.toSet

  //full names seen in exact imports or declared by a file
  private lazy val knownNames: Set[String] =
    exactRows.flatMap(r => UsageFinder.classPrefix(r._2.name)).toSet ++ packageClasses.map { case (_, pkg, c) => pkg + "." + c }

  private lazy val knownBySimpleName: Map[String, Set[String]] = knownNames.groupBy(UsageFinder.simpleName)

  //exact import lines per full name, to order close names that are equally close
  private lazy val importCounts: Map[String, Int] =
    exactRows.flatMap(r => UsageFinder.classPrefix(r._2.name)).groupBy(identity).map { case (n, list) => (n, list.size) }

  def available: Boolean = store.imports.isDefined

  //one credited file, localNames are what the file calls the class or its imported members
  private case class Credit(docId: Long, importLine: Int, wildcard: Boolean, localNames: Set[String])

  //names spelled like the query that some file imports, for a query that found no files
  //a simple query gets simple names and a full one gets full names, closest first then most imported
  def closeTo(query: String): Seq[NameCount] = {
    val full = query.contains(".")
    val simple = UsageFinder.simpleName(query)
    val near = CloseNames.within(simple, knownBySimpleName.keys).toMap
    val ranked: Seq[String] = if (full) {
      near.toSeq.flatMap { case (name, distance) => knownBySimpleName(name).map(n => (n, distance)) }
        .sortBy { case (n, distance) => (distance, CloseNames.distance(query, n), -importCounts.getOrElse(n, 0), n) }
        .map(_._1)
    } else {
      near.toSeq.sortBy { case (name, distance) =>
        (distance, -knownBySimpleName(name).toSeq.map(importCounts.getOrElse(_, 0)).sum, name)
      }.map(_._1)
    }
    //find may read file texts for wildcard imports, so only a few names are checked
    ranked.iterator.filter(_ != query).take(UsageFinder.maxCloseTries).map(name => (name, find(name, 0)))
      .filter(_._2.totalFiles > 0)
      .map { case (name, found) => NameCount(name, found.totalFiles, found.repos.size) }
      .take(UsageFinder.maxCloseNames).toList
  }

  //testsOnly lists only the test files, the totals still cover every file
  def find(query: String, k: Int, testsOnly: Boolean = false): Usages = {
    //file texts read during this request
    val texts = mutable.HashMap[Long, Option[String]]()
    def text(docId: Long): Option[String] = texts.getOrElseUpdate(docId, {
      //a request past its timeout is cancelled, so stop reading for it
      if (Thread.currentThread().isInterrupted) throw new InterruptedException("usages cancelled")
      store.content(docId)
    })

    val full = query.contains(".")
    val names = if (full) Seq(query) else knownBySimpleName.getOrElse(query, Set.empty[String]).toSeq
    val credited = names.map(name => (name, credit(name, text _))).filter {
      case (name, credits) => credits.nonEmpty || knownNames.contains(name)
    }
    val matches = credited.map { case (name, credits) =>
      NameCount(name, credits.size, credits.map(c => store.docs(c.docId).repo).distinct.size)
    }.sortBy(m => (-m.files, m.name))

    matches.headOption match {
      case None => Usages(query, None, Seq.empty, 0, Seq.empty, Seq.empty)
      case Some(top) =>
        val credits = credited.toMap.apply(top.name)
        val repos = credits.groupBy(c => store.docs(c.docId).repo).toSeq.map { case (repo, list) => (repo, list.size) }
          .sortBy { case (repo, count) => (-count, repo) }
        val ordered = order(credits, UsageFinder.simpleName(top.name))
        val listed = if (testsOnly) ordered.filter(c => UsageFinder.isTest(store.docs(c.docId).path)) else ordered
        val files = listed.take(math.max(k, 0)).map(c => usageFile(c, text(c.docId)))
        Usages(query, Some(top.name), matches, credits.size, repos, files)
    }
  }

  //the files that import one full name
  private def credit(full: String, text: Long => Option[String]): Seq[Credit] = {
    val simple = UsageFinder.simpleName(full)
    val credits = mutable.HashMap[Long, Credit]()
    def add(docId: Long, line: Int, wildcard: Boolean, localName: String): Unit = {
      val next = credits.get(docId) match {
        case Some(c) => Credit(docId, math.min(c.importLine, line), c.wildcard && wildcard, c.localNames + localName)
        case None => Credit(docId, line, wildcard, Set(localName))
      }
      credits(docId) = next
    }

    //an exact import of the class or a member, or a wildcard on the class itself
    exactByPrefix.getOrElse(full, Seq.empty).foreach { case (docId, d) => add(docId, d.startLine, false, d.localName) }
    wildcardRows.getOrElse(full, Seq.empty).foreach { case (docId, d) => add(docId, d.startLine, true, simple) }

    //a wildcard on the package counts only when the file also names the class
    val dot = full.lastIndexOf('.')
    if (dot > 0 && knownNames.contains(full)) {
      val pkg = full.substring(0, dot)
      val holding = holdingToken(simple)
      wildcardRows.getOrElse(pkg, Seq.empty).foreach { case (docId, d) =>
        if (!leftOut(docId, d, simple) && holding.forall(_.contains(docId)) && !suppliedElsewhere(docId, pkg, simple) &&
          text(docId).exists(t => namesButDoesNotDeclare(t, simple))) {
          credits.get(docId) match {
            //already imported directly, so only the plain name is added
            case Some(c) => credits(docId) = c.copy(localNames = c.localNames + simple)
            case None => add(docId, d.startLine, true, simple)
          }
        }
      }
    }
    credits.values.toSeq
  }

  //true when the wildcard's own import list hides or renames the class
  private def leftOut(docId: Long, wildcard: ImportDecl, simple: String): Boolean =
    imports.getOrElse(docId, Seq.empty).exists(d => d.kind == ImportCodec.excluded && d.localName == simple &&
      d.name == wildcard.name && d.startLine == wildcard.startLine)

  //true when the class name in this file can mean a class outside pkg
  private def suppliedElsewhere(docId: Long, pkg: String, simple: String): Boolean = {
    val full = pkg + "." + simple
    val decls = imports.getOrElse(docId, Seq.empty)
    val otherImport = decls.exists(d => d.kind == ImportCodec.exact && d.localName == simple && d.name != full)
    val ownPackage = packageOf.get(docId).exists(own => own != pkg && packageClasses.contains((store.docs(docId).repo, own, simple)))
    val wildcards = decls.filter(d => d.kind == ImportCodec.wildcard && !leftOut(docId, d, simple)).map(_.name).distinct
      .count(prefix => knownNames.contains(prefix + "." + simple))
    otherImport || ownPackage || wildcards > 1
  }

  //documents whose postings hold the class name, none when the tokenizer drops it
  private def holdingToken(simple: String): Option[Set[Long]] =
    Tokenizer.tokenize(simple).lastOption.map(token => store.lookup(token).map(_._1).toSet)

  private def namesButDoesNotDeclare(text: String, simple: String): Boolean = {
    val word = UsageFinder.wholeWord(simple)
    val declaration = ("(?<![\\w$])(?:class|interface|trait|object|enum|record|type)\\s+" + Pattern.quote(simple) + "(?![\\w$])").r
    val code = text.split("\r?\n").filterNot(UsageFinder.isComment)
    word.findFirstIn(text).isDefined && !code.exists(line => declaration.findFirstIn(line).isDefined)
  }

  //one file per repo in turn, files within a repo by the class token count then path
  //inside a turn: code before tests, then files no longer than the average before longer ones, then repo rank and name
  //with only one repo there are no turns to share, so code before tests and short before long come before the count
  private def order(credits: Seq[Credit], simple: String): Seq[Credit] = {
    val counts: Map[Long, Int] = Tokenizer.tokenize(simple).lastOption.map(token => store.lookup(token).toMap).getOrElse(Map.empty)
    def isLong(c: Credit): Boolean = store.docs(c.docId).tokenLen > store.stats.avgDocLen
    def inTest(c: Credit): Boolean = UsageFinder.isTest(store.docs(c.docId).path)
    val oneRepo = credits.map(c => store.docs(c.docId).repo).distinct.size == 1
    val byRepo = credits.groupBy(c => store.docs(c.docId).repo).toSeq
      .sortBy { case (repo, _) => (-store.rankOf(repo), repo) }
      .map { case (_, list) => list.sortBy(c => (oneRepo && inTest(c), oneRepo && isLong(c), -counts.getOrElse(c.docId, 0), store.docs(c.docId).path)) }
    byRepo.zipWithIndex.flatMap { case (list, repoIndex) =>
      list.zipWithIndex.map { case (c, turn) => ((turn, inTest(c), isLong(c), repoIndex), c) }
    }.sortBy(_._1).map(_._2)
  }

  private def usageFile(credit: Credit, text: Option[String]): UsageFile = {
    val doc = store.docs(credit.docId)
    val importRanges = imports.getOrElse(credit.docId, Seq.empty).map(d => (d.startLine, d.endLine))
    val words = credit.localNames.toSeq.sorted.map(UsageFinder.wholeWord)
    val lines = text.map(_.split("\r?\n", -1).toSeq).getOrElse(Seq.empty)
    //import and package lines, they are neither uses nor part of an example
    def isHeader(number: Int, line: String): Boolean = {
      val trimmed = line.trim
      trimmed.startsWith("package ") || trimmed.startsWith("import ") ||
        importRanges.exists { case (start, end) => number >= start && number <= end }
    }
    //(line number, line) for every line that uses the class
    val used = lines.zipWithIndex.map { case (line, i) => (i + 1, line) }.filter { case (number, line) =>
      !UsageFinder.isComment(line) && !isHeader(number, line) && words.exists(_.findFirstIn(line).isDefined)
    }
    def marked(number: Int, line: String): UsageLine = {
      val cut = line.take(Searcher.maxLineLength)
      //matches are found in the whole line, so a name cut in half is not marked
      val offsets = words.flatMap(_.findAllMatchIn(line).map(m => (m.start, m.end))).filter(_._2 <= cut.length).distinct.sorted
      UsageLine(number, cut, offsets)
    }
    val shown = used.take(UsageFinder.maxLinesPerFile).map { case (number, line) => marked(number, line) }
    val example = exampleWindow(lines, used.map(_._1), isHeader).map { case (numbers, complete) =>
      val uses = used.map(_._1).toSet
      UsageExample(numbers.map { n =>
        //only use lines are marked, a comment that names the class is not
        if (uses.contains(n)) marked(n, lines(n - 1)) else UsageLine(n, lines(n - 1).take(Searcher.maxLineLength), Seq.empty)
      }, complete)
    }
    UsageFile(doc.repo, doc.path, doc.lang, store.licenseOf(doc.repo), credit.importLine, credit.wildcard, used.size, shown, example)
  }

  //(line numbers, complete) of the example, the window rule is written down in docs/DECISIONS.md
  private def exampleWindow(lines: Seq[String], used: Seq[Int], isHeader: (Int, String) => Boolean): Option[(Seq[Int], Boolean)] = {
    val all = lines.toVector
    def isLong(n: Int): Boolean = all(n - 1).length > Searcher.maxLineLength
    def fits(n: Int): Boolean = n >= 1 && n <= all.size && !isLong(n) && !isHeader(n, all(n - 1))
    val useSet = used.toSet
    //one candidate per use line that fits, taken as the first use of its window
    val windows = used.filter(fits).map { first =>
      var start = first
      while (start > first - UsageFinder.linesBeforeUse && fits(start - 1)) start -= 1
      var end = first
      while (end - start + 1 < UsageFinder.maxExampleLines && fits(end + 1)) end += 1
      (start to end)
    }
    if (windows.isEmpty) {
      //every use line is too long to copy whole
      used.headOption.map(n => (Seq(n), false))
    } else {
      //maxBy keeps the first of equal windows
      val best = windows.maxBy(_.count(useSet.contains))
      def blank(n: Int): Boolean = all(n - 1).trim.isEmpty
      Some((best.dropWhile(blank).reverse.dropWhile(blank).reverse, true))
    }
  }
}

object UsageFinder {

  val maxLinesPerFile = 20
  val maxExampleLines = 12
  val linesBeforeUse = 2
  val maxNameLength = 200
  val maxCloseNames = 3
  val maxCloseTries = 10

  private val namePattern = "[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*"

  //a simple or full class name
  def isValidName(name: String): Boolean = name.length <= maxNameLength && name.matches(namePattern)

  def simpleName(full: String): String = full.substring(full.lastIndexOf('.') + 1)

  def baseName(path: String): String = {
    val file = path.substring(path.lastIndexOf('/') + 1)
    val dot = file.lastIndexOf('.')
    if (dot > 0) file.substring(0, dot) else file
  }

  //a test or tests directory (also name-test, name-tests), or a file named like FooTest or FooTests
  def isTest(path: String): Boolean = {
    val inTestDirectory = path.split('/').dropRight(1).map(_.toLowerCase(Locale.ROOT))
      .exists(dir => dir == "test" || dir == "tests" || dir.endsWith("-test") || dir.endsWith("-tests"))
    val name = baseName(path)
    inTestDirectory || name.endsWith("Test") || name.endsWith("Tests")
  }

  def prefixes(name: String): Seq[String] = {
    val segments = name.split('.')
    (1 to segments.length).map(n => segments.take(n).mkString("."))
  }

  //cuts a member or nested import at the class, the first segment that starts upper case
  def classPrefix(name: String): Option[String] = {
    val segments = name.split('.')
    val at = segments.indexWhere(s => s.nonEmpty && s.charAt(0).isUpper)
    //a name with no package is not a full name
    if (at < 1) None else Some(segments.take(at + 1).mkString("."))
  }

  def wholeWord(name: String): Regex =
    ("(?<![\\w$])" + Pattern.quote(name) + "(?![\\w$])").r

  def isComment(line: String): Boolean = {
    val trimmed = line.trim.toLowerCase(Locale.ROOT)
    trimmed.startsWith("//") || trimmed.startsWith("/*") || trimmed.startsWith("*")
  }
}
