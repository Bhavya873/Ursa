package ca.uwaterloo.ursa.server

import java.io.File
import java.io.IOException
import java.lang.management.ManagementFactory
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.MessageDigest
import java.time.LocalDate
import java.util.logging.Logger

import org.rogach.scallop.ScallopConf

//times search, quoted phrases and usages and compares the runs from before and after a change
//one run of main is one repeat, scripts/search-speed.sh starts a fresh jvm for each
object SearchSpeed {

  val log: Logger = Logger.getLogger(getClass.getName)

  val search = "search"
  val phrases = "phrases"
  val usages = "usages"
  val kinds: Seq[String] = Seq(search, phrases, usages)
  val before = "before"
  val after = "after"
  val repeatCount = 3
  val hitsPerQuery = 10
  val warmupPasses = 1
  val timedPasses = 5

  private val percentiles = Seq("p50Ms", "p95Ms")

  //sections are compared only when these agree
  private val sameForComparison = Seq("chip", "cores", "memoryGb", "index", "numDocs", "k", "warmupPasses", "passes")

  //repeats of one section must agree on these
  private val sameWithinSection = sameForComparison ++ Seq("commit", "os", "jvm")

  class Conf(args: Seq[String]) extends ScallopConf(args) {
    mainOptions = Seq(index, phase, repeat, commit, chip, output)
    val index = opt[String](descr = "index directory", required = true)
    val phase = opt[String](descr = "before or after", required = true,
      validate = value => value == before || value == after)
    val repeat = opt[Int](descr = "which repeat this run is, 1 starts the section again", required = true,
      validate = value => value >= 1 && value <= repeatCount)
    val commit = opt[String](descr = "commit of the code being timed", required = true)
    val chip = opt[String](descr = "processor name of this machine", required = true)
    val output = opt[String](descr = "results json", required = false, default = Some("results/search_speed.json"))
    val questions = opt[String](descr = "question set json", required = false,
      default = Some("eval/usage-questions/questions.json"))
    val words = opt[String](descr = "common words, one per line", required = false,
      default = Some("eval/common-words.txt"))
    val phraseQueries = opt[String](descr = "extra quoted phrases, one per line", required = false,
      default = Some("eval/phrase-queries.txt"))
    verify()
  }

  def main(argv: Array[String]): Unit = {
    val args = new Conf(argv)
    log.info("Index: " + args.index())
    log.info("Phase: " + args.phase())
    log.info("Repeat: " + args.repeat())
    log.info("Commit: " + args.commit())
    log.info("Chip: " + args.chip())
    log.info("Output: " + args.output())
    log.info("Questions: " + args.questions())
    log.info("Words: " + args.words())
    log.info("Phrase queries: " + args.phraseQueries())

    try {
      val sets = querySets(new File(args.questions()), new File(args.words()), new File(args.phraseQueries()))
      run(new File(args.index()), sets, args.phase(), args.repeat(), args.commit(), args.chip(),
        new File(args.output()), timedPasses)
      log.info("wrote " + args.output())
    } catch {
      case e @ (_: IllegalArgumentException | _: IOException) =>
        System.err.println("search speed: " + e.getMessage)
        sys.exit(1)
    }
  }

  //the queries of each kind, in the order of kinds
  def querySets(questions: File, words: File, phraseQueries: File): Seq[(String, Seq[String])] = {
    val classes = try {
      UsageEval.loadQuestions(questions).map(_.cls)
    } catch {
      case e: Exception => throw new IllegalArgumentException("cannot read " + questions + ": " + e, e)
    }
    val common = QueryBench.loadQueries(words)
    val typed = (classes ++ common).distinct
    //a class name starts with a capital, so only those common words are asked for usages
    val classLike = (classes ++ common.filter(word => Character.isUpperCase(word.charAt(0)))).distinct
    val quoted = (typed.map(query => "\"" + query + "\"") ++ QueryBench.loadQueries(phraseQueries)).distinct
    val sets = Seq(search -> typed, phrases -> quoted, usages -> classLike)
    sets.foreach { case (kind, queries) =>
      if (queries.isEmpty) throw new IllegalArgumentException("no queries for " + kind)
    }
    sets
  }

