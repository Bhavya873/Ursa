// The lines of a full file. All file text goes in as text nodes, never as HTML.
import { el } from "./dom.js";

// A batch ends at whichever limit comes first, so the browser can respond between batches.
const BATCH_LINES = 500;
const BATCH_CHARS = 40000;
// A longer line (minified or generated code) stays plain: thousands of spans in it freeze the page.
const COLOUR_CHARS = 100000;

// Returns a function that appends text[from, to) to a node, wrapping the coloured parts in spans.
// It is called for consecutive pieces of one line, so it never looks back at a span it has passed:
// a long line costs matches + spans, not matches x spans.
function colouredWriter(text, syntax) {
  let next = 0; // the first span that does not end before the current piece
  return (node, from, to) => {
    let position = from;
    while (next < syntax.length) {
      const [start, end, kind] = syntax[next];
      if (start >= to) break;
      const a = Math.max(start, position);
      const b = Math.min(end, to);
      if (a < b) {
        if (a > position) node.append(text.substring(position, a));
        node.append(el("span", { class: kind, text: text.substring(a, b) }));
        position = b;
      }
      if (end > to) break; // the rest of this span belongs to the next piece
      next++;
    }
    if (to > position) node.append(text.substring(position, to));
  };
}

// Each match is one <mark>, whatever colours it covers.
export function renderLine(number, text, matches, syntax = []) {
  const src = el("span", { class: "src" });
  const write = colouredWriter(text, text.length > COLOUR_CHARS ? [] : syntax);
  let position = 0;
  for (const [start, end] of matches) {
    write(src, position, start);
    const mark = el("mark");
    write(mark, start, end);
    src.append(mark);
    position = end;
  }
  write(src, position, text.length);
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
