package ca.uwaterloo.ursa.server

import ca.uwaterloo.ursa.common.Bm25
import ca.uwaterloo.ursa.common.Tokenizer
import java.util.regex.Pattern

import scala.collection.mutable
import scala.collection.mutable.ArrayBuffer

//a query split into search terms, quoted phrases and filters
//terms are all distinct terms, words are the ones typed outside quotes
case class ParsedQuery(terms: Seq[String], lang: Option[String], repo: Option[String], path: Option[String],
                       phrases: Seq[String] = Seq.empty, words: Seq[String] = Seq.empty)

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
      val scores = candidates(parsed, conjunctive, snap)
      val filtered = scores.filter { case (docId, _) => passesFilters(docId, parsed, snap) }
      val matching = if (parsed.phrases.isEmpty) filtered else withPhrases(filtered, parsed.phrases, snap)
      val ranked = matching.toSeq.map { case (docId, entry) =>
        val doc = infoOf(docId, snap)
        val rank = store.rankOf(doc.repo)
        (docId, entry, rank, entry.bm25 * (1.0 + rankWeight * rank))
      }.sortBy { case (docId, _, _, finalScore) => (-finalScore, docId) }
      val top = ranked.take(math.max(k, 0)).map { case (docId, entry, rank, finalScore) =>
        buildHit(docId, entry, rank, finalScore, parsed, snap)
      }
      SearchResult(parsed, modeName, ranked.size, top,
        parsed.terms.map(t => (t, store.lookup(t).size + snap.lookup(t).size)))
    }
  }

  private class Entry(var bm25: Double, val terms: ArrayBuffer[String])

  private def infoOf(docId: Long, snap: OverlaySnapshot): DocInfo =
    store.docs.getOrElse(docId, snap.doc(docId).get.info)

  //sums bm25 over the terms, and keeps documents holding every term for and queries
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

  //without a phrase the mode decides which terms a document needs
  //with one it needs every phrase term, and the words outside quotes only add to its score
  private def candidates(query: ParsedQuery, conjunctive: Boolean, snap: OverlaySnapshot): Map[Long, Entry] = {
    val required = query.phrases.flatMap(Tokenizer.tokenize).distinct
    if (required.isEmpty) {
      //no phrase, or only phrases such as "(" that the typed words have to select files for
      scoreDocs(query.terms, conjunctive, snap)
    } else {
      scoreDocs(query.terms, false, snap).filter { case (_, entry) => required.forall(t => entry.terms.contains(t)) }
    }
  }

  //reads each candidate file and keeps those holding every phrase, one text in memory at a time
  private def withPhrases(docs: Map[Long, Entry], phrases: Seq[String], snap: OverlaySnapshot): Map[Long, Entry] = {
    val tests = phrases.map(Searcher.phraseTest)
    docs.filter { case (docId, _) =>
      //a request past its timeout is cancelled, so stop reading for it
      if (Thread.currentThread().isInterrupted) throw new InterruptedException("search cancelled")
      textOf(docId, snap).exists(text => tests.forall(holds => holds(text)))
    }
  }

  private def textOf(docId: Long, snap: OverlaySnapshot): Option[String] = {
    if (store.docs.contains(docId)) store.content(docId) else snap.doc(docId).map(_.text)
  }

  private def passesFilters(docId: Long, query: ParsedQuery, snap: OverlaySnapshot): Boolean = {
    val doc = infoOf(docId, snap)
    query.lang.forall(l => doc.lang.equalsIgnoreCase(l)) &&
      query.repo.forall(r => doc.repo.equalsIgnoreCase(r)) &&
      query.path.forall(p => doc.path.toLowerCase.contains(p.toLowerCase))
  }

  private def buildHit(docId: Long, entry: Entry, rank: Double, finalScore: Double, query: ParsedQuery,
                       snap: OverlaySnapshot): Hit = {
    val overlayDoc = if (store.docs.contains(docId)) None else snap.doc(docId)
    val doc = infoOf(docId, snap)
    val snippet = textOf(docId, snap).map(t => Searcher.makeSnippet(t, query.words.toSet, query.phrases))
      .getOrElse(Seq.empty)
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

  //a quoted phrase opening at the start of a word and closed before whitespace or the end, else a plain word
  private val wordPattern = "(?<!\\S)\"[\\s\\S]*?\"(?!\\S)|\\S+".r

  //splits a query on whitespace, keeping a quoted phrase and its quotes as one word
  def splitWords(text: String): Seq[String] = wordPattern.findAllIn(text).toList

  //the text of a quoted word, None for a plain word and for empty quotes
  def phraseOf(word: String): Option[String] = {
    if (word.length >= 2 && word.startsWith("\"") && word.endsWith("\"")) {
      Some(word.substring(1, word.length - 1).trim).filter(_.nonEmpty)
    } else {
      None
    }
  }

  //literal and case sensitive, a run of whitespace matches any run
  //an end that is an identifier character must not have another one next to it
  def phrasePattern(phrase: String): Pattern = {
    val identifierChar = "[\\p{L}\\p{Nd}_-]"
    val body = phrase.split("\\s+").map(part => Pattern.quote(part)).mkString("\\s+")
    val before = if (phrase.take(1).matches(identifierChar)) "(?<!" + identifierChar + ")" else ""
    val after = if (phrase.takeRight(1).matches(identifierChar)) "(?!" + identifierChar + ")" else ""
    Pattern.compile(before + body + after)
  }

  //answers as phrasePattern(phrase).matcher(text).find() does, for a trimmed phrase that is not empty
  //every match starts with the first word, so the pattern is tried only where indexOf finds that word
  //trying it at every character was most of the time of a phrase search
  def phraseTest(phrase: String): String => Boolean = {
    val pattern = phrasePattern(phrase)
    val firstWord = phrase.split("\\s+")(0)
    text => {
      //transparent bounds let the pattern see the character before the region
      val matcher = pattern.matcher(text).useTransparentBounds(true)
      var at = text.indexOf(firstWord)
      while (at >= 0 && !matcher.region(at, text.length).lookingAt()) at = text.indexOf(firstWord, at + 1)
      at >= 0
    }
  }

  //quoted words are phrases, key:value words set a filter, everything else is tokenized into search terms
  def parseQuery(text: String): ParsedQuery = {
    var lang: Option[String] = None
    var repo: Option[String] = None
    var path: Option[String] = None
    val phrases = new ArrayBuffer[String]()
    val rest = new ArrayBuffer[String]()
    val all = new ArrayBuffer[String]()
    splitWords(text.trim).foreach(word => {
      val colon = word.indexOf(':')
      val key = if (colon > 0) word.substring(0, colon).toLowerCase else ""
      val value = if (colon > 0) word.substring(colon + 1) else ""
      val phrase = phraseOf(word)
      if (phrase.isDefined) {
        phrases += phrase.get
        all += phrase.get
      } else if (filterKeys.contains(key) && value.nonEmpty) {
        key match {
          case "lang" => lang = Some(value.toLowerCase)
          case "repo" => repo = Some(value)
          case _ => path = Some(value)
        }
      } else {
        rest += word
        all += word
      }
    })
    val terms = Tokenizer.tokenize(all.mkString(" ")).distinct
    val words = Tokenizer.tokenize(rest.mkString(" ")).distinct
    ParsedQuery(terms, lang, repo, path, phrases.toList, words)
  }

  private def splitLines(content: String): Vector[String] = content.split("\r?\n", -1).toVector

  //(start, end) of every phrase match inside each line, a match over several lines gives one range per line
  private def phraseRanges(content: String, lines: Vector[String], phrases: Seq[String]): Vector[Seq[(Int, Int)]] = {
    val ranges = Array.fill(lines.size)(new ArrayBuffer[(Int, Int)]())
    //offset of each line in the content, its break is one or two characters
    val starts = lines.scanLeft(0)((start, line) => {
      val end = start + line.length
      if (content.startsWith("\r\n", end)) end + 2 else end + 1
    })
    phrases.foreach(phrase => {
      val matcher = phrasePattern(phrase).matcher(content)
      //matches come in order, so the first line to look at only moves forward
      var first = 0
      while (matcher.find()) {
        while (first + 1 < lines.size && starts(first + 1) <= matcher.start) first += 1
        var i = first
        while (i < lines.size && starts(i) < matcher.end) {
          val from = math.max(matcher.start - starts(i), 0)
          val until = math.min(matcher.end - starts(i), lines(i).length)
          if (from < until) ranges(i) += ((from, until))
          i += 1
        }
      }
    })
    ranges.map(_.toList: Seq[(Int, Int)]).toVector
  }

  //sorts the ranges and joins the overlapping ones
  private def mergeRanges(ranges: Seq[(Int, Int)]): Seq[(Int, Int)] = {
    ranges.sorted.foldLeft(Vector.empty[(Int, Int)]) { case (done, (start, end)) =>
      if (done.nonEmpty && start < done.last._2) {
        done.init :+ ((done.last._1, math.max(done.last._2, end)))
      } else {
        done :+ ((start, end))
      }
    }
  }

  //every line of a file with the offsets of its query matches, for the full file page
  def fileLines(content: String, terms: Set[String],
                phrases: Seq[String] = Seq.empty): Seq[(String, Seq[(Int, Int)])] = {
    val lines = splitLines(content)
    //a final newline ends the last line, it does not start another one
    val trimmed = if (lines.size > 1 && lines.last.isEmpty) lines.init else lines
    val marked = phraseRanges(content, lines, phrases)
    trimmed.indices.map(i => {
      val words = if (terms.isEmpty) Seq.empty else lineMatches(trimmed(i), terms)
      (trimmed(i), mergeRanges(words ++ marked(i)))
    })
  }

  private val identifierPattern = "[\\p{L}\\p{Nd}_-]+".r

  //picks the line of the first phrase match, else the line with the most query hits,
  //and returns it with two lines either side
  def makeSnippet(content: String, terms: Set[String], phrases: Seq[String] = Seq.empty): Seq[SnippetLine] = {
    val lines = splitLines(content)
    if (lines.isEmpty) {
      Seq.empty
    } else {
      val matches = lines.map(line => lineMatches(line, terms))
      val marked = phraseRanges(content, lines, phrases)
      val phraseLine = marked.indexWhere(_.nonEmpty)
      val best = if (phraseLine >= 0) phraseLine else bestLine(lines, matches, terms)
      val from = math.max(0, best - snippetContext)
      val until = math.min(lines.size, best + snippetContext + 1)
      (from until until).map(i => {
        //very long lines are cut so the response stays small
        val text = lines(i).take(maxLineLength)
        val words = matches(i).filter { case (_, end) => end <= text.length }
        //a phrase mark running past the cut is kept up to it
        val cut = marked(i).map { case (start, end) => (start, math.min(end, text.length)) }
          .filter { case (start, end) => start < end }
        SnippetLine(i + 1, text, mergeRanges(words ++ cut))
      })
    }
  }

  //the best line has the most distinct query terms, then the most matching identifiers
  private def bestLine(lines: Vector[String], matches: Vector[Seq[(Int, Int)]], terms: Set[String]): Int = {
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
    best
  }

  //offsets of identifiers in the line that produce at least one query term
  def lineMatches(line: String, terms: Set[String]): Seq[(Int, Int)] = {
    identifierPattern.findAllMatchIn(line).filter(m => {
      Tokenizer.tokenize(m.matched).exists(terms.contains)
    }).map(m => (m.start, m.end)).toSeq
  }
}