  //times one repeat and writes it into its section of the output, the other section is kept
  def run(indexDir: File, sets: Seq[(String, Seq[String])], phase: String, repeat: Int, commit: String,
          chip: String, output: File, passes: Int): Unit = {
    //read before any work, so the load is what the run started under
    val system = ManagementFactory.getOperatingSystemMXBean.asInstanceOf[com.sun.management.OperatingSystemMXBean]
    val loadAverage = system.getSystemLoadAverage
    val previous = readDocument(output)
    val store = IndexStore.load(indexDir)
    if (store.imports.isEmpty) {
      throw new IllegalArgumentException("the index in " + indexDir + " has no import data, usages cannot be timed")
    }
    val header: Map[String, Any] = Map(
      "commit" -> commit,
      "chip" -> chip,
      "cores" -> Runtime.getRuntime.availableProcessors(),
      "memoryGb" -> system.getTotalPhysicalMemorySize / (1024L * 1024 * 1024),
      "os" -> (System.getProperty("os.name") + " " + System.getProperty("os.version")),
      "jvm" -> (System.getProperty("java.vm.name") + " " + System.getProperty("java.version")),
      //the folder name only, result files are published
      "index" -> indexDir.getCanonicalFile.getName,
      "numDocs" -> store.stats.numDocs,
      "k" -> hitsPerQuery,
      "warmupPasses" -> warmupPasses,
      "passes" -> passes,
      "date" -> LocalDate.now().toString)
    val measured = measure(store, sets, passes)
    val repeated = Map("repeat" -> repeat, "loadAverage" -> loadAverage, "kinds" -> measured)
    QueryBench.writeResults(output, addRepeat(previous, phase, header, repeated))
  }

  private def measure(store: IndexStore, sets: Seq[(String, Seq[String])], passes: Int): Map[String, Any] = {
    val searcher = new Searcher(store, 1.0)
    val finder = new UsageFinder(store)
    sets.map { case (kind, queries) =>
      val answer: String => Any =
        if (kind == usages) query => finder.find(query, hitsPerQuery)
        else query => searcher.search(query, hitsPerQuery)
      kind -> timeKind(queries, answer, passes)
    }.toMap
  }

  private def timeKind(queries: Seq[String], answer: String => Any, passes: Int): Map[String, Any] = {
    def pass(): Seq[(Double, Any)] = queries.map(query => {
      val start = System.nanoTime()
      val result = answer(query)
      ((System.nanoTime() - start) / 1e6, result)
    })
    (0 until warmupPasses).foreach(_ => pass())
    val timed = (0 until passes).map(_ => pass())
    val allMs = timed.flatMap(_.map(_._1)).sorted
    val answers = timed.last.map(_._2)
    val perQuery = queries.indices.map(i => Map(
      "query" -> queries(i),
      "medianMs" -> QueryBench.percentile(timed.map(_(i)._1).sorted, 50),
      "total" -> totalOf(answers(i))))
    Map(
      "p50Ms" -> QueryBench.percentile(allMs, 50),
      "p95Ms" -> QueryBench.percentile(allMs, 95),
      "answersSha256" -> hashAnswers(answers),
      "queries" -> perQuery)
  }

  private def totalOf(answer: Any): Int = answer match {
    case result: SearchResult => result.total
    case found: Usages => found.totalFiles
  }

