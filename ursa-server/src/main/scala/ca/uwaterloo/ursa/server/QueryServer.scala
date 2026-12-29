package ca.uwaterloo.ursa.server

import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.logging.Logger

import ca.uwaterloo.ursa.common.Tokenizer
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer

import scala.collection.mutable

//thrown for a request the client got wrong, the message is safe to show
class BadRequest(message: String, val status: Int = 400) extends Exception(message)

//read only http api and static ui, modelled on the WLP4 demo server
class QueryServer(config: ServerConfig, store: IndexStore) {

  private val log = Logger.getLogger(getClass.getName)
  private val overlay = new DemoOverlay(Searcher.nextFreeDocId(store))
  private val searcher = new Searcher(store, config.rankWeight, overlay)
  private val noResults = new NoResults(store, searcher)
  private lazy val usageFinder = new UsageFinder(store)
  private val limiter = new RateLimiter(config.ratePerMinute)
  private val workers = Executors.newFixedThreadPool(4)
  private var server: HttpServer = _

  def start(): Int = {
    server = HttpServer.create(new InetSocketAddress(config.host, config.port), 0)
    server.createContext("/", exchange => handle(exchange))
    server.setExecutor(Executors.newFixedThreadPool(8))
    server.start()
    server.getAddress.getPort
  }

  def stop(): Unit = {
    if (server != null) server.stop(0)
    workers.shutdownNow()
  }

  private def handle(exchange: HttpExchange): Unit = {
    try {
      val path = exchange.getRequestURI.getPath
      val method = exchange.getRequestMethod
      if (path.startsWith("/api/")) {
        handleApi(exchange, method, path)
      } else if (method == "GET" || method == "HEAD") {
        oldSearchLink(exchange, path) match {
          case Some(target) => redirect(exchange, target)
          case None => serveStatic(exchange, path)
        }
      } else {
        send(exchange, 405, "text/plain; charset=utf-8", "method not allowed".getBytes(StandardCharsets.UTF_8))
      }
    } catch {
      case e: BadRequest => sendJson(exchange, e.status, Map("error" -> e.getMessage))
      case e: Throwable =>
        //details go to the log, never to the client
        log.severe("request failed: " + e)
        try sendJson(exchange, 500, Map("error" -> "internal error")) catch { case _: Throwable => }
    } finally {
      exchange.close()
    }
  }

  private def handleApi(exchange: HttpExchange, method: String, path: String): Unit = {
    if (path != "/api/health") {
      val ip = clientIp(exchange)
      if (!limiter.allow(ip)) {
        exchange.getResponseHeaders.set("Retry-After", "60")
        throw new BadRequest("rate limit exceeded, try again in a minute", 429)
      }
    }
    val params = parseQuery(exchange.getRequestURI.getRawQuery)
    (method, path) match {
      case ("GET", "/api/health") => sendJson(exchange, 200, health())
      case ("GET", "/api/search") => sendJson(exchange, 200, withTimeout(() => search(params)))
      case ("GET", "/api/usages") => sendJson(exchange, 200, withTimeout(() => usages(params)))
      case ("GET", "/api/file") => sendJson(exchange, 200, withTimeout(() => file(params)))
      case ("GET", "/api/related") => sendJson(exchange, 200, related(params))
      case ("GET", "/api/results") => sendJson(exchange, 200, withTimeout(() => results()))
      case ("POST", "/api/explain") =>
        val body = readBody(exchange)
        sendJson(exchange, 200, withTimeout(() => Explainer.explain(body)))
      case ("POST", "/api/demo/add") if config.demoOverlay => sendJson(exchange, 200, demoAdd(readBody(exchange)))
      case ("GET", "/api/demo/status") if config.demoOverlay =>
        sendJson(exchange, 200, Map("enabled" -> true, "overlayDocs" -> overlay.size, "max" -> overlay.max))
      case (_, "/api/demo/add" | "/api/demo/status") if config.demoOverlay =>
        throw new BadRequest("method not allowed", 405)
      case (_, "/api/health" | "/api/search" | "/api/usages" | "/api/file" | "/api/related" | "/api/results" | "/api/explain") =>
        throw new BadRequest("method not allowed", 405)
      case _ => throw new BadRequest("not found", 404)
    }
  }

  //runs work on a worker thread and gives up after the timeout
  private def withTimeout[T](work: () => T): T = {
    val future = workers.submit(new Callable[T] { override def call(): T = work() })
    try {
      future.get(config.timeoutMillis, TimeUnit.MILLISECONDS)
    } catch {
      case _: TimeoutException =>
        future.cancel(true)
        throw new BadRequest("request timed out", 503)
      case e: ExecutionException => throw e.getCause
    }
  }

