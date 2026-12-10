package ca.uwaterloo.ursa.common

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

//snippet text storage: each document is its own gzip member, members are concatenated in content.bin
//content.idx has one tab line per document: docId, byte offset, byte length
//one member per document keeps random access: the server reads and unzips only the bytes of the document it needs
object ContentCodec {

  val binName = "content.bin"
  val idxName = "content.idx"

  //gzip of the utf-8 bytes of the text, a complete member
  def compress(text: String): Array[Byte] = {
    val buffer = new ByteArrayOutputStream()
    val gzip = new GZIPOutputStream(buffer)
    try {
      gzip.write(text.getBytes(StandardCharsets.UTF_8))
    } finally {
      gzip.close()
    }
    buffer.toByteArray
  }

  //text of one member
  def decompress(bytes: Array[Byte]): String = {
    val gzip = new GZIPInputStream(new ByteArrayInputStream(bytes))
    val buffer = new ByteArrayOutputStream()
    try {
      val chunk = new Array[Byte](8192)
      var n = gzip.read(chunk)
      while (n != -1) {
        buffer.write(chunk, 0, n)
        n = gzip.read(chunk)
      }
    } finally {
      gzip.close()
    }
    new String(buffer.toByteArray, StandardCharsets.UTF_8)
  }

  //one content.idx line
  def indexLine(docId: Long, offset: Long, length: Int): String = {
    docId + "\t" + offset + "\t" + length
  }

  //parses one content.idx line, none when it is malformed
  def parseIndexLine(line: String): Option[(Long, (Long, Int))] = {
    val cols = line.split("\t", -1)
    if (cols.length < 3) {
      None
    } else {
      try {
        Some((cols(0).toLong, (cols(1).toLong, cols(2).toInt)))
      } catch {
        case _: NumberFormatException => None
      }
    }
  }
}
