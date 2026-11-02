package ca.uwaterloo.ursa.joins

import org.apache.spark.sql.{DataFrame, Row}
import org.apache.spark.sql.execution.ExtendedMode

import ca.uwaterloo.ursa.joins.JoinDefaults._

//one strategy of one question: a name and a function from the input tables to the answer
case class Strategy(name: String, run: Tables => Seq[Any])
case class Question(id: String, title: String, sql: String, strategies: Seq[Strategy], frame: Tables => DataFrame)

//the four analytic questions, each answered with a reduce-side join, a broadcast join and spark sql
object Joins {
  val Cogroup = "cogroup"
  val Broadcast = "broadcast"
  val Sql = "sql"

  //total order so that top-k answers do not depend on partitioning: rank high to low, then names
  def repoStatOrder = Ordering.by((r: RepoStat) => (r.rank, r.repo))(
    Ordering.Tuple2(Ordering.Double.reverse, Ordering.String))
  def topFileOrder = Ordering.by((f: TopFile) => (f.rank, f.repo, f.path))(
    Ordering.Tuple3(Ordering.Double.reverse, Ordering.String, Ordering.String))

  def questions(sizeThreshold: Long, top: Int): Seq[Question] = {
    val sqlA = SqlQueries.licenseCounts
    val sqlB = SqlQueries.repoStats(top)
    val sqlC = SqlQueries.langLicense
    val sqlD = SqlQueries.topFiles(sizeThreshold, top)
    Seq(
      Question("Q-A", "files per license", sqlA, Seq(
        Strategy(Cogroup, t => licenseCountsCogroup(t)),
        Strategy(Broadcast, t => licenseCountsBroadcast(t)),
        Strategy(Sql, t => licenseCountsSql(t))), t => SqlQueries.run(t, sqlA)),
      Question("Q-B", "bytes and files per repo with rank, top " + top, sqlB, Seq(
        Strategy(Cogroup, t => repoStatsCogroup(t, top)),
        Strategy(Broadcast, t => repoStatsBroadcast(t, top)),
        Strategy(Sql, t => repoStatsSql(t, top))), t => SqlQueries.run(t, sqlB)),
      Question("Q-C", "average file size by language and license", sqlC, Seq(
        Strategy(Cogroup, t => langLicenseCogroup(t)),
        Strategy(Broadcast, t => langLicenseBroadcast(t)),
        Strategy(Sql, t => langLicenseSql(t))), t => SqlQueries.run(t, sqlC)),
      Question("Q-D", "top " + top + " files by repo rank over " + sizeThreshold + " bytes", sqlD, Seq(
        Strategy(Cogroup, t => topFilesCogroup(t, sizeThreshold, top)),
        Strategy(Broadcast, t => topFilesBroadcast(t, sizeThreshold, top)),
        Strategy(Sql, t => topFilesSql(t, sizeThreshold, top))), t => SqlQueries.run(t, sqlD)))
  }

  //text of the optimized plans of a question, taken after one run so adaptive execution shows the final plan
  def explain(question: Question, tables: Tables): String = {
    val df = question.frame(tables)
    df.collect()
    question.sql + "\n\n" + df.queryExecution.explainString(ExtendedMode)
  }

  // ---------- Q-A: files per license (files join repos) ----------

  def licenseCountsCogroup(t: Tables): Seq[LicenseCount] = {
    //count files per repo first, then join the counts with the license of the repo
    val filesPerRepo = t.filesRdd.map(f => (f.repo, 1L)).reduceByKey(_ + _)
    val repoLicenses = t.reposRdd.map(r => (r.repo, r.license))

    val counts = filesPerRepo.cogroup(repoLicenses).flatMap { case (repo, (fileCounts, licenses)) =>
      //a repo with no files adds nothing; a file without a repo row keeps its count under UNKNOWN
      if (fileCounts.isEmpty) {
        Iterator.empty
      } else {
        val license = if (licenses.isEmpty) UnknownLicense else orElse(licenses.head, UnknownLicense)
        Iterator((license, fileCounts.head))
      }
    }
    counts.reduceByKey(_ + _).map { case (license, files) => LicenseCount(license, files) }.
      collect().sortBy(_.license).toSeq
  }

  def licenseCountsBroadcast(t: Tables): Seq[LicenseCount] = {
    //the repo table is small, so every task gets a copy and looks the license up in map
    val licenses = t.filesRdd.sparkContext.broadcast(
      t.reposRdd.map(r => (r.repo, orElse(r.license, UnknownLicense))).collect().toMap)

    t.filesRdd.map(f => (licenses.value.getOrElse(f.repo, UnknownLicense), 1L)).reduceByKey(_ + _).
      map { case (license, files) => LicenseCount(license, files) }.collect().sortBy(_.license).toSeq
  }

