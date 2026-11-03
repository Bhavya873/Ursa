package ca.uwaterloo.ursa.graph

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Paths}

import org.apache.hadoop.fs.{FileSystem, Path}
import org.apache.log4j.Logger
import org.apache.spark.{HashPartitioner, SparkConf, SparkContext}
import org.apache.spark.rdd.RDD
import org.rogach.scallop.ScallopConf

/*
 * Adapted from the CS451 A4 PageRank: buildAdjList, HashPartitioner + cache(), dead-end mass
 * redistribution, unpersist of old ranks. Differences from A4:
 *  - damping is a Double 0.85 (A4 used a Float literal)
 *  - the new ranks are materialised (count) before the old ranks are unpersisted; A4 unpersisted
 *    first, which forces Spark to recompute the whole lineage on the next iteration
 *  - checkpoint every N iterations to truncate the lineage
 *  - file ranks are aggregated to a normalized repoRank
 */
object PageRank {
  val log = Logger.getLogger(getClass().getName())
  val DAMPING = 0.85

  class Conf(args: Seq[String]) extends ScallopConf(args) {
    mainOptions = Seq(input, output, iterations)
    val input = opt[String](descr = "adjacency input: one line per node 'node neighbor neighbor ...' (ImportGraph's adjacency output)", required = true)
    val output = opt[String](descr = "output directory (file ranks in ranks/, repo ranks in repoRank/)", required = true)
    val iterations = opt[Int](descr = "number of iterations", required = false, default = Some(20), validate = (_ > 0))
    val partitions = opt[Int](descr = "number of partitions (0 = determine from input)", required = false, default = Some(0))
    val checkpointEvery = opt[Int](descr = "checkpoint ranks every N iterations (0 = never)", required = false, default = Some(5))
    val ids = opt[String](descr = "ImportGraph ids output (id<TAB>repo<TAB>path), needed for repo ranks and named top 20", required = false)
    val top20 = opt[String](descr = "write top-20 csv (rank,name,score) to this path", required = false)
    val topRepos = opt[Boolean](descr = "top-20 csv lists repos (by repoRank) instead of files", required = false, default = Some(false))
    verify()
  }

  // build the adj list and return an RDD with int, array[int]
  def buildAdjList(textFile: RDD[String]): RDD[(Int, Array[Int])] = {
    textFile.flatMap { line =>
      val word = line.trim.split("\\s+")
      if (word.isEmpty || word(0).isEmpty) {
        None
      } else {
        val node = word(0).toInt
        val neighbors = if (word.length > 1) word.slice(1, word.length).map(_.toInt) else Array[Int]()
        Some((node, neighbors))
      }
    }
  }

  /** Runs `iterations` of PageRank. Ranks sum to 1. Requires sc.setCheckpointDir when checkpointEvery > 0. */
  def run(adjList: RDD[(Int, Array[Int])], iterations: Int, checkpointEvery: Int = 0, damping: Double = DAMPING): RDD[(Int, Double)] = {
    val N = adjList.count
    var ranks: RDD[(Int, Double)] = adjList.mapValues(_ => 1.0 / N.toDouble).cache() //each node starts with rank 1 / N
    ranks.count()

    for (i <- 1 to iterations) {
      val contribs = adjList.join(ranks).flatMap {
        case (_, (neighbours, currRank)) =>
          //a dead end has no neighbours and contributes nothing here; its mass is redistributed below
          if (neighbours.length == 0) {
            Iterator.empty
          } else {
            val share = currRank / neighbours.length.toDouble
            neighbours.iterator.map(neighbour => (neighbour, share))
          }
      }

      val reducedContribs = contribs.reduceByKey(_ + _)

      //nodes with no incoming links still need an entry
      val allContribs = adjList.leftOuterJoin(reducedContribs).mapValues {
        case (_, Some(contrib)) => contrib
        case (_, None) => 0.0
      }.cache()

      //mass that went into dead ends is 1 - damped total; spread it, together with the teleport mass, uniformly
      val totalRankWithDamping = allContribs.values.reduce(_ + _) * damping
      val missingRankPerNode = (1.0 - totalRankWithDamping) / N.toDouble

      val prevRank = ranks
      ranks = allContribs.mapValues(c => c * damping + missingRankPerNode).cache()
      if (checkpointEvery > 0 && i % checkpointEvery == 0) ranks.checkpoint()
      ranks.count() // materialise before dropping the previous ranks
      allContribs.unpersist()
      prevRank.unpersist()
    }
    ranks
  }