  private def clientIp(exchange: HttpExchange): String = {
    val forwarded = Option(exchange.getRequestHeaders.getFirst("X-Forwarded-For"))
    if (config.trustProxy && forwarded.exists(_.nonEmpty)) {
      forwarded.get.split(",")(0).trim
    } else {
      exchange.getRemoteAddress.getAddress.getHostAddress
    }
  }

  private def health(): Map[String, Any] = Map(
    "status" -> "ok",
    "numDocs" -> store.stats.numDocs,
    "numTerms" -> store.numTerms,
    "numRepos" -> store.numRepos,
    "rankWeight" -> config.rankWeight,
    "generation" -> store.stats.generation,
    "subset" -> !config.ownFolder,
    "ownFolder" -> config.ownFolder
  )

  private def search(params: Map[String, String]): Map[String, Any] = {
    val q = params.getOrElse("q", "").trim
    if (q.isEmpty) throw new BadRequest("missing query parameter q")
    if (q.length > 500) throw new BadRequest("query too long")
    val k = params.get("k").flatMap(v => scala.util.Try(v.toInt).toOption).getOrElse(10)
    val mode = params.getOrElse("mode", "and").toLowerCase
    val start = System.nanoTime()
    val result = searcher.search(q, math.min(math.max(k, 1), config.maxK), mode, params.get("lang"))
    val tookMs = (System.nanoTime() - start) / 1e6
    //only an empty result looks for something else to try
    val help = if (result.total == 0 && result.query.terms.nonEmpty) noResults.help(q, result.mode, params.get("lang"))
    else NoResultHelp(Seq.empty, Seq.empty)
    Map(
      "query" -> q,
      "mode" -> result.mode,
      "terms" -> result.query.terms,
      "filters" -> Map("lang" -> result.query.lang, "repo" -> result.query.repo, "path" -> result.query.path),
      "total" -> result.total,
      "termStats" -> result.termStats.map { case (t, df) => Map("term" -> t, "df" -> df) },
      "tookMs" -> tookMs,
      "hits" -> result.hits.map(hitJson),
      "suggestions" -> help.suggestions.map(s => Map("query" -> s.query, "total" -> s.total)),
      "withoutFilter" -> help.withoutFilter.map(s => Map("removed" -> s.removed, "query" -> s.query, "total" -> s.total))
    )
  }

  //who imports a class and the lines that use it
  private def usages(params: Map[String, String]): Map[String, Any] = {
    val cls = params.getOrElse("class", "").trim
    if (cls.isEmpty) throw new BadRequest("missing query parameter class")
    if (cls.length > UsageFinder.maxNameLength) throw new BadRequest("class name too long")
    if (!UsageFinder.isValidName(cls)) throw new BadRequest("class must be a name like Splitter or com.google.common.base.Splitter")
    if (!usageFinder.available) {
      throw new BadRequest("this index has no import data, rebuild it with the current BuildIndex", 404)
    }
    val k = params.get("k").flatMap(v => scala.util.Try(v.toInt).toOption).getOrElse(10)
    val testsOnly = params.getOrElse("tests", "") match {
      case "" => false
      case "only" => true
      case _ => throw new BadRequest("tests must be only")
    }
    val result = usageFinder.find(cls, math.min(math.max(k, 1), config.maxK), testsOnly)
    val suggestions = if (result.totalFiles == 0) usageFinder.closeTo(cls) else Seq.empty
    Map(
      "class" -> result.cls,
      "name" -> result.name,
      "matches" -> result.matches.map(m => Map("name" -> m.name, "files" -> m.files, "repos" -> m.repos)),
      "totalFiles" -> result.totalFiles,
      "suggestions" -> suggestions.map(m => Map("name" -> m.name, "files" -> m.files, "repos" -> m.repos)),
      "repos" -> result.repos.map { case (repo, files) => Map("repo" -> repo, "files" -> files) },
      "files" -> result.files.map(f => Map(
        "repo" -> f.repo, "path" -> f.path, "lang" -> f.lang, "license" -> f.license,
        "commit" -> store.commitOf(f.repo),
        "importLine" -> f.importLine, "wildcard" -> f.wildcard, "totalLines" -> f.totalLines,
        "lines" -> f.lines.map(usageLineJson),
        "example" -> f.example.map(x => Map("lines" -> x.lines.map(usageLineJson), "complete" -> x.complete))
      ))
    )
  }

  private def usageLineJson(line: UsageLine): Map[String, Any] = Map("line" -> line.number, "text" -> line.text,
    "matches" -> line.matches.map { case (s, e) => Seq(s, e) })

