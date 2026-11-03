package ca.uwaterloo.ursa.graph

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Paths}

import org.apache.hadoop.fs.{FileSystem, Path}
import org.apache.log4j.Logger
import org.apache.spark.SparkContext
import org.apache.spark.rdd.RDD
import org.apache.spark.sql.SparkSession
import org.rogach.scallop.ScallopConf

/** Counts of import statements by outcome. `resolved + unresolvedWildcard + unresolvedExternal + ambiguous + selfImports == importStatements`. */
case class GraphStats(
    files: Long,
    importStatements: Long,
    resolved: Long,
    unresolvedWildcard: Long,
    unresolvedExternal: Long,
    ambiguous: Long,
    selfImports: Long,
    fileEdges: Long,
    repoEdges: Long) {
  /** resolved edges over all import statements that could be edges (self imports excluded) */
  def coverage: Double = {
    val denom = importStatements - selfImports
    if (denom == 0) 0.0 else resolved.toDouble / denom
  }

  def toJson(input: String): String =
    s"""{
       |  "input": "$input",
       |  "files": $files,
       |  "importStatements": $importStatements,
       |  "resolvedEdges": $resolved,
       |  "unresolvedWildcard": $unresolvedWildcard,
       |  "unresolvedExternal": $unresolvedExternal,
       |  "unresolvedAmbiguous": $ambiguous,
       |  "selfImports": $selfImports,
       |  "distinctFileEdges": $fileEdges,
       |  "distinctRepoEdges": $repoEdges,
       |  "coverage": $coverage
       |}
       |""".stripMargin
}

case class GraphResult(
    ids: RDD[(Int, (String, String))], // fileId -> (repo, path)
    adjacency: RDD[(Int, Array[Int])], // every file is a node, dead ends have no neighbours
    edges: RDD[(Int, Int)], // distinct (srcFileId, dstFileId)
    repoEdges: RDD[((String, String), Long)], // (srcRepo, dstRepo) -> number of file edges, repo self edges dropped
    stats: GraphStats)

object ImportGraph {
  val log = Logger.getLogger(getClass().getName())

  class Conf(args: Seq[String]) extends ScallopConf(args) {
    mainOptions = Seq(input, output)
    val input = opt[String](descr = "directory containing corpus.parquet", required = true)
    val output = opt[String](descr = "output directory", required = true)
    val stats = opt[String](descr = "stats json path", required = false, default = Some("results/importgraph-stats.json"))
    val label = opt[String](descr = "value of the \"input\" field in the stats json", required = false, default = Some("corpus"))
    verify()
  }

  private val Resolved = 0
  private val Wildcard = 1
  private val External = 2
  private val Ambiguous = 3
  private val SelfImport = 4

