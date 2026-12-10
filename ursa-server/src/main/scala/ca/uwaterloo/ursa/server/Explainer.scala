package ca.uwaterloo.ursa.server

import ca.uwaterloo.ursa.common.PostingsCodec
import ca.uwaterloo.ursa.common.PostingsFormats
import ca.uwaterloo.ursa.common.Tokenizer

import scala.collection.mutable

//the pipeline explorer
//pasted text is split into lines and each non empty line is treated as one tiny document
//so every term gets a real postings list of (line number, tf) to encode
//this runs the same Tokenizer and PostingsCodec classes as the batch job
object Explainer {

  val maxTermsShown = 40
  val maxTermFrequenciesShown = 40
  val maxTokensShown = 400

  def explain(text: String): Map[String, Any] = {
    val lines = text.split("\r?\n", -1).toVector
    val tokens = Tokenizer.tokenize(text)
    val frequencies = termFrequencies(tokens)

    //term -> postings of (line number, tf in that line), line numbers start at 1
    val postingsByTerm = new mutable.LinkedHashMap[String, Seq[(Long, Int)]]()
    val perLine = lines.zipWithIndex.map { case (line, i) => (i + 1L, termFrequencies(Tokenizer.tokenize(line))) }
    val termToPostings = new mutable.HashMap[String, mutable.ArrayBuffer[(Long, Int)]]()
    perLine.foreach { case (lineNumber, tfs) =>
      tfs.foreach { case (term, tf) =>
        termToPostings.getOrElseUpdate(term, new mutable.ArrayBuffer[(Long, Int)]()) += ((lineNumber, tf))
      }
    }
    frequencies.foreach { case (term, _) => postingsByTerm(term) = termToPostings(term).toSeq }

    //example terms: most lines first, then most frequent
    val shown = postingsByTerm.toSeq.sortBy { case (term, postings) =>
      (-postings.size, -frequencies.find(_._1 == term).map(_._2).getOrElse(0), term)
    }.take(maxTermsShown)

    var totalRaw = 0
    var totalFixed = 0
    var totalVariable = 0
    postingsByTerm.values.foreach(postings => {
      totalRaw += PostingsFormats.sizeOfRawLongs(postings)
      totalFixed += PostingsFormats.sizeOfGapFixed(postings)
      totalVariable += PostingsFormats.sizeOfGapVariable(postings)
    })

    Map(
      "lineCount" -> lines.count(_.trim.nonEmpty),
      "tokenCount" -> tokens.size,
      "tokens" -> tokens.take(maxTokensShown),
      "tokensTruncated" -> (tokens.size > maxTokensShown),
      "termCount" -> frequencies.size,
      "termFrequencies" -> frequencies.take(maxTermFrequenciesShown).map { case (term, tf) =>
        Map("term" -> term, "tf" -> tf)
      },
      "postingsNote" -> "Each non-empty line is treated as one document (docId = line number).",
      "terms" -> shown.map { case (term, postings) => describeTerm(term, postings) },
      "totals" -> Map(
        "terms" -> postingsByTerm.size,
        "rawLongs" -> totalRaw,
        "gapFixed" -> totalFixed,
        "gapVariable" -> totalVariable
      )
    )
  }

  //term frequencies, most frequent first, ties by first appearance
  private def termFrequencies(tokens: Seq[String]): Seq[(String, Int)] = {
    val counts = new mutable.LinkedHashMap[String, Int]()
    tokens.foreach(token => counts(token) = counts.getOrElse(token, 0) + 1)
    counts.toSeq.sortBy { case (_, tf) => -tf }
  }

  private def describeTerm(term: String, postings: Seq[(Long, Int)]): Map[String, Any] = {
    val encoded = PostingsCodec.encode(postings)
    Map(
      "term" -> term,
      "df" -> postings.size,
      "postings" -> postings.map { case (docId, tf) => Map("docId" -> docId, "tf" -> tf) },
      "gaps" -> gaps(postings),
      "hex" -> hex(encoded),
      "postingHex" -> perPostingHex(postings),
      "sizes" -> Map(
        "rawLongs" -> PostingsFormats.sizeOfRawLongs(postings),
        "gapFixed" -> PostingsFormats.sizeOfGapFixed(postings),
        "gapVariable" -> encoded.length
      )
    )
  }

  def gaps(postings: Seq[(Long, Int)]): Seq[Long] = {
    var previous = 0L
    postings.map { case (docId, _) =>
      val gap = docId - previous
      previous = docId
      gap
    }
  }

  //the bytes of each posting, found from the growth of the encoding as postings are added
  private def perPostingHex(postings: Seq[(Long, Int)]): Seq[String] = {
    val whole = PostingsCodec.encode(postings)
    var start = 0
    postings.indices.map(i => {
      val end = PostingsCodec.encode(postings.take(i + 1)).length
      val piece = hex(whole.slice(start, end))
      start = end
      piece
    })
  }

  def hex(bytes: Array[Byte]): String = {
    bytes.map(b => "%02x".format(b & 0xff)).mkString(" ")
  }
}
