package ca.uwaterloo.ursa.server

import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.util.logging.Logger

import ca.uwaterloo.ursa.common.ContentCodec
import ca.uwaterloo.ursa.common.ImportCodec
import ca.uwaterloo.ursa.common.ImportDecl
import ca.uwaterloo.ursa.common.PostingsCodec
import org.apache.hadoop.conf.Configuration
import org.apache.hadoop.fs.Path
import org.apache.hadoop.io.BytesWritable
import org.apache.hadoop.io.SequenceFile
import org.apache.hadoop.io.Text

import scala.collection.mutable
import scala.collection.mutable.ArrayBuffer
import scala.io.Source

case class DocInfo(docId: Long, repo: String, path: String, lang: String, tokenLen: Int)

case class IndexStats(numDocs: Long, totalTokens: Long, avgDocLen: Double, numTerms: Long, generation: String)

case class RelatedTerm(term: String, pmi: Double)

//the whole index held in memory
//postings stay compressed and are decoded when a term is looked up
//file contents stay on disk and are read by offset when a snippet is needed
//content.bin holds one gzip member per document, content.jsonl is the older uncompressed layout
class IndexStore(val dir: File,
                 val stats: IndexStats,
                 val postings: Map[String, Array[Byte]],
                 val docs: Map[Long, DocInfo],
                 val repoRank: Map[String, Double],
                 val related: Map[String, Seq[RelatedTerm]],
                 val licenses: Map[String, String],
                 contentOffsets: Map[Long, (Long, Int)],
                 compressed: Boolean,
                 //package and import lines by docId, none when the index has no imports.tsv
                 val imports: Option[Map[Long, Seq[ImportDecl]]] = None,
                 //commit indexed per repo, empty for an index built before repos.tsv recorded it
                 commits: Map[String, String] = Map.empty) {

  def numTerms: Int = postings.size

  //distinct repos among the documents
  lazy val numRepos: Int = docs.values.map(_.repo).toSet.size

  def resultsDir: File = new File(dir, "results")

  //decoded postings of a term, empty when the term is unknown
  def lookup(term: String): Seq[(Long, Int)] = {
    postings.get(term) match {
      case Some(bytes) => PostingsCodec.decode(bytes)
      case None => Seq.empty
    }
  }

  def doc(docId: Long): Option[DocInfo] = docs.get(docId)

  //built on the first file page, (repo, path) is stable across index rebuilds while docIds need not be
  private lazy val docsByKey: Map[(String, String), DocInfo] = docs.values.map(d => ((d.repo, d.path), d)).toMap

  def findDoc(repo: String, path: String): Option[DocInfo] = docsByKey.get((repo, path))

  def rankOf(repo: String): Double = repoRank.getOrElse(repo, 0.0)

  def licenseOf(repo: String): Option[String] = licenses.get(repo)

  def commitOf(repo: String): Option[String] = commits.get(repo)

  def relatedTo(term: String): Seq[RelatedTerm] = related.getOrElse(term, Seq.empty)

  //reads the file text of one document from content.bin, or from content.jsonl in an old index dir
  def content(docId: Long): Option[String] = {
    contentOffsets.get(docId).flatMap { case (offset, length) =>
      try {
        if (compressed) readCompressed(offset, length) else readJsonLine(offset)
      } catch {
        //a truncated or corrupt file (EOFException, ZipException) loses the snippet, not the hit
        case e: java.io.IOException =>
          IndexStore.log.warning("cannot read content of doc " + docId + ": " + e)
          None
      }
    }
  }

  //reads the byte range of one gzip member and unzips it
  private def readCompressed(offset: Long, length: Int): Option[String] = {
    val reader = new RandomAccessFile(new File(dir, ContentCodec.binName), "r")
    try {
      val bytes = new Array[Byte](length)
      reader.seek(offset)
      reader.readFully(bytes)
      Some(ContentCodec.decompress(bytes))
    } finally {
      reader.close()
    }
  }

  //reads one line of content.jsonl
  private def readJsonLine(offset: Long): Option[String] = {
    val reader = new RandomAccessFile(new File(dir, "content.jsonl"), "r")
    try {
      reader.seek(offset)
      val line = reader.readLine()
      if (line == null) {
        None
      } else {
        //readLine maps bytes to chars one to one, so decode the bytes again as utf-8
        val text = new String(line.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8)
        Json.parse(text) match {
          case m: Map[_, _] => m.asInstanceOf[Map[String, Any]].get("content").map(_.toString)
          case _ => None
        }
      }
    } finally {
      reader.close()
    }
  }
}

