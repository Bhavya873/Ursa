package ca.uwaterloo.ursa.server

import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files

import org.scalatest.funsuite.AnyFunSuite

class SearchSpeedSpec extends AnyFunSuite {

  private def write(text: String): File = {
    val file = new File(FixtureIndex.tempDir(), "input")
    Files.write(file.toPath, text.getBytes(StandardCharsets.UTF_8))
    file
  }

  private val questions = write(
    "[{\"id\":1,\"question\":\"q\",\"class\":\"Token\",\"answers\":[]}," +
      "{\"id\":2,\"question\":\"q\",\"class\":\"HttpClient\",\"answers\":[]}]")
  private val words = write("# a comment\nthe\nString\nToken\n")
  private val phraseQueries = write("\"new Token\"\n\"the\"\n")
  private val sets = SearchSpeed.querySets(questions, words, phraseQueries)

  private def indexDir(): File =
    FixtureIndex.create(FixtureIndex.tempDir(), imports = Some(Seq.empty))

  private def read(file: File): String = new String(Files.readAllBytes(file.toPath), StandardCharsets.UTF_8)

  private def fields(value: Any): Map[String, Any] = value.asInstanceOf[Map[String, Any]]

  private def header(commit: String): Map[String, Any] = Map("commit" -> commit, "chip" -> "c", "numDocs" -> 5)

  private def repeated(number: Int, p95: Double, hash: String = "h"): Map[String, Any] = Map(
    "repeat" -> number,
    "kinds" -> SearchSpeed.kinds.map(kind =>
      kind -> Map("p50Ms" -> 1.0, "p95Ms" -> p95, "answersSha256" -> hash)).toMap)

  //a document with three repeats in each section, built the way the runs build it
  private def measured(old: Seq[Double], now: Seq[Double], nowHash: String = "h"): Map[String, Any] = {
    val runs = old.zipWithIndex.map { case (ms, i) => (SearchSpeed.before, "a", repeated(i + 1, ms)) } ++
      now.zipWithIndex.map { case (ms, i) => (SearchSpeed.after, "b", repeated(i + 1, ms, nowHash)) }
    runs.foldLeft(Map.empty[String, Any]) { case (document, (phase, commit, run)) =>
      //through text and back, as between two jvms
      val saved = fields(Json.parse(Json.write(document)))
      SearchSpeed.addRepeat(saved, phase, header(commit), run)
    }
  }

  private def p95Of(document: Map[String, Any]): Map[String, Any] =
    fields(fields(fields(document("comparison"))(SearchSpeed.search))("p95Ms"))

  test("each kind gets its own queries") {
    assert(sets == Seq(
      SearchSpeed.search -> Seq("Token", "HttpClient", "the", "String"),
      SearchSpeed.phrases -> Seq("\"Token\"", "\"HttpClient\"", "\"the\"", "\"String\"", "\"new Token\""),
      SearchSpeed.usages -> Seq("Token", "HttpClient", "String")))
  }

  test("a gain counts only when it is larger than the spread of the repeats") {
    val clear = p95Of(measured(Seq(100.0, 104.0, 102.0), Seq(50.0, 51.0, 56.0)))
    assert(clear("before") == 102.0 && clear("after") == 51.0)
    assert(clear("gain") == 51.0 && clear("spread") == 6.0)
    assert(clear("gainLargerThanSpread") == true)
    val noise = p95Of(measured(Seq(100.0, 130.0, 110.0), Seq(90.0, 100.0, 95.0)))
    assert(noise("gain") == 15.0 && noise("spread") == 30.0)
    assert(noise("gainLargerThanSpread") == false)
    val slower = p95Of(measured(Seq(10.0, 10.0, 10.0), Seq(12.0, 12.0, 12.0)))
    assert(slower("gainLargerThanSpread") == false)
  }

  test("the comparison says whether the answers stayed the same") {
    def matches(document: Map[String, Any]): Any =
      fields(fields(document("comparison"))(SearchSpeed.usages))("answersMatch")
    assert(matches(measured(Seq(2.0, 2.0, 2.0), Seq(1.0, 1.0, 1.0))) == true)
    assert(matches(measured(Seq(2.0, 2.0, 2.0), Seq(1.0, 1.0, 1.0), "other")) == false)
  }

