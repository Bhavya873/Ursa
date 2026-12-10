package ca.uwaterloo.ursa.corpus

import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files

import org.apache.spark.{SparkConf, SparkContext}
import org.apache.spark.sql.SparkSession
import org.scalatest.funsuite.AnyFunSuite

class MergeCorpusSpec extends AnyFunSuite {

  test("stats of a batch are read back and added up") {
    val dir = Files.createTempDirectory("ursa-merge-stats").toFile
    val file = new File(dir, "stats.json")
    CorpusBuilder.writeStats(file.getPath, 10, 4, Map("duplicate" -> 1L, "binary" -> 5L), 400, 1000)
    val stats = MergeCorpus.readBatchStats(file)
    assert(stats == BatchStats(10, 4, 1000, 400, Map("binary" -> 5L, "duplicate" -> 1L)))
    val twice = MergeCorpus.addStats(stats, stats.copy(dropped = Map("generated" -> 2L)))
    assert(twice == BatchStats(20, 8, 2000, 800, Map("binary" -> 5L, "duplicate" -> 1L, "generated" -> 2L)))
  }

  test("a repo listed twice keeps the row with a sha, then the later commit") {
    val none = RepoRow("r", "MIT", 1, 1, "", "")
    val old = RepoRow("r", "MIT", 1, 1, "aaa", "2025-01-01T00:00:00+00:00")
    val recent = RepoRow("r", "MIT", 1, 1, "bbb", "2026-01-01T00:00:00+00:00")
    assert(MergeCorpus.pickRepo(none, old) == old)
    assert(MergeCorpus.pickRepo(old, none) == old)
    assert(MergeCorpus.pickRepo(old, recent) == recent)
    assert(MergeCorpus.pickRepo(recent, old) == recent)
  }

  test("no finished batch is an error and the output stays") {
    val dir = Files.createTempDirectory("ursa-merge-empty").toFile
    val output = new File(dir, "merged")
    output.mkdirs()
    Files.write(new File(output, "keep.txt").toPath, "x".getBytes)
    val sc = new SparkContext(new SparkConf().setAppName("merge-empty").setMaster("local[1]"))
    try {
      intercept[IllegalArgumentException] {
        MergeCorpus.mergeCorpus(sc, new File(dir, "nothing").getPath, output.getPath, new File(dir, "s.json").getPath)
      }
      assert(new File(output, "keep.txt").isFile)
    } finally {
      sc.stop()
    }
  }

