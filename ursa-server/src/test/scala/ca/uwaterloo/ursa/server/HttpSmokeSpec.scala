package ca.uwaterloo.ursa.server

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

import ca.uwaterloo.ursa.common.ImportCodec
import ca.uwaterloo.ursa.common.ImportDecl
import org.scalatest.BeforeAndAfterAll
import org.scalatest.funsuite.AnyFunSuite

class HttpSmokeSpec extends AnyFunSuite with BeforeAndAfterAll {

  private val config = ServerConfig.fromEnv(Map("PORT" -> "0", "HOST" -> "127.0.0.1", "URSA_RATE_PER_MIN" -> "1000",
    "URSA_MAX_BODY_BYTES" -> "2048"))
  private val dir = FixtureIndex.create(FixtureIndex.tempDir())
  private val server = new QueryServer(config, IndexStore.load(dir))
  private var base = ""

  override def beforeAll(): Unit = {
    base = "http://127.0.0.1:" + server.start()
  }

  override def afterAll(): Unit = server.stop()

  private def request(method: String, path: String, body: String = null): (Int, String) = {
    val conn = new URL(base + path).openConnection().asInstanceOf[HttpURLConnection]
    conn.setRequestMethod(method)
    if (body != null) {
      conn.setDoOutput(true)
      conn.getOutputStream.write(body.getBytes(StandardCharsets.UTF_8))
    }
    val code = conn.getResponseCode
    val stream = if (code >= 400) conn.getErrorStream else conn.getInputStream
    val text = if (stream == null) "" else scala.io.Source.fromInputStream(stream, "UTF-8").mkString
    (code, text)
  }

  private def json(text: String): Map[String, Any] = Json.parse(text).asInstanceOf[Map[String, Any]]

  test("health") {
    val (code, body) = request("GET", "/api/health")
    assert(code == 200)
    assert(json(body)("status") == "ok")
    assert(json(body)("numDocs") == 5.0)
    assert(json(body)("numRepos") == 3.0)
    assert(json(body)("rankWeight") == config.rankWeight)
    assert(json(body)("subset") == true && json(body)("ownFolder") == false)
  }

  test("health says when the index is the user's own folder") {
    val own = new QueryServer(config.copy(ownFolder = true), IndexStore.load(dir))
    val port = own.start()
    try {
      val body = scala.io.Source.fromURL("http://127.0.0.1:" + port + "/api/health", "UTF-8").mkString
      assert(json(body)("subset") == false && json(body)("ownFolder") == true)
    } finally own.stop()
  }

  test("search returns scored hits with snippets") {
    val (code, body) = request("GET", "/api/search?q=" + URLEncoder.encode("http response", "UTF-8") + "&k=3")
    assert(code == 200)
    val hits = json(body)("hits").asInstanceOf[Seq[Map[String, Any]]]
    assert(hits.size == 1)
    assert(hits.head("path") == "src/Http.java")
    assert(hits.head("score").asInstanceOf[Map[String, Any]].contains("bm25"))
    assert(hits.head("license") == "Apache-2.0")
    //this index has two columns in repos.tsv, so there is no commit
    assert(hits.head.contains("commit") && hits.head("commit") == null)
  }

  private def search(q: String, extra: String = ""): Map[String, Any] =
    json(request("GET", "/api/search?q=" + URLEncoder.encode(q, "UTF-8") + extra)._2)

  private def list(body: Map[String, Any], key: String): Seq[Map[String, Any]] =
    body(key).asInstanceOf[Seq[Map[String, Any]]]

  //every query offered must really return the number of files it promises
  private def offered(q: String, extra: String = ""): (Seq[String], Seq[(String, String)]) = {
    val body = search(q, extra)
    assert(body("total") == 0.0, q)
    val suggestions = list(body, "suggestions")
    val without = list(body, "withoutFilter")
    (suggestions ++ without).foreach { offer =>
      val again = search(offer("query").asInstanceOf[String], if (extra.startsWith("&mode=")) extra else "")
      assert(again("total") == offer("total") && again("total").asInstanceOf[Double] > 0, offer)
    }
    (suggestions.map(_("query").toString), without.map(o => (o("removed").toString, o("query").toString)))
  }

  test("a typo gets the close word from the index") {
    assert(offered("tokne") == ((Seq("token"), Seq.empty)))
    //parse and parser are both one edit away and in one file each, so the name decides
    assert(offered("parsr")._1 == Seq("parse", "parser"))
    assert(offered("respnse")._1 == Seq("response"))
    assert(offered("Tokne lang:scala") == ((Seq("token lang:scala"), Seq.empty)))
    assert(offered("parsr respnse", "&mode=or")._1 == Seq("parse response"))
  }

  test("the close word is offered without filters that leave it with nothing") {
    assert(offered("respnse lang:scala")._1 == Seq("response"))
  }

