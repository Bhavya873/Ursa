import assert from "node:assert/strict";
import { test } from "node:test";
import {
  closeNote, copyText, countText, dedent, failureText, firstUseLine, nothingText, otherNames, stateOf
} from "../../main/resources/ui/usage-view.js";

const line = (number, text, matches = []) => ({ line: number, text, matches });

test("shared indentation is removed and the marks move with it", () => {
  const out = dedent([line(4, "    Splitter s;", [[4, 12]]), line(5, ""), line(6, "      s.split(x);")]);
  assert.deepEqual(out, [line(4, "Splitter s;", [[0, 8]]), line(5, ""), line(6, "  s.split(x);")]);
});

test("a blank line with spaces does not stop the dedent, tabs count as written", () => {
  assert.deepEqual(dedent([line(1, "\t\ta"), line(2, " "), line(3, "\tb")]).map((l) => l.text), ["\ta", "", "b"]);
  assert.deepEqual(dedent([line(1, "\ta"), line(2, "  b")]).map((l) => l.text), ["\ta", "  b"]);
});

test("copy text is the lines shown, without line numbers", () => {
  assert.equal(copyText(dedent([line(9, "  if (x) {"), line(10, ""), line(11, "  }")])), "if (x) {\n\n}");
});

test("the first use line is the first marked line of the example, else the import line", () => {
  assert.equal(firstUseLine({ importLine: 3, example: { lines: [line(8, "a"), line(9, "T t", [[0, 1]])] } }), 9);
  assert.equal(firstUseLine({ importLine: 3, example: null }), 3);
});

test("a cut example line with no marks is still the line linked", () => {
  const example = { complete: false, lines: [line(40, "x".repeat(300))] };
  assert.equal(firstUseLine({ importLine: 3, example }), 40);
});

test("counts are worded for one and many", () => {
  assert.equal(countText(1, 1), "Imported by 1 file in 1 repository.");
  assert.equal(countText(1234, 8), "Imported by 1,234 files in 8 repositories.");
});

test("other names with files are listed up to five and the rest counted", () => {
  const matches = ["a", "b", "c", "d", "e", "f", "g", "h"].map((n, i) => ({ name: n + ".S", files: i === 7 ? 0 : 9 - i }));
  const { shown, left } = otherNames(matches, "a.S", 5);
  assert.deepEqual(shown.map((m) => m.name), ["b.S", "c.S", "d.S", "e.S", "f.S"]);
  assert.equal(left, 1);
});

test("the state of an answer", () => {
  assert.equal(stateOf({ name: null, totalFiles: 0 }), "unknown");
  assert.equal(stateOf({ name: "a.S", totalFiles: 0 }), "unused");
  assert.equal(stateOf({ name: "a.S", totalFiles: 2 }), "found");
});

test("failures are worded, and only the passing ones offer Retry", () => {
  assert.deepEqual(failureText({ status: 400 }, "a b"),
    { text: "“a b” is not a class name. Use a name like Splitter or com.google.common.base.Splitter.", retry: false });
  assert.deepEqual(failureText({ status: 404 }, "S"), { text: "This index was built without import data.", retry: false });
  assert.deepEqual(failureText({ status: 503 }, "S"), { text: "The server took too long to answer.", retry: true });
  assert.equal(failureText({ status: "timeout" }, "S").text, "The server took too long to answer.");
  assert.equal(failureText({ status: 429, retryAfter: "60" }, "S").text, "Too many requests. Try again in about 60 seconds.");
  assert.deepEqual(failureText(new TypeError("x"), "S"), { text: "Could not reach the server.", retry: true });
});

test("the capital letters hint is only given when no close name is", () => {
  const unknown = { name: null, suggestions: [] };
  assert.equal(nothingText(unknown, "Tokn"),
    "No indexed file imports or declares Tokn. Check the capital letters, or type the full name with its package.");
  assert.equal(nothingText({ name: null, suggestions: [{ name: "Token" }] }, "Tokn"), "No indexed file imports or declares Tokn.");
  assert.equal(nothingText({ name: "p.Direct", totalFiles: 0, suggestions: [] }, "Direct"),
    "p.Direct is in the index, but no indexed file imports it.");
});

test("a close class name is described by its files and repositories", () => {
  assert.equal(closeNote({ files: 1, repos: 1 }), "1 file in 1 repository");
  assert.equal(closeNote({ files: 1234, repos: 8 }), "1,234 files in 8 repositories");
});
