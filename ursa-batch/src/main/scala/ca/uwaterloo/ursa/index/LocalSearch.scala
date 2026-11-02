package ca.uwaterloo.ursa.index

import java.util.Locale

import org.apache.log4j._
import org.rogach.scallop._

import ca.uwaterloo.ursa.common.Bm25
import ca.uwaterloo.ursa.common.PostingsCodec
import ca.uwaterloo.ursa.common.Tokenizer

case class Hit(score: Double, docId: Long, repo: String, path: String)

//a whole index in memory, postings stay encoded until a query needs them
class LocalIndex(val postings: Map[String, Array[Byte]], val docs: Map[Long, DocRecord], val stats: IndexStats)

//the correctness oracle for the server: plain scala, no spark
object LocalSearch {
  val log = Logger.getLogger(getClass().getName())

  class Conf(args: Seq[String]) extends ScallopConf(args) {
    mainOptions = Seq(index, query)
    val index = opt[String](descr = "index directory", required = true)
    val query = opt[String](descr = "query string", required = true)
    val mode = opt[String](descr = "and or or", required = false, default = Some("and"),
      validate = value => value == "and" || value == "or")
    val top = opt[Int](descr = "number of results", required = false, default = Some(10))
    verify()
  }

  def load(indexDir: String): LocalIndex = {
    val postings = IndexReader.readPostingBytes(indexDir).toMap
    val docs = IndexReader.readDocs(indexDir).map(doc => (doc.docId, doc)).toMap
    new LocalIndex(postings, docs, IndexReader.readStats(indexDir))
  }

  //query words are tokenized like the corpus, a word that starts with p: or s: is kept as one field term
  def queryTerms(query: String): Seq[String] = {
    val words = query.split("\\s+").filter(word => word.nonEmpty).toSeq
    val terms = words.flatMap(word => {
      if (word.startsWith("p:") || word.startsWith("s:")) {
        Seq(word.toLowerCase(Locale.ROOT))
      } else {
        Tokenizer.tokenize(word)
      }
    })
    terms.distinct
  }

  //ranks by bm25, ties are broken by the smaller docId
  def search(index: LocalIndex, query: String, conjunctive: Boolean, top: Int = 10): Seq[Hit] = {
    val terms = queryTerms(query)
    val decoded = terms.map(term => (term, index.postings.get(term).map(bytes => PostingsCodec.decode(bytes))))
    val present = decoded.collect { case (term, Some(postings)) => (term, postings) }
    val usable = if (terms.isEmpty) false else if (conjunctive) present.size == terms.size else present.nonEmpty
    if (!usable) {
      Seq.empty
    } else {
      val scores = scala.collection.mutable.Map[Long, Double]()
      val matched = scala.collection.mutable.Map[Long, Int]()
      present.foreach { case (_, postings) =>
        val idf = Bm25.idf(index.stats.numDocs, postings.size.toLong)
        postings.foreach { case (docId, tf) =>
          val docLen = index.docs(docId).tokenLen
          scores(docId) = scores.getOrElse(docId, 0.0) + Bm25.score(tf, docLen, index.stats.avgDocLen, idf)
          matched(docId) = matched.getOrElse(docId, 0) + 1
        }
      }
      val candidates = scores.toSeq.filter { case (docId, _) => !conjunctive || matched(docId) == terms.size }
      val ranked = candidates.sortBy { case (docId, score) => (-score, docId) }.take(top)
      ranked.map { case (docId, score) => Hit(score, docId, index.docs(docId).repo, index.docs(docId).path) }
    }
  }

  def main(argv: Array[String]): Unit = {
    val args = new Conf(argv)
    log.info("Index: " + args.index())
    log.info("Query: " + args.query())
    log.info("Mode: " + args.mode())

    val index = load(args.index())
    val hits = search(index, args.query(), args.mode() == "and", args.top())
    hits.foreach(hit => System.out.println(hit.score + " " + hit.repo + " " + hit.path))
  }
}
