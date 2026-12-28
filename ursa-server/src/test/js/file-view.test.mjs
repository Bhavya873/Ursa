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

test("batches cover every line once and stay small", () => {
  for (const lines of [[], ["a"], Array(1201).fill("x"), Array(10).fill("y".repeat(30000))]) {
    const ranges = batches(lines);
    assert.equal(ranges.reduce((at, [from, until]) => { assert.equal(from, at); return until; }, 0), lines.length);
    assert.ok(ranges.every(([from, until]) => until - from <= 500));
  }
});
