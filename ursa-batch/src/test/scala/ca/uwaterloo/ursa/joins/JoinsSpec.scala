package ca.uwaterloo.ursa.joins

import java.nio.file.{Files, Path}

import org.apache.spark.sql.SparkSession
import org.scalatest.BeforeAndAfterAll
import org.scalatest.funsuite.AnyFunSuite

class JoinsSpec extends AnyFunSuite with BeforeAndAfterAll {
  var spark: SparkSession = _
  var tmp: Path = _
  var fixture: JoinFixtureData = _
  var fixtureDir: String = _
  val threshold = 20000L
  val top = 20

  override def beforeAll() {
    spark = SparkSession.builder.master("local[2]").appName("JoinsSpec").
      config("spark.sql.shuffle.partitions", "4").config("spark.ui.enabled", "false").getOrCreate()
    spark.sparkContext.setLogLevel("warn")
    tmp = Files.createTempDirectory("ursa-joins")
    fixture = JoinFixture.build(30, 1500, 7)
    fixtureDir = tmp.resolve("fixture").toString
    JoinFixture.write(spark, fixture, fixtureDir)
  }

  override def afterAll() {
    spark.stop()
  }

  val formats = Seq("parquet", "text")

  // ---------- plain scala reference computations on the fixture ----------

  def licenseOf(data: JoinFixtureData): Map[String, String] = {
    data.repos.map(r => (r.repo, if (r.license == null || r.license.isEmpty) "UNKNOWN" else r.license)).toMap
  }

  def expectedA(data: JoinFixtureData): Seq[LicenseCount] = {
    val license = licenseOf(data)
    data.files.groupBy(f => license.getOrElse(f.repo, "UNKNOWN")).
      map { case (l, rows) => LicenseCount(l, rows.size) }.toSeq.sortBy(_.license)
  }

  def expectedB(data: JoinFixtureData): Seq[RepoStat] = {
    val rank = data.ranks.toMap
    data.files.groupBy(_.repo).map { case (repo, rows) =>
      RepoStat(repo, rows.map(_.sizeBytes).sum, rows.size, rank.getOrElse(repo, 0.0))
    }.toSeq.sortBy(r => (-r.rank, r.repo)).take(top)
  }

  def expectedC(data: JoinFixtureData): Seq[LangLicenseStat] = {
    val license = licenseOf(data)
    data.files.groupBy(f => (if (f.lang == null) "unknown" else f.lang, license.getOrElse(f.repo, "UNKNOWN"))).
      map { case ((lang, l), rows) => LangLicenseStat(lang, l, rows.size, rows.map(_.sizeBytes).sum) }.
      toSeq.sortBy(s => (s.lang, s.license))
  }

  def expectedD(data: JoinFixtureData, min: Long): Seq[TopFile] = {
    val rank = data.ranks.toMap
    data.files.filter(_.sizeBytes > min).map(f => TopFile(f.repo, f.path, f.sizeBytes, rank.getOrElse(f.repo, 0.0))).
      sortBy(f => (-f.rank, f.repo, f.path)).take(top)
  }

  def expected(id: String, data: JoinFixtureData, min: Long): Seq[Any] = id match {
    case "Q-A" => expectedA(data)
    case "Q-B" => expectedB(data)
    case "Q-C" => expectedC(data)
    case "Q-D" => expectedD(data, min)
  }

  // ---------- (a) and (b): strategies agree with each other and with plain scala ----------

  for (format <- formats) {
    test("all three strategies are identical and equal plain scala, input format " + format) {
      val tables = JoinInputs.load(spark, fixtureDir, format)
      for (question <- Joins.questions(threshold, top)) {
        val answers = question.strategies.map(s => (s.name, s.run(tables)))
        EnrichJoins.assertIdentical(question.id + " " + format, answers)
        val reference = expected(question.id, fixture, threshold)
        assert(reference.nonEmpty, question.id + " reference is empty, fixture too small")
        for ((name, answer) <- answers) {
          assert(answer == reference, question.id + " " + name + " " + format + " differs from the scala computation")
        }
      }
    }
  }

  test("the fixture has the awkward cases the joins must survive") {
    assert(fixture.repos.exists(_.license == null))
    assert(fixture.files.exists(f => !fixture.repos.exists(_.repo == f.repo)))
    assert(fixture.files.exists(f => f.path.contains("\"") && f.path.contains("\\")))
    assert(fixture.ranks.size < fixture.repos.size)
  }

  test("assertIdentical fails loudly when a strategy differs") {
    val left = Seq(LicenseCount("MIT", 1))
    val right = Seq(LicenseCount("MIT", 2))
    intercept[IllegalStateException] {
      EnrichJoins.assertIdentical("test", Seq(("a", left), ("b", right)))
    }
  }

