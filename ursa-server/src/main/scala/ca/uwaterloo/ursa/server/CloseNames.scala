package ca.uwaterloo.ursa.server

import java.util.Locale

//spelling distance for "close names" when a search finds nothing
//the rule and its limits are written down in docs/DECISIONS.md
object CloseNames {

  //how far off a name may be: nothing under three characters or without a letter
  def allowed(name: String): Int =
    if (name.length < 3 || !name.exists(_.isLetter)) 0 else if (name.length <= 5) 1 else 2

  //edit distance ignoring capitals, where swapping two neighbouring characters is one edit
  def distance(first: String, second: String): Int = {
    val a = first.toLowerCase(Locale.ROOT)
    val b = second.toLowerCase(Locale.ROOT)
    //three rows of the table: two back, one back and the one being filled
    var before = new Array[Int](b.length + 1)
    var previous = Array.tabulate(b.length + 1)(identity)
    var current = new Array[Int](b.length + 1)
    for (i <- 1 to a.length) {
      current(0) = i
      for (j <- 1 to b.length) {
        val change = if (a(i - 1) == b(j - 1)) 0 else 1
        var best = math.min(math.min(previous(j) + 1, current(j - 1) + 1), previous(j - 1) + change)
        if (i > 1 && j > 1 && a(i - 1) == b(j - 2) && a(i - 2) == b(j - 1)) best = math.min(best, before(j - 2) + 1)
        current(j) = best
      }
      val spare = before
      before = previous
      previous = current
      current = spare
    }
    previous(b.length)
  }

  //the candidates close enough to name, with their distance, in no set order
  def within(name: String, candidates: Iterable[String]): Seq[(String, Int)] = {
    val limit = allowed(name)
    if (limit == 0) {
      Seq.empty
    } else {
      //a length difference over the limit cannot be close, so most candidates are never compared
      candidates.iterator.filter(c => math.abs(c.length - name.length) <= limit)
        .map(c => (c, distance(name, c))).filter(_._2 <= limit).toList
    }
  }
}
