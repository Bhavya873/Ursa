package ca.uwaterloo.ursa.server

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.PrintWriter
import java.util.logging.Logger

import ca.uwaterloo.ursa.common.ContentCodec

//turns the content.jsonl of an index dir into content.bin and content.idx, the original file stays
//run: java -cp ursa-server/target/ursa-server-1.0.jar ca.uwaterloo.ursa.server.CompressContent --index <dir>
object CompressContent {

  val log: Logger = Logger.getLogger(getClass.getName)

  //the docId is read from the line prefix because json numbers are doubles and lose large ids
  private val docIdPrefix = """\{\s*"docId"\s*:\s*(\d+)""".r

  //gets the index dir from --index <dir>
  def parseIndexDir(args: Array[String]): Option[String] = {
    val at = args.indexOf("--index")
    if (at >= 0 && at + 1 < args.length) Some(args(at + 1)) else None
  }

  //docId and text of one content.jsonl line
  def parseLine(line: String): Option[(Long, String)] = {
    docIdPrefix.findPrefixMatchOf(line).flatMap { m =>
      Json.parse(line) match {
        case entry: Map[_, _] => entry.asInstanceOf[Map[String, Any]].get("content").map(text => (m.group(1).toLong, text.toString))
        case _ => None
      }
    }
  }

  //writes content.bin and content.idx next to content.jsonl, gives the number of documents
  def compress(dir: File): Long = {
    val source = new File(dir, "content.jsonl")
    if (!source.isFile) {
      throw new IllegalArgumentException("no content.jsonl in " + dir)
    }
    val reader = new BufferedReader(new InputStreamReader(new BufferedInputStream(new FileInputStream(source), 1 << 16), "UTF-8"))
    val binOut = new BufferedOutputStream(new FileOutputStream(new File(dir, ContentCodec.binName)))
    val idxOut = new PrintWriter(new java.io.OutputStreamWriter(new FileOutputStream(new File(dir, ContentCodec.idxName)), "UTF-8"))
    var offset = 0L
    var docs = 0L
    try {
      var line = reader.readLine()
      while (line != null) {
        parseLine(line).foreach { case (docId, text) =>
          val member = ContentCodec.compress(text)
          binOut.write(member)
          idxOut.print(ContentCodec.indexLine(docId, offset, member.length) + "\n")
          offset += member.length
          docs += 1
        }
        line = reader.readLine()
      }
    } finally {
      reader.close()
      binOut.close()
      idxOut.close()
    }
    docs
  }

  def main(args: Array[String]): Unit = {
    val indexDir = parseIndexDir(args).getOrElse {
      System.err.println("usage: CompressContent --index <index dir>")
      sys.exit(2)
    }
    log.info("Index: " + indexDir)
    val docs = compress(new File(indexDir))
    log.info("Compressed " + docs + " documents into " + ContentCodec.binName + " and " + ContentCodec.idxName)
  }
}
