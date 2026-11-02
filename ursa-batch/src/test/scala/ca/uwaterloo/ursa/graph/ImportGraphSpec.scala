package ca.uwaterloo.ursa.graph

import java.nio.file.Files

import org.apache.spark.sql.SparkSession
import org.scalatest.funsuite.AnyFunSuite

class ImportGraphSpec extends AnyFunSuite {
  // fixture corpus (repo, path, sha, lang, sizeBytes, content) in the Parquet input contract
  private val corpus = Seq(
    ("r1", "src/main/java/p/A.java", "s1", "java", 10L,
      "package p;\nimport p.B;\nimport q.C;\nimport java.util.List;\nimport java.util.*;\nclass A {}"),
    ("r1", "src/main/java/p/B.java", "s2", "java", 10L,
      "package p;\nimport static q.C.helper;\nclass B {}"),
    ("r2", "src/main/scala/q/C.scala", "s3", "scala", 10L,
      "package q\nimport p.{B, A}\nimport q._\nobject C"),
    ("r2", "src/main/scala/q/D.scala", "s4", "scala", 10L,
      "package q\nobject D")
  )

  test("registry and edges on a 4-file Parquet fixture") {
    val spark = SparkSession.builder().master("local[2]").appName("ig-test").getOrCreate()
    spark.sparkContext.setLogLevel("warn")
    try {
      val dir = Files.createTempDirectory("ursa-corpus")
      import spark.implicits._
      corpus.toDF("repo", "path", "sha", "lang", "sizeBytes", "content")
        .write.parquet(dir.resolve("corpus.parquet").toString)

      val files = spark.read.parquet(dir.resolve("corpus.parquet").toString).select("repo", "path", "content").rdd
        .map(r => (r.getString(0), r.getString(1), r.getString(2)))
      val g = ImportGraph.build(spark.sparkContext, files)

      // ids from sorted (repo, path)
      assert(g.ids.collect().toMap == Map(
        0 -> ("r1", "src/main/java/p/A.java"), 1 -> ("r1", "src/main/java/p/B.java"),
        2 -> ("r2", "src/main/scala/q/C.scala"), 3 -> ("r2", "src/main/scala/q/D.scala")))
      // A->B, A->C, B->C (static), C->B, C->A
      assert(g.edges.collect().toSet == Set((0, 1), (0, 2), (1, 2), (2, 1), (2, 0)))
      val adj = g.adjacency.collect().map { case (k, v) => k -> v.toSeq }.toMap
      assert(adj == Map(0 -> Seq(1, 2), 1 -> Seq(2), 2 -> Seq(0, 1), 3 -> Seq()))
      // repo edges: r1->r2: A->C, B->C = 2 ; r2->r1: C->B, C->A = 2
      assert(g.repoEdges.collect().toMap == Map(("r1", "r2") -> 2L, ("r2", "r1") -> 2L))

      val s = g.stats
      assert(s.files == 4)
      assert(s.resolved == 5)
      assert(s.unresolvedWildcard == 2) // java.util.* and q._
      assert(s.unresolvedExternal == 1) // java.util.List
      assert(s.importStatements == 8)
      assert(s.fileEdges == 5)
      assert(math.abs(s.coverage - 5.0 / 8) < 1e-12)
    } finally spark.stop()
  }
}
