package ca.uwaterloo.ursa.server

import ca.uwaterloo.ursa.common.Bm25
import ca.uwaterloo.ursa.common.PostingsCodec
import ca.uwaterloo.ursa.common.Tokenizer
import org.scalatest.funsuite.AnyFunSuite

class SearcherSpec extends AnyFunSuite {

  private val store = IndexStore.load(FixtureIndex.create(FixtureIndex.tempDir()))
  private val searcher = new Searcher(store, 1.0)

  //scores straight from the fixture text with no index at all
  private def naive(query: String, conjunctive: Boolean, weight: Double = 1.0,
                    keep: FixtureDoc => Boolean = _ => true): Seq[(Long, Double)] = {
    val tokenized = FixtureIndex.docs.map(d => (d, Tokenizer.tokenize(d.content)))
    val n = tokenized.size
    val avg = tokenized.map(_._2.size).sum.toDouble / n
    val terms = Tokenizer.tokenize(query).distinct
    val scored = tokenized.flatMap { case (d, tokens) =>
      val tfs = terms.map(t => tokens.count(_ == t))
      val ok = if (conjunctive) tfs.forall(_ > 0) else tfs.exists(_ > 0)
      if (!ok || !keep(d)) {
        None
      } else {
        val bm25 = terms.zip(tfs).filter(_._2 > 0).map { case (t, tf) =>
          val df = tokenized.count(_._2.contains(t))
          Bm25.score(tf, tokens.size, avg, Bm25.idf(n, df))
        }.sum
        Some((d.docId, bm25 * (1 + weight * FixtureIndex.repoRank(d.repo))))
      }
    }
    scored.sortBy { case (id, s) => (-s, id) }
  }

  private def check(query: String, mode: String, keep: FixtureDoc => Boolean = _ => true): Unit = {
    val expected = naive(query, mode == "and", 1.0, keep)
    val actual = searcher.search(query, 10, mode).hits.map(h => (h.docId, h.score))
    assert(actual.map(_._1) == expected.map(_._1))
    actual.zip(expected).foreach { case ((_, a), (_, e)) => assert(math.abs(a - e) < 1e-9) }
  }

  test("single term matches the naive scorer") {
    check("token", "and")
    assert(searcher.search("token").hits.nonEmpty)
  }

  test("and mode requires every term") {
    check("http response", "and")
    val ids = searcher.search("http response").hits.map(_.docId)
    assert(ids == Seq(FixtureIndex.docs.head.docId))
  }

  test("or mode matches the naive scorer and returns more than and") {
    check("http response", "or")
    assert(searcher.search("http response", 10, "or").total > searcher.search("http response", 10, "and").total)
  }

  test("camel case query is tokenized like the index") {
    check("getHttpResponse", "and")
    assert(searcher.search("getHttpResponse").hits.size == 1)
  }

  test("lang filter in the query and as a parameter") {
    check("token lang:scala", "or", _.lang == "scala")
    val viaParam = searcher.search("token", 10, "or", Some("scala")).hits
    assert(viaParam.nonEmpty && viaParam.forall(_.lang == "scala"))
  }

  test("repo and path filters") {
    check("token repo:mit/tools", "or", _.repo == "mit/tools")
    val byPath = searcher.search("token path:lexer", 10, "or").hits
    assert(byPath.map(_.path) == Seq("tools/Lexer.scala"))
  }

  test("score breakdown multiplies bm25 by repo rank") {
    val hit = searcher.search("http", 10, "or").hits.head
    assert(math.abs(hit.score - hit.bm25 * (1 + hit.repoRank)) < 1e-9)
    assert(hit.license.isDefined)
  }

  test("rank weight zero gives pure bm25 order") {
    val plain = new Searcher(store, 0.0).search("http", 10, "or").hits
    assert(plain.forall(h => math.abs(h.score - h.bm25) < 1e-9))
    assert(plain.map(_.bm25) == plain.map(_.bm25).sorted.reverse)
  }

  test("k limits hits but total counts all matches") {
    val result = searcher.search("token http", 1, "or")
    assert(result.hits.size == 1)
    assert(result.total > 1)
  }

  test("matched terms and snippet with offsets") {
    val hit = searcher.search("getHttpResponse").hits.head
    assert(hit.matchedTerms.contains("response"))
    val matched = hit.snippet.filter(_.matches.nonEmpty)
    assert(matched.nonEmpty)
    //the line with the most distinct query terms is line 3 and the window is two lines either side
    val line = hit.snippet.find(_.number == 3).get
    assert(line.matches.map { case (s, e) => line.text.substring(s, e) } == Seq("Response", "getHttpResponse"))
    assert(hit.snippet.size <= 5)
  }

  test("unknown term and empty query give no hits") {
    assert(searcher.search("zzzznothing").hits.isEmpty)
    assert(searcher.search("lang:java").hits.isEmpty)
  }

