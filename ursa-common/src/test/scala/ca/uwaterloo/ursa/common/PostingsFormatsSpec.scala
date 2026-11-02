package ca.uwaterloo.ursa.common

import org.scalatest.funsuite.AnyFunSuite

import scala.util.Random

class PostingsFormatsSpec extends AnyFunSuite {

  //docIds are spread over a large id space, like hashed document keys
  def realisticPostings(): Seq[(Long, Int)] = {
    val random = new Random(7)
    val docIds = Seq.fill(5000)(random.nextInt(2000000).toLong).distinct.sorted
    docIds.map(docId => (docId, 1 + random.nextInt(20)))
  }

  def allDecodings(postings: Seq[(Long, Int)]): Seq[Seq[(Long, Int)]] = {
    Seq(
      PostingsFormats.decodeRawLongs(PostingsFormats.rawLongs(postings)),
      PostingsFormats.decodeGapFixed(PostingsFormats.gapFixed(postings)),
      PostingsFormats.decodeGapVariable(PostingsFormats.gapVariable(postings)))
  }

  test("all three formats decode to the same postings") {
    val postings = realisticPostings()
    allDecodings(postings).foreach(decoded => assert(decoded == postings))
  }

  test("all three formats handle a single posting") {
    val postings = Seq((42L, 3))
    allDecodings(postings).foreach(decoded => assert(decoded == postings))
  }

  test("gapFixed falls back to 8 byte gaps when a gap exceeds the Int range") {
    val postings = Seq((1L, 2), (1L + (1L << 33), 5))
    val bytes = PostingsFormats.gapFixed(postings)
    assert(bytes(0) == PostingsFormats.gapNeedsLong)
    assert(bytes.length == 1 + 2 * 12)
    assert(PostingsFormats.decodeGapFixed(bytes) == postings)
  }

  test("gapFixed uses 4 byte gaps when every gap fits") {
    val postings = Seq((1L, 2), (1L + Int.MaxValue, 5))
    val bytes = PostingsFormats.gapFixed(postings)
    assert(bytes(0) == PostingsFormats.gapFitsInInt)
    assert(bytes.length == 1 + 2 * 8)
    assert(PostingsFormats.decodeGapFixed(bytes) == postings)
  }

  test("sizes are ordered gapVariable <= gapFixed <= rawLongs") {
    val postings = realisticPostings()
    val variable = PostingsFormats.sizeOfGapVariable(postings)
    val fixed = PostingsFormats.sizeOfGapFixed(postings)
    val raw = PostingsFormats.sizeOfRawLongs(postings)
    assert(variable <= fixed)
    assert(fixed <= raw)
    assert(raw == postings.size * 12)
  }
}
