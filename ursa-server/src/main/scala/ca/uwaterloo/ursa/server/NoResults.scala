package ca.uwaterloo.ursa.server

import ca.uwaterloo.ursa.common.Tokenizer

//a query that does return files, and how many
case class Suggestion(query: String, total: Int)

//removed is the filter words taken out of the query to get query
case class FilterRemoval(removed: String, query: String, total: Int)

case class NoResultHelp(suggestions: Seq[Suggestion], withoutFilter: Seq[FilterRemoval])

//what to try when a code search finds nothing: close spellings of words the index does not have,
//and the same search without a filter. every query offered has been run and returns files
//the limits are written down in docs/DECISIONS.md
class NoResults(store: IndexStore, searcher: Searcher) {

  private val maxSuggestions = 3
  private val maxTries = 10
  //each missing word is compared with every term, so a long pasted query is left alone
  private val maxMissingWords = 5
  private val wholeIdentifier = "[\\p{L}\\p{Nd}_-]+"

  def help(queryText: String, mode: String, langParam: Option[String]): NoResultHelp = {
    val typed = Searcher.splitWords(queryText.trim)
    //the older lang= parameter counts as a lang: filter, so it can be named and removed
    val words = langParam.filter(l => l.nonEmpty && !l.exists(_.isWhitespace)) match {
      case Some(lang) if Searcher.parseQuery(queryText).lang.isEmpty => typed :+ ("lang:" + lang.toLowerCase)
      case _ => typed
    }

    def total(query: String): Int = searcher.search(query, 0, mode).total
    //beside a phrase the other words are optional, so another spelling cannot find more files
    val close = if (Searcher.parseQuery(queryText).phrases.isEmpty) suggestions(words, total _) else Seq.empty
    NoResultHelp(close, withoutFilter(words, total _))
  }

  //the filter a word sets, read the way Searcher.parseQuery reads it
  private def filterKey(word: String): Option[String] = {
    val colon = word.indexOf(':')
    val key = if (colon > 0) word.substring(0, colon).toLowerCase else ""
    if (Searcher.filterKeys.contains(key) && colon < word.length - 1) Some(key) else None
  }

  private def suggestions(words: Seq[String], total: String => Int): Seq[Suggestion] = {
    val snapshot = searcher.overlay.snapshot
    //(position, term) for each typed word that no document holds
    val missing = words.zipWithIndex.flatMap { case (word, at) =>
      if (filterKey(word).isDefined || !word.matches(wholeIdentifier)) None
      else Tokenizer.tokenize(word).lastOption
        .filter(t => !store.postings.contains(t) && snapshot.lookup(t).isEmpty)
        .map(t => (at, t))
    }
    if (missing.isEmpty || missing.size > maxMissingWords) {
      Seq.empty
    } else {
      val candidates: Seq[Seq[String]] = if (missing.size == 1) {
        val (at, term) = missing.head
        closeTerms(term, maxTries).map(t => words.updated(at, t))
      } else {
        //one query with every missing word replaced by its closest term
        val replaced = missing.foldLeft(words) { case (now, (at, term)) =>
          closeTerms(term, 1).headOption.map(t => now.updated(at, t)).getOrElse(now)
        }
        if (replaced == words) Seq.empty else Seq(replaced)
      }
      def working(queries: Seq[Seq[String]]): Seq[Suggestion] =
        queries.iterator.map(_.mkString(" ")).map(q => Suggestion(q, total(q))).filter(_.total > 0)
          .take(maxSuggestions).toList
      val filtered = working(candidates)
      if (filtered.nonEmpty || !words.exists(filterKey(_).isDefined)) filtered
      else working(candidates.map(_.filter(filterKey(_).isEmpty)))
    }
  }

  //closest first, then the term in more documents, then by name
  private def closeTerms(term: String, count: Int): Seq[String] = {
    val byDistance = CloseNames.within(term, store.postings.keys).groupBy(_._2).toSeq.sortBy(_._1)
    //postings are decoded for the document count only as far down the distances as needed
    byDistance.iterator.flatMap { case (_, terms) =>
      terms.map { case (t, _) => (t, store.lookup(t).size) }.sortBy { case (t, df) => (-df, t) }.map(_._1)
    }.take(count).toList
  }

  private def withoutFilter(words: Seq[String], total: String => Int): Seq[FilterRemoval] = {
    val keys = words.flatMap(filterKey).distinct
    def without(removed: Seq[String]): Option[FilterRemoval] = {
      val query = words.filterNot(w => filterKey(w).exists(removed.contains)).mkString(" ")
      //named by the value in force, the last of a repeated key
      val named = removed.flatMap(key => words.reverse.find(w => filterKey(w).contains(key))).mkString(" ")
      Some(total(query)).filter(_ > 0).map(n => FilterRemoval(named, query, n))
    }
    val single = keys.flatMap(key => without(Seq(key)))
    if (single.nonEmpty || keys.size < 2) single else without(keys).toSeq
  }
}
