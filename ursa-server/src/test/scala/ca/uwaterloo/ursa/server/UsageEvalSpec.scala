package ca.uwaterloo.ursa.server

import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files

import ca.uwaterloo.ursa.common.ImportCodec
import ca.uwaterloo.ursa.common.ImportDecl
import org.scalatest.funsuite.AnyFunSuite

class UsageEvalSpec extends AnyFunSuite {

  private def questionsFile(json: String): File = {
    val file = File.createTempFile("questions", ".json")
    Files.write(file.toPath, json.getBytes(StandardCharsets.UTF_8))
    file
  }

  private def question(id: Int, cls: String, answers: (String, String, String)*): String = {
    Json.write(Map("id" -> id, "question" -> ("How do people use " + cls + "?"), "class" -> cls,
      "answers" -> answers.map { case (repo, path, why) => Map("repo" -> repo, "path" -> path, "why" -> why) }))
  }

  private val index = FixtureIndex.create(FixtureIndex.tempDir())
  private val parser = ("mit/tools", "tools/Parser.java", "builds a Token")
  private val lexer = ("mit/tools", "tools/Lexer.scala", "returns a Token")

  private def problemsOf(json: String, count: Int): Seq[String] =
    UsageEval.run(index, questionsFile(json), 10, count).left.getOrElse(Seq.empty)

  test("score and totals for a first place hit, a lower hit and a miss") {
    val ranked = Seq(("r", "a"), ("r", "b"), ("r", "c"))
    val first = UsageEval.score(ranked, Set(("r", "a"), ("r", "z")), 3)
    val lower = UsageEval.score(ranked, Set(("r", "c")), 3)
    val miss = UsageEval.score(ranked, Set(("other", "a")), 3)
    assert(first == UsageEval.Score(1, 2, Some(1)))
    assert(lower == UsageEval.Score(1, 1, Some(3)))
    assert(miss == UsageEval.Score(0, 1, None))

    val totals = UsageEval.totals(Seq(first, lower, miss))
    assert(totals.hit == 2)
    assert(math.abs(totals.meanShare - (0.5 + 1.0 + 0.0) / 3) < 1e-9)
    assert(math.abs(totals.meanReciprocalRank - (1.0 + 1.0 / 3 + 0.0) / 3) < 1e-9)
  }

  test("files ranked below k do not count") {
    val ranked = Seq(("r", "a"), ("r", "b"))
    assert(UsageEval.score(ranked, Set(("r", "b")), 1) == UsageEval.Score(0, 1, None))
  }

  test("run searches the class name on the fixture index") {
    val json = "[" + question(1, "HttpClient", ("apache/commons", "src/Http.java", "declares it")) + "," +
      question(2, "Token", parser, lexer) + "]"
    val results = UsageEval.run(index, questionsFile(json), 10, 2).right.get
    assert(results.map(_._2) == Seq(UsageEval.Score(1, 1, Some(1)), UsageEval.Score(2, 2, Some(1))))
    assert(UsageEval.report(results, 10).contains("questions with a hit in the top 10: 2 of 2"))
  }

  test("usages scores the files that import the class and saves the chosen name") {
    val parserDoc = FixtureIndex.docs.find(_.path == "tools/Parser.java").get
    val withImports = FixtureIndex.create(FixtureIndex.tempDir(),
      imports = Some(Seq((parserDoc, ImportDecl(ImportCodec.exact, "x.Token", "Token", 1, 1)))))
    val json = "[" + question(1, "Token", parser, lexer) + "]"
    val rows = UsageEval.runRows(withImports, questionsFile(json), 10, 1, UsageEval.usagesMethod).right.get
    assert(rows.map(r => (r.score, r.name)) == Seq((UsageEval.Score(1, 2, Some(1)), Some("x.Token"))))
    val saved = Json.parse(UsageEval.toJson(rows, "fixture", UsageEval.usagesMethod, 10)).asInstanceOf[Map[String, Any]]
    assert(saved("label") == "fixture" && saved("method") == "usages" && saved("questionsWithHit") == 1.0)
    assert(saved("questions").asInstanceOf[Seq[Map[String, Any]]].head("name") == "x.Token")
  }

  test("usages on an index without import data is a problem") {
    val json = "[" + question(1, "Token", parser) + "]"
    val result = UsageEval.runRows(index, questionsFile(json), 10, 1, UsageEval.usagesMethod)
    assert(result.left.get.head.contains("no import data"))
  }

  test("a made up path is named and rejected") {
    val json = "[" + question(1, "Token", ("mit/tools", "tools/NoSuch.java", "made up")) + "]"
    assert(problemsOf(json, 1) == Seq("question 1: not in the index: mit/tools tools/NoSuch.java"))
  }

  test("every problem is reported") {
    val json = "[" +
      question(1, "Token", ("apache/commons", "src/Util.java", "no such class here")) + "," +
      question(1, "Token", ("mit/tools", "tools/Parser.java", " ")) + "," +
      question(3, "Token") + "," +
      question(4, "Token", parser, parser) + "]"
    val problems = problemsOf(json, 20)
    Seq("expected 20 questions, found 4", "question 1: id is repeated",
      "question 1: class name Token is not in apache/commons src/Util.java",
      "question 1: empty why for mit/tools tools/Parser.java", "question 3: no answers",
      "question 4: listed twice: mit/tools tools/Parser.java").foreach(p => assert(problems.contains(p), p))
    assert(problems.size == 6)
  }

  test("a badly formed file is a problem, not a crash") {
    assert(problemsOf("[{\"id\": 1}]", 1).head.startsWith("cannot read "))
    assert(problemsOf("not json", 1).head.startsWith("cannot read "))
  }

  test("the checked in question set is well formed") {
    val file = new File("../eval/usage-questions/questions.json")
    val questions = UsageEval.loadQuestions(file)
    assert(questions.map(_.id) == (1 to 20))
    questions.foreach(q => {
      assert(q.answers.size >= 3 && q.answers.size <= 5, q.cls)
      assert(q.answers.map(_.repo).distinct.size >= 2, q.cls)
      assert(q.answers.forall(_.why.trim.nonEmpty), q.cls)
    })
  }
}