object IndexStore {

  val log: Logger = Logger.getLogger(getClass.getName)

  def load(dir: File): IndexStore = {
    if (!dir.isDirectory) {
      throw new IllegalArgumentException("index directory not found: " + dir)
    }
    val stats = readStats(new File(dir, "stats.json"))
    val postings = readPostings(new File(dir, "postings"))
    val docs = readDocs(new File(dir, "docs.tsv"))
    val repoRank = readPairs(new File(dir, "repo_rank.tsv")).map { case (k, v) => (k, parseDouble(v)) }
    val licenses = readPairs(new File(dir, "repos.tsv"))
    val commits = readCommits(new File(dir, "repos.tsv"))
    val related = readRelated(new File(dir, "related-terms.jsonl"))
    //content.bin wins when it exists, otherwise fall back to content.jsonl
    val compressed = new File(dir, ContentCodec.binName).isFile
    val offsets = if (compressed) readContentIndex(new File(dir, ContentCodec.idxName)) else readContentOffsets(new File(dir, "content.jsonl"))
    log.info("loaded index " + dir + ": " + postings.size + " terms, " + docs.size + " docs, " +
      repoRank.size + " ranked repos, " + related.size + " related-term entries")
    val imports = readImports(new File(dir, ImportCodec.fileName))
    new IndexStore(dir, stats, postings, docs, repoRank, related, licenses, offsets, compressed, imports, commits)
  }

  private def parseDouble(text: String): Double = {
    try {
      text.trim.toDouble
    } catch {
      case _: NumberFormatException => 0.0
    }
  }

  private def readStats(file: File): IndexStats = {
    if (!file.isFile) {
      throw new IllegalArgumentException("missing stats.json in " + file.getParent)
    }
    val source = Source.fromFile(file, "UTF-8")
    val text = try source.mkString finally source.close()
    val map = Json.parse(text) match {
      case fields: Map[_, _] => fields.asInstanceOf[Map[String, Any]]
      case _ => throw new IllegalArgumentException(file + " must hold a JSON object")
    }
    def num(key: String): Double = map.get(key) match {
      case Some(d: Double) => d
      case Some(s: String) => parseDouble(s)
      case _ => 0.0
    }
    IndexStats(num("numDocs").toLong, num("totalTokens").toLong, num("avgDocLen"), num("numTerms").toLong,
      map.get("generation").map(_.toString).getOrElse(""))
  }

  //reads every part file of the postings SequenceFile directory
  private def readPostings(dir: File): Map[String, Array[Byte]] = {
    val parts = Option(dir.listFiles()).getOrElse(Array.empty[File])
      .filter(f => f.isFile && f.getName.startsWith("part-")).sortBy(_.getName)
    if (parts.isEmpty) {
      throw new IllegalArgumentException("no postings/part-* files in " + dir)
    }
    val conf = new Configuration(false)
    conf.set("fs.defaultFS", "file:///")
    conf.set("fs.file.impl", "org.apache.hadoop.fs.LocalFileSystem")
    val map = new mutable.HashMap[String, Array[Byte]]()
    parts.foreach(part => {
      val reader = new SequenceFile.Reader(conf, SequenceFile.Reader.file(new Path(part.toURI)))
      try {
        val key = new Text()
        val value = new BytesWritable()
        while (reader.next(key, value)) {
          //BytesWritable buffers are padded, so copy only the used bytes
          map(key.toString) = java.util.Arrays.copyOf(value.getBytes, value.getLength)
        }
      } finally {
        reader.close()
      }
    })
    map.toMap
  }