  def licenseCountsSql(t: Tables): Seq[LicenseCount] = {
    SqlQueries.run(t, SqlQueries.licenseCounts).collect().
      map(row => LicenseCount(row.getString(0), row.getLong(1))).sortBy(_.license).toSeq
  }

  // ---------- Q-B: bytes and files per repo, joined to PageRank, top k ----------

  def repoStatsCogroup(t: Tables, top: Int): Seq[RepoStat] = {
    val perRepo = t.filesRdd.map(f => (f.repo, (f.sizeBytes, 1L))).
      reduceByKey { case ((b1, c1), (b2, c2)) => (b1 + b2, c1 + c2) }

    //left join: a repo with no rank row gets the default rank
    val joined = perRepo.cogroup(t.ranksRdd).flatMap { case (repo, (stats, ranks)) =>
      if (stats.isEmpty) {
        Iterator.empty
      } else {
        val (bytes, files) = stats.head
        val rank = if (ranks.isEmpty) DefaultRank else ranks.head
        Iterator(RepoStat(repo, bytes, files, rank))
      }
    }
    joined.takeOrdered(top)(repoStatOrder).toSeq
  }

  def repoStatsBroadcast(t: Tables, top: Int): Seq[RepoStat] = {
    val ranks = t.filesRdd.sparkContext.broadcast(t.ranksRdd.collect().toMap)

    val perRepo = t.filesRdd.map(f => (f.repo, (f.sizeBytes, 1L))).
      reduceByKey { case ((b1, c1), (b2, c2)) => (b1 + b2, c1 + c2) }
    perRepo.map { case (repo, (bytes, files)) =>
      RepoStat(repo, bytes, files, ranks.value.getOrElse(repo, DefaultRank))
    }.takeOrdered(top)(repoStatOrder).toSeq
  }

  def repoStatsSql(t: Tables, top: Int): Seq[RepoStat] = {
    SqlQueries.run(t, SqlQueries.repoStats(top)).collect().
      map(row => RepoStat(row.getString(0), row.getLong(1), row.getLong(2), row.getDouble(3))).toSeq
  }

  // ---------- Q-C: average file size by language and license ----------

  def langLicenseCogroup(t: Tables): Seq[LangLicenseStat] = {
    //sum bytes and count files per (repo, language) before the join to keep the shuffle small
    val perRepoLang = t.filesRdd.map(f => ((f.repo, orElse(f.lang, UnknownLang)), (f.sizeBytes, 1L))).
      reduceByKey { case ((b1, c1), (b2, c2)) => (b1 + b2, c1 + c2) }.
      map { case ((repo, lang), (bytes, files)) => (repo, (lang, bytes, files)) }
    val repoLicenses = t.reposRdd.map(r => (r.repo, r.license))

    val joined = perRepoLang.cogroup(repoLicenses).flatMap { case (repo, (langStats, licenses)) =>
      val license = if (licenses.isEmpty) UnknownLicense else orElse(licenses.head, UnknownLicense)
      langStats.map { case (lang, bytes, files) => ((lang, license), (bytes, files)) }
    }
    joined.reduceByKey { case ((b1, c1), (b2, c2)) => (b1 + b2, c1 + c2) }.
      map { case ((lang, license), (bytes, files)) => LangLicenseStat(lang, license, files, bytes) }.
      collect().sortBy(s => (s.lang, s.license)).toSeq
  }

  def langLicenseBroadcast(t: Tables): Seq[LangLicenseStat] = {
    val licenses = t.filesRdd.sparkContext.broadcast(
      t.reposRdd.map(r => (r.repo, orElse(r.license, UnknownLicense))).collect().toMap)

    t.filesRdd.map(f => ((orElse(f.lang, UnknownLang), licenses.value.getOrElse(f.repo, UnknownLicense)), (f.sizeBytes, 1L))).
      reduceByKey { case ((b1, c1), (b2, c2)) => (b1 + b2, c1 + c2) }.
      map { case ((lang, license), (bytes, files)) => LangLicenseStat(lang, license, files, bytes) }.
      collect().sortBy(s => (s.lang, s.license)).toSeq
  }

  def langLicenseSql(t: Tables): Seq[LangLicenseStat] = {
    SqlQueries.run(t, SqlQueries.langLicense).collect().
      map(row => LangLicenseStat(row.getString(0), row.getString(1), row.getLong(2), row.getLong(3))).
      sortBy(s => (s.lang, s.license)).toSeq
  }