  //the whole text of one indexed file, with the matches of the optional query q
  private def file(params: Map[String, String]): Map[String, Any] = {
    val repo = params.getOrElse("repo", "")
    val path = params.getOrElse("path", "")
    val q = params.getOrElse("q", "").trim
    if (repo.isEmpty || path.isEmpty) throw new BadRequest("missing query parameter repo or path")
    if (q.length > 500) throw new BadRequest("query too long")
    //only files named in the index can be read, the parameters are never used as a file system path
    val demoDoc = overlay.snapshot.docs.find(d => d.info.repo == repo && d.info.path == path)
    val (doc, text) = demoDoc match {
      case Some(d) => (d.info, d.text)
      case None =>
        val info = store.findDoc(repo, path).getOrElse(throw new BadRequest("file not found", 404))
        (info, store.content(info.docId).getOrElse(throw new BadRequest("file text not available", 404)))
    }
    val query = Searcher.parseQuery(q)
    val lines = Searcher.fileLines(text, query.words.toSet, query.phrases)
    Map(
      "repo" -> doc.repo,
      "path" -> doc.path,
      "lang" -> doc.lang,
      "license" -> (if (demoDoc.isDefined) Some(DemoOverlay.license) else store.licenseOf(doc.repo)),
      "commit" -> (if (demoDoc.isDefined) None else store.commitOf(doc.repo)),
      "demo" -> demoDoc.isDefined,
      "lines" -> lines.map(_._1),
      //[line number, [[start, end], ...]] for the lines that match
      "matches" -> lines.zipWithIndex.collect { case ((_, m), i) if m.nonEmpty =>
        Seq(i + 1, m.map { case (s, e) => Seq(s, e) })
      }
    )
  }

  //demo only: adds one synthetic example to the in-memory overlay
  private def demoAdd(body: String): Map[String, Any] = {
    val start = System.nanoTime()
    val name = try {
      Json.parse(body) match {
        case m: Map[_, _] => m.asInstanceOf[Map[String, Any]].get("name") match {
          case Some(s: String) => s
          case _ => ""
        }
        case _ => ""
      }
    } catch {
      case _: Exception => throw new BadRequest("body must be JSON like {\"name\":\"myFunction\"}")
    }
    if (!DemoOverlay.isValidName(name)) {
      throw new BadRequest("name must start with a letter and use 3 to 41 letters, digits or underscores")
    }
    overlay.add(name) match {
      case Some(docId) => Map("added" -> true, "docId" -> docId, "tookMs" -> (System.nanoTime() - start) / 1e6,
        //the real tokenizer output for the whole example file (term, count) and for the name alone
        "nameTokens" -> Tokenizer.tokenize(name),
        "tokens" -> overlay.snapshot.doc(docId).map(_.termFreqs.toSeq.sortBy(_._1).map {
          case (t, c) => Map("term" -> t, "count" -> c)
        }).getOrElse(Seq.empty))
      case None => throw new BadRequest("that name was already added to the demo", 409)
    }
  }

  private def hitJson(hit: Hit): Map[String, Any] = Map(
    "docId" -> hit.docId,
    "repo" -> hit.repo,
    "path" -> hit.path,
    "lang" -> hit.lang,
    "license" -> hit.license,
    "commit" -> (if (hit.demo) None else store.commitOf(hit.repo)),
    "score" -> Map("bm25" -> hit.bm25, "repoRank" -> hit.repoRank, "final" -> hit.score),
    "demo" -> hit.demo,
    "matchedTerms" -> hit.matchedTerms,
    "snippet" -> hit.snippet.map(l => Map("line" -> l.number, "text" -> l.text,
      "matches" -> l.matches.map { case (s, e) => Seq(s, e) }))
  )

  private def related(params: Map[String, String]): Map[String, Any] = {
    val term = params.getOrElse("term", "").trim.toLowerCase
    if (term.isEmpty) throw new BadRequest("missing query parameter term")
    Map("term" -> term, "related" -> store.relatedTo(term).map(r => Map("term" -> r.term, "pmi" -> r.pmi)))
  }

  //each json and csv file in the results folder, shown by the Benchmarks page.
  //json files: name is the file name without .json; csv files: name is the full file name and data holds the text.
  private def results(): Seq[Map[String, Any]] = {
    val files = Option(store.resultsDir.listFiles()).getOrElse(Array.empty[File])
      .filter(f => f.isFile && (f.getName.endsWith(".json") || f.getName.endsWith(".csv"))).sortBy(_.getName)
    files.toSeq.flatMap(file => {
      try {
        val text = new String(Files.readAllBytes(file.toPath), StandardCharsets.UTF_8)
        if (file.getName.endsWith(".csv")) Some(Map("name" -> file.getName, "file" -> file.getName, "data" -> Map("csv" -> text)))
        else Some(Map("name" -> file.getName.stripSuffix(".json"), "file" -> file.getName, "data" -> Json.parse(text)))
      } catch {
        case e: Exception =>
          log.warning("skipping unreadable results file " + file.getName + ": " + e.getMessage)
          None
      }
    })
  }