  test("two batches that share one file keep it once and the counts add up") {
    val dir = Files.createTempDirectory("ursa-merge").toFile
    val batches = new File(dir, "batches")
    val sc = new SparkContext(new SparkConf().setAppName("merge-test").setMaster("local[2]"))
    sc.setLogLevel("warn")
    try {
      val spark = SparkSession.builder().config(sc.getConf).getOrCreate()
      import spark.implicits._
      val same = "class Same {}\n"
      val own1 = "class Own1 {}\n"
      val own2 = "object Own2\n"
      def row(repo: String, path: String, sha: String, text: String) =
        CorpusRow(repo, path, sha, CorpusBuilder.getLang(path), text.length.toLong, text)

      //batch 1: a/one has Same.java and its own file, one non source file and one duplicate were dropped
      val one = new File(batches, "1")
      Seq(row("a/one", "src/Same.java", "sha-same", same), row("a/one", "src/Own1.java", "sha-own1", own1)).toDF()
        .write.parquet(new File(one, "corpus.parquet").getPath)
      Seq(RepoRow("a/one", "MIT", 2, same.length + own1.length, "aaa111", "2026-01-01T00:00:00+00:00")).toDF()
        .write.parquet(new File(one, "repos.parquet").getPath)
      CorpusBuilder.writeStats(new File(one, "stats.json").getPath, 4, 2, Map("otherExtension" -> 1L, "duplicate" -> 1L),
        same.length + own1.length, 100)

      //batch 2: b/two holds the same file again, plus its own
      val two = new File(batches, "2")
      Seq(row("b/two", "lib/Copy.java", "sha-same", same), row("b/two", "lib/Own2.scala", "sha-own2", own2)).toDF()
        .write.parquet(new File(two, "corpus.parquet").getPath)
      Seq(RepoRow("b/two", "Apache-2.0", 2, same.length + own2.length, "bbb222", "2026-02-02T00:00:00+00:00")).toDF()
        .write.parquet(new File(two, "repos.parquet").getPath)
      CorpusBuilder.writeStats(new File(two, "stats.json").getPath, 2, 2, Map(), same.length + own2.length, 50)

      val output = new File(dir, "merged")
      val stats = new File(dir, "merged-stats.json")
      MergeCorpus.mergeCorpus(sc, batches.getPath, output.getPath, stats.getPath)

      val corpus = spark.read.parquet(new File(output, "corpus.parquet").getPath).collect()
      val kept = corpus.map(r => (r.getAs[String]("repo"), r.getAs[String]("path"))).toSet
      //the shared file stays in the smaller repo name and appears once
      assert(corpus.length == 3)
      assert(kept == Set(("a/one", "src/Same.java"), ("a/one", "src/Own1.java"), ("b/two", "lib/Own2.scala")))

      //repos keep their metadata and get the file counts of the merged corpus
      val repos = spark.read.parquet(new File(output, "repos.parquet").getPath).collect()
        .map(r => (r.getAs[String]("repo"), (r.getAs[String]("license"), r.getAs[Long]("fileCount"), r.getAs[String]("headSha")))).toMap
      assert(repos == Map("a/one" -> (("MIT", 2L, "aaa111")), "b/two" -> (("Apache-2.0", 1L, "bbb222"))))

      val json = new String(Files.readAllBytes(stats.toPath), StandardCharsets.UTF_8)
      assert(json.contains("\"batches\": 2"))
      assert(json.contains("\"filesSeen\": 6"))
      assert(json.contains("\"filesKept\": 3"))
      assert(json.contains("\"crossBatchDuplicates\": 1"))
      //one duplicate inside batch 1 plus the cross batch copy
      assert(json.contains("\"duplicate\": 2"))
      assert(json.contains("\"otherExtension\": 1"))
      assert(json.contains("\"bytesKept\": " + (same.length + own1.length + own2.length)))
    } finally {
      sc.stop()
    }
  }

  def write(root: File, rel: String, content: String): Unit = {
    val file = new File(root, rel)
    file.getParentFile.mkdirs()
    Files.write(file.toPath, content.getBytes(StandardCharsets.UTF_8))
  }

  //a/gpl (licence other) and b/mit share Shared.java, c/bsd has its own file; every repo has a licence file
  def writeRaw(input: File): Unit = {
    val shared = "public class Shared { int x = 1; }\n"
    write(input, "a/gpl/LICENSE", "GNU GENERAL PUBLIC LICENSE Version 3\n")
    write(input, "a/gpl/Shared.java", shared)
    write(input, "a/gpl/GplOnly.java", "class GplOnly {}\n")
    write(input, "b/mit/LICENSE", "Permission is hereby granted, free of charge, to any person\n")
    write(input, "b/mit/Shared.java", shared)
    write(input, "b/mit/MitOnly.java", "class MitOnly {}\n")
    write(input, "c/bsd/LICENSE", "Redistribution and use in source and binary forms\n")
    write(input, "c/bsd/BsdOnly.java", "class BsdOnly {}\n")
  }

  def text(file: File): String = new String(Files.readAllBytes(file.toPath), StandardCharsets.UTF_8)

  def keptSet(spark: SparkSession, merged: File): Set[(String, String)] =
    spark.read.parquet(new File(merged, "corpus.parquet").getPath).collect().map(r => (r.getAs[String]("repo"), r.getAs[String]("path"))).toSet

