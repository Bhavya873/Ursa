package ca.uwaterloo.ursa.joins

import org.apache.hadoop.conf.Configuration
import org.apache.hadoop.fs.Path
import org.apache.spark.rdd.RDD
import org.apache.spark.sql.DataFrame

//rows of the three input tables (the corpus content column is not needed by any join)
case class FileRec(repo: String, path: String, sha: String, lang: String, sizeBytes: Long)
case class RepoRec(repo: String, license: String, fileCount: Long, totalBytes: Long)

//the same three tables twice: as rdds (for cogroup and broadcast) and as dataframes (for spark sql)
case class Tables(
  filesRdd: RDD[FileRec], reposRdd: RDD[RepoRec], ranksRdd: RDD[(String, Double)],
  filesDf: DataFrame, reposDf: DataFrame, ranksDf: DataFrame)

//answers of the four questions; every field is a string, long or double so equality is exact
case class LicenseCount(license: String, files: Long)
case class RepoStat(repo: String, bytes: Long, files: Long, rank: Double)
case class LangLicenseStat(lang: String, license: String, files: Long, totalBytes: Long) {
  //average file size, always computed from the two long sums so every strategy agrees bit for bit
  def avgBytes: Double = totalBytes.toDouble / files
}
case class TopFile(repo: String, path: String, sizeBytes: Long, rank: Double)

object JoinDefaults {
  //left join semantics: a file whose repo has no metadata row or no rank row is kept with these values
  val UnknownLicense = "UNKNOWN"
  val UnknownLang = "unknown"
  val DefaultRank = 0.0

  //null and empty string both mean missing (a text export cannot tell them apart)
  def orElse(value: String, default: String): String = {
    if (value == null || value.isEmpty) default else value
  }
}

object FsUtil {
  //deletes the output path first, as in the course assignments
  def deleteIfExists(conf: Configuration, pathName: String) {
    val path = new Path(pathName)
    val fs = path.getFileSystem(conf)
    if (fs.exists(path)) {
      fs.delete(path, true)
    }
  }
}
