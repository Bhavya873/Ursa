package ca.uwaterloo.ursa

import org.apache.spark.SparkConf
import org.rogach.scallop._

//options shared by the ursa spark jobs (same idea as course a2 Config.scala)
class Conf(args: Seq[String]) extends ScallopConf(args) {
  mainOptions = Seq(input, output)
  val input = opt[String](descr = "input path", required = true)
  val output = opt[String](descr = "output path", required = true)
  val stats = opt[String](descr = "local path of the stats json written by the driver", required = false, default = Some("results/corpus-stats.json"))
  val permissiveOnly = opt[Boolean](descr = "CorpusBuilder and MergeCorpus: drop the files of repos whose licence is not Apache-2.0, MIT or BSD (a repo with no licence file, none, or an unrecognised one, other, is dropped too)", required = false, default = Some(false))
  val singleRepo = opt[Boolean](descr = "CorpusBuilder: the input folder is one project, named after the folder, instead of input/owner/repo", required = false, default = Some(false))
  val numExecutors = opt[Int](descr = "number of executors", required = false)
  val executorCores = opt[Int](descr = "number of executor cores", required = false)
  val executorMemory = opt[String](descr = "executor memory", required = false)
  verify()
}

object Config {
  //builds a SparkConf and applies the executor options only when they were supplied
  def sparkConf(appName: String, args: Conf): SparkConf = {
    val conf = new SparkConf().setAppName(appName)
    if (args.numExecutors.isSupplied) {
      conf.set("spark.executor.instances", args.numExecutors().toString)
    }
    if (args.executorCores.isSupplied) {
      conf.set("spark.executor.cores", args.executorCores().toString)
    }
    if (args.executorMemory.isSupplied) {
      conf.set("spark.executor.memory", args.executorMemory())
    }
    conf
  }
}
