package ca.uwaterloo.ursa.server

import ca.uwaterloo.ursa.common.Tokenizer

//one synthetic example file held in memory
case class OverlayDoc(info: DocInfo, text: String, termFreqs: Map[String, Int])

//an immutable view of the overlay, a search uses one snapshot from start to end
class OverlaySnapshot(val docs: Vector[OverlayDoc]) {

  private val byId: Map[Long, OverlayDoc] = docs.map(d => (d.info.docId, d)).toMap

  //term -> (docId, tf), built once per snapshot
  private val postings: Map[String, Seq[(Long, Int)]] =
    docs.flatMap(d => d.termFreqs.map { case (term, tf) => (term, (d.info.docId, tf)) })
      .groupBy(_._1).map { case (term, pairs) => (term, pairs.map(_._2)) }

  def lookup(term: String): Seq[(Long, Int)] = postings.getOrElse(term, Seq.empty)

  def doc(docId: Long): Option[OverlayDoc] = byId.get(docId)

  def isEmpty: Boolean = docs.isEmpty
}

//demo only: a small in-memory set of example documents on top of the read-only base index
//nothing is written to disk and everything is lost when the process stops
//docIds start after the largest base docId so they never collide with real documents
//when more than max examples are added the oldest one is dropped
class DemoOverlay(firstDocId: Long, val max: Int = DemoOverlay.defaultMax) {

  @volatile private var current = new OverlaySnapshot(Vector.empty)
  private var added = 0L

  def snapshot: OverlaySnapshot = current

  def size: Int = current.docs.size

  //returns the new docId, or None when the name was already added
  def add(name: String): Option[Long] = synchronized {
    if (current.docs.exists(_.info.path == DemoOverlay.pathOf(name))) {
      None
    } else {
      val text = DemoOverlay.sourceFor(name)
      val tokens = Tokenizer.tokenize(text)
      val docId = firstDocId + added
      added += 1
      val info = DocInfo(docId, DemoOverlay.repo, DemoOverlay.pathOf(name), "java", tokens.size)
      val doc = OverlayDoc(info, text, tokens.groupBy(identity).map { case (t, occ) => (t, occ.size) })
      val next = (current.docs :+ doc).takeRight(max)
      current = new OverlaySnapshot(next)
      Some(docId)
    }
  }
}

object DemoOverlay {

  val defaultMax = 50
  val repo = "ursa/demo-example"
  val license = "demo"
  val namePattern = "[A-Za-z][A-Za-z0-9_]{2,40}"

  //matches() needs the whole string, so a trailing newline is rejected
  def isValidName(name: String): Boolean = name.matches(namePattern)

  def pathOf(name: String): String = "demo/" + name + ".java"

  //the fixed template: the name appears as a method
  def sourceFor(name: String): String =
    "// Demo example added while the server is running; held in memory only.\n" +
      "public class ExampleFromDemo {\n" +
      "    public static int " + name + "(int x) { return x * 2; }\n" +
      "}\n"
}
