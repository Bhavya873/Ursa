package ca.uwaterloo.ursa.server

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.nio.file.Files

import org.scalatest.funsuite.AnyFunSuite

class ContentStoreSpec extends AnyFunSuite {

  private val compressedDir = FixtureIndex.create(FixtureIndex.tempDir())
  private val plainDir = FixtureIndex.create(FixtureIndex.tempDir(), compressContent = false)
  private val compressedStore = IndexStore.load(compressedDir)
  private val plainStore = IndexStore.load(plainDir)

  test("fixture layouts differ as expected") {
    assert(new File(compressedDir, "content.bin").isFile && new File(compressedDir, "content.idx").isFile)
    assert(!new File(compressedDir, "content.jsonl").exists)
    assert(new File(plainDir, "content.jsonl").isFile && !new File(plainDir, "content.bin").exists)
  }

  test("content from content.bin equals content from content.jsonl for every doc") {
    FixtureIndex.docs.foreach { d =>
      assert(plainStore.content(d.docId).contains(d.content))
      assert(compressedStore.content(d.docId) == plainStore.content(d.docId))
    }
    assert(compressedStore.content(-5L).isEmpty)
  }

  test("converter turns an old content.jsonl into content.bin, empty and non ascii text included") {
    val dir = FixtureIndex.create(FixtureIndex.tempDir(), compressContent = false)
    val extra = Seq((12345678901234567L, ""), (987654321098765432L, "café 日本語 😀 \"quoted\" \\ back\ttab\r\nnext"))
    val jsonl = new File(dir, "content.jsonl")
    val lines = extra.map { case (docId, text) => "{\"docId\":" + docId + ",\"content\":" + Json.quote(text) + "}\n" }
    Files.write(jsonl.toPath, (new String(Files.readAllBytes(jsonl.toPath), StandardCharsets.UTF_8) + lines.mkString).getBytes(StandardCharsets.UTF_8))
    val before = Files.readAllBytes(jsonl.toPath).toSeq

    val docs = CompressContent.compress(dir)
    assert(docs == FixtureIndex.docs.size + extra.size)
    //the original stays untouched
    assert(Files.readAllBytes(jsonl.toPath).toSeq == before)

    val converted = IndexStore.load(dir)
    FixtureIndex.docs.foreach(d => assert(converted.content(d.docId).contains(d.content)))
    extra.foreach { case (docId, text) => assert(converted.content(docId).contains(text)) }
    assert(CompressContent.parseIndexDir(Array("--index", "x")) == Some("x"))
    assert(CompressContent.parseIndexDir(Array("--other")).isEmpty)
  }

  test("a truncated or corrupt content.bin gives no text, the hit stays without a snippet") {
    val dir = FixtureIndex.create(FixtureIndex.tempDir())
    val bin = new File(dir, "content.bin")
    val bytes = Files.readAllBytes(bin.toPath)
    Files.write(bin.toPath, bytes.take(bytes.length / 2))
    val store = IndexStore.load(dir)
    //the last doc lies past the cut, the first one is still whole or cut, either way nothing throws
    FixtureIndex.docs.foreach(d => store.content(d.docId))
    assert(store.content(FixtureIndex.docs.last.docId).isEmpty)
    val hits = new Searcher(store, 1.0).search("token", 10, "or").hits
    assert(hits.nonEmpty)
    assert(hits.exists(_.snippet.isEmpty))

    //garbage bytes in the first member is a ZipException
    Files.write(bin.toPath, new Array[Byte](bytes.length))
    assert(IndexStore.load(dir).content(FixtureIndex.docs.head.docId).isEmpty)
  }

  test("searcher hits and snippets are identical with the compressed and the plain index") {
    val queries = Seq("http", "http response", "token", "getHttpResponse", "map", "lang:java token", "nothingmatches")
    queries.foreach { q =>
      Seq("or", "and").foreach { mode =>
        val a = new Searcher(compressedStore, 1.0).search(q, 10, mode).hits
        val b = new Searcher(plainStore, 1.0).search(q, 10, mode).hits
        assert(a == b)
      }
    }
    assert(new Searcher(compressedStore, 1.0).search("http", 10, "or").hits.exists(_.snippet.nonEmpty))
  }

  test("/api/search answers are identical with the compressed and the plain index") {
    val config = ServerConfig.fromEnv(Map("PORT" -> "0", "HOST" -> "127.0.0.1", "URSA_RATE_PER_MIN" -> "1000"))
    val compressedServer = new QueryServer(config, compressedStore)
    val plainServer = new QueryServer(config, plainStore)
    val compressedPort = compressedServer.start()
    val plainPort = plainServer.start()
    try {
      Seq("http response", "token", "http").foreach { q =>
        val path = "/api/search?k=5&q=" + URLEncoder.encode(q, "UTF-8")
        //the timing field differs from call to call
        val a = withoutTiming(get("http://127.0.0.1:" + compressedPort + path))
        val b = withoutTiming(get("http://127.0.0.1:" + plainPort + path))
        assert(a == b)
        assert(a.contains("\"snippet\""))
      }
    } finally {
      compressedServer.stop()
      plainServer.stop()
    }
  }

  private def withoutTiming(body: String): String = body.replaceAll("\"tookMs\":[0-9.eE+-]+", "\"tookMs\":0")

  private def get(url: String): String = {
    val conn = new URL(url).openConnection().asInstanceOf[HttpURLConnection]
    assert(conn.getResponseCode == 200)
    scala.io.Source.fromInputStream(conn.getInputStream, "UTF-8").mkString
  }
}
