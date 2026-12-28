package ca.uwaterloo.ursa.graph

import scala.util.matching.Regex

import ca.uwaterloo.ursa.common.ImportCodec
import ca.uwaterloo.ursa.common.ImportDecl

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

  private val IdentifierRe: Regex = """\w+""".r

  //the package line and every import of a file with their line numbers, for imports.tsv
  //unlike parseImports a wildcard keeps its prefix, a rename keeps its local name and hidden names are kept
  def importRows(content: String): Seq[ImportDecl] = {
    def lineAt(offset: Int): Int = 1 + content.substring(0, offset).count(_ == '\n')

    //a file with only a package object has no package name
    val packageRow = PackageRe.findFirstMatchIn(content).filter(_.group(1) != "object").map(m => {
      val line = lineAt(m.start(1))
      ImportDecl(ImportCodec.packageKind, m.group(1).stripPrefix("_root_."), "", line, line)
    })
    val importRows = ImportRe.findAllMatchIn(content).toSeq.flatMap(m => {
      val isStatic = m.group(1) != null
      val prefix = m.group(2).stripPrefix("_root_.")
      val startLine = lineAt(m.start)
      val endLine = lineAt(m.end)
      def exact(name: String, localName: String) = ImportDecl(ImportCodec.exact, name, localName, startLine, endLine)
      val wildcard = ImportDecl(ImportCodec.wildcard, prefix, "", startLine, endLine)
      //a hidden or renamed class is left out of the wildcard in the same list
      def excluded(name: String) = ImportDecl(ImportCodec.excluded, prefix, name, startLine, endLine)

      if (m.group(3) != null) {
        Seq(wildcard)
      } else if (m.group(4) != null) {
        //comments can sit between the names of a multi line list
        val items = m.group(4).replaceAll("//[^\n]*|(?s)/\\*.*?\\*/", "").split(",").toSeq.map(_.trim)
        items.flatMap(item => item.split("=>").map(_.trim) match {
          case Array("_") | Array("*") => Some(wildcard)
          case Array(name @ IdentifierRe()) => Some(exact(prefix + "." + name, name))
          //`_` as the new name hides the class
          case Array(name @ IdentifierRe(), "_") => Seq(excluded(name))
          case Array(name @ IdentifierRe(), local @ IdentifierRe()) =>
            Seq(excluded(name), exact(prefix + "." + name, local))
          case _ => None
        })
      } else {
        val name = if (isStatic || prefix.contains('.')) Some(prefix) else None
        name.map(n => exact(n, n.substring(n.lastIndexOf('.') + 1))).toSeq
      }
    })
    packageRow.toSeq ++ importRows
  }

  /** Candidates for a name, longest first: a static or nested import `a.b.C.m` also tries `a.b.C` (at most two segments dropped). */
  def candidates(name: String): Seq[String] = {
    val segs = name.split('.')
    (0 to 2).filter(d => d == 0 || segs.length - d >= 2).map(d => segs.take(segs.length - d).mkString("."))
  }
}