  // ---------- Q-D: top k files by repo rank among files over a size threshold ----------

  def topFilesCogroup(t: Tables, threshold: Long, top: Int): Seq[TopFile] = {
    val bigFiles = t.filesRdd.filter(f => f.sizeBytes > threshold).map(f => (f.repo, (f.path, f.sizeBytes)))

    val joined = bigFiles.cogroup(t.ranksRdd).flatMap { case (repo, (files, ranks)) =>
      val rank = if (ranks.isEmpty) DefaultRank else ranks.head
      files.map { case (path, size) => TopFile(repo, path, size, rank) }
    }
    joined.takeOrdered(top)(topFileOrder).toSeq
  }

  def topFilesBroadcast(t: Tables, threshold: Long, top: Int): Seq[TopFile] = {
    val ranks = t.filesRdd.sparkContext.broadcast(t.ranksRdd.collect().toMap)

    t.filesRdd.filter(f => f.sizeBytes > threshold).
      map(f => TopFile(f.repo, f.path, f.sizeBytes, ranks.value.getOrElse(f.repo, DefaultRank))).
      takeOrdered(top)(topFileOrder).toSeq
  }

  def topFilesSql(t: Tables, threshold: Long, top: Int): Seq[TopFile] = {
    SqlQueries.run(t, SqlQueries.topFiles(threshold, top)).collect().
      map(row => TopFile(row.getString(0), row.getString(1), row.getLong(2), row.getDouble(3))).toSeq
  }
}

//the sql texts; spark picks the join strategy (broadcast hash join or sort merge join)
object SqlQueries {
  val licenseExpr = "coalesce(nullif(r.license, ''), 'UNKNOWN')"

  def run(t: Tables, query: String): DataFrame = {
    t.filesDf.createOrReplaceTempView("files")
    t.reposDf.createOrReplaceTempView("repos")
    t.ranksDf.createOrReplaceTempView("ranks")
    t.filesDf.sparkSession.sql(query)
  }

  def licenseCounts: String = {
    "SELECT " + licenseExpr + " AS license, count(*) AS n_files " +
    "FROM files f LEFT JOIN repos r ON f.repo = r.repo " +
    "GROUP BY " + licenseExpr
  }

  def repoStats(top: Int): String = {
    "SELECT s.repo, s.bytes, s.n_files, coalesce(k.pagerank, 0.0) AS repo_rank " +
    "FROM (SELECT repo, sum(sizeBytes) AS bytes, count(*) AS n_files FROM files GROUP BY repo) s " +
    "LEFT JOIN ranks k ON s.repo = k.repo " +
    "ORDER BY repo_rank DESC, s.repo ASC LIMIT " + top
  }

  def langLicense: String = {
    "SELECT coalesce(nullif(f.lang, ''), 'unknown') AS lang, " + licenseExpr + " AS license, " +
    "count(*) AS n_files, sum(f.sizeBytes) AS total_bytes " +
    "FROM files f LEFT JOIN repos r ON f.repo = r.repo " +
    "GROUP BY coalesce(nullif(f.lang, ''), 'unknown'), " + licenseExpr
  }

  def topFiles(threshold: Long, top: Int): String = {
    "SELECT f.repo, f.path, f.sizeBytes, coalesce(k.pagerank, 0.0) AS repo_rank " +
    "FROM files f LEFT JOIN ranks k ON f.repo = k.repo " +
    "WHERE f.sizeBytes > " + threshold + " " +
    "ORDER BY repo_rank DESC, f.repo ASC, f.path ASC LIMIT " + top
  }

  //file level rows with license and repo rank, for the index and server jobs
  def enriched: String = {
    "SELECT f.repo, f.path, f.sha, f.lang, f.sizeBytes, " + licenseExpr + " AS license, " +
    "coalesce(k.pagerank, 0.0) AS repo_rank " +
    "FROM files f LEFT JOIN repos r ON f.repo = r.repo LEFT JOIN ranks k ON f.repo = k.repo"
  }

  //per repo totals joined to the license and the rank
  def repoStatsFull: String = {
    "SELECT s.repo, " + licenseExpr + " AS license, s.n_files, s.bytes, coalesce(k.pagerank, 0.0) AS repo_rank " +
    "FROM (SELECT repo, sum(sizeBytes) AS bytes, count(*) AS n_files FROM files GROUP BY repo) s " +
    "LEFT JOIN repos r ON s.repo = r.repo LEFT JOIN ranks k ON s.repo = k.repo " +
    "ORDER BY repo_rank DESC, s.repo ASC"
  }
}
