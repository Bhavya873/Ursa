// The lines of a full file. All file text goes in as text nodes, never as HTML.
import { el } from "./dom.js";

// A batch ends at whichever limit comes first, so the browser can respond between batches.
const BATCH_LINES = 500;
const BATCH_CHARS = 40000;

// Appends text[from, to) to node, wrapping the coloured parts in spans.
function appendColoured(node, text, from, to, syntax) {
  let position = from;
  for (const [start, end, kind] of syntax) {
    const a = Math.max(start, position);
    const b = Math.min(end, to);
    if (a >= b) continue;
    if (a > position) node.append(text.substring(position, a));
    node.append(el("span", { class: kind, text: text.substring(a, b) }));
    position = b;
  }
  if (to > position) node.append(text.substring(position, to));
}

// Each match is one <mark>, whatever colours it covers.
export function renderLine(number, text, matches, syntax = []) {
  const src = el("span", { class: "src" });
  let position = 0;
  for (const [start, end] of matches) {
    appendColoured(src, text, position, start, syntax);
    const mark = el("mark");
    appendColoured(mark, text, start, end, syntax);
    src.append(mark);
    position = end;
  }
  appendColoured(src, text, position, text.length, syntax);
  return el("div", { class: "ln", id: "L" + number }, [
    el("a", { class: "gutter", href: "#L" + number, text: String(number) }),
    src
  ]);
}

// [from, until) index ranges covering all lines.
export function batches(lines) {
  const ranges = [];
  let from = 0;
  let chars = 0;
  for (let i = 0; i < lines.length; i++) {
    chars += lines[i].length;
    if (i + 1 - from >= BATCH_LINES || chars >= BATCH_CHARS || i + 1 === lines.length) {
      ranges.push([from, i + 1]);
      from = i + 1;
      chars = 0;
    }
  }
  return ranges;
}
