package ca.uwaterloo.ursa.index

import java.io.BufferedOutputStream
import java.io.OutputStream
import java.io.PrintWriter
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

import scala.collection.mutable.ArrayBuffer

import org.apache.hadoop.fs._
import org.apache.hadoop.io.BytesWritable
import org.apache.hadoop.io.Text
import org.apache.log4j._
import org.apache.spark._
import org.apache.spark.rdd.RDD
import org.apache.spark.scheduler.SparkListener
import org.apache.spark.scheduler.SparkListenerTaskEnd
import org.apache.spark.sql.SparkSession
import org.apache.spark.storage.StorageLevel
import org.apache.spark.util.AccumulatorV2
import org.rogach.scallop._

import ca.uwaterloo.ursa.common.ContentCodec
import ca.uwaterloo.ursa.common.ImportCodec
import ca.uwaterloo.ursa.common.PostingsCodec
import ca.uwaterloo.ursa.common.Tokenizer
import ca.uwaterloo.ursa.graph.ImportParser

//one analyzed file: its dense id, metadata, content and the term frequencies
//tokenLen counts the tokens of the content only, not the p: and s: tokens
case class AnalyzedDoc(docId: Long, repo: String, path: String, lang: String, tokenLen: Int,
                       content: String, termCounts: Map[String, Int])

//keeps the largest value any task reported
class MaxAccumulator extends AccumulatorV2[Long, Long] {
  private var max = 0L
  override def isZero: Boolean = max == 0L
  override def copy(): MaxAccumulator = {
    val copied = new MaxAccumulator()
    copied.max = max
    copied
  }
  override def reset(): Unit = { max = 0L }
  override def add(v: Long): Unit = { if (v > max) max = v }
  override def merge(other: AccumulatorV2[Long, Long]): Unit = { add(other.value) }
  override def value: Long = max
}

//sends (term, docId) keys to the partition of their term, so one term is never split
class TermPartitioner(val termRanges: RangePartitioner[String, Int]) extends Partitioner {
  override def numPartitions: Int = termRanges.numPartitions
  override def getPartition(key: Any): Int = {
    val (term, _) = key.asInstanceOf[(String, Long)]
    termRanges.getPartition(term)
  }
  override def equals(other: Any): Boolean = other match {
    case that: TermPartitioner => that.termRanges == termRanges
    case _ => false
  }
  override def hashCode(): Int = termRanges.hashCode()
}

object BuildIndex {
  val log = Logger.getLogger(getClass().getName())

  class Conf(args: Seq[String]) extends ScallopConf(args) {
    mainOptions = Seq(input, output, strategy)
    val input = opt[String](descr = "input directory holding corpus.parquet", required = true)
    val output = opt[String](descr = "output index directory", required = true)
    val partitions = opt[Int](descr = "number of partitions", required = false, default = Some(4))
    val strategy = opt[String](descr = "a3 or streaming", required = false, default = Some("streaming"),
      validate = value => value == "a3" || value == "streaming")
    val numExecutors = opt[Int](descr = "number of executors", required = false)
    val executorCores = opt[Int](descr = "number of executor cores", required = false)
    val executorMemory = opt[String](descr = "executor memory", required = false)
    verify()
  }

  private val classPattern = "(class|interface|trait|object|enum)\\s+(\\w+)".r

  //gets the frequency of every term of one file
  //content tokens, p: tokens from the path, s: tokens from declared class names
  def getTermCounts(path: String, content: String): Map[String, Int] = {
    val contentTokens = Tokenizer.tokenize(content)
    val pathTokens = Tokenizer.tokenize(path).map(token => "p:" + token)
    val classTokens = classPattern.findAllMatchIn(content).map(found => "s:" + found.group(2).toLowerCase(Locale.ROOT))
    val terms = contentTokens.iterator ++ pathTokens.iterator ++ classTokens
    val counts = scala.collection.mutable.Map[String, Int]()
    for (term <- terms) {
      if (counts.contains(term)) {
        counts(term) += 1
      } else {
        counts(term) = 1
      }
    }
    counts.toMap
  }