  test("repeat 1 starts its section again and keeps the other one") {
    val both = measured(Seq(2.0, 2.0, 2.0), Seq(1.0, 1.0, 1.0))
    val again = SearchSpeed.addRepeat(both, SearchSpeed.after, header("c"), repeated(1, 1.0))
    assert(again(SearchSpeed.before) == both(SearchSpeed.before))
    assert(fields(again(SearchSpeed.after))("commit") == "c")
    assert(fields(again(SearchSpeed.after))("repeats").asInstanceOf[Seq[Any]].size == 1)
    assert(!again.contains("comparison"))
  }

  test("sections from different machines are not compared") {
    val both = measured(Seq(2.0, 2.0, 2.0), Seq(1.0, 1.0, 1.0))
    val moved = both + (SearchSpeed.after -> (fields(both(SearchSpeed.after)) + ("chip" -> "other")))
    assert(SearchSpeed.compare(moved).isEmpty)
    assert(SearchSpeed.compare(both).isDefined)
  }

  test("a repeat that does not belong to its section is refused") {
    def refused(document: Map[String, Any], commit: String, run: Map[String, Any]): String =
      intercept[IllegalArgumentException] {
        SearchSpeed.addRepeat(document, SearchSpeed.before, header(commit), run)
      }.getMessage
    val one = SearchSpeed.addRepeat(Map.empty, SearchSpeed.before, header("a"), repeated(1, 1.0))
    assert(refused(Map.empty, "a", repeated(2, 1.0)).contains("needs repeat 1"))
    assert(refused(one, "a", repeated(3, 1.0)).contains("cannot be added"))
    assert(refused(one, "b", repeated(2, 1.0)).contains("commit"))
    assert(refused(one, "a", repeated(2, 1.0, "other")).contains("answers differ"))
  }

  test("three runs on an index give all kinds, stable answers and no local path") {
    val index = indexDir()
    val output = new File(FixtureIndex.tempDir(), "speed.json")
    (1 to SearchSpeed.repeatCount).foreach(repeat =>
      SearchSpeed.run(index, sets, SearchSpeed.before, repeat, "abc", "chip", output, 1))
    val text = read(output)
    val section = fields(fields(Json.parse(text))(SearchSpeed.before))
    val repeats = section("repeats").asInstanceOf[Seq[Any]].map(fields)
    assert(repeats.size == 3)
    assert(section("commit") == "abc" && section("numDocs") == 5.0 && section("index") == index.getName)
    val kinds = fields(repeats.head("kinds"))
    assert(kinds.keySet == SearchSpeed.kinds.toSet)
    val searched = fields(kinds(SearchSpeed.search))("queries").asInstanceOf[Seq[Any]].map(fields)
    assert(searched.find(_("query") == "Token").exists(_("total") == 2.0))
    assert(!text.contains(index.getParent) && !text.contains(System.getProperty("user.home")))
  }

  test("the answer hash follows what a search returns") {
    val searcher = new Searcher(IndexStore.load(indexDir()), 1.0)
    val answer = searcher.search("token")
    assert(SearchSpeed.hashAnswers(Seq(answer)) == SearchSpeed.hashAnswers(Seq(searcher.search("token"))))
    val reordered = answer.copy(hits = answer.hits.reverse)
    assert(SearchSpeed.hashAnswers(Seq(answer)) != SearchSpeed.hashAnswers(Seq(reordered)))
  }

  test("bad input is named") {
    def message(body: => Unit): String = intercept[IllegalArgumentException](body).getMessage
    assert(message(SearchSpeed.querySets(write("nonsense"), words, phraseQueries)).contains("cannot read"))
    assert(message(SearchSpeed.querySets(write("[]"), write(""), write(""))).contains("no queries"))
    val output = new File(FixtureIndex.tempDir(), "speed.json")
    def runOn(index: File, out: File): Unit =
      SearchSpeed.run(index, sets, SearchSpeed.before, 1, "abc", "chip", out, 1)
    assert(message(runOn(FixtureIndex.create(FixtureIndex.tempDir()), output)).contains("no import data"))
    assert(message(runOn(indexDir(), write("[1]"))).contains("must hold a JSON object"))
    assert(message(runOn(indexDir(), write("{\"after\":{}}"))).contains("without a list of repeats"))
    assert(!output.exists())
  }
}