  private def readBody(exchange: HttpExchange): String = {
    val declared = Option(exchange.getRequestHeaders.getFirst("Content-Length")).flatMap(v => scala.util.Try(v.toLong).toOption)
    if (declared.exists(_ > config.maxBodyBytes)) throw new BadRequest("request too large", 413)
    val in = exchange.getRequestBody
    val out = new ByteArrayOutputStream()
    val buffer = new Array[Byte](4096)
    var n = in.read(buffer)
    while (n != -1) {
      out.write(buffer, 0, n)
      if (out.size() > config.maxBodyBytes) throw new BadRequest("request too large", 413)
      n = in.read(buffer)
    }
    new String(out.toByteArray, StandardCharsets.UTF_8)
  }

  private def parseQuery(raw: String): Map[String, String] = {
    if (raw == null || raw.isEmpty) {
      Map.empty
    } else {
      val map = new mutable.HashMap[String, String]()
      raw.split("&").foreach(pair => {
        val idx = pair.indexOf('=')
        val key = if (idx < 0) pair else pair.substring(0, idx)
        val value = if (idx < 0) "" else pair.substring(idx + 1)
        try {
          map(URLDecoder.decode(key, "UTF-8")) = URLDecoder.decode(value, "UTF-8")
        } catch {
          case _: IllegalArgumentException => throw new BadRequest("bad query string")
        }
      })
      map.toMap
    }
  }

  private val contentTypes = Map(
    "html" -> "text/html; charset=utf-8",
    "css" -> "text/css; charset=utf-8",
    "js" -> "application/javascript; charset=utf-8",
    "svg" -> "image/svg+xml"
  )

  //keyword search used to be the home page, so links like /?q=splitter are sent on to its new address
  private def oldSearchLink(exchange: HttpExchange, path: String): Option[String] = {
    val raw = Option(exchange.getRequestURI.getRawQuery).getOrElse("")
    val isHome = path == "/" || path == "/index.html"
    if (isHome && raw.split("&").exists(p => p == "q" || p.startsWith("q="))) Some("/search.html?" + raw) else None
  }

  private def redirect(exchange: HttpExchange, target: String): Unit = {
    exchange.getResponseHeaders.set("Location", target)
    exchange.sendResponseHeaders(302, -1)
  }

  private def serveStatic(exchange: HttpExchange, rawPath: String): Unit = {
    val name = if (rawPath == "/" || rawPath == "/index.html") "index.html" else rawPath.stripPrefix("/")
    val extension = name.substring(name.lastIndexOf('.') + 1)
    val valid = name.matches("[A-Za-z0-9_.-]+") && !name.contains("..") && contentTypes.contains(extension)
    val stream = if (valid) getClass.getResourceAsStream("/ui/" + name) else null
    if (stream == null) {
      send(exchange, 404, "text/plain; charset=utf-8", "not found".getBytes(StandardCharsets.UTF_8))
    } else {
      val bytes = try {
        val out = new ByteArrayOutputStream()
        val buffer = new Array[Byte](8192)
        var n = stream.read(buffer)
        while (n != -1) {
          out.write(buffer, 0, n)
          n = stream.read(buffer)
        }
        out.toByteArray
      } finally {
        stream.close()
      }
      send(exchange, 200, contentTypes(extension), bytes)
    }
  }

  private def sendJson(exchange: HttpExchange, status: Int, value: Any): Unit = {
    send(exchange, status, "application/json; charset=utf-8", Json.write(value).getBytes(StandardCharsets.UTF_8))
  }

  private def send(exchange: HttpExchange, status: Int, contentType: String, body: Array[Byte]): Unit = {
    val headers = exchange.getResponseHeaders
    headers.set("Content-Type", contentType)
    headers.set("X-Content-Type-Options", "nosniff")
    headers.set("Content-Security-Policy", "default-src 'self'; style-src 'self'; script-src 'self'; img-src 'self' data:")
    headers.set("Cache-Control", if (contentType.startsWith("application/json")) "no-store" else "no-cache")
    if (exchange.getRequestMethod == "HEAD") {
      exchange.sendResponseHeaders(status, -1)
    } else {
      exchange.sendResponseHeaders(status, body.length.toLong)
      exchange.getResponseBody.write(body)
    }
  }
}
