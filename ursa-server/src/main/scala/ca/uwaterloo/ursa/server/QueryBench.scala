package ca.uwaterloo.ursa.server

import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.time.Instant
import java.util.logging.Logger

import org.rogach.scallop.ScallopConf

//in-process query latency benchmark
//run: java -Xmx1g -cp ursa-server/target/ursa-server-1.0.jar ca.uwaterloo.ursa.server.QueryBench --index <dir> --output <file> --label <name>
object QueryBench {

  val log: Logger = Logger.getLogger(getClass.getName)

  class Conf(args: Seq[String]) extends ScallopConf(args) {
    mainOptions = Seq(index, output, label)
    val index = opt[String](descr = "index directory", required = true)
    val queries = opt[String](descr = "query list, one per line", required = false, default = Some("eval/queries.txt"))
    val passes = opt[Int](descr = "timed passes over the query list", required = false, default = Some(5))
    val warmup = opt[Int](descr = "untimed warm-up passes", required = false, default = Some(1))
    val k = opt[Int](descr = "hits per query", required = false, default = Some(10))
    val mode = opt[String](descr = "and or or", required = false, default = Some("and"))
    val output = opt[String](descr = "output json path", required = true)
    val label = opt[String](descr = "name of this run, stored in the json", required = true)
    verify()
  }

  def main(argv: Array[String]): Unit = {
    val args = new Conf(argv)
    log.info("Index: " + args.index())
    log.info("Queries: " + args.queries())
    log.info("Passes: " + args.passes())
    log.info("Warmup: " + args.warmup())
    log.info("K: " + args.k())
    log.info("Mode: " + args.mode())
    log.info("Output: " + args.output())
    log.info("Label: " + args.label())

    val results = run(new File(args.index()), new File(args.queries()), args.passes(), args.warmup(),
      args.k(), args.mode(), args.label())
    writeResults(new File(args.output()), results)
    log.info("wrote " + args.output())
  }

  //loads the index like Main does, times every query and returns the json map
  def run(indexDir: File, queriesFile: File, passes: Int, warmup: Int, k: Int, mode: String,
          label: String): Map[String, Any] = {
    val queries = loadQueries(queriesFile)
    val store = IndexStore.load(indexDir)
    val searcher = new Searcher(store, 1.0)

    //warm-up passes are not timed
    (0 until warmup).foreach(_ => timePass(searcher, queries, k, mode))
    val timed = (0 until passes).map(_ => timePass(searcher, queries, k, mode))

    //timed(pass)(query) is (milliseconds, total hits)
    val allMs = timed.flatMap(_.map(_._1)).sorted
    val perQuery = queries.indices.map(i => {
      val ms = timed.map(_(i)._1)
      Map("query" -> queries(i), "medianMs" -> percentile(ms.sorted, 50), "hits" -> timed.head(i)._2)
    })
    val zeroHits = perQuery.count(_("hits") == 0)
    val runtime = Runtime.getRuntime

    Map(
      "label" -> label,
      "indexDir" -> indexDir.getPath,
      "numDocs" -> store.stats.numDocs,
      "numTerms" -> store.numTerms,
      "queryCount" -> queries.size,
      "zeroHitQueries" -> zeroHits,
      "passes" -> passes,
      "warmupPasses" -> warmup,
      "k" -> k,
      "mode" -> mode,
      "samples" -> allMs.size,
      "latencyMs" -> Map(
        "p50" -> percentile(allMs, 50),
        "p95" -> percentile(allMs, 95),
        "p99" -> percentile(allMs, 99),
        "max" -> (if (allMs.isEmpty) 0.0 else allMs.last),
        "mean" -> (if (allMs.isEmpty) 0.0 else allMs.sum / allMs.size)),
      "perQuery" -> perQuery,
      "jvm" -> (System.getProperty("java.vm.name") + " " + System.getProperty("java.version")),
      "osArch" -> System.getProperty("os.arch"),
      "availableProcessors" -> runtime.availableProcessors(),
      "maxHeapMb" -> runtime.maxMemory() / (1024 * 1024),
      "timestamp" -> Instant.now().toString,
      "note" -> "in-process, single thread, warm JVM; excludes HTTP and network"
    )
  }

  //reads the query list, skipping blank lines and # comments
  def loadQueries(file: File): Seq[String] = {
    val text = new String(Files.readAllBytes(file.toPath), StandardCharsets.UTF_8)
    text.split("\n").map(_.trim).filter(line => line.nonEmpty && !line.startsWith("#")).toSeq
  }

  //runs every query once with the same search path as /api/search (snippets included), returns (ms, total hits)
  def timePass(searcher: Searcher, queries: Seq[String], k: Int, mode: String): Seq[(Double, Int)] = {
    queries.map(q => {
      val start = System.nanoTime()
      val result = searcher.search(q, k, mode, None)
      val ms = (System.nanoTime() - start) / 1e6
      (ms, result.total)
    })
  }

  //nearest rank percentile of an ascending sorted sequence, p in (0, 100]
  def percentile(sorted: Seq[Double], p: Double): Double = {
    if (sorted.isEmpty) {
      0.0
    } else {
      val rank = math.max(1, math.ceil(p / 100.0 * sorted.size).toInt)
      sorted(math.min(rank, sorted.size) - 1)
    }
  }

  def writeResults(file: File, results: Map[String, Any]): Unit = {
    val parent = file.getAbsoluteFile.getParentFile
    if (parent != null) parent.mkdirs()
    Files.write(file.toPath, (Json.write(results) + "\n").getBytes(StandardCharsets.UTF_8))
  }
}
