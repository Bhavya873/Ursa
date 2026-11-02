package ca.uwaterloo.ursa.batch

import org.apache.spark.{SparkConf, SparkContext}
import org.scalatest.funsuite.AnyFunSuite

class SmokeSpec extends AnyFunSuite {
  test("spark local mode counts words") {
    val sc = new SparkContext(new SparkConf().setAppName("smoke").setMaster("local[2]"))
    sc.setLogLevel("warn")
    val counts = sc.parallelize(Seq("a b a", "b a")).flatMap(_.split(" ")).map((_, 1)).reduceByKey(_ + _).collect().toMap
    sc.stop()
    assert(counts == Map("a" -> 3, "b" -> 2))
  }
}
