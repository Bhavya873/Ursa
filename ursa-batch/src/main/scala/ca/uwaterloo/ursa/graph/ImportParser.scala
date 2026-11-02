package ca.uwaterloo.ursa.graph

import scala.util.matching.Regex

/** A parsed import. `names` are fully-qualified candidate names (exact imports); a wildcard import has no names. */
case class ParsedImport(names: Seq[String], wildcard: Boolean)

/** Regex-based extraction of package declarations and imports from Java and Scala source. */
object ImportParser {
  // first `package a.b.c` line (Java `package a.b;`, Scala `package a.b` or `package a.b {`)
  private val PackageRe: Regex = """(?m)^[ \t]*package[ \t]+([\w.]+)""".r

  // import [static] a.b.C [. * | . _ | . { list }] [;] ; the list may span lines
  private val ImportRe: Regex =
    """(?m)^[ \t]*import[ \t]+(static[ \t]+)?([\w.]+?)(?:\.(\*|_)|\.\{([^}]*)\})?[ \t]*;?[ \t]*(?://.*)?$""".r

  // directories that are source roots and not part of a package, used when a file has no package line
  private val RootRe: Regex = """^(?:.*/)?(?:src/(?:main|test)/(?:java|scala)|java|scala)/""".r

  def packageOf(content: String): Option[String] =
    PackageRe.findFirstMatchIn(content).map(_.group(1))

  def baseName(path: String): String = {
    val file = path.substring(path.lastIndexOf('/') + 1)
    val dot = file.lastIndexOf('.')
    if (dot > 0) file.substring(0, dot) else file
  }

  /** `x.y.z.ClassName` from the package declaration and file base name; path suffix as fallback. */
  def qualifiedName(path: String, content: String): String = packageOf(content) match {
    case Some(pkg) => pkg + "." + baseName(path)
    case None =>
      val dot = path.lastIndexOf('.')
      val noExt = if (dot > path.lastIndexOf('/')) path.substring(0, dot) else path
      val rel = RootRe.replaceFirstIn(noExt, "")
      rel.replace('/', '.')
  }

  def parseImports(content: String): Seq[ParsedImport] =
    ImportRe.findAllMatchIn(content).toSeq.flatMap { m =>
      val prefix = m.group(2)
      val star = m.group(3)
      val braces = m.group(4)
      if (star != null) Seq(ParsedImport(Nil, wildcard = true))
      else if (braces != null) {
        braces.split(",").toSeq.map(_.trim).filter(_.nonEmpty).flatMap { item =>
          val parts = item.split("=>").map(_.trim)
          if (parts(0) == "_") Some(ParsedImport(Nil, wildcard = true))
          else if (parts.length == 2 && parts(1) == "_") None // hiding import `{C => _}`
          else Some(ParsedImport(Seq(prefix + "." + parts(0)), wildcard = false))
        }
      } else Seq(ParsedImport(Seq(prefix), wildcard = false))
    }

  /** Candidates for a name, longest first: a static or nested import `a.b.C.m` also tries `a.b.C` (at most two segments dropped). */
  def candidates(name: String): Seq[String] = {
    val segs = name.split('.')
    (0 to 2).filter(d => d == 0 || segs.length - d >= 2).map(d => segs.take(segs.length - d).mkString("."))
  }
}
