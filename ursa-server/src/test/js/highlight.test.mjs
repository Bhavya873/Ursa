// Colouring and match stepping. Run: node --test ursa-server/src/test/js/*.mjs
import assert from "node:assert/strict";
import { test } from "node:test";
import { highlighter } from "../../main/resources/ui/highlight.js";
import { hasTerms, hitsOf, selectionFor, stepFrom, stepKey } from "../../main/resources/ui/match-nav.js";

// Each line as "kind:text" pieces.
function colour(lang, lines) {
  const next = highlighter(lang);
  return lines.map((line) => next(line).map(([start, end, kind]) => kind + ":" + line.substring(start, end)));
}

test("keywords, line comments, strings and char literals", () => {
  assert.deepEqual(colour("java", ['public String s = "a // b"; // "c"', "char c = '\\''; char d = '\"'; x.classify();"]), [
    ["kw:public", 'str:"a // b"', 'com:// "c"'],
    ["kw:char", "str:'\\''", "kw:char", "str:'\"'"]
  ]);
});

test("block comments nest in Scala and not in Java", () => {
  const lines = ["/* a /* b */ val", "x */ val y"];
  assert.deepEqual(colour("scala", lines), [["com:/* a /* b */ val"], ["com:x */", "kw:val"]]);
  assert.deepEqual(colour("java", lines), [["com:/* a /* b */"], []]);
});

test("an unclosed comment runs to the end of the file", () => {
  assert.deepEqual(colour("java", ["int a; /* open", 'return "x";', "", "class B {}"]),
    [["kw:int", "com:/* open"], ['com:return "x";'], [], ["com:class B {}"]]);
});

test("an unclosed string ends with its line", () => {
  assert.deepEqual(colour("java", ['s = "open /* not a comment', "return 1;"]), [['str:"open /* not a comment'], ["kw:return"]]);
  assert.deepEqual(colour("java", ['s = "ends in a backslash\\', "return;"]), [['str:"ends in a backslash\\'], ["kw:return"]]);
});

test("triple-quoted strings span lines, and an unclosed one runs to the end", () => {
  assert.deepEqual(colour("scala", ['val a = """one // no', 'two "q" \\"""" + null']),
    [["kw:val", 'str:"""one // no'], ['str:two "q" \\""""', "kw:null"]]);
  assert.deepEqual(colour("java", ['var t = """', "class", '""";']), [["kw:var", 'str:"""'], ["str:class"], ['str:"""']]);
  assert.deepEqual(colour("scala", ['x = """open', "val y"]), [['str:"""open'], ["str:val y"]]);
});

test("strings and comments inside Scala interpolation", () => {
  assert.deepEqual(colour("scala", ['s"a ${m("}") + { if (x) 1 }} b" + null']),
    [['str:"a ${', 'str:"}"', "kw:if", 'str:} b"', "kw:null"]]);
  assert.deepEqual(colour("scala", ['s"${ a /* } */ }" else']), [['str:"${', "com:/* } */", 'str:}"', "kw:else"]]);
  // unclosed interpolation does not leak into the next line
  assert.deepEqual(colour("scala", ['s"${ oops', "val z"]), [['str:"${'], ["kw:val"]]);
});

test("symbols, backticks, member names and other languages stay plain", () => {
  assert.deepEqual(colour("scala", ["f('sym, `type`, x.then(y))"]), [[]]);
  assert.deepEqual(colour("python", ['class A: "x" # y']), [[]]);
});

test("stepping walks every match and wraps", () => {
  const hits = hitsOf([[3, [[0, 1], [4, 5]]], [9, [[0, 1]]]]);
  assert.deepEqual(hits, [{ line: 3, nth: 0 }, { line: 3, nth: 1 }, { line: 9, nth: 0 }]);
  assert.equal(stepFrom(hits, 0, 1, 0), 1);
  assert.equal(stepFrom(hits, 2, 1, 0), 0);
  assert.equal(stepFrom(hits, 0, -1, 0), 2);
  // from a line in the address that has no match
  assert.equal(stepFrom(hits, -1, 1, 5), 2);
  assert.equal(stepFrom(hits, -1, -1, 5), 1);
  assert.equal(stepFrom(hits, -1, 1, 50), 0);
  assert.equal(stepFrom(hits, -1, -1, 1), 2);
  assert.equal(stepFrom([], -1, 1, 0), -1);
});

test("a query of filters or lone letters has nothing to match", () => {
  for (const q of ["", "lang:java", "LANG:scala repo:a/b path:src/Main.java", "a", "x + y", "_a_ -", "::"]) {
    assert.equal(hasTerms(q), false, q);
  }
  for (const q of ["parse", "lang:java parse", "7", "aB", "i18n", "lang:", "http://x", "a.io"]) {
    assert.equal(hasTerms(q), true, q);
  }
});

test("a quoted phrase has something to match unless it is punctuation alone", () => {
  for (const q of ['"new Token("x")"', '"lang:java"', '"repo:a b" lang:scala']) assert.equal(hasTerms(q), true, q);
  for (const q of ['"==="', '"(" lang:java']) assert.equal(hasTerms(q), false, q);
});

test("a line in the address wins, when the page opens and after it", () => {
  const hits = hitsOf([[3, [[0, 1], [4, 5]]], [9, [[0, 1]]]]);
  for (const opening of [true, false]) {
    assert.deepEqual(selectionFor(hits, "#L9", opening), { addressLine: 9, current: 2 });
    assert.deepEqual(selectionFor(hits, "#L4", opening), { addressLine: 4, current: -1 });
  }
});

test("with no line, opening selects the first match and Back clears", () => {
  const hits = hitsOf([[3, [[0, 1]]]]);
  for (const hash of ["", "#top", "#L"]) {
    assert.deepEqual(selectionFor(hits, hash, true), { addressLine: 0, current: 0 });
    assert.deepEqual(selectionFor(hits, hash, false), { addressLine: 0, current: -1 });
  }
  assert.deepEqual(selectionFor([], "", true), { addressLine: 0, current: -1 });
});

test("n and p step, unless a modifier is held or the person is typing", () => {
  const press = (key, extra) => stepKey({ key, target: { tagName: "BODY" }, ...extra });
  assert.equal(press("n"), 1);
  assert.equal(press("p"), -1);
  assert.equal(press("N"), 0);
  assert.equal(press("x"), 0);
  for (const key of ["n", "p"]) {
    for (const modifier of ["metaKey", "ctrlKey", "altKey"]) assert.equal(press(key, { [modifier]: true }), 0, modifier);
    for (const tagName of ["INPUT", "TEXTAREA", "SELECT"]) assert.equal(press(key, { target: { tagName } }), 0, tagName);
    assert.equal(press(key, { target: { tagName: "DIV", isContentEditable: true } }), 0);
  }
});
