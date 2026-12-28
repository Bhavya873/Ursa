package ca.uwaterloo.ursa.index

import java.nio.file.Files

import org.apache.spark.SparkConf
import org.apache.spark.sql.SparkSession
import org.scalatest.funsuite.AnyFunSuite

import ca.uwaterloo.ursa.common.Bm25
import ca.uwaterloo.ursa.common.ContentCodec
import ca.uwaterloo.ursa.common.PostingsCodec
import ca.uwaterloo.ursa.common.Tokenizer

class BuildIndexSpec extends AnyFunSuite {

  private val toyFiles = ToyCorpus.files(50, 7L)
  private val workDir = Files.createTempDirectory("ursa-index-test").toFile.getAbsolutePath
  private val a3Dir = workDir + "/a3"
  private val streamingDir = workDir + "/streaming"

  //writes the toy corpus once and builds the index with both strategies
  private lazy val built: Unit = {
    val spark = SparkSession.builder().config(new SparkConf().setAppName("toy").setMaster("local[2]")).getOrCreate()
    spark.sparkContext.setLogLevel("warn")
    ToyCorpus.writeParquet(spark, workDir, toyFiles)
    spark.stop()
    BuildIndex.main(Array("--input", workDir, "--output", a3Dir, "--partitions", "3", "--strategy", "a3"))
    BuildIndex.main(Array("--input", workDir, "--output", streamingDir, "--partitions", "3", "--strategy", "streaming"))
  }

  //the naive index: files sorted by (repo, path), dense ids, plain maps
  private val sortedFiles = toyFiles.sortBy(file => (file.repo, file.path))
  private val naiveTermCounts: Seq[Map[String, Int]] = sortedFiles.map(file => BuildIndex.getTermCounts(file.path, file.content))
  private val naiveTokenLens: Seq[Int] = sortedFiles.map(file => Tokenizer.tokenize(file.content).size)

  private def naivePostings: Map[String, Seq[(Long, Int)]] = {
    val pairs = naiveTermCounts.zipWithIndex.flatMap { case (counts, docId) =>
      counts.toSeq.map { case (term, tf) => (term, (docId.toLong, tf)) }
    }
    pairs.groupBy(_._1).map { case (term, list) => (term, list.map(_._2).sortBy(_._1)) }
  }

  test("both strategies match the naive index") {
    built
    val expected = naivePostings
    for (dir <- Seq(a3Dir, streamingDir)) {
      val actual = IndexReader.readPostings(dir).toSeq
      assert(actual.size == actual.map(_._1).distinct.size, "a term was written twice in " + dir)
      assert(actual.toMap == expected)
    }
  }

  test("both strategies write byte identical postings and the same side files") {
    built
    val a3Bytes = IndexReader.readPostingBytes(a3Dir).map { case (t, b) => (t, b.toSeq) }.toMap
    val streamingBytes = IndexReader.readPostingBytes(streamingDir).map { case (t, b) => (t, b.toSeq) }.toMap
    assert(a3Bytes == streamingBytes)
    assert(a3Bytes.nonEmpty)
    for (name <- Seq("docs.tsv", "content.bin", "content.idx", "imports.tsv")) {
      val left = Files.readAllBytes(java.nio.file.Paths.get(a3Dir, name)).toSeq
      val right = Files.readAllBytes(java.nio.file.Paths.get(streamingDir, name)).toSeq
      assert(left == right)
    }
  }

  test("docs and stats follow the contract") {
    built
    val docs = IndexReader.readDocs(streamingDir)
    assert(docs.map(_.docId) == (0L until 50L))
    assert(docs.map(doc => (doc.repo, doc.path)) == sortedFiles.map(file => (file.repo, file.path)))
    assert(docs.map(_.tokenLen) == naiveTokenLens)
    val stats = IndexReader.readStats(streamingDir)
    assert(stats.numDocs == 50L)
    assert(stats.totalTokens == naiveTokenLens.sum.toLong)
    assert(math.abs(stats.avgDocLen - naiveTokenLens.sum.toDouble / 50) < 1e-9)
    assert(stats.numTerms == naivePostings.size.toLong)
    assert(stats.generation == 1)
    //content.idx points at one gzip member per document in content.bin
    val bin = Files.readAllBytes(java.nio.file.Paths.get(streamingDir, "content.bin"))
    val idx = new String(Files.readAllBytes(java.nio.file.Paths.get(streamingDir, "content.idx")), "UTF-8").split("\n").toSeq
      .flatMap(line => ContentCodec.parseIndexLine(line))
    assert(idx.map(_._1) == (0L until 50L))
    idx.foreach { case (docId, (offset, length)) =>
      assert(ContentCodec.decompress(bin.slice(offset.toInt, offset.toInt + length)) == sortedFiles(docId.toInt).content)
    }
  }