  //analyzes one file
  def analyze(docId: Long, repo: String, path: String, lang: String, content: String): AnalyzedDoc = {
    val tokenLen = Tokenizer.tokenize(content).size
    AnalyzedDoc(docId, repo, path, lang, tokenLen, content, getTermCounts(path, content))
  }

  //adapted from course A3 BuildInvertedIndexCompressed.postCompression
  def postCompression(sortedPostings: Seq[(Long, Int)]): BytesWritable = {
    new BytesWritable(PostingsCodec.encode(sortedPostings))
  }

  //reads the corpus, gives dense ids to files sorted by (repo, path)
  def loadDocs(spark: SparkSession, input: String, partitions: Int): RDD[AnalyzedDoc] = {
    val frame = spark.read.parquet(new Path(input, "corpus.parquet").toString)
    val files = frame.select("repo", "path", "lang", "content").rdd.map(row =>
      ((row.getString(0), row.getString(1)), (row.getString(2), row.getString(3))))
    val sortedFiles = files.sortByKey(numPartitions = partitions)
    sortedFiles.zipWithIndex.map {
      case (((repo, path), (lang, content)), docId) => analyze(docId, repo, path, lang, content)
    }
  }

  //adapted from course A3 BuildInvertedIndexCompressed.buildPartitionIndex
  //keeps the whole partition in memory with toList and groupBy, kept to compare against streaming
  def buildPartitionIndex(partitionedDocs: Iterator[(Long, Map[String, Int])],
                          held: MaxAccumulator): Iterator[(String, List[(Long, Int)])] = {
    //build a list of all the postings
    val postings = partitionedDocs.flatMap {
      case (id, termCounts) => termCounts.toList.map { case (term, tf) => (term, (id, tf)) }
    }.toList
    held.add(postings.size.toLong)

    //combines all postings by the words
    val combinedPostings = postings.groupBy { case (term, _) => term }

    //sort the id and freq for delta compression
    combinedPostings.iterator.map {
      case (term, termPostings) =>
        (term, termPostings.map { case (_, pair) => pair }.sortBy { case (id, _) => id })
    }
  }

  //a3 partitions hold different doc ranges, so the same term appears in several partitions and is merged here
  def mergePostings(left: List[(Long, Int)], right: List[(Long, Int)]): List[(Long, Int)] = {
    (left ++ right).sortBy { case (id, _) => id }
  }

  //strategy a3: range partition the docIds, build a partition index, merge the terms
  def buildA3(docs: RDD[AnalyzedDoc], partitions: Int, held: MaxAccumulator): RDD[(Text, BytesWritable)] = {
    val docTerms = docs.map(doc => (doc.docId, doc.termCounts))
    //partition by docId range so delta compression is more effective
    val rangePartitioner = new RangePartitioner(partitions, docTerms)
    val partitionedDocs = docTerms.repartitionAndSortWithinPartitions(rangePartitioner)
    val partialIndexes = partitionedDocs.mapPartitions(partition => buildPartitionIndex(partition, held))
    val merged = partialIndexes.reduceByKey(new HashPartitioner(partitions), mergePostings _)
    merged.map { case (term, postings) => (new Text(term), postCompression(postings)) }
  }

  //strategy streaming: sort by (term, docId) and write each term as its run ends
  def buildStreaming(docs: RDD[AnalyzedDoc], partitions: Int, held: MaxAccumulator): RDD[(Text, BytesWritable)] = {
    //one ((term, docId), tf) per term and file, tf is already summed inside the file
    val termDocFreqs = docs.flatMap(doc =>
      doc.termCounts.iterator.map { case (term, tf) => ((term, doc.docId), tf) })
    //partition by term range so each term lives in one partition
    val termSample = docs.flatMap(doc => doc.termCounts.keysIterator.map(term => (term, 0)))
    val termPartitioner = new TermPartitioner(new RangePartitioner(partitions, termSample))
    val sorted = termDocFreqs.repartitionAndSortWithinPartitions(termPartitioner)
    sorted.mapPartitions(partition => collectRuns(partition, held).map {
      case (term, postings) => (new Text(term), postCompression(postings))
    })
  }