  test("permissive only in the builder keeps the shared file in the permissive repo through the merge") {
    val dir = Files.createTempDirectory("ursa-merge-permissive").toFile
    val raw = new File(dir, "raw")
    writeRaw(raw)
    val sc = new SparkContext(new SparkConf().setAppName("merge-permissive").setMaster("local[2]"))
    sc.setLogLevel("warn")
    try {
      val spark = SparkSession.builder().config(sc.getConf).getOrCreate()
      //one batch built through CorpusBuilder with the filter on
      val batch = new File(dir, "batches/1")
      CorpusBuilder.buildCorpus(sc, raw.getPath, batch.getPath, new File(batch, "stats.json").getPath, permissiveOnly = true)

      val output = new File(dir, "merged")
      val stats = new File(dir, "merged.json")
      MergeCorpus.mergeCorpus(sc, new File(dir, "batches").getPath, output.getPath, stats.getPath, permissiveOnly = true)
      //b/mit keeps the file it shares with the excluded a/gpl
      assert(keptSet(spark, output) == Set(("b/mit", "Shared.java"), ("b/mit", "MitOnly.java"), ("c/bsd", "BsdOnly.java")))
      val repos = spark.read.parquet(new File(output, "repos.parquet").getPath).collect()
        .map(r => (r.getAs[String]("repo"), r.getAs[Long]("fileCount"))).toMap
      assert(repos == Map("b/mit" -> 2L, "c/bsd" -> 1L))
      val json = text(stats)
      //the exclusion the builder recorded is in the merged stats, once, and is not counted twice as a drop
      assert(json.contains("{\"repo\": \"a/gpl\", \"license\": \"other\", \"files\": 2}"))
      assert(json.contains("\"excludedLicense\": 2"))
      assert(json.contains("\"filesSeen\": 8") && json.contains("\"filesKept\": 3") && json.contains("\"crossBatchDuplicates\": 0"))
      val merged = MergeCorpus.readBatchStats(stats)
      assert(merged.excluded == Seq(ExcludedRepo("a/gpl", "other", 2)))
      assert(merged.seen == merged.kept + merged.dropped.values.sum)
    } finally {
      sc.stop()
    }
  }

  test("permissive only in the merge still drops the repos of a batch built without the filter") {
    val dir = Files.createTempDirectory("ursa-merge-permissive-late").toFile
    val raw = new File(dir, "raw")
    writeRaw(raw)
    val sc = new SparkContext(new SparkConf().setAppName("merge-permissive-late").setMaster("local[2]"))
    sc.setLogLevel("warn")
    try {
      val spark = SparkSession.builder().config(sc.getConf).getOrCreate()
      val batch = new File(dir, "batches/1")
      CorpusBuilder.buildCorpus(sc, raw.getPath, batch.getPath, new File(batch, "stats.json").getPath)

      val all = new File(dir, "all")
      MergeCorpus.mergeCorpus(sc, new File(dir, "batches").getPath, all.getPath, new File(dir, "all.json").getPath)
      assert(keptSet(spark, all).size == 4)
      //nothing excluded gives an empty list
      assert(text(new File(dir, "all.json")).contains("\"excludedRepos\": []"))

      val output = new File(dir, "merged")
      val stats = new File(dir, "merged.json")
      MergeCorpus.mergeCorpus(sc, new File(dir, "batches").getPath, output.getPath, stats.getPath, permissiveOnly = true)
      //the batch dedupe had already given Shared.java to a/gpl, so b/mit has lost it: why the builder takes the flag too
      assert(keptSet(spark, output) == Set(("b/mit", "MitOnly.java"), ("c/bsd", "BsdOnly.java")))
      val json = text(stats)
      assert(json.contains("\"excludedLicense\": 2"))
      assert(json.contains("{\"repo\": \"a/gpl\", \"license\": \"other\", \"files\": 2}"))
      assert(json.contains("\"filesKept\": 2"))
    } finally {
      sc.stop()
    }
  }

  test("excluded repo names and licences are escaped in the stats json") {
    val dir = Files.createTempDirectory("ursa-merge-escape").toFile
    val file = new File(dir, "stats.json")
    MergeCorpus.writeStats(file.getPath, BatchStats(1, 1, 1, 1, Map()), 0, 1, Seq(ExcludedRepo("a/\"b\"", "x\\y\"z", 3)))
    val json = text(file)
    assert(json.contains("{\"repo\": \"a/\\\"b\\\"\", \"license\": \"x\\\\y\\\"z\", \"files\": 3}"))
    //and it reads back, as CorpusReport needs it
    assert(MergeCorpus.readBatchStats(file).excluded == Seq(ExcludedRepo("a/\"b\"", "x\\y\"z", 3)))
  }
}
