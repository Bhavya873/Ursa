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
               matchedTerms: Seq[String], snippet: Seq[SnippetLine])

case class SearchResult(query: ParsedQuery, mode: String, total: Int, hits: Seq[Hit])

//bm25 x repo rank search over an IndexStore
//final score is bm25 * (1 + rankWeight * repoRank)
class Searcher(store: IndexStore, rankWeight: Double = 1.0) {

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
      val scores = scoreDocs(parsed.terms, conjunctive)
      val filtered = scores.filter { case (docId, _) => passesFilters(docId, parsed) }
      val ranked = filtered.toSeq.map { case (docId, entry) =>
        val doc = store.docs(docId)
        val rank = store.rankOf(doc.repo)
        (docId, entry, rank, entry.bm25 * (1.0 + rankWeight * rank))
      }.sortBy { case (docId, _, _, finalScore) => (-finalScore, docId) }
      val top = ranked.take(math.max(k, 0)).map { case (docId, entry, rank, finalScore) =>
        buildHit(docId, entry, rank, finalScore, parsed.terms)
      }
      SearchResult(parsed, modeName, ranked.size, top)
    }
  }

  private class Entry(var bm25: Double, val terms: ArrayBuffer[String])

  //sums bm25 over the terms, and keeps documents holding every term for and queries
  private def scoreDocs(terms: Seq[String], conjunctive: Boolean): Map[Long, Entry] = {
    val n = store.stats.numDocs
    val avg = store.stats.avgDocLen
    val scores = new mutable.HashMap[Long, Entry]()
    terms.foreach(term => {
      val postings = store.lookup(term)
      val idf = Bm25.idf(n, postings.size)
      postings.foreach { case (docId, tf) =>
        store.doc(docId).foreach(doc => {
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

  private def passesFilters(docId: Long, query: ParsedQuery): Boolean = {
    val doc = store.docs(docId)
    query.lang.forall(l => doc.lang.equalsIgnoreCase(l)) &&
      query.repo.forall(r => doc.repo.equalsIgnoreCase(r)) &&
      query.path.forall(p => doc.path.toLowerCase.contains(p.toLowerCase))
  }

  private def buildHit(docId: Long, entry: Entry, rank: Double, finalScore: Double, terms: Seq[String]): Hit = {
    val doc = store.docs(docId)
    val snippet = store.content(docId).map(text => Searcher.makeSnippet(text, terms.toSet)).getOrElse(Seq.empty)
    Hit(docId, doc.repo, doc.path, doc.lang, store.licenseOf(doc.repo), entry.bm25, rank, finalScore,
      entry.terms.toSeq, snippet)
  }
}

object Searcher {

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
  private def lineMatches(line: String, terms: Set[String]): Seq[(Int, Int)] = {
    identifierPattern.findAllMatchIn(line).filter(m => {
      Tokenizer.tokenize(m.matched).exists(terms.contains)
    }).map(m => (m.start, m.end)).toSeq
  }
}
