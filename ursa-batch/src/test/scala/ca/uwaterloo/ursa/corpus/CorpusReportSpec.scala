package ca.uwaterloo.ursa.corpus

import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files

import org.apache.spark.sql.SparkSession
import org.scalatest.funsuite.AnyFunSuite

class CorpusReportSpec extends AnyFunSuite {

  def text(file: File): String = new String(Files.readAllBytes(file.toPath), StandardCharsets.UTF_8)

  test("the report holds the counts of repos.parquet, the merged stats and the failed repos") {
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
      MergeCorpus.writeStats(new File(corpus, "corpus-stats.json").getPath, BatchStats(9, 6, 900, 510, Map("duplicate" -> 3L)), 0, 1)
      val failed = new File(dir, "failed.txt")
      Files.write(failed.toPath, "x/gone\ny/gone\n\n".getBytes(StandardCharsets.UTF_8))
      val out = new File(dir, "results/corpus-stats.json")
      val licenses = new File(dir, "licenses.tsv")

      CorpusReport.main(Array("--input", corpus.getPath, "--output", out.getPath, "--label", "fixture", "--repo-list", "eval/x.txt",
        "--failed", failed.getPath, "--licenses", licenses.getPath))

      val json = text(out)
      assert(json.contains("\"input\": \"fixture\""))
      assert(json.contains("\"repoList\": \"eval/x.txt\""))
      assert(json.contains("\"reposCloned\": 3"))
      assert(json.contains("\"reposFailed\": 2"))
      assert(json.contains("\"filesKept\": 6"))
      assert(json.contains("\"Apache-2.0\": 2"))
      assert(json.contains("\"MIT\": 1"))
      //repos are sorted by name
      assert(json.indexOf("a/one") < json.indexOf("b/two") && json.indexOf("b/two") < json.indexOf("c/three"))
      assert(json.contains("\"headSha\": \"aaa\"") && json.contains("\"totalBytes\": 300"))
      assert(text(licenses) == "a/one\tApache-2.0\nb/two\tMIT\nc/three\tApache-2.0\n")
    } finally {
      spark.stop()
    }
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