  test("imports.tsv holds the package and import lines under each docId") {
    val dir = workDir + "/imports"
    val spark = SparkSession.builder().config(new SparkConf().setAppName("imports").setMaster("local[2]")).getOrCreate()
    spark.sparkContext.setLogLevel("warn")
    ToyCorpus.writeParquet(spark, dir, Seq(
      toyFiles.head.copy(repo = "a/a", path = "A.java", content = "package p;\nimport x.y.Token;\nimport x.z.*;\nclass A {}\n"),
      toyFiles.head.copy(repo = "b/b", path = "B.java", content = "class B {}\n")))
    spark.stop()
    BuildIndex.main(Array("--input", dir, "--output", dir + "/index", "--partitions", "2"))
    val text = new String(Files.readAllBytes(java.nio.file.Paths.get(dir, "index", "imports.tsv")), "UTF-8")
    assert(text == "0\tpackage\tp\t\t1\t1\n0\texact\tx.y.Token\tToken\t2\t2\n0\twildcard\tx.z\t\t3\t3\n")
  }

  private val queries: Seq[String] = Seq(
    "http", "http response", "user name", "get request", "stream buffer reader", "config server client",
    "cache", "queue node", "tree map", "parse token key", "spark kafka", "file path writer",
    "error result", "option future", "list index value", "s:" + naiveClassName, "p:src", "build",
    "zzzmissing", "http zzzmissing")

  private def naiveClassName: String = {
    sortedFiles.head.content.split("\\s+")(1).toLowerCase
  }

  //scores every document by brute force with the same bm25 functions
  private def naiveSearch(query: String, conjunctive: Boolean): Seq[(Long, Double)] = {
    val terms = LocalSearch.queryTerms(query)
    val postings = naivePostings
    val n = 50L
    val avg = naiveTokenLens.sum.toDouble / n
    val scored = (0 until 50).flatMap(docId => {
      val perTerm = terms.flatMap(term => {
        val tf = naiveTermCounts(docId).getOrElse(term, 0)
        if (tf > 0) Some(Bm25.score(tf, naiveTokenLens(docId), avg, Bm25.idf(n, postings(term).size))) else None
      })
      val keep = if (conjunctive) perTerm.size == terms.size && terms.nonEmpty else perTerm.nonEmpty
      if (keep) Some((docId.toLong, perTerm.sum)) else None
    })
    scored.sortBy { case (docId, score) => (-score, docId) }.take(10)
  }

  test("LocalSearch top 10 equals an exhaustive scorer for 20 queries") {
    built
    val index = LocalSearch.load(streamingDir)
    assert(queries.size == 20)
    var nonEmpty = 0
    for (query <- queries; conjunctive <- Seq(true, false)) {
      val expected = naiveSearch(query, conjunctive)
      val actual = LocalSearch.search(index, query, conjunctive)
      assert(actual.map(_.docId) == expected.map(_._1), "docIds differ for " + query + " conjunctive=" + conjunctive)
      actual.zip(expected).foreach { case (hit, (_, score)) => assert(math.abs(hit.score - score) < 1e-9) }
      if (actual.nonEmpty) nonEmpty += 1
    }
    assert(nonEmpty > 20)
  }

  test("compression study orders the formats") {
    built
    val result = CompressionStudy.study(IndexReader.readPostings(streamingDir))
    assert(result.numTerms == naivePostings.size.toLong)
    assert(result.numPostings == naivePostings.values.map(_.size).sum.toLong)
    assert(result.gapVariableBytes <= result.gapFixedBytes)
    assert(result.gapFixedBytes <= result.rawLongsBytes)
    assert(result.gapVariableBytes == IndexReader.readPostingBytes(streamingDir).map(_._2.length.toLong).sum)
    assert(CompressionStudy.toJson("toy", result).contains("\"input\":\"toy\""))
  }

  test("postings codec decodes what the index stores") {
    built
    val (term, bytes) = IndexReader.readPostingBytes(a3Dir).next()
    assert(PostingsCodec.encode(PostingsCodec.decode(bytes)).toSeq == bytes.toSeq)
    assert(term.nonEmpty)
  }
}
