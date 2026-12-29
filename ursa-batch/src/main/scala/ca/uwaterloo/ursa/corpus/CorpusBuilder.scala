package ca.uwaterloo.ursa.corpus

import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path => LocalPath, Paths, StandardCopyOption}
import java.security.MessageDigest

import ca.uwaterloo.ursa.{Conf, Config}
import org.apache.hadoop.fs.Path
import org.apache.log4j._
import org.apache.spark.SparkContext
import org.apache.spark.sql.SparkSession

//one row of the corpus; reason is empty when the file is kept
case class Candidate(repo: String, path: String, sha: String, lang: String, sizeBytes: Long, content: String, reason: String)

//output rows
case class CorpusRow(repo: String, path: String, sha: String, lang: String, sizeBytes: Long, content: String)
//headSha and lastCommit come from the clone, so a deleted clone can be made again at the same commit
case class RepoRow(repo: String, license: String, fileCount: Long, totalBytes: Long, headSha: String, lastCommit: String)

//a repo left out of the corpus because of its licence, with the files it had after the skip rules
case class ExcludedRepo(repo: String, license: String, files: Long)

object CorpusBuilder {
  val log = Logger.getLogger(getClass().getName())

  val maxFileBytes = 1024 * 1024
  val skippedDirs = Set("vendor", "node_modules", "target", "build")
  val generatedMarkers = Seq("Code generated", "DO NOT EDIT", "@generated")

  //gets the language of a path from its extension, empty when it is not java or scala
  def getLang(path: String): String = {
    if (path.endsWith(".java")) {
      "java"
    } else if (path.endsWith(".scala")) {
      "scala"
    } else {
      ""
    }
  }

  //true when any directory of the relative path is one we skip
  def inSkippedDir(path: String): Boolean = {
    val dirs = path.split("/").dropRight(1)
    dirs.exists(dir => skippedDirs.contains(dir))
  }

  //a null byte in the content means binary
  def isBinary(bytes: Array[Byte]): Boolean = {
    bytes.contains(0.toByte)
  }

  //generated code says so in its header
  def isGenerated(text: String): Boolean = {
    val header = text.take(1024)
    generatedMarkers.exists(marker => header.contains(marker))
  }

  //minified code has very long lines
  def isMinified(text: String): Boolean = {
    val lines = text.split("\n")
    if (lines.isEmpty) return false
    val longest = lines.map(_.length).max
    val avg = text.length / lines.length
    longest > 2000 || (text.length > 1000 && avg > 200)
  }

  //the rules that need only the path and size, so a skipped file is never read; empty string means read it
  def skipWithoutReading(path: String, sizeBytes: Long): String = {
    if (inSkippedDir(path)) {
      "excludedDir"
    } else if (getLang(path) == "") {
      "otherExtension"
    } else if (sizeBytes > maxFileBytes) {
      "tooLarge"
    } else {
      ""
    }
  }

  //the rules that need the content, empty string means keep
  def skipForContent(bytes: Array[Byte]): String = {
    if (isBinary(bytes)) {
      "binary"
    } else {
      val text = new String(bytes, StandardCharsets.UTF_8)
      if (isGenerated(text)) {
        "generated"
      } else if (isMinified(text)) {
        "minified"
      } else {
        ""
      }
    }
  }

  //sha-256 of the bytes as hex
  def sha256(bytes: Array[Byte]): String = {
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
    digest.map(b => "%02x".format(b)).mkString
  }

  //guesses an spdx style id from licence text
  def detectLicense(text: String): String = {
    //licence files wrap lines and use double spaces, so every run of whitespace counts as one space
    val lower = text.toLowerCase.replaceAll("\\s+", " ")
    if (lower.contains("apache license") && lower.contains("version 2.0")) {
      "Apache-2.0"
    } else if (lower.contains("permission is hereby granted, free of charge")) {
      "MIT"
    } else if (lower.contains("redistribution and use in source and binary forms")) {
      "BSD"
    } else {
      "other"
    }
  }

  //licence of a clone from its top level licence files: none when there is no such file; with several files
  //(dual licensed repos, e.g. LICENSE-APACHE and LICENSE-MIT) the first permissive one in name order, else the first file's
  //only Apache-2.0, MIT and BSD count as permissive, so none and other are excluded by --permissive-only
  def repoLicense(repoDir: File): String = {
    val files = repoDir.listFiles()
    val licenseFiles = if (files == null) Array[File]() else files.filter { f =>
      val name = f.getName.toUpperCase
      f.isFile && (name.startsWith("LICENSE") || name.startsWith("LICENCE") || name.startsWith("COPYING"))
    }.sortBy(_.getName)
    if (licenseFiles.isEmpty) {
      "none"
    } else {
      //a licence that cannot be read is an unrecognised one, so --permissive-only leaves the repo out
      val detected = licenseFiles.map(f => ifReadable(f.toPath)(Files.readAllBytes(f.toPath)).map(b => detectLicense(new String(b, StandardCharsets.UTF_8))).getOrElse("other")).toSeq
      detected.find(MergeCorpus.permissiveLicenses.contains).getOrElse(detected.head)
    }
  }

