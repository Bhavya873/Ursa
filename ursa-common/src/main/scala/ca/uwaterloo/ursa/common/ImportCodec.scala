package ca.uwaterloo.ursa.common

//one import or package line of a file
//kind is exact, wildcard, package or excluded
//name is the imported name, the wildcard's prefix or the package
//localName is what the file calls an exact import, or the class an excluded line leaves out of
//the wildcard with the same prefix and start line, empty otherwise
case class ImportDecl(kind: String, name: String, localName: String, startLine: Int, endLine: Int)

//imports.tsv has one tab line per declaration: docId, kind, name, localName, startLine, endLine
object ImportCodec {

  val fileName = "imports.tsv"

  val exact = "exact"
  val wildcard = "wildcard"
  val packageKind = "package"
  val excluded = "excluded"

  private val kinds = Set(exact, wildcard, packageKind, excluded)

  //one imports.tsv line
  def line(docId: Long, decl: ImportDecl): String = {
    Seq(docId.toString, decl.kind, decl.name, decl.localName, decl.startLine.toString, decl.endLine.toString).mkString("\t")
  }

  //parses one imports.tsv line, none when it is malformed
  def parseLine(text: String): Option[(Long, ImportDecl)] = {
    val cols = text.split("\t", -1)
    if (cols.length != 6 || !kinds.contains(cols(1)) || cols(2).isEmpty) {
      None
    } else {
      try {
        Some((cols(0).toLong, ImportDecl(cols(1), cols(2), cols(3), cols(4).toInt, cols(5).toInt)))
      } catch {
        case _: NumberFormatException => None
      }
    }
  }
}
