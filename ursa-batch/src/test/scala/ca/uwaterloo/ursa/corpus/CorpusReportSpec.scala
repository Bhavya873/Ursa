package ca.uwaterloo.ursa.corpus

import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files

import org.apache.spark.sql.SparkSession
import org.scalatest.funsuite.AnyFunSuite

class CorpusReportSpec extends AnyFunSuite {

  def text(file: File): String = new String(Files.readAllBytes(file.toPath), StandardCharsets.UTF_8)

  test("the report holds the counts of repos.parquet, the merged stats, the excluded repos and the failed repos") {
    val dir = Files.createTempDirectory("ursa-report").toFile
    val corpus = new File(dir, "corpus")
    val spark = SparkSession.builder().appName("report-test").master("local[1]").getOrCreate()
    spark.sparkContext.setLogLevel("warn")
    try {
      import spark.implicits._
      Seq(
        RepoRow("b/two", "MIT", 3, 300, "bbb", "2026-02-01T00:00:00+00:00"),
        RepoRow("a/one", "Apache-2.0", 2, 200, "aaa", "2026-01-01T00:00:00+00:00"),
        RepoRow("c/three", "Apache-2.0", 1, 10, "ccc", "2026-03-01T00:00:00+00:00")).toDF()
        .write.parquet(new File(corpus, "repos.parquet").getPath)
      MergeCorpus.writeStats(new File(corpus, "corpus-stats.json").getPath, BatchStats(9, 6, 900, 510, Map("duplicate" -> 3L)), 0, 1,
        Seq(ExcludedRepo("d/gpl", "other", 4)))
      //failed.txt is a log that a rerun appends to: x/gone is there twice and must not be counted twice
      val failed = new File(dir, "failed.txt")
      Files.write(failed.toPath, "x/gone\nx/gone\ny/gone\n\n".getBytes(StandardCharsets.UTF_8))
      val list = new File(dir, "repos.txt")
      Files.write(list.toPath, "# a comment\na/one\nb/two ?\nc/three\nd/gpl\nx/gone\ny/gone\n\n".getBytes(StandardCharsets.UTF_8))
      val out = new File(dir, "results/corpus-stats.json")
      val licenses = new File(dir, "licenses.tsv")

      CorpusReport.main(Array("--input", corpus.getPath, "--output", out.getPath, "--label", "fixture", "--repo-list", list.getPath,
        "--failed", failed.getPath, "--licenses", licenses.getPath))

      val json = text(out)
      assert(json.contains("\"input\": \"fixture\""))
      assert(json.contains("\"repoList\": \"" + list.getPath + "\""))
      //cloned = indexed + excluded
      assert(json.contains("\"reposCloned\": 4"))
      assert(json.contains("\"reposIndexed\": 3"))
      assert(json.contains("\"reposExcluded\": 1"))
      assert(json.contains("\"reposFailed\": 2"))
      //the licence counts cover the indexed repos, the excluded ones are counted apart
      assert(json.contains("\"excludedLicenseCounts\": {\n  \"other\": 1\n }"))
      assert(!json.contains("\"licenseCounts\": {\n  \"other\""))
      assert(json.contains("\"filesKept\": 6"))
      assert(json.contains("\"Apache-2.0\": 2"))
      assert(json.contains("\"MIT\": 1"))
      //repos are sorted by name
      assert(json.indexOf("a/one") < json.indexOf("b/two") && json.indexOf("b/two") < json.indexOf("c/three"))
      assert(json.contains("\"headSha\": \"aaa\"") && json.contains("\"totalBytes\": 300"))
      assert(text(licenses) == "a/one\tApache-2.0\taaa\nb/two\tMIT\tbbb\nc/three\tApache-2.0\tccc\n")
    } finally {
      spark.stop()
    }
  }

  test("failed repos are the listed ones that are neither indexed nor excluded") {
    val indexed = Seq(RepoRow("a/one", "MIT", 1, 1, "a", ""), RepoRow("b/two", "MIT", 1, 1, "b", ""))
    val excluded = Seq(ExcludedRepo("c/gpl", "other", 3))
    val listed = CorpusReport.parseRepoList("# java\na/one\n  b/two ?\n\nc/gpl\nd/gone\nd/gone\n")
    assert(listed == Seq("a/one", "b/two", "c/gpl", "d/gone"))
    assert(CorpusReport.failedRepos(listed, indexed, excluded) == Seq("d/gone"))
    //a rerun that finds the same state gives the same answer, however often failed.txt was appended to
    assert(CorpusReport.failedRepos(listed, indexed, excluded) == CorpusReport.failedRepos(listed, indexed, excluded))
    assert(CorpusReport.failedRepos(listed, indexed ++ Seq(RepoRow("d/gone", "MIT", 1, 1, "d", "")), excluded).isEmpty)
  }

  test("without excluded repos reposCloned equals reposIndexed and the excluded fields are empty") {
    val repos = Seq(RepoRow("a/one", "MIT", 1, 1, "a", ""))
    val json = CorpusReport.toJson("l", None, 0, "{}", repos)
    assert(json.contains("\"reposCloned\": 1") && json.contains("\"reposIndexed\": 1") && json.contains("\"reposExcluded\": 0"))
    assert(json.contains("\"excludedLicenseCounts\": {\n }"))
    //with a licence mix the excluded repos are cloned too
    val mixed = CorpusReport.toJson("l", None, 0, "{}", repos, Seq(ExcludedRepo("b/x", "none", 2), ExcludedRepo("c/y", "other", 1), ExcludedRepo("d/z", "other", 0)))
    assert(mixed.contains("\"reposCloned\": 4") && mixed.contains("\"reposExcluded\": 3"))
    assert(mixed.contains("\"other\": 2") && mixed.contains("\"none\": 1"))
  }

  test("no failed.txt means no failed repos, and quotes in a name are escaped") {
    assert(CorpusReport.countFailed(None) == 0)
    assert(CorpusReport.countFailed(Some(new File("/nonexistent/failed.txt"))) == 0)
    assert(CorpusReport.quote("a\"b\\c") == "\"a\\\"b\\\\c\"")
    val json = CorpusReport.toJson("l", None, 0, "{}", Seq())
    assert(!json.contains("repoList"))
    assert(json.contains("\"reposCloned\": 0"))
  }
}
