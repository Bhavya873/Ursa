// The lines of a full file. All file text goes in as text nodes, never as HTML.
import { appendMarked, el } from "./dom.js";

// A batch ends at whichever limit comes first, so the browser can respond between batches.
const BATCH_LINES = 500;
const BATCH_CHARS = 40000;

export function renderLine(number, text, matches) {
  return el("div", { class: "ln", id: "L" + number }, [
    el("a", { class: "gutter", href: "#L" + number, text: String(number) }),
    appendMarked(el("span", { class: "src" }), text, matches)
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
