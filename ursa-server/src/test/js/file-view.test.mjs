// File text must reach the page as text only. Run: node --test ursa-server/src/test/js/
import assert from "node:assert/strict";
import { test } from "node:test";
import { batches, renderLine } from "../../main/resources/ui/file-view.js";

// Just enough of the DOM. There is no innerHTML here, so markup cannot be parsed from a string.
class Node {
  constructor(tag) { this.tag = tag; this.children = []; this.attrs = {}; }
  setAttribute(name, value) { this.attrs[name] = value; }
  append(...items) { this.children.push(...items); }
  set textContent(text) { this.children = [text]; }
}
globalThis.document = { createElement: (tag) => new Node(tag) };

const tags = (node) => typeof node === "string" ? [] : [node.tag, ...node.children.flatMap(tags)];
const text = (node) => typeof node === "string" ? node : node.children.map(text).join("");

test("hostile content stays text, inside and outside matches", () => {
  const source = '<img src=x onerror=alert(1)> & "q" </pre><script>x</script>';
  for (const matches of [[], [[1, 4]], [[0, source.length]]]) {
    const [number, src] = renderLine(7, source, matches).children;
    assert.equal(text(src), source);
    assert.deepEqual(tags(src).filter((t) => t !== "span" && t !== "mark"), []);
    assert.equal(number.attrs.href, "#L7");
  }
});

test("colouring keeps the text, and a match stays one mark across colours", () => {
  const source = 'val s = "<b>"';
  const [, src] = renderLine(1, source, [[2, 6]], [[0, 3, "kw"], [8, 13, "str"]]).children;
  assert.equal(text(src), source);
  const marks = src.children.filter((c) => c.tag === "mark");
  assert.deepEqual(marks.map(text), [source.substring(2, 6)]);
  assert.deepEqual(tags(src).filter((t) => t !== "span" && t !== "mark"), []);
});

test("colouring a long line reads each span a fixed number of times", () => {
  const reads = (count) => {
    const text = "ab ".repeat(count);
    const ranges = Array.from({ length: count }, (_, i) => [3 * i, 3 * i + 2]);
    let n = 0;
    const syntax = new Proxy(ranges.map(([a, b]) => [a, b, "kw"]), {
      get: (target, key) => { if (/^\d+$/.test(key)) n++; return target[key]; }
    });
    const [, src] = renderLine(1, text, ranges, syntax).children;
    assert.equal(text, src.children.map((c) => typeof c === "string" ? c : c.children[0].children[0]).join(""));
    return n;
  };
  assert.ok(reads(2000) <= 2 * reads(1000) + 10);
  assert.ok(reads(1000) <= 3000);
});

test("colours that cross a match boundary stay whole", () => {
  const [, src] = renderLine(1, "abcdefghij", [[2, 4], [6, 7]], [[1, 8, "str"]]).children;
  const shape = (node) => typeof node === "string" ? node : node.tag + "(" + node.children.map(shape).join(",") + ")";
  assert.equal(src.children.map(shape).join(" "), "a span(b) mark(span(cd)) span(ef) mark(span(g)) span(h) ij");
});

test("an extremely long line is not coloured, and its matches are still marked", () => {
  const text = "x".repeat(100001);
  const [, src] = renderLine(1, text, [[0, 1]], [[0, 5, "kw"]]).children;
  assert.deepEqual(tags(src), ["span", "mark"]);
});

test("batches cover every line once and stay small", () => {
  for (const lines of [[], ["a"], Array(1201).fill("x"), Array(10).fill("y".repeat(30000))]) {
    const ranges = batches(lines);
    assert.equal(ranges.reduce((at, [from, until]) => { assert.equal(from, at); return until; }, 0), lines.length);
    assert.ok(ranges.every(([from, until]) => until - from <= 500));
  }
});
