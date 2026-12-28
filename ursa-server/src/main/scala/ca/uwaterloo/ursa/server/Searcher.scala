package ca.uwaterloo.ursa.server

import ca.uwaterloo.ursa.common.Bm25
import ca.uwaterloo.ursa.common.Tokenizer

import scala.collection.mutable
import scala.collection.mutable.ArrayBuffer

//a query split into search terms and filters
case class ParsedQuery(terms: Seq[String], lang: Option[String], repo: Option[String], path: Option[String])

//one line of a snippet, matches are (start, end) character offsets inside the line
case class SnippetLine(number: Int, text: String, matches: Seq[(Int, Int)])

case class Hit(docId: Long, repo: String, path: String, lang: String, license: Option[String],
               bm25: Double, repoRank: Double, score: Double,
               matchedTerms: Seq[String], snippet: Seq[SnippetLine], demo: Boolean = false)

//termStats: for each query term the number of documents holding it (base df plus overlay df, the df used by bm25)
case class SearchResult(query: ParsedQuery, mode: String, total: Int, hits: Seq[Hit],
                        termStats: Seq[(String, Int)] = Seq.empty)

//bm25 x repo rank search over an IndexStore
//final score is bm25 * (1 + rankWeight * repoRank)
//
//demo overlay: documents added at runtime live in the DemoOverlay and are merged with the base postings at query time
//bm25 statistics: N and avgDocLen come from the base index only, and df is the base df plus the overlay df
//so a query that matches no overlay document scores exactly as it did before the overlay existed
class Searcher(store: IndexStore, rankWeight: Double, val overlay: DemoOverlay) {

  def this(store: IndexStore, rankWeight: Double) = this(store, rankWeight, new DemoOverlay(Searcher.nextFreeDocId(store)))

  def this(store: IndexStore) = this(store, 1.0)


  def search(queryText: String, k: Int = 10, mode: String = "and", langParam: Option[String] = None): SearchResult = {
    val parsed0 = Searcher.parseQuery(queryText)
    val parsed = if (parsed0.lang.isEmpty && langParam.exists(_.nonEmpty)) {
      parsed0.copy(lang = langParam.map(_.toLowerCase))
    } else {
      parsed0
    }
    val conjunctive = mode != "or"
    val modeName = if (conjunctive) "and" else "or"
    if (parsed.terms.isEmpty) {
      SearchResult(parsed, modeName, 0, Seq.empty)
    } else {
      val snap = overlay.snapshot
      val scores = scoreDocs(parsed.terms, conjunctive, snap)
      val filtered = scores.filter { case (docId, _) => passesFilters(docId, parsed, snap) }
      val ranked = filtered.toSeq.map { case (docId, entry) =>
        val doc = infoOf(docId, snap)
        val rank = store.rankOf(doc.repo)
        (docId, entry, rank, entry.bm25 * (1.0 + rankWeight * rank))
      }.sortBy { case (docId, _, _, finalScore) => (-finalScore, docId) }
      val top = ranked.take(math.max(k, 0)).map { case (docId, entry, rank, finalScore) =>
        buildHit(docId, entry, rank, finalScore, parsed.terms, snap)
      }
      SearchResult(parsed, modeName, ranked.size, top,
        parsed.terms.map(t => (t, store.lookup(t).size + snap.lookup(t).size)))
    }
  }

  private class Entry(var bm25: Double, val terms: ArrayBuffer[String])

  //sums bm25 over the terms, and keeps documents holding every term for and queries
  private def infoOf(docId: Long, snap: OverlaySnapshot): DocInfo =
    store.docs.getOrElse(docId, snap.doc(docId).get.info)

  private def scoreDocs(terms: Seq[String], conjunctive: Boolean, snap: OverlaySnapshot): Map[Long, Entry] = {
    val n = store.stats.numDocs
    val avg = store.stats.avgDocLen
    val scores = new mutable.HashMap[Long, Entry]()
    terms.foreach(term => {
      val basePostings = store.lookup(term)
      val extra = snap.lookup(term)
      val idf = Bm25.idf(n, basePostings.size + extra.size)
      (basePostings ++ extra).foreach { case (docId, tf) =>
        store.doc(docId).orElse(snap.doc(docId).map(_.info)).foreach(doc => {
          val entry = scores.getOrElseUpdate(docId, new Entry(0.0, new ArrayBuffer[String]()))
          entry.bm25 += Bm25.score(tf, doc.tokenLen, avg, idf)
          entry.terms += term
        })
      }
    })
    if (conjunctive) {
      scores.filter { case (_, entry) => entry.terms.size == terms.size }.toMap
    } else {
      scores.toMap
    }
  }