  //head commit sha and its committer date (iso 8601) of a clone, both empty when git cannot say
  def repoCommit(repoDir: File): (String, String) = {
    val gitDir = new File(repoDir, ".git")
    if (!gitDir.exists()) {
      ("", "")
    } else {
      try {
        val process = new ProcessBuilder("git", "--git-dir=" + gitDir.getAbsolutePath, "log", "-1", "--format=%H%n%cI")
          .redirectErrorStream(true).start()
        val output = scala.io.Source.fromInputStream(process.getInputStream, "UTF-8").getLines().toSeq
        if (process.waitFor() == 0 && output.length == 2) (output(0).trim, output(1).trim) else ("", "")
      } catch {
        case _: java.io.IOException => ("", "")
      }
    }
  }

  //repos are two levels down: input/owner/repo
  def listRepos(input: String): Array[(String, String)] = {
    val owners = Option(new File(input).listFiles()).getOrElse(Array[File]()).filter(_.isDirectory).sortBy(_.getName)
    owners.flatMap { owner =>
      val repos = Option(owner.listFiles()).getOrElse(Array[File]()).filter(_.isDirectory).sortBy(_.getName)
      repos.map(repo => (owner.getName + "/" + repo.getName, repo.getAbsolutePath))
    }
  }

  //the input folder itself as the only repo, named after the folder
  def singleRepo(input: String): (String, String) = {
    val folder = Paths.get(input).toAbsolutePath.normalize
    (folder.getFileName.toString, folder.toString)
  }

  //all regular files of a repo as relative paths, without walking .git
  def listFiles(dir: File, prefix: String): Seq[String] = {
    val children = Option(dir.listFiles()).getOrElse(Array[File]()).sortBy(_.getName)
    children.toSeq.flatMap { child =>
      val rel = if (prefix == "") child.getName else prefix + "/" + child.getName
      if (Files.isSymbolicLink(child.toPath)) {
        Seq()
      } else if (child.isDirectory) {
        if (child.getName == ".git") Seq() else listFiles(child, rel)
      } else {
        Seq(rel)
      }
    }
  }

  //none, with a warning, when the file system refuses, so one locked file does not stop the job
  private def ifReadable[T](file: LocalPath)(read: => T): Option[T] = {
    try {
      Some(read)
    } catch {
      case e: IOException =>
        log.warn("Cannot read " + file + ": " + e)
        None
    }
  }

  //reads every file of one repo and says whether it is kept
  def readRepo(repo: String, repoDir: String): Seq[Candidate] = {
    listFiles(new File(repoDir), "").map { rel =>
      val file = Paths.get(repoDir, rel)
      //a folder that can be listed but not entered refuses even the size
      val size = ifReadable(file)(Files.size(file))
      def dropped(reason: String): Candidate = Candidate(repo, rel, "", getLang(rel), size.getOrElse(0L), "", reason)
      size match {
        case None => dropped("unreadable")
        case Some(sizeBytes) =>
          val skippedUnread = skipWithoutReading(rel, sizeBytes)
          if (skippedUnread != "") {
            dropped(skippedUnread)
          } else {
            ifReadable(file)(Files.readAllBytes(file)) match {
              case None => dropped("unreadable")
              case Some(bytes) =>
                val reason = skipForContent(bytes)
                if (reason == "") {
                  Candidate(repo, rel, sha256(bytes), getLang(rel), sizeBytes, new String(bytes, StandardCharsets.UTF_8), "")
                } else {
                  dropped(reason)
                }
            }
          }
      }
    }
  }

  //keeps the copy with the smallest repo name, then smallest path
  def pickCopy(a: Candidate, b: Candidate): Candidate = {
    if (Ordering[(String, String)].lteq((a.repo, a.path), (b.repo, b.path))) a else b
  }

  //the entries of the excludedRepos json list (shared with MergeCorpus)
  def excludedJson(excluded: Seq[ExcludedRepo]): String = {
    excluded.sortBy(_.repo).map(e => "\n    {\"repo\": " + CorpusReport.quote(e.repo) + ", \"license\": " + CorpusReport.quote(e.license) + ", \"files\": " + e.files + "}").mkString(",")
  }

