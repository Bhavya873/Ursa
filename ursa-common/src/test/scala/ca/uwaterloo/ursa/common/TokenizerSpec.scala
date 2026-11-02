package ca.uwaterloo.ursa.common

import org.scalatest.funsuite.AnyFunSuite

class TokenizerSpec extends AnyFunSuite {

  test("camelCase with snake_case and digits") {
    val tokens = Tokenizer.tokenize("getHttpResponse_v2")
    assert(tokens == Seq("get", "http", "response", "v", "2", "gethttpresponsev2"))
  }

  test("plain word gives one token") {
    assert(Tokenizer.tokenize("Index") == Seq("index"))
  }

  test("acronym followed by a word") {
    assert(Tokenizer.tokenize("HTTPResponse") == Seq("http", "response", "httpresponse"))
  }

  test("snake_case and kebab-case") {
    assert(Tokenizer.tokenize("max_doc_len") == Seq("max", "doc", "len", "maxdoclen"))
    assert(Tokenizer.tokenize("foo-bar") == Seq("foo", "bar", "foobar"))
  }

  test("digit boundaries") {
    assert(Tokenizer.tokenize("sha256sum") == Seq("sha", "256", "sum", "sha256sum"))
  }

  test("punctuation separates identifiers") {
    val tokens = Tokenizer.tokenize("val total = list.map(fooBar)")
    assert(tokens == Seq("val", "total", "list", "map", "foo", "bar", "foobar"))
  }

  test("single character noise is dropped but digits are kept") {
    assert(Tokenizer.tokenize("int x = 42;") == Seq("int", "42"))
    assert(Tokenizer.tokenize("7") == Seq("7"))
    assert(Tokenizer.tokenize("a + b") == Seq())
  }

  test("repeated words are kept for term frequency") {
    assert(Tokenizer.tokenize("foo foo") == Seq("foo", "foo"))
  }

  test("empty and symbol only text") {
    assert(Tokenizer.tokenize("") == Seq())
    assert(Tokenizer.tokenize("{ } ( ) ; _ - __") == Seq())
  }

  test("tokens longer than 64 characters are dropped") {
    assert(Tokenizer.tokenize("a" * 64) == Seq("a" * 64))
    assert(Tokenizer.tokenize("a" * 65) == Seq())
  }
}