  private def readLines(file: File): Seq[String] = {
    if (!file.isFile) {
      Seq.empty
    } else {
      val source = Source.fromFile(file, "UTF-8")
      try source.getLines().filter(_.nonEmpty).toVector finally source.close()
    }
  }

  //third column of repos.tsv, only a full commit id is kept since it goes into a link
  private def readCommits(file: File): Map[String, String] = {
    readLines(file).map(_.split("\t", -1)).collect {
      case cols if cols.length >= 3 && cols(2).matches("[0-9a-f]{40}") => (cols(0), cols(2))
    }.toMap
  }

  private def readDocs(file: File): Map[Long, DocInfo] = {
    val map = new mutable.HashMap[Long, DocInfo]()
    readLines(file).foreach(line => {
      val cols = line.split("\t", -1)
      if (cols.length >= 5) {
        try {
          val docId = cols(0).toLong
          map(docId) = DocInfo(docId, cols(1), cols(2), cols(3), cols(4).toInt)
        } catch {
          case _: NumberFormatException => log.warning("skipping bad docs.tsv line")
        }
      }
    })
    map.toMap
  }

  //two column tab files such as repo_rank.tsv and repos.tsv, a missing file gives an empty map
  private def readPairs(file: File): Map[String, String] = {
    readLines(file).flatMap(line => {
      val cols = line.split("\t", -1)
      if (cols.length >= 2) Some((cols(0), cols(1))) else None
    }).toMap
  }

  private def readImports(file: File): Option[Map[Long, Seq[ImportDecl]]] = {
    if (!file.isFile) {
      None
    } else {
      val rows = readLines(file).flatMap(line => ImportCodec.parseLine(line))
      Some(rows.groupBy(_._1).map { case (docId, list) => (docId, list.map(_._2)) })
    }
  }

  private def readRelated(file: File): Map[String, Seq[RelatedTerm]] = {
    val map = new mutable.HashMap[String, Seq[RelatedTerm]]()
    readLines(file).foreach(line => {
      try {
        val entry = Json.parse(line).asInstanceOf[Map[String, Any]]
        val term = entry("term").toString
        val related = entry.getOrElse("related", Seq.empty).asInstanceOf[Seq[Any]].map(item => {
          val m = item.asInstanceOf[Map[String, Any]]
          RelatedTerm(m("term").toString, m.get("pmi").map(_.asInstanceOf[Double]).getOrElse(0.0))
        })
        map(term) = related
      } catch {
        case _: Exception => log.warning("skipping bad related-terms line")
      }
    })
    map.toMap
  }

  //docId to (offset, length) of its gzip member, from content.idx
  private def readContentIndex(file: File): Map[Long, (Long, Int)] = {
    if (!file.isFile) {
      log.warning("content.bin has no content.idx next to it, snippets are off")
    }
    readLines(file).flatMap(line => ContentCodec.parseIndexLine(line)).toMap
  }

  //finds the byte offset of each line of content.jsonl and the docId it holds, the length is not needed
  private def readContentOffsets(file: File): Map[Long, (Long, Int)] = {
    val map = new mutable.HashMap[Long, (Long, Int)]()
    if (file.isFile) {
      val in = new BufferedInputStream(new FileInputStream(file), 1 << 16)
      try {
        var offset = 0L
        var lineStart = 0L
        val head = new ArrayBuffer[Byte]()
        var b = in.read()
        while (b != -1) {
          if (b == '\n') {
            addOffset(map, head, lineStart)
            head.clear()
            lineStart = offset + 1
          } else if (head.length < 48) {
            head += b.toByte
          }
          offset += 1
          b = in.read()
        }
        addOffset(map, head, lineStart)
      } finally {
        in.close()
      }
    }
    map.toMap
  }

  private val docIdPrefix = """\{\s*"docId"\s*:\s*(\d+)""".r

  private def addOffset(map: mutable.HashMap[Long, (Long, Int)], head: ArrayBuffer[Byte], lineStart: Long): Unit = {
    if (head.nonEmpty) {
      val prefix = new String(head.toArray, StandardCharsets.UTF_8)
      docIdPrefix.findPrefixMatchOf(prefix).foreach(m => map(m.group(1).toLong) = (lineStart, 0))
    }
  }
}