  //equal hashes mean the same totals, files in the same order, scores, snippets and use lines
  def hashAnswers(answers: Seq[Any]): String = {
    val text = Json.write(answers.map(answerFields))
    MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))
      .map(byte => "%02x".format(byte & 0xff)).mkString
  }

  //fields are listed by hand so the hash does not depend on which collection type holds them
  private def answerFields(answer: Any): Seq[Any] = answer match {
    case result: SearchResult =>
      Seq(result.total, result.hits.map(hit => Seq(hit.repo, hit.path, hit.score,
        hit.snippet.map(line => Seq(line.number, line.text, line.matches)))))
    case found: Usages =>
      Seq(found.name, found.totalFiles, found.matches.map(m => Seq(m.name, m.files, m.repos)), found.repos,
        found.files.map(file => Seq(file.repo, file.path, file.importLine, file.wildcard, file.totalLines,
          file.lines.map(line => Seq(line.number, line.text, line.matches)))))
  }

  private def readDocument(file: File): Map[String, Any] = {
    if (!file.exists()) {
      Map.empty
    } else {
      Json.parse(new String(Files.readAllBytes(file.toPath), StandardCharsets.UTF_8)) match {
        case fields: Map[_, _] => checkSections(file, fields.asInstanceOf[Map[String, Any]])
        case _ => throw new IllegalArgumentException(file + " must hold a JSON object")
      }
    }
  }

  private def checkSections(file: File, document: Map[String, Any]): Map[String, Any] = {
    Seq(before, after).flatMap(document.get).foreach {
      case section: Map[_, _] if section.asInstanceOf[Map[String, Any]].get("repeats").exists(_.isInstanceOf[Seq[_]]) =>
      case _ => throw new IllegalArgumentException(file + " has a section without a list of repeats")
    }
    document
  }

  private def fieldsOf(value: Any): Map[String, Any] = value.asInstanceOf[Map[String, Any]]

  private def repeatsOf(section: Map[String, Any]): Seq[Map[String, Any]] =
    section("repeats").asInstanceOf[Seq[Any]].map(fieldsOf)

  //numbers read back from the file are doubles, so both sides are compared as they are written
  private def differing(keys: Seq[String], first: Map[String, Any], second: Map[String, Any]): Seq[String] =
    keys.filter(key => Json.write(first.getOrElse(key, null)) != Json.write(second.getOrElse(key, null)))

  private def hashesOf(repeated: Map[String, Any]): Seq[Any] =
    kinds.map(kind => fieldsOf(fieldsOf(repeated("kinds"))(kind))("answersSha256"))

  //the document with one more repeat in a section, repeat 1 starts that section again
  def addRepeat(document: Map[String, Any], phase: String, header: Map[String, Any],
                repeated: Map[String, Any]): Map[String, Any] = {
    val number = repeated("repeat").asInstanceOf[Int]
    val section = if (number == 1) {
      header + ("repeats" -> Seq(repeated))
    } else {
      val current = document.get(phase).map(fieldsOf).getOrElse(
        throw new IllegalArgumentException("repeat " + number + " of " + phase + " needs repeat 1 first"))
      val repeats = repeatsOf(current)
      if (repeats.size != number - 1) {
        throw new IllegalArgumentException(phase + " has " + repeats.size + " repeats, so repeat " + number +
          " cannot be added")
      }
      val changed = differing(sameWithinSection, current, header)
      if (changed.nonEmpty) {
        throw new IllegalArgumentException("changed since repeat 1: " + changed.mkString(", "))
      }
      if (hashesOf(repeats.head) != hashesOf(repeated)) {
        throw new IllegalArgumentException("the answers differ from repeat 1")
      }
      current + ("repeats" -> (repeats :+ repeated))
    }
    val sections = (document - "comparison") + (phase -> section)
    compare(sections).map(comparison => sections + ("comparison" -> comparison)).getOrElse(sections)
  }

  //none until both sections are complete and were measured on the same machine and index
  def compare(document: Map[String, Any]): Option[Map[String, Any]] = {
    for {
      first <- document.get(before).map(fieldsOf) if repeatsOf(first).size == repeatCount
      second <- document.get(after).map(fieldsOf) if repeatsOf(second).size == repeatCount
      if comparable(first, second)
    } yield kinds.map(kind => kind -> compareKind(kind, repeatsOf(first), repeatsOf(second))).toMap
  }

  private def comparable(first: Map[String, Any], second: Map[String, Any]): Boolean = {
    val changed = differing(sameForComparison, first, second)
    if (changed.nonEmpty) log.warning("not comparing before and after, they differ in " + changed.mkString(", "))
    changed.isEmpty
  }

  //gain is how much lower the median repeat got, spread is the widest range of repeats in either section
  private def compareKind(kind: String, first: Seq[Map[String, Any]],
                          second: Seq[Map[String, Any]]): Map[String, Any] = {
    def of(repeated: Map[String, Any]): Map[String, Any] = fieldsOf(fieldsOf(repeated("kinds"))(kind))
    val times = percentiles.map(name => {
      val old = first.map(of(_)(name).asInstanceOf[Double]).sorted
      val now = second.map(of(_)(name).asInstanceOf[Double]).sorted
      val gain = QueryBench.percentile(old, 50) - QueryBench.percentile(now, 50)
      val spread = math.max(old.last - old.head, now.last - now.head)
      name -> Map("before" -> QueryBench.percentile(old, 50), "after" -> QueryBench.percentile(now, 50),
        "gain" -> gain, "spread" -> spread, "gainLargerThanSpread" -> (gain > spread))
    }).toMap
    times + ("answersMatch" -> (of(first.head)("answersSha256") == of(second.head)("answersSha256")))
  }
}