  test("query parsing") {
    val p = Searcher.parseQuery("getHttp lang:Java repo:a/b path:src/x Foo")
    assert(p.lang == Some("java"))
    assert(p.repo == Some("a/b"))
    assert(p.path == Some("src/x"))
    assert(p.terms == Tokenizer.tokenize("getHttp Foo").distinct)
    //a key with no value is plain text
    assert(Searcher.parseQuery("lang:").lang.isEmpty)
    assert(Searcher.parseQuery("foo:bar").terms.nonEmpty)
  }

  test("index store loads postings, optional files and content") {
    assert(store.stats.numDocs == FixtureIndex.docs.size)
    assert(PostingsCodec.decode(store.postings("token")).nonEmpty)
    assert(store.relatedTo("http").map(_.term) == Seq("response", "client"))
    assert(store.content(FixtureIndex.docs(1).docId).contains(FixtureIndex.docs(1).content))
  }

  test("index store works without optional files") {
    val bare = IndexStore.load(FixtureIndex.create(FixtureIndex.tempDir(), withOptional = false))
    val result = new Searcher(bare, 1.0).search("token", 10, "or")
    assert(result.hits.nonEmpty)
    assert(result.hits.forall(h => h.repoRank == 0.0 && h.license.isEmpty))
  }

  //---- quoted phrases ----

  private val phraseDocs = FixtureIndex.docs ++ Seq(
    FixtureDoc("r/one", "src/A.java", "java", "class A {\n  Token x = new Token(\"x\");\n  String s = \"lang:java\";\n}\n"),
    FixtureDoc("r/one", "src/B.java", "java", "class B {\n  x = Token new;\n  new  Other Token;\n  int count-1, recount, count_2;\n}\n"),
    FixtureDoc("r/two", "src/C.scala", "scala", "val a = new\n    Token(y)\nval b = NEW Token(y)\n// renew Token(y) new Tokens(y)\n")
  )
  private val phraseSearcher =
    new Searcher(IndexStore.load(FixtureIndex.create(FixtureIndex.tempDir(), docs = phraseDocs)), 1.0)

  private def pathsOf(query: String, mode: String = "and"): Set[String] =
    phraseSearcher.search(query, 100, mode).hits.map(_.path).toSet

  //checks every fixture text directly: literal, case kept, any whitespace for a run, whole identifiers at the ends
  private def holds(text: String, phrase: String): Boolean = {
    def isId(c: Char) = Character.isLetterOrDigit(c) || c == '_' || c == '-'
    //end of the match starting at i, or -1
    def endAt(i: Int): Int = {
      var t = i
      var p = 0
      while (p < phrase.length) {
        if (phrase(p).isWhitespace) {
          if (t >= text.length || !text(t).isWhitespace) return -1
          while (t < text.length && text(t).isWhitespace) t += 1
          while (p < phrase.length && phrase(p).isWhitespace) p += 1
        } else {
          if (t >= text.length || text(t) != phrase(p)) return -1
          t += 1
          p += 1
        }
      }
      t
    }
    (0 until text.length).exists(i => {
      val end = endAt(i)
      end >= 0 && !(isId(phrase.head) && i > 0 && isId(text(i - 1))) &&
        !(isId(phrase.last) && end < text.length && isId(text(end)))
    })
  }

  test("phrase results equal a direct check of every fixture text") {
    val phrases = Seq("new Token", "Token new", "new Token(\"x\")", "new Token(y)", "Token(s);", "count", "count-1",
      "Token x", "lang:java", "= new", "getHttpResponse(Request r) {", "HttpResponse", "token", "return send(r); }")
    phrases.foreach(phrase => {
      val expected = phraseDocs.filter(d => holds(d.content, phrase)).map(_.path).toSet
      Seq("and", "or").foreach(mode => assert(pathsOf("\"" + phrase + "\"", mode) == expected, phrase + " " + mode))
    })
  }

  test("the file check finds a phrase exactly where the pattern does") {
    def holds(phrase: String, text: String): Boolean = Searcher.phraseTest(phrase)(text)
    //identifier edges, and a false start before a real match
    assert(!holds("count", "recount counter count-1 count_2"))
    assert(holds("count", "recount count"))
    assert(holds("new Token", "renew Token; new Tokens; new Token()"))
    //a match that overlaps a false start
    assert(holds("aa aa b", "aa aa aa b"))
    //whitespace across lines, case and punctuation
    assert(holds("return new Token", "return\r\n    new\tToken"))
    assert(!holds("new Token", "newToken New Token"))
    assert(holds("(this == o)", "if(this == o)"))
    assert(!holds("(this == o)", "(this = o)"))
    //the start and the end of the file
    assert(holds("package a", "package a"))
    assert(!holds("package a", "package"))
    assert(!holds("package a", ""))
  }

  test("a file must hold each of several phrases") {
    assert(pathsOf("\"new Token\" \"class Parser\"", "and") == Set("tools/Parser.java"))
    assert(pathsOf("\"new Token\" \"class Missing\"", "and").isEmpty)
  }