  /**
   * repoRank: sum file ranks per repo (R, a probability mass), then score = log(1 + R * N) / max over repos of the same,
   * so the top repo is 1.0 and the rest lie in (0, 1]. R * N is the repo's mass in units of an average file, so a repo
   * holding a uniform share of N files gets log(1 + files); the log damps the heavy tail before max-normalising.
   */
  def repoRank(fileRanks: RDD[(Int, Double)], repoOf: RDD[(Int, String)], n: Long): RDD[(String, Double)] = {
    val raw = fileRanks.join(repoOf).map { case (_, (r, repo)) => (repo, r) }.reduceByKey(_ + _)
      .mapValues(r => math.log1p(r * n))
    val max = raw.values.max()
    raw.mapValues(v => if (max > 0) v / max else 0.0)
  }

  def main(argv: Array[String]) {
    val args = new Conf(argv)
    log.info("Input: " + args.input())
    log.info("Output: " + args.output())
    log.info("Number of partitions: " + args.partitions())
    log.info("Number of iterations: " + args.iterations())
    log.info("Checkpoint every: " + args.checkpointEvery())
    val conf = new SparkConf().setAppName("Ursa PageRank")
    val sc = new SparkContext(conf)
    sc.setLogLevel("warn")

    val outputDir = new Path(args.output())
    val fs = outputDir.getFileSystem(sc.hadoopConfiguration)
    fs.delete(outputDir, true)
    val ckpt = new Path(args.output() + "_checkpoint")
    fs.delete(ckpt, true)
    if (args.checkpointEvery() > 0) sc.setCheckpointDir(ckpt.toString)

    val textFile = sc.textFile(args.input())
    val partitions = if (args.partitions() > 0) args.partitions() else textFile.getNumPartitions
    val adjList = buildAdjList(textFile).partitionBy(new HashPartitioner(partitions)).cache()
    val N = adjList.count

    val ranks = run(adjList, args.iterations(), args.checkpointEvery())
    val out = args.output().stripSuffix("/")
    ranks.sortBy(_._2, ascending = false).map { case (n, r) => s"$n\t$r" }.saveAsTextFile(out + "/ranks")

    if (args.ids.isDefined) {
      val idTable = sc.textFile(args.ids()).map(_.split("\t")).map(a => (a(0).toInt, (a(1), a(2))))
      val repoOf = idTable.mapValues(_._1)
      val repos = repoRank(ranks, repoOf, N)
      repos.sortBy(_._2, ascending = false).map { case (r, s) => s"$r\t$s" }.saveAsTextFile(out + "/repoRank")

      if (args.top20.isDefined) {
        val top: Array[(String, Double)] =
          if (args.topRepos()) repos.top(20)(Ordering.by[(String, Double), Double](_._2))
          else ranks.join(idTable).map { case (_, (r, (repo, path))) => (repo + ":" + path, r) }
            .top(20)(Ordering.by[(String, Double), Double](_._2))
        writeTop20(args.top20(), top)
      }
    } else if (args.top20.isDefined) {
      writeTop20(args.top20(), ranks.top(20)(Ordering.by[(Int, Double), Double](_._2)).map { case (n, r) => (n.toString, r) })
    }
    sc.stop()
  }

  def writeTop20(path: String, top: Array[(String, Double)]): Unit = {
    val p = Paths.get(path)
    if (p.getParent != null) Files.createDirectories(p.getParent)
    val sorted = top.sortBy(-_._2)
    val lines = "rank,name,score" +: sorted.zipWithIndex.map { case ((name, s), i) =>
      val q = "\"" + name.replace("\"", "\"\"") + "\""
      s"${i + 1},$q,$s"
    }
    Files.write(p, (lines.mkString("\n") + "\n").getBytes(StandardCharsets.UTF_8))
  }
}
