package ca.uwaterloo.ursa.server

import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files

import org.scalatest.funsuite.AnyFunSuite

class QueryBenchSpec extends AnyFunSuite {

  test("percentile uses the nearest rank") {
    val xs = Seq(1.0, 2.0, 3.0, 4.0, 5.0, 6.0, 7.0, 8.0, 9.0, 10.0)
    assert(QueryBench.percentile(xs, 50) == 5.0)
    assert(QueryBench.percentile(xs, 95) == 10.0)
    assert(QueryBench.percentile(xs, 99) == 10.0)
    assert(QueryBench.percentile(xs, 10) == 1.0)
    assert(QueryBench.percentile(xs, 11) == 2.0)
    assert(QueryBench.percentile(Seq(1.0, 2.0, 3.0, 4.0), 50) == 2.0)
  }

  test("percentile of one element and p100") {
    assert(QueryBench.percentile(Seq(7.5), 50) == 7.5)
    assert(QueryBench.percentile(Seq(7.5), 99) == 7.5)
    assert(QueryBench.percentile(Seq(1.0, 2.0, 3.0), 100) == 3.0)
    assert(QueryBench.percentile(Seq.empty, 50) == 0.0)
  }

  test("loadQueries skips comments and blank lines") {
    val file = File.createTempFile("queries", ".txt")
    Files.write(file.toPath, "# note\nhttp client\n\n  token  \n".getBytes(StandardCharsets.UTF_8))
    assert(QueryBench.loadQueries(file) == Seq("http client", "token"))
  }

  test("benchmark over the fixture index writes consistent json") {
    val index = FixtureIndex.create(FixtureIndex.tempDir())
    val queries = File.createTempFile("queries", ".txt")
    Files.write(queries.toPath, "# fixture\nhttp\ntoken\nhttp response\nnosuchterm\n".getBytes(StandardCharsets.UTF_8))
    val output = new File(FixtureIndex.tempDir(), "out/latency.json")
    val results = QueryBench.run(index, queries, 3, 1, 10, "and", "fixture")
    QueryBench.writeResults(output, results)

    val json = Json.parse(new String(Files.readAllBytes(output.toPath), StandardCharsets.UTF_8))
      .asInstanceOf[Map[String, Any]]
    Seq("label", "numDocs", "numTerms", "queryCount", "zeroHitQueries", "passes", "warmupPasses", "k",
      "mode", "latencyMs", "perQuery", "jvm", "osArch", "availableProcessors", "maxHeapMb", "timestamp", "note")
      .foreach(key => assert(json.contains(key), key))
    //the file is served by /api/results, so it must not name a local folder
    assert(!json.contains("indexDir") && !Json.write(results).contains(index.getPath))
    assert(json("label") == "fixture")
    assert(json("queryCount") == 4.0)
    assert(json("zeroHitQueries") == 1.0)
    assert(json("samples") == 12.0)
    assert(json("numDocs") == FixtureIndex.docs.size.toDouble)
    val perQuery = json("perQuery").asInstanceOf[Seq[Map[String, Any]]]
    assert(perQuery.size == 4)
    assert(perQuery.count(_("hits") == 0.0) == 1)
    val latency = json("latencyMs").asInstanceOf[Map[String, Any]]
    Seq("p50", "p95", "p99", "max", "mean").foreach(key => assert(latency.contains(key), key))
    assert(latency("p50").asInstanceOf[Double] <= latency("p99").asInstanceOf[Double])
    assert(latency("p99").asInstanceOf[Double] <= latency("max").asInstanceOf[Double])
  }
}
