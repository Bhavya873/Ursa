package ca.uwaterloo.ursa.common

import java.nio.ByteBuffer

import scala.collection.mutable.ArrayBuffer

//three encodings of the same postings for the compression study
//rawLongs: per posting 8 byte docId then 4 byte tf, no compression
//gapFixed: one flag byte, then per posting a gap then a 4 byte tf
//  flag 0 means every gap fits in 4 bytes, flag 1 means every gap uses 8 bytes
//  the flag is 1 when any gap is larger than Int.MaxValue
//gapVariable: the A3 format in PostingsCodec
object PostingsFormats {

  val gapFitsInInt: Byte = 0
  val gapNeedsLong: Byte = 1

  def rawLongs(postings: Seq[(Long, Int)]): Array[Byte] = {
    val buffer = ByteBuffer.allocate(postings.size * 12)
    postings.foreach { case (docId, tf) =>
      buffer.putLong(docId)
      buffer.putInt(tf)
    }
    buffer.array()
  }

  def decodeRawLongs(bytes: Array[Byte]): Seq[(Long, Int)] = {
    val buffer = ByteBuffer.wrap(bytes)
    val postings = new ArrayBuffer[(Long, Int)]()
    while (buffer.remaining() > 0) {
      val docId = buffer.getLong()
      val tf = buffer.getInt()
      postings += ((docId, tf))
    }
    postings.toSeq
  }

  def gapFixed(postings: Seq[(Long, Int)]): Array[Byte] = {
    val gaps = computeGaps(postings)
    val wide = gaps.exists(gap => gap > Int.MaxValue)
    val gapWidth = if (wide) 8 else 4
    val buffer = ByteBuffer.allocate(1 + postings.size * (gapWidth + 4))
    if (wide) {
      buffer.put(gapNeedsLong)
    } else {
      buffer.put(gapFitsInInt)
    }
    postings.zip(gaps).foreach { case ((_, tf), gap) =>
      if (wide) {
        buffer.putLong(gap)
      } else {
        buffer.putInt(gap.toInt)
      }
      buffer.putInt(tf)
    }
    buffer.array()
  }

  def decodeGapFixed(bytes: Array[Byte]): Seq[(Long, Int)] = {
    val buffer = ByteBuffer.wrap(bytes)
    val wide = buffer.get() == gapNeedsLong
    val postings = new ArrayBuffer[(Long, Int)]()
    var docId = 0L
    while (buffer.remaining() > 0) {
      val gap = if (wide) buffer.getLong() else buffer.getInt().toLong
      val tf = buffer.getInt()
      docId = docId + gap
      postings += ((docId, tf))
    }
    postings.toSeq
  }

  def gapVariable(postings: Seq[(Long, Int)]): Array[Byte] = {
    PostingsCodec.encode(postings)
  }

  def decodeGapVariable(bytes: Array[Byte]): Seq[(Long, Int)] = {
    PostingsCodec.decode(bytes)
  }

  def sizeOfRawLongs(postings: Seq[(Long, Int)]): Int = {
    rawLongs(postings).length
  }

  def sizeOfGapFixed(postings: Seq[(Long, Int)]): Int = {
    gapFixed(postings).length
  }

  def sizeOfGapVariable(postings: Seq[(Long, Int)]): Int = {
    gapVariable(postings).length
  }

  //gaps between neighbouring docIds, the first gap is the first docId
  private def computeGaps(postings: Seq[(Long, Int)]): Seq[Long] = {
    val gaps = new ArrayBuffer[Long]()
    var previousDocId = 0L
    postings.foreach { case (docId, _) =>
      if (docId < previousDocId) {
        throw new IllegalArgumentException("postings must be sorted by docId")
      }
      gaps += (docId - previousDocId)
      previousDocId = docId
    }
    gaps.toSeq
  }
}