  private def passesFilters(docId: Long, query: ParsedQuery, snap: OverlaySnapshot): Boolean = {
    val doc = infoOf(docId, snap)
    query.lang.forall(l => doc.lang.equalsIgnoreCase(l)) &&
      query.repo.forall(r => doc.repo.equalsIgnoreCase(r)) &&
      query.path.forall(p => doc.path.toLowerCase.contains(p.toLowerCase))
  }

  private def buildHit(docId: Long, entry: Entry, rank: Double, finalScore: Double, terms: Seq[String],
                       snap: OverlaySnapshot): Hit = {
    val overlayDoc = if (store.docs.contains(docId)) None else snap.doc(docId)
    val doc = infoOf(docId, snap)
    val text = overlayDoc.map(d => Some(d.text)).getOrElse(store.content(docId))
    val snippet = text.map(t => Searcher.makeSnippet(t, terms.toSet)).getOrElse(Seq.empty)
    val license = if (overlayDoc.isDefined) Some(DemoOverlay.license) else store.licenseOf(doc.repo)
    Hit(docId, doc.repo, doc.path, doc.lang, license, entry.bm25, rank, finalScore,
      entry.terms.toSeq, snippet, overlayDoc.isDefined)
  }
}

object Searcher {

  //first docId that no base document uses
  def nextFreeDocId(store: IndexStore): Long = if (store.docs.isEmpty) 0L else store.docs.keys.max + 1

  val filterKeys: Set[String] = Set("lang", "repo", "path")
  val snippetContext = 2
  val maxLineLength = 300

  //key:value tokens set a filter, everything else is tokenized into search terms
  def parseQuery(text: String): ParsedQuery = {
    var lang: Option[String] = None
    var repo: Option[String] = None
    var path: Option[String] = None
    val rest = new ArrayBuffer[String]()
    text.trim.split("\\s+").filter(_.nonEmpty).foreach(word => {
      val colon = word.indexOf(':')
      val key = if (colon > 0) word.substring(0, colon).toLowerCase else ""
      val value = if (colon > 0) word.substring(colon + 1) else ""
      if (filterKeys.contains(key) && value.nonEmpty) {
        key match {
          case "lang" => lang = Some(value.toLowerCase)
          case "repo" => repo = Some(value)
          case _ => path = Some(value)
        }
      } else {
        rest += word
      }
    })
    val terms = Tokenizer.tokenize(rest.mkString(" ")).distinct
    ParsedQuery(terms, lang, repo, path)
  }

  //every line of a file with the offsets of its query matches, for the full file page
  def fileLines(content: String, terms: Set[String]): Seq[(String, Seq[(Int, Int)])] = {
    val lines = content.split("\r?\n", -1).toVector
    //a final newline ends the last line, it does not start another one
    val trimmed = if (lines.size > 1 && lines.last.isEmpty) lines.init else lines
    trimmed.map(line => (line, if (terms.isEmpty) Seq.empty else lineMatches(line, terms)))
  }

  private val identifierPattern = "[\\p{L}\\p{Nd}_-]+".r

  //picks the line with the most query hits and returns it with two lines either side
  def makeSnippet(content: String, terms: Set[String]): Seq[SnippetLine] = {
    val lines = content.split("\r?\n", -1).toVector
    if (lines.isEmpty) {
      Seq.empty
    } else {
      val matches = lines.map(line => lineMatches(line, terms))
      //the best line has the most distinct query terms, then the most matching identifiers
      val distinct = lines.map(line => Tokenizer.tokenize(line).toSet.count(terms.contains))
      var best = 0
      var bestKey = (-1, -1)
      matches.indices.foreach(i => {
        val key = (distinct(i), matches(i).size)
        if (key._1 > bestKey._1 || (key._1 == bestKey._1 && key._2 > bestKey._2)) {
          best = i
          bestKey = key
        }
      })
      val from = math.max(0, best - snippetContext)
      val until = math.min(lines.size, best + snippetContext + 1)
      (from until until).map(i => {
        //very long lines are cut so the response stays small
        val text = lines(i).take(maxLineLength)
        SnippetLine(i + 1, text, matches(i).filter { case (_, end) => end <= text.length })
      })
    }
  }

  //offsets of identifiers in the line that produce at least one query term
  def lineMatches(line: String, terms: Set[String]): Seq[(Int, Int)] = {
    identifierPattern.findAllMatchIn(line).filter(m => {
      Tokenizer.tokenize(m.matched).exists(terms.contains)
    }).map(m => (m.start, m.end)).toSeq
  }
}
