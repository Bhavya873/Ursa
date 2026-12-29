package ca.uwaterloo.ursa.server

import java.util.Locale

//turns /api/search and /api/usages answers into the lines the ursa command prints
//an answer without the expected fields makes these throw
object CliText {

  private type Obj = Map[String, Any]

  //indexed code and server messages must not send escape codes to the terminal
  def clean(text: String): String = text.filter(c => c == '\t' || !Character.isISOControl(c))

  def search(answer: Obj): Seq[String] = {
    val total = int(answer, "total")
    val hits = list(answer, "hits")
    val lines = if (total == 0) {
      "No files match." +: (didYouMean(answer) ++ withoutFilter(answer))
    } else {
      (counted(total, "file matches", "files match") + "." + shownText(hits.size, total)) +: hits.flatMap(hit)
    }
    lines.map(clean)
  }

  //cls is the name the user typed
  def usages(answer: Obj, cls: String): Seq[String] = {
    val name = Option(answer("name")).map(_.toString)
    val total = int(answer, "totalFiles")
    val others = list(answer, "matches").filter(m => !name.contains(text(m, "name")) && int(m, "files") > 0)
    val found = name match {
      case Some(full) if total > 0 =>
        val files = list(answer, "files")
        val summary = full + ": imported by " + counted(total, "file", "files") + " in " +
          counted(list(answer, "repos").size, "repository", "repositories") + "." + shownText(files.size, total)
        summary +: files.flatMap(usageFile)
      case Some(full) => unusedClass(answer, full)
      case None => unknownClass(answer, cls)
    }
    (found ++ otherNames(others)).map(clean)
  }

  private def hit(hit: Obj): Seq[String] = {
    val snippet = list(hit, "snippet")
    val first = snippet.find(line => items(line, "matches").nonEmpty).orElse(snippet.headOption)
    block(hit, first.map(int(_, "line")), snippet)
  }

  //the line in the header is the first use, as the class usage page picks it
  private def usageFile(file: Obj): Seq[String] = {
    val example = Option(file("example")).map(e => list(e.asInstanceOf[Obj], "lines")).getOrElse(Seq.empty)
    val first = example.find(line => items(line, "matches").nonEmpty).orElse(example.headOption)
    block(file, Some(first.map(int(_, "line")).getOrElse(int(file, "importLine"))), example)
  }

  private def block(file: Obj, line: Option[Int], code: Seq[Obj]): Seq[String] = {
    val header = text(file, "repo") + " " + text(file, "path") + line.map(":" + _).getOrElse("")
    Seq("", header) ++ code.map(l => "  " + int(l, "line") + ": " + text(l, "text"))
  }

  private def didYouMean(answer: Obj): Seq[String] = {
    val queries = list(answer, "suggestions").map(s => "  " + text(s, "query") + fileNote(int(s, "total")))
    if (queries.isEmpty) Seq.empty else "Did you mean:" +: queries
  }

  private def withoutFilter(answer: Obj): Seq[String] = list(answer, "withoutFilter").flatMap { s =>
    Seq("Without " + text(s, "removed") + ":", "  " + text(s, "query") + fileNote(int(s, "total")))
  }

  private def unknownClass(answer: Obj, cls: String): Seq[String] = {
    val missing = "No indexed file imports or declares " + cls + "."
    val close = list(answer, "suggestions").map(nameNote)
    if (close.isEmpty) Seq(missing + " Check the capital letters, or type the full name with its package.")
    else Seq(missing, "Did you mean:") ++ close
  }

  private def unusedClass(answer: Obj, full: String): Seq[String] = {
    val close = list(answer, "suggestions").map(nameNote)
    val unused = full + " is in the index, but no indexed file imports it."
    if (close.isEmpty) Seq(unused) else Seq(unused, "Close names:") ++ close
  }

  private def otherNames(others: Seq[Obj]): Seq[String] =
    if (others.isEmpty) Seq.empty
    else Seq("", "Other classes with this name (ask by full name):") ++ others.map(nameNote)

  private def nameNote(m: Obj): String = "  " + text(m, "name") + fileNote(int(m, "files"))

  private def fileNote(files: Int): String = " (" + counted(files, "file", "files") + ")"

  private def shownText(shown: Int, total: Int): String = if (shown < total) " Showing " + shown + "." else ""

  private def counted(n: Int, one: String, many: String): String =
    "%,d".formatLocal(Locale.US, n) + " " + (if (n == 1) one else many)

  private def text(obj: Obj, key: String): String = obj(key).asInstanceOf[String]

  //the json reader returns every number as a Double
  private def int(obj: Obj, key: String): Int = obj(key).asInstanceOf[Double].toInt

  private def items(obj: Obj, key: String): Seq[Any] = obj(key).asInstanceOf[Seq[Any]]

  private def list(obj: Obj, key: String): Seq[Obj] = items(obj, key).map(_.asInstanceOf[Obj])
}