  test("a filter that hides every match is offered for removal") {
    assert(offered("max lang:scala") == ((Seq.empty, Seq(("lang:scala", "max")))))
    //neither filter alone helps, so both go
    assert(offered("max lang:scala repo:scala/lib") == ((Seq.empty, Seq(("lang:scala repo:scala/lib", "max")))))
    //only the filter in the way is named
    assert(offered("max path:Util lang:scala") == ((Seq.empty, Seq(("lang:scala", "max path:Util")))))
    //the older lang parameter is a filter too
    assert(offered("max", "&lang=scala") == ((Seq.empty, Seq(("lang:scala", "max")))))
  }

  test("a phrase is searched through the api") {
    val body = search("\"new Token(s)\"")
    assert(list(body, "hits").map(_("path")) == Seq("tools/Parser.java"))
    assert(body("total") == 1.0)
  }

  test("removing a filter keeps the phrase whole, and no spelling is offered beside it") {
    assert(offered("\"new  Token\" lang:scala path:Parser") ==
      ((Seq.empty, Seq(("lang:scala", "\"new  Token\" path:Parser"), ("path:Parser", "\"new  Token\" lang:scala")))))
    assert(offered("\"Token new\" tokne") == ((Seq.empty, Seq.empty)))
  }

  test("nothing is offered when there is nothing close, or something was found") {
    Seq("zzzznothing", "lang:scala", "x").foreach(q => {
      val body = search(q)
      assert(list(body, "suggestions").isEmpty && list(body, "withoutFilter").isEmpty, q)
    })
    val found = search("token")
    assert(list(found, "suggestions").isEmpty && list(found, "withoutFilter").isEmpty)
  }

  test("search without q is a 400 json error") {
    val (code, body) = request("GET", "/api/search")
    assert(code == 400)
    assert(json(body).contains("error"))
  }

  test("related and results") {
    val (c1, b1) = request("GET", "/api/related?term=http")
    assert(c1 == 200)
    assert(json(b1)("related").asInstanceOf[Seq[_]].size == 2)
    val (c2, b2) = request("GET", "/api/results")
    assert(c2 == 200)
    val items = Json.parse(b2).asInstanceOf[Seq[Map[String, Any]]]
    assert(items.size == 2)
    assert(items.map(_("file")).toSet == Set("compression.json", "top.csv"))
    val csv = items.find(_("file") == "top.csv").get
    assert(csv("name") == "top.csv")
    assert(csv("data").asInstanceOf[Map[String, Any]]("csv").asInstanceOf[String].startsWith("rank,name"))
  }

  test("usages is a 404 on an index without import data") {
    val (code, body) = request("GET", "/api/usages?class=Token")
    assert(code == 404)
    assert(json(body)("error").asInstanceOf[String].contains("no import data"))
  }

  test("usages rejects bad names and methods") {
    Seq("/api/usages", "/api/usages?class=a%20b", "/api/usages?class=a..b", "/api/usages?class=" + "x" * 300)
      .foreach(path => assert(request("GET", path)._1 == 400, path))
    assert(request("POST", "/api/usages?class=Token", "x")._1 == 405)
  }

  test("usages returns files, lines and repo counts") {
    val parser = FixtureIndex.docs.find(_.path == "tools/Parser.java").get
    val withImports = FixtureIndex.create(FixtureIndex.tempDir(),
      imports = Some(Seq((parser, ImportDecl(ImportCodec.exact, "x.Token", "Token", 1, 1)))))
    val other = new QueryServer(config, IndexStore.load(withImports))
    val previous = base
    base = "http://127.0.0.1:" + other.start()
    try {
      val (code, body) = request("GET", "/api/usages?class=Token&k=5")
      assert(code == 200)
      assert(json(body)("name") == "x.Token" && json(body)("totalFiles") == 1.0)
      assert(json(body)("repos") == Seq(Map("repo" -> "mit/tools", "files" -> 1.0)))
      val file = json(body)("files").asInstanceOf[Seq[Map[String, Any]]].head
      assert(file("path") == "tools/Parser.java" && file("license") == "MIT" && file("totalLines") == 2.0)
      assert(file.contains("commit") && file("commit") == null)
      assert(file("lines").asInstanceOf[Seq[Map[String, Any]]].map(_("line")) == Seq(2.0, 3.0))
      val example = file("example").asInstanceOf[Map[String, Any]]
      assert(example("complete") == true)
      val lines = example("lines").asInstanceOf[Seq[Map[String, Any]]]
      assert(lines.filter(_("matches") != Seq.empty).map(_("line")) == Seq(2.0, 3.0))
      assert(lines.forall(l => l("text").isInstanceOf[String]))
      val (unknownCode, unknown) = request("GET", "/api/usages?class=NoSuchThing")
      assert(unknownCode == 200 && json(unknown)("files") == Seq.empty && json(unknown)("totalFiles") == 0.0)
      assert(list(json(unknown), "suggestions").isEmpty)
      val typo = json(request("GET", "/api/usages?class=Tokn")._2)
      assert(typo("totalFiles") == 0.0)
      assert(list(typo, "suggestions") == Seq(Map("name" -> "Token", "files" -> 1.0, "repos" -> 1.0)))
      list(typo, "suggestions").foreach(s => {
        val again = json(request("GET", "/api/usages?class=" + s("name"))._2)
        assert(again("totalFiles") == s("files") && list(again, "suggestions").isEmpty)
      })
    } finally {
      base = previous
      other.stop()
    }
  }