  //writes the counts by hand as json; excludedRepos is written only when a repo was excluded, so a build without one is unchanged
  def writeStats(path: String, seen: Long, kept: Long, droppedByReason: Map[String, Long], keptBytes: Long, seenBytes: Long, excluded: Seq[ExcludedRepo] = Seq()): Unit = {
    val reasons = droppedByReason.toSeq.sortBy(_._1).map { case (reason, count) => "    \"" + reason + "\": " + count }.mkString(",\n")
    val excludedPart = if (excluded.isEmpty) "" else ",\n  \"excludedRepos\": [" + excludedJson(excluded) + "\n  ]"
    val json = "{\n  \"filesSeen\": " + seen + ",\n  \"filesKept\": " + kept + ",\n  \"bytesSeen\": " + seenBytes +
      ",\n  \"bytesKept\": " + keptBytes + ",\n  \"filesDropped\": {\n" + reasons + "\n  }" + excludedPart + "\n}\n"
    val file = new File(path)
    if (file.getAbsoluteFile.getParentFile != null) {
      file.getAbsoluteFile.getParentFile.mkdirs()
    }
    //write to a temp file next to it and rename, so a half written stats.json is never seen
    val temp = new File(file.getAbsoluteFile.getParentFile, file.getName + ".tmp")
    Files.write(temp.toPath, json.getBytes(StandardCharsets.UTF_8))
    Files.move(temp.toPath, file.toPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
  }

  //runs the whole job on a spark context; with permissiveOnly the files of repos whose licence is not Apache-2.0, MIT or BSD
  //are dropped before the duplicate check, so a file shared with a permissive repo stays in that repo
  def buildCorpus(sc: SparkContext, input: String, output: String, statsPath: String, permissiveOnly: Boolean = false, oneRepo: Boolean = false): Unit = {
    val outputDir = new Path(output)
    outputDir.getFileSystem(sc.hadoopConfiguration).delete(outputDir, true)

    //one task per repo reads and classifies its files
    val repos = if (oneRepo) Array(singleRepo(input)) else listRepos(input)
    val licenses = repos.map { case (repo, dir) => (repo, repoLicense(new File(dir))) }.toMap
    val excludedLicense = if (permissiveOnly) licenses.filterNot { case (_, license) => MergeCorpus.permissiveLicenses.contains(license) } else Map[String, String]()
    val candidates = sc.parallelize(repos.toSeq, math.max(1, repos.length)).flatMap { case (repo, dir) => readRepo(repo, dir) }.cache()

    //counts of what was seen and why files were dropped
    val seen = candidates.count()
    val seenBytes = candidates.map(_.sizeBytes).fold(0L)(_ + _)
    val droppedByReason = candidates.filter(_.reason != "").map(c => (c.reason, 1L)).reduceByKey(_ + _).collect().toMap

    //files of excluded repos are one more drop reason, so seen = kept + dropped still holds
    val clean = candidates.filter(_.reason == "")
    val excludedFiles = if (excludedLicense.isEmpty) Map[String, Long]() else clean.filter(c => excludedLicense.contains(c.repo)).map(c => (c.repo, 1L)).reduceByKey(_ + _).collectAsMap().toMap
    val excluded = excludedLicense.toSeq.map { case (repo, license) => ExcludedRepo(repo, license, excludedFiles.getOrElse(repo, 0L)) }
    val eligible = if (excludedLicense.isEmpty) clean else clean.filter(c => !excludedLicense.contains(c.repo))

    //drops exact duplicate content across repos
    val unique = eligible.map(c => (c.sha, c)).reduceByKey(pickCopy).values.cache()
    val kept = unique.count()
    val keptBytes = unique.map(_.sizeBytes).fold(0L)(_ + _)
    val duplicates = eligible.count() - kept

    //repo metadata from the clones
    val keptByRepo = unique.map(c => (c.repo, (1L, c.sizeBytes))).reduceByKey((a, b) => (a._1 + b._1, a._2 + b._2)).collectAsMap()
    val repoRows = repos.filterNot { case (repo, _) => excludedLicense.contains(repo) }.map { case (repo, dir) =>
      val (count, bytes) = keptByRepo.getOrElse(repo, (0L, 0L))
      val (headSha, lastCommit) = repoCommit(new File(dir))
      RepoRow(repo, licenses(repo), count, bytes, headSha, lastCommit)
    }.toSeq

    //parquet output
    val spark = SparkSession.builder().config(sc.getConf).getOrCreate()
    import spark.implicits._
    unique.map(c => CorpusRow(c.repo, c.path, c.sha, c.lang, c.sizeBytes, c.content)).toDF()
      .write.parquet(new Path(output, "corpus.parquet").toString)
    repoRows.toDF().write.parquet(new Path(output, "repos.parquet").toString)

    val dropped = droppedByReason + ("duplicate" -> duplicates) ++ (if (excluded.isEmpty) Map[String, Long]() else Map("excludedLicense" -> excluded.map(_.files).sum))
    writeStats(statsPath, seen, kept, dropped, keptBytes, seenBytes, excluded)
    excluded.foreach(e => log.warn("Excluded repo " + e.repo + " (licence " + e.license + "), " + e.files + " files"))
    log.info("Files seen: " + seen + ", kept: " + kept + ", duplicates dropped: " + duplicates)
  }

  def main(argv: Array[String]): Unit = {
    val args = new Conf(argv)

    log.info("Input: " + args.input())
    log.info("Output: " + args.output())
    log.info("Single repo: " + args.singleRepo())

    val conf = Config.sparkConf("CorpusBuilder", args)
    val sc = new SparkContext(conf)
    sc.setLogLevel("warn")

    buildCorpus(sc, args.input(), args.output(), args.stats(), args.permissiveOnly(), args.singleRepo())
    sc.stop()
  }
}
