package ca.uwaterloo.ursa.index

import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files

import org.apache.spark.SparkConf
import org.apache.spark.sql.SparkSession
import org.scalatest.funsuite.AnyFunSuite

class CompressionStudyLabelSpec extends AnyFunSuite {

  test("--label is the input field of compression.json, the index directory is the default") {
    val work = Files.createTempDirectory("ursa-compression-label").toFile.getAbsolutePath
    val spark = SparkSession.builder().config(new SparkConf().setAppName("label").setMaster("local[2]")).getOrCreate()
    spark.sparkContext.setLogLevel("warn")
    ToyCorpus.writeParquet(spark, work, ToyCorpus.files(10, 3L))
    spark.stop()
    val index = work + "/index"
    BuildIndex.main(Array("--input", work, "--output", index, "--partitions", "2", "--strategy", "streaming"))

    def read(path: String): String = new String(Files.readAllBytes(new File(path).toPath), StandardCharsets.UTF_8)
    val labelled = work + "/labelled.json"
    val plain = work + "/plain.json"
    CompressionStudy.main(Array("--input", index, "--output", labelled, "--label", "corpus-x"))
    CompressionStudy.main(Array("--input", index, "--output", plain))
    assert(read(labelled).startsWith("{\"input\":\"corpus-x\","))
    assert(read(plain).startsWith("{\"input\":\"" + BuildIndex.escapeJson(index) + "\","))
  }
}
