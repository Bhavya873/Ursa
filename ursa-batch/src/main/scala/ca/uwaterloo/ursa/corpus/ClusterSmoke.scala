package ca.uwaterloo.ursa.corpus

import ca.uwaterloo.ursa.{Conf, Config}
import org.apache.hadoop.fs.Path
import org.apache.log4j._
import org.apache.spark.SparkContext

//cluster smoke test: writes text to hdfs from the executors, reads it back and prints which hosts ran tasks
object ClusterSmoke {
  val log = Logger.getLogger(getClass().getName())

  def main(argv: Array[String]): Unit = {
    val args = new Conf(argv)

    log.info("Input: " + args.input())
    log.info("Output: " + args.output())

    val conf = Config.sparkConf("ClusterSmoke", args)
    val sc = new SparkContext(conf)
    sc.setLogLevel("warn")

    //delete the output first
    val outputDir = new Path(args.output())
    outputDir.getFileSystem(sc.hadoopConfiguration).delete(outputDir, true)

    //write from many tasks so both workers take part
    val hosts = sc.parallelize(1 to 40, 8).map(i => java.net.InetAddress.getLocalHost.getHostName + "\t" + i)
    hosts.saveAsTextFile(args.output())

    //read it back and count lines per host
    val perHost = sc.textFile(args.output()).map(line => (line.split("\t")(0), 1)).reduceByKey(_ + _).collect()
    perHost.foreach { case (host, count) => println("SMOKE host " + host + " lines " + count) }
    println("SMOKE total " + perHost.map(_._2).sum)
    sc.stop()
  }
}
