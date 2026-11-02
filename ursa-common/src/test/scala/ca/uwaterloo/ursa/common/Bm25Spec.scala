package ca.uwaterloo.ursa.common

import org.scalatest.funsuite.AnyFunSuite

class Bm25Spec extends AnyFunSuite {

  val tolerance = 1e-9

  test("idf of a term in one of one documents is ln(4/3)") {
    //(1 - 1 + 0.5) / (1 + 0.5) = 1/3
    assert(math.abs(Bm25.idf(1, 1) - 0.28768207245178096) < tolerance)
  }

  test("idf of a term in one of three documents is ln(8/3)") {
    //(3 - 1 + 0.5) / (1 + 0.5) = 5/3, then 1 + 5/3 = 8/3
    assert(math.abs(Bm25.idf(3, 1) - 0.9808292530117262) < tolerance)
  }

  test("rarer terms have larger idf") {
    assert(Bm25.idf(1000, 2) > Bm25.idf(1000, 500))
  }

  test("idf stays positive when the term is in every document") {
    assert(Bm25.idf(10, 10) > 0.0)
  }

  test("score with tf 1 and average length equals idf") {
    //numerator 1 * 2.2, denominator 1 + 1.2 * 1 = 2.2
    assert(math.abs(Bm25.score(1, 100, 100.0, 2.0) - 2.0) < tolerance)
  }

  test("score with tf 2 and average length") {
    //2 * 2.2 / (2 + 1.2) = 1.375
    assert(math.abs(Bm25.score(2, 50, 50.0, 1.0) - 1.375) < tolerance)
  }

  test("score with a document twice the average length") {
    //norm = 1 - 0.75 + 0.75 * 2 = 1.75, denominator = 1 + 1.2 * 1.75 = 3.1
    //score = 2.2 / 3.1
    assert(math.abs(Bm25.score(1, 200, 100.0, 1.0) - 2.2 / 3.1) < tolerance)
  }

  test("custom k1 and b") {
    //k1 = 2, b = 0 means no length normalisation, 3 * 3 / (3 + 2) = 1.8
    assert(math.abs(Bm25.score(3, 999, 10.0, 1.0, 2.0, 0.0) - 1.8) < tolerance)
  }

  test("longer documents score lower for the same tf") {
    assert(Bm25.score(3, 50, 100.0, 1.0) > Bm25.score(3, 400, 100.0, 1.0))
  }
}
