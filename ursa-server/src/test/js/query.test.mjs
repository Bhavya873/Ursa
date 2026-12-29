// The page address and the filters in the query text. Run: node --test ursa-server/src/test/js/*.mjs
import assert from "node:assert/strict";
import { test } from "node:test";
import { applySearch, emptyNote, helpRows, normaliseQuery, readFilters, stateFromSearch, urlFor, withFilter, withoutFilters } from "../../main/resources/ui/query.js";

test("filters are read the way the server reads them", () => {
  assert.deepEqual(readFilters("a LANG:Java Repo:google/Guava path:src/a:b"), { lang: "java", repo: "google/Guava", path: "src/a:b" });
  // no value, no key or an unknown key: a search word, not a filter
  assert.deepEqual(readFilters("repo: :x size:3 std::move"), { lang: "", repo: "", path: "" });
  assert.equal(readFilters("lang:java lang:scala").lang, "scala");
});

test("only the filters in force stay in the query", () => {
  assert.equal(normaliseQuery("  lang:java   retry\tlang:scala "), "retry lang:scala");
  assert.equal(normaliseQuery("retry retry"), "retry retry");
});

test("setting a filter keeps the words and the other filters", () => {
  assert.equal(withFilter("retry", "repo", "google/guava"), "retry repo:google/guava");
  assert.equal(withFilter("repo:a/b retry lang:java", "repo", "c/d"), "repo:c/d retry lang:java");
  assert.equal(withFilter("retry Repo:a/b repo:c/d", "repo", ""), "retry");
  assert.equal(withFilter("", "path", "test"), "path:test");
  assert.equal(withoutFilters("lang:java retry repo:a/b path:x"), "retry");
});

test("an address holds the whole search and gives it back", () => {
  for (const state of [
    { q: "rate limiter", mode: "and" },
    { q: "retry lang:scala repo:typelevel/fs2 path:core/shared", mode: "or" },
    { q: "a&b #x ?y =z 100% c++ path:a+b", mode: "and" },
    { q: "", mode: "and" }
  ]) {
    const url = urlFor(state);
    assert.deepEqual(stateFromSearch(new URL(url, "http://x").search), state, url);
  }
});

test("defaults are left out of the address", () => {
  assert.equal(urlFor({ q: "", mode: "or" }), "/search.html");
  assert.equal(urlFor({ q: "splitter", mode: "and" }), "/search.html?q=splitter");
});

test("an older link with lang= still filters, and the query wins over it", () => {
  assert.deepEqual(stateFromSearch("?q=splitter&lang=java&mode=or"), { q: "splitter lang:java", mode: "or" });
  assert.equal(stateFromSearch("?q=splitter+lang%3Ascala&lang=java").q, "splitter lang:scala");
  assert.equal(stateFromSearch("?q=splitter&lang=cobol").q, "splitter");
  assert.equal(stateFromSearch("?lang=java").q, "");
});

test("applying the search already on screen puts it back in the box", () => {
  const calls = [];
  const actions = { search: (next) => calls.push(["search", next]), reflect: (q) => calls.push(["reflect", q]) };
  const screen = { q: "retry", mode: "and" };
  // "retry lang:java" typed but not submitted, then Clear filters
  applySearch(screen, withoutFilters("retry lang:java"), "and", actions);
  applySearch(screen, withFilter("retry", "lang", "java"), "and", actions);
  applySearch(screen, "retry", "or", actions);
  assert.deepEqual(calls, [
    ["reflect", "retry"],
    ["search", { q: "retry lang:java", mode: "and" }],
    ["search", { q: "retry", mode: "or" }]
  ]);
});

test("only a query of filters alone asks for a word", () => {
  assert.match(emptyNote("lang:java path:x", [], "and").text, /^Add a word/);
  // words the tokenizer drops are still words
  for (const q of ["x", "===", "=== lang:java"]) {
    assert.deepEqual(emptyNote(q, [], "and"), { text: "No files match.", anyWord: false }, q);
  }
  assert.deepEqual(emptyNote("retry zzz", ["retry", "zzz"], "and"), { text: "No files match all words.", anyWord: true });
  assert.equal(emptyNote("retry repo:guava", ["retry"], "and").text,
    "No files match with these filters. Repository takes the full owner/name.");
});

test("a quoted phrase stays whole, spacing and filter keys included", () => {
  const q = '"new  Token("x")" lang:java';
  assert.equal(normaliseQuery("  " + q + "  "), q);
  assert.deepEqual(readFilters('"lang:scala repo:a/b" x'), { lang: "", repo: "", path: "" });
  assert.deepEqual(stateFromSearch(new URL(urlFor({ q, mode: "and" }), "http://x").search), { q, mode: "and" });
  assert.equal(withFilter(q, "repo", "a/b"), q + " repo:a/b");
  assert.equal(withFilter('"a lang:x b" lang:java', "lang", "scala"), '"a lang:x b" lang:scala');
  assert.equal(withoutFilters(q), '"new  Token("x")"');
  // unclosed: split on spaces as before
  assert.equal(normaliseQuery('"new   Token'), '"new Token');
});

test("an empty result for a phrase says the quoted text was not found", () => {
  assert.deepEqual(emptyNote('"new Token" x', ["new", "token"], "and"), { text: "The quoted text was not found.", anyWord: false });
  assert.deepEqual(emptyNote('"new Token" lang:java', ["new", "token"], "and"),
    { text: "No files match with these filters.", anyWord: false });
  assert.deepEqual(emptyNote('"==="', [], "and"), { text: "No files match.", anyWord: false });
});

test("offers carry their file count and name any filter a close word drops", () => {
  const rows = helpRows("respnse lang:scala", {
    suggestions: [{ query: "response", total: 1 }],
    withoutFilter: []
  });
  assert.deepEqual(rows, { close: [{ query: "response", note: "1 file, without lang:scala" }], remove: [] });
  assert.deepEqual(helpRows("tokne lang:scala", { suggestions: [{ query: "token lang:scala", total: 1200 }], withoutFilter: [] }).close,
    [{ query: "token lang:scala", note: "1,200 files" }]);
  assert.deepEqual(helpRows("max lang:scala", { suggestions: [], withoutFilter: [{ removed: "lang:scala", query: "max", total: 2 }] }).remove,
    [{ query: "max", removed: "lang:scala", note: "2 files" }]);
});
