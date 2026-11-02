package ca.uwaterloo.ursa.graph

import java.nio.file.Files

import org.apache.spark.{HashPartitioner, SparkConf, SparkContext}
import org.scalatest.funsuite.AnyFunSuite

class PageRankSpec extends AnyFunSuite {
  // 0 -> 1, 1 -> 2, 2 -> 0 and 2 -> 3 form a cycle; 3 is a dead end
  private val graph = Map(0 -> Seq(1), 1 -> Seq(2), 2 -> Seq(0, 3), 3 -> Seq.empty[Int])

  /** plain power iteration: r' = (1 - d)/N + d * (incoming + deadMass/N) */
  private def expected(g: Map[Int, Seq[Int]], iterations: Int, d: Double): Map[Int, Double] = {
    val n = g.size
    var r = g.keys.map(k => k -> 1.0 / n).toMap
    for (_ <- 1 to iterations) {
      val dead = g.collect { case (k, ns) if ns.isEmpty => r(k) }.sum
      val incoming = g.keys.map(k => k -> 0.0).toMap ++
        g.toSeq.flatMap { case (k, ns) => ns.map(t => (t, r(k) / ns.size)) }.groupBy(_._1).mapValues(_.map(_._2).sum)
      r = g.keys.map(k => k -> ((1 - d) / n + d * (incoming(k) + dead / n))).toMap
    }
    r
  }

  test("PageRank matches a plain power iteration on a graph with a cycle and a dead end") {
    val sc = new SparkContext(new SparkConf().setAppName("pr-test").setMaster("local[2]"))
    sc.setLogLevel("warn")
    try {
      sc.setCheckpointDir(Files.createTempDirectory("ursa-ckpt").toString)
      val lines = sc.parallelize(graph.toSeq.map { case (k, ns) => (k +: ns).mkString(" ") })
      val adj = PageRank.buildAdjList(lines).partitionBy(new HashPartitioner(2)).cache()
      val got = PageRank.run(adj, iterations = 20, checkpointEvery = 5).collect().toMap
      val want = expected(graph, 20, 0.85)
      assert(got.keySet == want.keySet)
      want.foreach { case (k, v) => assert(math.abs(got(k) - v) < 1e-6, s"node $k: ${got(k)} vs $v") }
      assert(math.abs(got.values.sum - 1.0) < 1e-6)
    } finally sc.stop()
  }

  test("repoRank sums file ranks per repo and scales to [0,1] with max 1") {
    val sc = new SparkContext(new SparkConf().setAppName("pr-repo-test").setMaster("local[2]"))
    sc.setLogLevel("warn")
    try {
      val ranks = sc.parallelize(Seq((0, 0.4), (1, 0.1), (2, 0.3), (3, 0.2)))
      val repoOf = sc.parallelize(Seq((0, "a"), (1, "a"), (2, "b"), (3, "c")))
      val rr = PageRank.repoRank(ranks, repoOf, 4).collect().toMap
      assert(math.abs(rr("a") - 1.0) < 1e-12)
      assert(math.abs(rr("b") - math.log1p(0.3 * 4) / math.log1p(0.5 * 4)) < 1e-12)
      assert(rr.values.forall(v => v > 0 && v <= 1))
    } finally sc.stop()
  }
}