  //one pass over sorted ((term, docId), tf), holds only the postings of the current term
  def collectRuns(sorted: Iterator[((String, Long), Int)],
                  held: MaxAccumulator): Iterator[(String, Seq[(Long, Int)])] = {
    val lookahead = sorted.buffered
    new Iterator[(String, Seq[(Long, Int)])] {
      override def hasNext: Boolean = lookahead.hasNext
      override def next(): (String, Seq[(Long, Int)]) = {
        val term = lookahead.head._1._1
        val postings = new ArrayBuffer[(Long, Int)]()
        while (lookahead.hasNext && lookahead.head._1._1 == term) {
          val ((_, docId), tf) = lookahead.next()
          postings += ((docId, tf))
        }
        held.add(postings.size.toLong)
        (term, postings.toSeq)
      }
    }
  }

  //writes docs.tsv, content.bin, content.idx and imports.tsv in docId order, one file at a time through the driver
  //content.bin is one gzip member per document, content.idx says where each member starts and how long it is
  def writeDocFiles(docs: RDD[AnalyzedDoc], fs: FileSystem, outputDir: Path): Unit = {
    val tsvOut = new PrintWriter(new java.io.OutputStreamWriter(fs.create(new Path(outputDir, "docs.tsv")), "UTF-8"))
    val binOut = new BufferedOutputStream(fs.create(new Path(outputDir, ContentCodec.binName)))
    val idxOut = new PrintWriter(new java.io.OutputStreamWriter(fs.create(new Path(outputDir, ContentCodec.idxName)), "UTF-8"))
    val importsOut = new PrintWriter(new java.io.OutputStreamWriter(fs.create(new Path(outputDir, ImportCodec.fileName)), "UTF-8"))
    try {
      var offset = 0L
      docs.toLocalIterator.foreach(doc => {
        tsvOut.print(docLine(doc) + "\n")
        val member = ContentCodec.compress(doc.content)
        binOut.write(member)
        idxOut.print(ContentCodec.indexLine(doc.docId, offset, member.length) + "\n")
        offset += member.length
        ImportParser.importRows(doc.content).foreach(decl => importsOut.print(ImportCodec.line(doc.docId, decl) + "\n"))
      })
    } finally {
      //close all four even when one close throws
      try {
        tsvOut.close()
      } finally {
        try {
          binOut.close()
        } finally {
          try {
            idxOut.close()
          } finally {
            importsOut.close()
          }
        }
      }
    }
  }

  def docLine(doc: AnalyzedDoc): String = {
    Seq(doc.docId.toString, clean(doc.repo), clean(doc.path), clean(doc.lang), doc.tokenLen.toString).mkString("\t")
  }

  //tabs and newlines would break docs.tsv
  private def clean(field: String): String = field.replaceAll("[\t\r\n]", " ")

  def escapeJson(text: String): String = {
    val out = new StringBuilder()
    text.foreach(c => {
      if (c == '"') out.append("\\\"")
      else if (c == '\\') out.append("\\\\")
      else if (c == '\n') out.append("\\n")
      else if (c == '\r') out.append("\\r")
      else if (c == '\t') out.append("\\t")
      else if (c < ' ') out.append("\\u%04x".format(c.toInt))
      else out.append(c)
    })
    out.toString
  }

  def writeText(fs: FileSystem, path: Path, text: String): Unit = {
    val out: OutputStream = fs.create(path)
    try {
      out.write(text.getBytes("UTF-8"))
    } finally {
      out.close()
    }
  }

