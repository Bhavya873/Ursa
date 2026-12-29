package ca.uwaterloo.ursa.server

import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files

import ca.uwaterloo.ursa.common.ContentCodec
import ca.uwaterloo.ursa.common.DocKey
import ca.uwaterloo.ursa.common.ImportCodec
import ca.uwaterloo.ursa.common.ImportDecl
import ca.uwaterloo.ursa.common.PostingsCodec
import ca.uwaterloo.ursa.common.Tokenizer
import org.apache.hadoop.conf.Configuration
import org.apache.hadoop.fs.Path
import org.apache.hadoop.io.BytesWritable
import org.apache.hadoop.io.SequenceFile
import org.apache.hadoop.io.Text

case class FixtureDoc(repo: String, path: String, lang: String, content: String) {
  def docId: Long = DocKey.of(repo, path)
}

//writes a tiny index in the batch job output layout, for tests and manual runs
object FixtureIndex {

  val docs: Seq[FixtureDoc] = Seq(
    FixtureDoc("apache/commons", "src/Http.java", "java",
      "package a;\nclass HttpClient {\n  Response getHttpResponse(Request r) {\n    return send(r);\n  }\n}\n"),
    FixtureDoc("apache/commons", "src/Util.java", "java",
      "class Util {\n  static int max(int a, int b) { return a > b ? a : b; }\n  // http helper\n}\n"),
    FixtureDoc("scala/lib", "src/List.scala", "scala",
      "object ListOps {\n  def map(xs: List[Int]): List[Int] = xs\n  def httpGet(url: String) = url\n}\n"),
    FixtureDoc("mit/tools", "tools/Parser.java", "java",
      "class Parser {\n  Token parseToken(String s) { return new Token(s); }\n  Token token;\n}\n"),
    FixtureDoc("mit/tools", "tools/Lexer.scala", "scala",
      "class Lexer { def nextToken(): Token = new Token(\"x\") }\n")
  )

  val repoRank: Map[String, Double] = Map("apache/commons" -> 0.9, "scala/lib" -> 0.2, "mit/tools" -> 0.5)
  val licenses: Map[String, String] = Map("apache/commons" -> "Apache-2.0", "scala/lib" -> "Apache-2.0", "mit/tools" -> "MIT")
  //made-up commit ids, written only when a test asks for the third column of repos.tsv
  val commits: Map[String, String] = Map("apache/commons" -> "a" * 40, "scala/lib" -> "b" * 40, "mit/tools" -> "c" * 40)

  //compressContent false writes the older content.jsonl layout, true writes content.bin and content.idx
  //imports None writes no imports.tsv, like an index built before import data
  def create(dir: File, withOptional: Boolean = true, compressContent: Boolean = true,
             docs: Seq[FixtureDoc] = docs, imports: Option[Seq[(FixtureDoc, ImportDecl)]] = None,
             commits: Map[String, String] = Map.empty): File = {
    dir.mkdirs()
    imports.foreach(rows => write(new File(dir, ImportCodec.fileName),
      rows.map { case (d, decl) => ImportCodec.line(d.docId, decl) + "\n" }.mkString))
    val tokenized = docs.map(d => (d, Tokenizer.tokenize(d.content)))
    //term -> postings sorted by docId
    val byTerm = tokenized.flatMap { case (d, tokens) =>
      tokens.groupBy(identity).map { case (term, occurrences) => (term, (d.docId, occurrences.size)) }
    }.groupBy(_._1).map { case (term, pairs) => (term, pairs.map(_._2).sortBy(_._1)) }

    writePostings(new File(dir, "postings"), byTerm)
    val docLines = tokenized.map { case (d, tokens) =>
      Seq(d.docId, d.repo, d.path, d.lang, tokens.size).mkString("\t")
    }
    write(new File(dir, "docs.tsv"), docLines.mkString("\n") + "\n")
    if (compressContent) {
      writeCompressedContent(dir, docs)
    } else {
      val contentLines = docs.map(d => "{\"docId\":" + d.docId + ",\"content\":" + Json.quote(d.content) + "}")
      write(new File(dir, "content.jsonl"), contentLines.mkString("\n") + "\n")
    }
    val total = tokenized.map(_._2.size).sum
    write(new File(dir, "stats.json"),
      "{\"numDocs\":" + docs.size + ",\"totalTokens\":" + total + ",\"avgDocLen\":" + (total.toDouble / docs.size) +
        ",\"numTerms\":" + byTerm.size + ",\"generation\":\"fixture\"}")
    if (withOptional) {
      write(new File(dir, "repo_rank.tsv"), repoRank.map { case (r, s) => r + "\t" + s }.mkString("\n") + "\n")
      write(new File(dir, "repos.tsv"), licenses.map { case (r, l) => r + "\t" + l + commits.get(r).map("\t" + _).getOrElse("") }.mkString("\n") + "\n")
      write(new File(dir, "related-terms.jsonl"),
        "{\"term\":\"http\",\"related\":[{\"term\":\"response\",\"pmi\":1.2},{\"term\":\"client\",\"pmi\":0.8}]}\n")
      new File(dir, "results").mkdirs()
      write(new File(dir, "results/compression.json"),
        "[{\"format\":\"rawLongs\",\"bytes\":1200},{\"format\":\"gapFixed\",\"bytes\":700},{\"format\":\"gapVariable\",\"bytes\":300}]")
      write(new File(dir, "results/top.csv"), "rank,name,score\n1,\"a:b.java\",0.5\n")
    }
    dir
  }

  //one gzip member per document, the same layout as the batch job
  private def writeCompressedContent(dir: File, docs: Seq[FixtureDoc]): Unit = {
    val members = docs.map(d => (d.docId, ContentCodec.compress(d.content)))
    val offsets = members.scanLeft(0L)((offset, member) => offset + member._2.length)
    Files.write(new File(dir, ContentCodec.binName).toPath, members.flatMap(_._2).toArray)
    val idxLines = members.zip(offsets).map { case ((docId, bytes), offset) => ContentCodec.indexLine(docId, offset, bytes.length) }
    write(new File(dir, ContentCodec.idxName), idxLines.mkString("\n") + "\n")
  }

  def tempDir(): File = Files.createTempDirectory("ursa-fixture").toFile

  private def write(file: File, text: String): Unit = {
    Files.write(file.toPath, text.getBytes(StandardCharsets.UTF_8))
  }

  private def writePostings(dir: File, byTerm: Map[String, Seq[(Long, Int)]]): Unit = {
    dir.mkdirs()
    val conf = new Configuration(false)
    conf.set("fs.defaultFS", "file:///")
    val writer = SequenceFile.createWriter(conf, SequenceFile.Writer.file(new Path(new File(dir, "part-00000").toURI)),
      SequenceFile.Writer.keyClass(classOf[Text]), SequenceFile.Writer.valueClass(classOf[BytesWritable]))
    try {
      byTerm.toSeq.sortBy(_._1).foreach { case (term, postings) =>
        writer.append(new Text(term), new BytesWritable(PostingsCodec.encode(postings)))
      }
    } finally {
      writer.close()
    }
  }

  //starts a server on the fixture for manual checks: FixtureIndex.main(Array(dir))
  def main(args: Array[String]): Unit = {
    val dir = create(new File(args(0)))
    System.out.println("fixture index written to " + dir)
  }
}
