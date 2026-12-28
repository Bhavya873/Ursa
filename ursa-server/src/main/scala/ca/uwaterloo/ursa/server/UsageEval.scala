package ca.uwaterloo.ursa.server

import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.Locale
import java.util.logging.Logger

import org.rogach.scallop.ScallopConf

//scores search or usages results against the "how do people use X?" question set
//run: java -cp ursa-server/target/ursa-server-1.0.jar ca.uwaterloo.ursa.server.UsageEval --index <dir>
object UsageEval {

  val log: Logger = Logger.getLogger(getClass.getName)

  val questionCount = 20

  val searchMethod = "search"
  val usagesMethod = "usages"

  case class Answer(repo: String, path: String, why: String)

  case class Question(id: Int, question: String, cls: String, answers: Seq[Answer])

  //found and expected count files, firstRank is the 1 based rank of the best expected file in the top k
  case class Score(found: Int, expected: Int, firstRank: Option[Int])

  case class Totals(hit: Int, meanShare: Double, meanReciprocalRank: Double)

  //name is the full class name usages chose, none for search or an unknown class
  case class Row(question: Question, score: Score, name: Option[String])

  class Conf(args: Seq[String]) extends ScallopConf(args) {
    mainOptions = Seq(index, questions, k, method, output, label)
    val index = opt[String](descr = "index directory", required = true)
    val questions = opt[String](descr = "question set json", required = false,
      default = Some("eval/usage-questions/questions.json"))
    val k = opt[Int](descr = "results looked at per question", required = false, default = Some(10))
    val method = opt[String](descr = "search or usages", required = false, default = Some(searchMethod),
      validate = value => value == searchMethod || value == usagesMethod)
    val output = opt[String](descr = "also save the score as json in this file", required = false)
    val label = opt[String](descr = "name of the index, saved in the json", required = false, default = Some(""))
    verify()
  }

  def main(argv: Array[String]): Unit = {
    val args = new Conf(argv)
    log.info("Index: " + args.index())
    log.info("Questions: " + args.questions())
    log.info("K: " + args.k())
    log.info("Method: " + args.method())
    log.info("Output: " + args.output.toOption.getOrElse("none"))
    log.info("Label: " + args.label())

    runRows(new File(args.index()), new File(args.questions()), args.k(), questionCount, args.method()) match {
      case Left(problems) =>
        problems.foreach(p => System.err.println(p))
        sys.exit(1)
      case Right(rows) =>
        System.out.println(report(rows.map(r => (r.question, r.score)), args.k()))
        args.output.toOption.foreach(path => {
          val json = toJson(rows, args.label(), args.method(), args.k())
          Files.write(new File(path).toPath, (json + "\n").getBytes(StandardCharsets.UTF_8))
        })
    }
  }

  //Left holds every problem of the question set, nothing is scored until there are none
  def run(indexDir: File, questionsFile: File, k: Int,
          expectedCount: Int): Either[Seq[String], Seq[(Question, Score)]] = {
    runRows(indexDir, questionsFile, k, expectedCount, searchMethod).right.map(_.map(r => (r.question, r.score)))
  }

  def runRows(indexDir: File, questionsFile: File, k: Int, expectedCount: Int,
              method: String): Either[Seq[String], Seq[Row]] = {
    val questions = try {
      loadQuestions(questionsFile)
    } catch {
      case e: Exception => return Left(Seq("cannot read " + questionsFile + ": " + e))
    }
    val store = IndexStore.load(indexDir)
    val problems = validate(store, questions, expectedCount)
    if (problems.nonEmpty) {
      Left(problems)
    } else if (method == usagesMethod && store.imports.isEmpty) {
      Left(Seq("the index in " + indexDir + " has no import data"))
    } else {
      val searcher = new Searcher(store, 1.0)
      val finder = new UsageFinder(store)
      Right(questions.map(q => {
        val (ranked, name) = if (method == usagesMethod) {
          val usages = finder.find(q.cls, k)
          (usages.files.map(f => (f.repo, f.path)), usages.name)
        } else {
          //the class name alone, in and mode, as the website searches by default
          (searcher.search(q.cls, k, "and", None).hits.map(h => (h.repo, h.path)), None)
        }
        Row(q, score(ranked, q.answers.map(a => (a.repo, a.path)).toSet, k), name)
      }))
    }
  }

