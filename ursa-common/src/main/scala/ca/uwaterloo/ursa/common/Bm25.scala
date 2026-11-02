package ca.uwaterloo.ursa.common

//bm25 scoring as pure functions
object Bm25 {

  //inverse document frequency, n is the number of documents, df the documents holding the term
  def idf(n: Long, df: Long): Double = {
    math.log(1.0 + (n - df + 0.5) / (df + 0.5))
  }

  //score of one term in one document
  def score(tf: Int, docLen: Int, avgDocLen: Double, idf: Double,
            k1: Double = 1.2, b: Double = 0.75): Double = {
    val lengthNorm = 1.0 - b + b * docLen / avgDocLen
    val numerator = tf * (k1 + 1.0)
    val denominator = tf + k1 * lengthNorm
    idf * numerator / denominator
  }
}
