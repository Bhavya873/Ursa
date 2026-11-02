package ca.uwaterloo.ursa.common

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

import org.apache.hadoop.io.WritableUtils

import scala.collection.mutable.ArrayBuffer

//the A3 postings format
//postings are (docId, tf) sorted by docId, docIds must be strictly increasing and not negative
//each posting is the docId gap as a VLong followed by the tf as a VInt
//the first gap is the first docId itself
//adapted from course A3 BuildInvertedIndexCompressed.postCompression
object PostingsCodec {

  def encode(postings: Seq[(Long, Int)]): Array[Byte] = {
    checkSorted(postings)
    val bytes = new ByteArrayOutputStream()
    val out = new DataOutputStream(bytes)
    var previousDocId = 0L
    postings.foreach { case (docId, tf) =>
      //writes the gap instead of the docId
      WritableUtils.writeVLong(out, docId - previousDocId)
      WritableUtils.writeVInt(out, tf)
      previousDocId = docId
    }
    out.flush()
    bytes.toByteArray
  }

  def decode(bytes: Array[Byte]): Seq[(Long, Int)] = {
    val in = new DataInputStream(new ByteArrayInputStream(bytes))
    val postings = new ArrayBuffer[(Long, Int)]()
    var docId = 0L
    while (in.available() > 0) {
      //adds the gap back to get the docId
      docId = docId + WritableUtils.readVLong(in)
      val tf = WritableUtils.readVInt(in)
      postings += ((docId, tf))
    }
    postings.toSeq
  }

  //checks docIds are not negative and strictly increasing and tf is not negative
  private def checkSorted(postings: Seq[(Long, Int)]): Unit = {
    var previousDocId = -1L
    postings.foreach { case (docId, tf) =>
      if (docId < 0) {
        throw new IllegalArgumentException("negative docId " + docId)
      }
      if (docId <= previousDocId) {
        throw new IllegalArgumentException("postings must be sorted by docId, got " + docId + " after " + previousDocId)
      }
      if (tf < 0) {
        throw new IllegalArgumentException("negative tf " + tf)
      }
      previousDocId = docId
    }
  }
}