  def toJson(rows: Seq[Row], label: String, method: String, k: Int): String = {
    val t = totals(rows.map(_.score))
    Json.write(Map(
      "label" -> label,
      "method" -> method,
      "k" -> k,
      "questionsWithHit" -> t.hit,
      "meanShare" -> t.meanShare,
      "meanReciprocalRank" -> t.meanReciprocalRank,
      "questions" -> rows.map(r => Map(
        "id" -> r.question.id,
        "class" -> r.question.cls,
        "name" -> r.name,
        "found" -> r.score.found,
        "expected" -> r.score.expected,
        "firstRank" -> r.score.firstRank
      ))
    ))
  }

  def loadQuestions(file: File): Seq[Question] = {
    val text = new String(Files.readAllBytes(file.toPath), StandardCharsets.UTF_8)
    Json.parse(text).asInstanceOf[Seq[Map[String, Any]]].map(q => {
      val answers = q("answers").asInstanceOf[Seq[Map[String, Any]]].map(a =>
        Answer(a("repo").toString, a("path").toString, a("why").toString))
      Question(q("id").asInstanceOf[Double].toInt, q("question").toString, q("class").toString, answers)
    })
  }

  def validate(store: IndexStore, questions: Seq[Question], expectedCount: Int): Seq[String] = {
    val countProblems =
      if (questions.size == expectedCount) Seq.empty
      else Seq("expected " + expectedCount + " questions, found " + questions.size)
    val repeatedIds = questions.groupBy(_.id).filter(_._2.size > 1).keys.toSeq.sorted
      .map(id => "question " + id + ": id is repeated")
    countProblems ++ repeatedIds ++ questions.flatMap(q => checkAnswers(store, q))
  }

  private def checkAnswers(store: IndexStore, q: Question): Seq[String] = {
    val prefix = "question " + q.id + ": "
    val wholeWord = ("\\b" + java.util.regex.Pattern.quote(q.cls) + "\\b").r
    val none = if (q.answers.isEmpty) Seq(prefix + "no answers") else Seq.empty
    val twice = q.answers.groupBy(a => (a.repo, a.path)).filter(_._2.size > 1).keys.toSeq
      .map { case (repo, path) => prefix + "listed twice: " + repo + " " + path }
    none ++ twice ++ q.answers.flatMap(a => {
      val name = a.repo + " " + a.path
      val why = if (a.why.trim.isEmpty) Seq(prefix + "empty why for " + name) else Seq.empty
      val file = store.findDoc(a.repo, a.path) match {
        case None => Seq(prefix + "not in the index: " + name)
        case Some(doc) =>
          if (store.content(doc.docId).exists(text => wholeWord.findFirstIn(text).isDefined)) Seq.empty
          else Seq(prefix + "class name " + q.cls + " is not in " + name)
      }
      why ++ file
    })
  }

  //pure, so another search can be scored from its own ranked (repo, path) list
  def score(ranked: Seq[(String, String)], expected: Set[(String, String)], k: Int): Score = {
    val top = ranked.take(k).distinct
    val first = top.indexWhere(expected.contains)
    Score(top.count(expected.contains), expected.size, if (first < 0) None else Some(first + 1))
  }

  def totals(scores: Seq[Score]): Totals = {
    val n = math.max(scores.size, 1).toDouble
    Totals(scores.count(_.found > 0),
      scores.map(s => s.found.toDouble / math.max(s.expected, 1)).sum / n,
      scores.map(s => s.firstRank.map(1.0 / _).getOrElse(0.0)).sum / n)
  }

  //one line per question, then the three totals
  def report(results: Seq[(Question, Score)], k: Int): String = {
    val lines = results.map { case (q, s) =>
      "%2d  %-16s found %d of %d  first rank %s".formatLocal(Locale.ROOT,
        Int.box(q.id), q.cls, Int.box(s.found), Int.box(s.expected), s.firstRank.map(_.toString).getOrElse("-"))
    }
    val t = totals(results.map(_._2))
    (lines ++ Seq(
      "questions with a hit in the top " + k + ": " + t.hit + " of " + results.size,
      "mean share of expected files in the top " + k + ": " + "%.3f".formatLocal(Locale.ROOT, Double.box(t.meanShare)),
      "mean reciprocal rank: " + "%.3f".formatLocal(Locale.ROOT, Double.box(t.meanReciprocalRank))
    )).mkString("\n")
  }
}