  test("phrase words must be adjacent, in order and in the same case") {
    assert(pathsOf("\"new Token\"") == Set("tools/Parser.java", "tools/Lexer.scala", "src/A.java", "src/C.scala"))
    assert(pathsOf("\"Token new\"") == Set("src/B.java"))
    assert(pathsOf("\"New Token\"").isEmpty)
    //inner quotes and punctuation are literal
    assert(pathsOf("\"new Token(\"x\")\"") == Set("tools/Lexer.scala", "src/A.java"))
    assert(pathsOf("\"new Token[\"").isEmpty)
    //across a line break
    assert(pathsOf("\"  new   Token(y)  \"") == Set("src/C.scala"))
  }

  test("phrase ends match whole identifiers only") {
    assert(pathsOf("\"count\"").isEmpty)
    assert(pathsOf("\"count-1\"") == Set("src/B.java"))
    assert(pathsOf("\"HttpResponse\"").isEmpty)
  }

  test("unclosed and empty quotes behave as before, filter keys inside quotes are text") {
    assert(Searcher.parseQuery("\"new Token").phrases.isEmpty)
    assert(Searcher.parseQuery("\"new Token").terms == Seq("new", "token"))
    assert(Searcher.parseQuery("\"\" token").phrases.isEmpty)
    assert(Searcher.parseQuery("\"  \" token").phrases.isEmpty)
    //a quote inside a word does not open a phrase
    assert(Searcher.parseQuery("x=\"new Token\"").phrases.isEmpty)
    val p = Searcher.parseQuery("\"lang:scala repo:a/b path:x\" lang:java word")
    assert(p.phrases == Seq("lang:scala repo:a/b path:x"))
    assert(p.lang == Some("java") && p.repo.isEmpty && p.path.isEmpty)
    assert(p.words == Seq("word"))
    assert(pathsOf("\"lang:java\"") == Set("src/A.java"))
  }

  test("every phrase is required in both modes and words are optional beside one") {
    Seq("and", "or").foreach(mode => {
      assert(pathsOf("\"new Token\" \"Token x\"", mode) == Set("src/A.java"))
      assert(pathsOf("\"new Token\" zzzznothing", mode) == pathsOf("\"new Token\""))
    })
    //a word outside raises the rank of the files that hold it
    assert(phraseSearcher.search("\"new Token\" parser").hits.head.path == "tools/Parser.java")
    assert(phraseSearcher.search("\"new Token\" parser").hits.head.matchedTerms.contains("parser"))
    assert(pathsOf("\"new Token\" lang:scala") == Set("tools/Lexer.scala", "src/C.scala"))
    assert(pathsOf("\"new Token\" parser repo:r/one path:A") == Set("src/A.java"))
  }

  test("total counts every phrase match past k") {
    val result = phraseSearcher.search("\"new Token\"", 1)
    assert(result.hits.size == 1 && result.total == 4)
  }

  test("a query with no searchable term returns nothing") {
    assert(phraseSearcher.search("\"===\"").total == 0)
    assert(phraseSearcher.search("\"(\"").total == 0)
    //beside a word, the termless phrase is checked in the files that word selects
    assert(pathsOf("\"(\" x").isEmpty)
    assert(pathsOf("\"(\" lexer") == Set("tools/Lexer.scala"))
  }

  test("a demo overlay file can be found by phrase") {
    val s = new Searcher(store, 1.0)
    s.overlay.add("phraseDemo")
    val result = s.search("\"int phraseDemo(int x)\"")
    assert(result.hits.map(_.demo) == Seq(true))
    assert(s.search("\"phraseDemo int\"").total == 0)
  }

  test("snippet centres on the first phrase match and marks the phrase") {
    val hit = phraseSearcher.search("\"new Token(y)\"").hits.head
    val marked = hit.snippet.flatMap(l => l.matches.map { case (s, e) => (l.number, l.text.substring(s, e)) })
    //a match over two lines is one range per line
    assert(marked == Seq((1, "new"), (2, "    Token(y)")))
    val withWord = phraseSearcher.search("\"Token new\" count").hits.head
    val texts = withWord.snippet.flatMap(l => l.matches.map { case (s, e) => l.text.substring(s, e) })
    assert(texts == Seq("Token new", "count-1", "count_2"))
  }

  test("phrase ranges are merged and clipped at the line limit") {
    val lines = Searcher.fileLines("aa bb cc\n" + "x" * 298 + " bb cc", Set("cc"), Seq("aa bb", "bb cc"))
    assert(lines.head._2 == Seq((0, 8)))
    assert(lines(1)._2 == Seq((299, 304)))
    val snippet = Searcher.makeSnippet("x" * 298 + " bb cc", Set.empty[String], Seq("bb cc"))
    assert(snippet.head.matches == Seq((299, 300)))
  }
}
