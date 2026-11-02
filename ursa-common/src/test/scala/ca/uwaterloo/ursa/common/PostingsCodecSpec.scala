package ca.uwaterloo.ursa.common

import org.scalatest.funsuite.AnyFunSuite

import scala.util.Random

class PostingsCodecSpec extends AnyFunSuite {

  def roundTrip(postings: Seq[(Long, Int)]): Seq[(Long, Int)] = {
    PostingsCodec.decode(PostingsCodec.encode(postings))
  }

  test("empty list") {
    assert(PostingsCodec.encode(Seq()).length == 0)
    assert(roundTrip(Seq()) == Seq())
  }

  test("single posting") {
    assert(roundTrip(Seq((5L, 3))) == Seq((5L, 3)))
  }

  test("known bytes for small values") {
    //docIds 1 and 3 give gaps 1 and 2, one byte each
    val bytes = PostingsCodec.encode(Seq((1L, 4), (3L, 7)))
    assert(bytes.toSeq == Seq[Byte](1, 4, 2, 7))
  }

  test("random sorted lists") {
    val random = new Random(451)
    for (_ <- 1 to 50) {
      val size = random.nextInt(200)
      val docIds = Seq.fill(size)(random.nextInt(1000000).toLong).distinct.sorted
      val postings = docIds.map(docId => (docId, 1 + random.nextInt(1000)))
      assert(roundTrip(postings) == postings)
    }
  }

  test("very large gap") {
    val postings = Seq((3L, 1), (3L + (1L << 33), 2), (Long.MaxValue, 3))
    assert(roundTrip(postings) == postings)
  }

  test("term frequency up to Int.MaxValue") {
    val postings = Seq((0L, Int.MaxValue), (1L, 1), (2L, Int.MaxValue))
    assert(roundTrip(postings) == postings)
  }

  test("unsorted postings are rejected") {
    intercept[IllegalArgumentException] {
      PostingsCodec.encode(Seq((5L, 1), (2L, 1)))
    }
  }

  test("duplicate docIds are rejected") {
    intercept[IllegalArgumentException] {
      PostingsCodec.encode(Seq((5L, 1), (5L, 1)))
    }
  }

  test("negative docId is rejected") {
    intercept[IllegalArgumentException] {
      PostingsCodec.encode(Seq((-1L, 1)))
    }
  }
}