  // ---------- (c) missing rank or license does not drop files ----------

  test("a repo with no rank or no license keeps its files, rank defaults to 0.0") {
    val dir = tmp.resolve("tiny").toString
    val files = Seq(
      CorpusRow("r1", "a/A.java", "s1", "java", 100L, "x"),
      CorpusRow("r1", "a/B.java", "s2", "scala", 300L, "x"),
      CorpusRow("r2", "b/C.java", "s3", "java", 500L, "x"),        // r2 has no rank row
      CorpusRow("r3", "c/D.java", "s4", "java", 700L, "x"),        // r3 has a null license
      CorpusRow("ghost", "g/E.java", "s5", "java", 900L, "x"))     // ghost is in neither table
    val repos = Seq(RepoRow("r1", "MIT", 2, 400), RepoRow("r2", "Apache-2.0", 1, 500), RepoRow("r3", null, 1, 700))
    val ranks = Seq(("r1", 0.5), ("r3", 0.2))
    JoinFixture.write(spark, JoinFixtureData(files, repos, ranks), dir)

    for (format <- formats) {
      val tables = JoinInputs.load(spark, dir, format)
      for (question <- Joins.questions(0L, 20)) {
        EnrichJoins.assertIdentical(question.id + " " + format, question.strategies.map(s => (s.name, s.run(tables))))
      }
      for (strategy <- Joins.questions(0L, 20).find(_.id == "Q-A").get.strategies) {
        val counts = strategy.run(tables).asInstanceOf[Seq[LicenseCount]]
        assert(counts.map(_.files).sum == 5, strategy.name + " dropped files")
        assert(counts.contains(LicenseCount("UNKNOWN", 2)))   // null license r3 plus ghost
      }
      for (strategy <- Joins.questions(0L, 20).find(_.id == "Q-B").get.strategies) {
        val stats = strategy.run(tables).asInstanceOf[Seq[RepoStat]]
        assert(stats.map(_.repo).toSet == Set("r1", "r2", "r3", "ghost"))
        assert(stats.find(_.repo == "r2").get.rank == 0.0)
        assert(stats.find(_.repo == "ghost").get.rank == 0.0)
        assert(stats.map(_.repo) == Seq("r1", "r3", "ghost", "r2"))   // ties on 0.0 broken by repo name
      }
      for (strategy <- Joins.questions(0L, 20).find(_.id == "Q-D").get.strategies) {
        val topFiles = strategy.run(tables).asInstanceOf[Seq[TopFile]]
        assert(topFiles.size == 5)
        assert(topFiles.filter(_.rank == 0.0).map(_.path) == Seq("g/E.java", "b/C.java"))   // repo ghost sorts before r2
      }
    }

    // the enriched dataset keeps every file
    val out = tmp.resolve("tiny-out").toString
    val tables = JoinInputs.load(spark, dir, "parquet")
    EnrichJoins.writeOutputs(spark, tables, out)
    val enriched = spark.read.parquet(out + "/enriched.parquet")
    assert(enriched.count() == 5)
    val byPath = enriched.collect().map(r => (r.getAs[String]("path"), (r.getAs[String]("license"), r.getAs[Double]("repo_rank")))).toMap
    assert(byPath("b/C.java") == (("Apache-2.0", 0.0)))
    assert(byPath("c/D.java") == (("UNKNOWN", 0.2)))
    assert(byPath("g/E.java") == (("UNKNOWN", 0.0)))
    assert(spark.read.textFile(out + "/repo_stats.tsv").count() == 4)
  }

  // ---------- the whole job ----------

  test("EnrichJoins main writes joins.json, plans and outputs") {
    val out = tmp.resolve("job-out").toString
    val results = tmp.resolve("job-results").toString
    System.setProperty("spark.master", "local[2]")
    try {
      EnrichJoins.main(Array("--input", fixtureDir, "--output", out, "--results", results,
        "--runs", "1", "--size-threshold", "20000", "--input-label", "synthetic-fixture"))
    } finally {
      System.clearProperty("spark.master")
    }
    val json = new String(Files.readAllBytes(tmp.resolve("job-results").resolve("joins.json")), "UTF-8")
    assert(json.contains("\"input\": \"synthetic-fixture\""))
    //the file is served by /api/results, so it must not name a local folder
    assert(!json.contains(fixtureDir) && !json.contains("inputPath"))
    assert(json.split("\"question\"").length - 1 == 4 * 3 * 2)
    assert(Files.exists(tmp.resolve("job-results").resolve("join-plans").resolve("Q-B-sql-parquet.txt")))
    assert(Files.exists(tmp.resolve("job-out").resolve("enriched.parquet")))
  }
}