  def main(argv: Array[String]): Unit = {
    val args = new Conf(argv)
    log.info("Input: " + args.input())
    log.info("Output: " + args.output())
    log.info("Number of partitions: " + args.partitions())
    log.info("Strategy: " + args.strategy())

    val conf = new SparkConf().setAppName("BuildIndex")
    if (!conf.contains("spark.master")) {
      conf.setMaster("local[2]")
    }
    if (args.numExecutors.isSupplied) {
      conf.set("spark.executor.instances", args.numExecutors().toString)
    }
    if (args.executorCores.isSupplied) {
      conf.set("spark.executor.cores", args.executorCores().toString)
    }
    if (args.executorMemory.isSupplied) {
      conf.set("spark.executor.memory", args.executorMemory())
    }
    val spark = SparkSession.builder().config(conf).getOrCreate()
    val sc = spark.sparkContext
    sc.setLogLevel("warn")

    val outputDir = new Path(args.output())
    val fs = outputDir.getFileSystem(sc.hadoopConfiguration)
    fs.delete(outputDir, true)

    //measures the largest task peak execution memory and the shuffle bytes written
    val peakExecutionMemory = new AtomicLong(0L)
    val shuffleBytes = new AtomicLong(0L)
    sc.addSparkListener(new SparkListener {
      override def onTaskEnd(taskEnd: SparkListenerTaskEnd): Unit = {
        val metrics = taskEnd.taskMetrics
        if (metrics != null) {
          peakExecutionMemory.accumulateAndGet(metrics.peakExecutionMemory, (a, b) => math.max(a, b))
          shuffleBytes.addAndGet(metrics.shuffleWriteMetrics.bytesWritten)
        }
      }
    })
    val held = new MaxAccumulator()
    sc.register(held, "maxHeldPostings")

    val started = System.nanoTime()
    val docs = loadDocs(spark, args.input(), args.partitions()).persist(StorageLevel.MEMORY_AND_DISK)

    //counts the documents and the tokens of their content
    val (numDocs, totalTokens) = docs.aggregate((0L, 0L))(
      (sums, doc) => (sums._1 + 1L, sums._2 + doc.tokenLen.toLong),
      (left, right) => (left._1 + right._1, left._2 + right._2))

    writeDocFiles(docs, fs, outputDir)

    val postings = if (args.strategy() == "a3") {
      buildA3(docs, args.partitions(), held)
    } else {
      buildStreaming(docs, args.partitions(), held)
    }
    val postingsDir = new Path(outputDir, "postings").toString
    postings.saveAsSequenceFile(postingsDir)

    //counts the terms by reading back what was written
    val numTerms = sc.sequenceFile(postingsDir, classOf[Text], classOf[BytesWritable]).count()
    val buildSeconds = (System.nanoTime() - started) / 1e9
    docs.unpersist()

    val avgDocLen = if (numDocs == 0L) 0.0 else totalTokens.toDouble / numDocs.toDouble
    writeText(fs, new Path(outputDir, "stats.json"),
      "{\"numDocs\":" + numDocs + ",\"totalTokens\":" + totalTokens + ",\"avgDocLen\":" + avgDocLen +
        ",\"numTerms\":" + numTerms + ",\"generation\":1}\n")

    //maxHeldPostings is the most postings one task kept in memory: a whole partition for a3, one term for streaming
    writeText(fs, new Path(outputDir, "build-metrics.json"),
      "{\"strategy\":\"" + args.strategy() + "\",\"partitions\":" + args.partitions() +
        ",\"buildSeconds\":" + buildSeconds + ",\"maxHeldPostings\":" + held.value +
        ",\"peakExecutionMemoryBytes\":" + peakExecutionMemory.get() +
        ",\"shuffleWriteBytes\":" + shuffleBytes.get() +
        ",\"numDocs\":" + numDocs + ",\"numTerms\":" + numTerms + "}\n")
    spark.stop()
  }
}