  test("search and usages return the recorded commit") {
    val parser = FixtureIndex.docs.find(_.path == "tools/Parser.java").get
    val dir = FixtureIndex.create(FixtureIndex.tempDir(), commits = FixtureIndex.commits,
      imports = Some(Seq((parser, ImportDecl(ImportCodec.exact, "x.Token", "Token", 1, 1)))))
    val other = new QueryServer(config, IndexStore.load(dir))
    val previous = base
    base = "http://127.0.0.1:" + other.start()
    try {
      def first(path: String, key: String): Map[String, Any] =
        json(request("GET", path)._2)(key).asInstanceOf[Seq[Map[String, Any]]].head
      val hit = first("/api/search?q=response", "hits")
      assert(hit("commit") == "a" * 40 && hit("license") == "Apache-2.0")
      val file = first("/api/usages?class=Token", "files")
      assert(file("commit") == "c" * 40 && file("license") == "MIT")
    } finally {
      base = previous
      other.stop()
    }
  }

  test("usages can list only the test files") {
    val docs = Seq(FixtureDoc("r/one", "src/Main.java", "java", "import x.Token;\nclass Main { Token t; }\n"),
      FixtureDoc("r/one", "a/test/MainTest.java", "java", "import x.Token;\nclass MainTest { Token t; }\n"))
    val rows = docs.map(d => (d, ImportDecl(ImportCodec.exact, "x.Token", "Token", 1, 1)))
    val dir = FixtureIndex.create(FixtureIndex.tempDir(), docs = docs, imports = Some(rows))
    val other = new QueryServer(config, IndexStore.load(dir))
    val previous = base
    base = "http://127.0.0.1:" + other.start()
    try {
      def paths(body: String): Seq[Any] = json(body)("files").asInstanceOf[Seq[Map[String, Any]]].map(_("path"))
      val (_, all) = request("GET", "/api/usages?class=Token&tests=")
      assert(paths(all) == Seq("src/Main.java", "a/test/MainTest.java"))
      val (code, only) = request("GET", "/api/usages?class=Token&tests=only")
      assert(code == 200 && paths(only) == Seq("a/test/MainTest.java"))
      assert(json(only)("totalFiles") == 2.0 && json(only)("repos") == json(all)("repos"))
      assert(request("GET", "/api/usages?class=Token&tests=bad")._1 == 400)
    } finally {
      base = previous
      other.stop()
    }
  }

  test("explain") {
    val (code, body) = request("POST", "/api/explain", "int getHttpResponse() { return http; }")
    assert(code == 200)
    assert(json(body).contains("terms"))
  }

  test("a deeply nested demo body is the client's mistake") {
    //the default body cap, which is large enough to overflow a recursive reader
    val usual = new QueryServer(config.copy(maxBodyBytes = 20480), IndexStore.load(dir))
    val port = usual.start()
    try {
      val conn = new URL("http://127.0.0.1:" + port + "/api/demo/add").openConnection().asInstanceOf[HttpURLConnection]
      conn.setDoOutput(true)
      conn.getOutputStream.write(("[" * 20000).getBytes(StandardCharsets.UTF_8))
      assert(conn.getResponseCode == 400)
    } finally usual.stop()
  }

  test("explain rejects large bodies") {
    val (code, _) = request("POST", "/api/explain", "x" * 5000)
    assert(code == 413)
  }

  test("an old search link on the home page is redirected to the search page") {
    def answer(method: String, path: String): (Int, String) = {
      val conn = new URL(base + path).openConnection().asInstanceOf[HttpURLConnection]
      conn.setInstanceFollowRedirects(false)
      conn.setRequestMethod(method)
      (conn.getResponseCode, conn.getHeaderField("Location"))
    }
    for (method <- Seq("GET", "HEAD"); path <- Seq("/", "/index.html")) {
      assert(answer(method, path + "?q=a%20b&mode=or") == ((302, "/search.html?q=a%20b&mode=or")), method + " " + path)
    }
    assert(answer("GET", "/")._1 == 200)
    assert(answer("GET", "/?other=1")._1 == 200)
    assert(answer("GET", "/search.html?q=a")._1 == 200)
  }

  test("root serves html and unknown paths 404") {
    val (code, body) = request("GET", "/")
    assert(code == 200)
    assert(body.toLowerCase.contains("<html"))
    assert(request("GET", "/nope.html")._1 == 404)
    assert(request("GET", "/..%2f..%2fetc/passwd")._1 == 404)
    assert(request("GET", "/api/nope")._1 == 404)
    assert(request("POST", "/api/search")._1 == 405)
  }
}