  /** files: (repo, path, content). Nodes are files; ids come from zipWithIndex over files sorted by (repo, path). */
  def build(sc: SparkContext, files: RDD[(String, String, String)]): GraphResult = {
    val withId = files.sortBy(f => (f._1, f._2), ascending = true, numPartitions = files.getNumPartitions)
      .zipWithIndex().map { case ((repo, path, content), i) => (i.toInt, repo, path, content) }.cache()

    val ids = withId.map { case (id, repo, path, _) => (id, (repo, path)) }

    // registry: fully-qualified class name -> files declaring it (broadcast: names only, no content)
    val registry: Map[String, Array[(Int, String)]] = withId
      .map { case (id, repo, path, content) => (ImportParser.qualifiedName(path, content), (id, repo)) }
      .groupByKey().mapValues(_.toArray).collect().toMap
    val bc = sc.broadcast(registry)

    // one record per import statement: (kind, srcId, dstId)
    val outcomes = withId.flatMap { case (src, srcRepo, _, content) =>
      val reg = bc.value
      ImportParser.parseImports(content).map { imp =>
        if (imp.wildcard) (Wildcard, src, -1)
        else {
          val hits = imp.names.iterator.map(n => ImportParser.candidates(n)).flatMap(_.iterator)
            .map(reg.get).collectFirst { case Some(h) => h }
          hits match {
            case None => (External, src, -1)
            case Some(hs) =>
              val same = hs.filter(_._2 == srcRepo)
              val chosen =
                if (same.nonEmpty) Some(same.map(_._1).min)
                else if (hs.map(_._2).distinct.length == 1) Some(hs.map(_._1).min)
                else None
              chosen match {
                case None => (Ambiguous, src, -1)
                case Some(dst) if dst == src => (SelfImport, src, dst)
                case Some(dst) => (Resolved, src, dst)
              }
          }
        }
      }
    }.cache()

    val kindCounts = outcomes.map(o => (o._1, 1L)).reduceByKey(_ + _).collect().toMap.withDefaultValue(0L)
    val edges = outcomes.filter(_._1 == Resolved).map(o => (o._2, o._3)).distinct().cache()
    val fileCount = ids.count()

    val adjacency = ids.map { case (id, _) => (id, ()) }
      .leftOuterJoin(edges.groupByKey())
      .map { case (id, (_, ns)) => (id, ns.map(_.toArray.sorted).getOrElse(Array.empty[Int])) }

    val repoOf = ids.mapValues(_._1)
    val repoEdges = edges
      .join(repoOf).map { case (src, (dst, srcRepo)) => (dst, (srcRepo, src)) }
      .join(repoOf).map { case (_, ((srcRepo, _), dstRepo)) => ((srcRepo, dstRepo), 1L) }
      .filter { case ((a, b), _) => a != b }
      .reduceByKey(_ + _)
      .cache()

    val stats = GraphStats(
      files = fileCount,
      importStatements = kindCounts.values.sum,
      resolved = kindCounts(Resolved),
      unresolvedWildcard = kindCounts(Wildcard),
      unresolvedExternal = kindCounts(External),
      ambiguous = kindCounts(Ambiguous),
      selfImports = kindCounts(SelfImport),
      fileEdges = edges.count(),
      repoEdges = repoEdges.count())
    GraphResult(ids, adjacency, edges, repoEdges, stats)
  }

  def main(argv: Array[String]) {
    val args = new Conf(argv)
    log.info("Input: " + args.input())
    log.info("Output: " + args.output())
    log.info("Stats: " + args.stats())
    log.info("Label: " + args.label())

    val spark = SparkSession.builder().appName("Ursa ImportGraph").getOrCreate()
    val sc = spark.sparkContext
    sc.setLogLevel("warn")

    val outputDir = new Path(args.output())
    outputDir.getFileSystem(sc.hadoopConfiguration).delete(outputDir, true)

    val files = spark.read.parquet(args.input().stripSuffix("/") + "/corpus.parquet")
      .select("repo", "path", "content").rdd
      .map(r => (r.getString(0), r.getString(1), Option(r.getString(2)).getOrElse("")))

    val g = build(sc, files)
    val out = args.output().stripSuffix("/")
    g.ids.sortByKey().map { case (id, (repo, path)) => s"$id\t$repo\t$path" }.saveAsTextFile(out + "/ids")
    g.edges.sortBy(identity).map { case (s, d) => s"$s $d" }.saveAsTextFile(out + "/edges")
    g.adjacency.sortByKey().map { case (n, ns) => (n +: ns.toSeq).mkString(" ") }.saveAsTextFile(out + "/adjacency")
    g.repoEdges.map { case ((a, b), w) => s"$a\t$b\t$w" }.saveAsTextFile(out + "/repo-edges")

    val statsPath = Paths.get(args.stats())
    if (statsPath.getParent != null) Files.createDirectories(statsPath.getParent)
    Files.write(statsPath, g.stats.toJson(args.label()).getBytes(StandardCharsets.UTF_8))
    log.info("Stats: " + g.stats)
    spark.stop()
  }
}
