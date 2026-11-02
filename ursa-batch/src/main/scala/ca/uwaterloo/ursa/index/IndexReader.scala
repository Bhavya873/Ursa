package ca.uwaterloo.ursa.index

import scala.collection.mutable.ArrayBuffer
import scala.io.Source

import org.apache.hadoop.conf.Configuration
import org.apache.hadoop.fs.Path
import org.apache.hadoop.io.BytesWritable
import org.apache.hadoop.io.SequenceFile
import org.apache.hadoop.io.Text

import ca.uwaterloo.ursa.common.PostingsCodec

//one line of docs.tsv
case class DocRecord(docId: Long, repo: String, path: String, lang: String, tokenLen: Int)

//the contents of stats.json
case class IndexStats(numDocs: Long, totalTokens: Long, avgDocLen: Double, numTerms: Long, generation: Int)

//reads an index directory written by BuildIndex
//works on any hadoop path (local or hdfs), no spark needed
object IndexReader {

  //all part files of the postings sequence file, in name order
  def postingsFiles(indexDir: String, hadoopConf: Configuration = new Configuration()): Seq[Path] = {
    val postingsDir = new Path(indexDir, "postings")
    val fs = postingsDir.getFileSystem(hadoopConf)
    val statuses = fs.listStatus(postingsDir)
    statuses.map(status => status.getPath).filter(path => path.getName.startsWith("part-")).sortBy(path => path.getName).toSeq
  }

  //every (term, encoded postings) pair, one part file at a time
  def readPostingBytes(indexDir: String, hadoopConf: Configuration = new Configuration()): Iterator[(String, Array[Byte])] = {
    postingsFiles(indexDir, hadoopConf).iterator.flatMap(path => new SequenceFileIterator(path, hadoopConf))
  }

  //every (term, decoded postings) pair
  def readPostings(indexDir: String, hadoopConf: Configuration = new Configuration()): Iterator[(String, Seq[(Long, Int)])] = {
    readPostingBytes(indexDir, hadoopConf).map { case (term, bytes) => (term, PostingsCodec.decode(bytes)) }
  }

  //docs.tsv lines: docId, repo, path, lang, tokenLen
  def readDocs(indexDir: String, hadoopConf: Configuration = new Configuration()): Seq[DocRecord] = {
    val docsPath = new Path(indexDir, "docs.tsv")
    val fs = docsPath.getFileSystem(hadoopConf)
    val in = fs.open(docsPath)
    val source = Source.fromInputStream(in, "UTF-8")
    try {
      val docs = new ArrayBuffer[DocRecord]()
      source.getLines().filter(line => line.nonEmpty).foreach(line => {
        val fields = line.split("\t", -1)
        docs += DocRecord(fields(0).toLong, fields(1), fields(2), fields(3), fields(4).toInt)
      })
      docs.toSeq
    } finally {
      source.close()
    }
  }

  def readStats(indexDir: String, hadoopConf: Configuration = new Configuration()): IndexStats = {
    val statsPath = new Path(indexDir, "stats.json")
    val fs = statsPath.getFileSystem(hadoopConf)
    val in = fs.open(statsPath)
    val source = Source.fromInputStream(in, "UTF-8")
    val text = try source.mkString finally source.close()
    IndexStats(
      numberField(text, "numDocs").toLong,
      numberField(text, "totalTokens").toLong,
      numberField(text, "avgDocLen").toDouble,
      numberField(text, "numTerms").toLong,
      numberField(text, "generation").toInt)
  }

  //finds the number after "name": in a flat json object
  private def numberField(json: String, name: String): String = {
    val pattern = ("\"" + name + "\"\\s*:\\s*(-?[0-9.eE+-]+)").r
    pattern.findFirstMatchIn(json) match {
      case Some(found) => found.group(1)
      case None => throw new IllegalArgumentException("stats.json has no field " + name)
    }
  }

  //reads one sequence file lazily and closes it at the end
  private class SequenceFileIterator(path: Path, hadoopConf: Configuration) extends Iterator[(String, Array[Byte])] {
    private val reader = new SequenceFile.Reader(hadoopConf, SequenceFile.Reader.file(path))
    private val key = new Text()
    private val value = new BytesWritable()
    private var ready = false
    private var more = false

    override def hasNext: Boolean = {
      if (!ready) {
        more = reader.next(key, value)
        ready = true
        if (!more) {
          reader.close()
        }
      }
      more
    }

    override def next(): (String, Array[Byte]) = {
      if (!hasNext) {
        throw new NoSuchElementException("no more records in " + path)
      }
      ready = false
      //copies exactly the valid bytes of the reused writable
      (key.toString, java.util.Arrays.copyOf(value.getBytes, value.getLength))
    }
  }
}
