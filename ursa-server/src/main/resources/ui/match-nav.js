// Whether q holds anything to look for. lang:, repo: and path: only filter, and the tokenizer drops a
// lone letter, so this follows parseQuery in Searcher.scala and keepSingle in Tokenizer.scala.
import { wordsOf } from "./query.js";

export function hasTerms(q) {
  return wordsOf(q)
    .filter((word) => !/^(lang|repo|path):./i.test(word))
    .some((word) => (word.match(/[\p{L}\p{Nd}_-]+/gu) || [])
      .some((id) => /^(\p{Nd}|.{2,})$/u.test(id.replace(/[_-]/g, ""))));
}

// What the address selects. A line it names (#L12) wins, with the first match on that line, if any.
// With no line: the first match when the page opens, nothing after a change of address (Back).
export function selectionFor(hits, hash, opening) {
  const wanted = /^#L(\d+)$/.exec(hash);
  const addressLine = wanted ? Number(wanted[1]) : 0;
  let current = -1;
  if (addressLine) current = hits.findIndex((hit) => hit.line === addressLine);
  else if (opening && hits.length) current = 0;
  return { addressLine, current };
}

// +1 for n, -1 for p, 0 for any other key, with a modifier held, or while typing in a field.
export function stepKey(event) {
  if (event.metaKey || event.ctrlKey || event.altKey) return 0;
  const target = event.target;
  if (target.isContentEditable || ["INPUT", "TEXTAREA", "SELECT"].includes(target.tagName)) return 0;
  return event.key === "n" ? 1 : event.key === "p" ? -1 : 0;
}

// Which match is next. A hit is one marked range: its line and its place among the marks of that line.

export function hitsOf(matches) {
  return matches.flatMap(([line, ranges]) => ranges.map((range, nth) => ({ line, nth })));
}

// The index after stepping by +1 or -1 from current, wrapping at both ends. With no current match
// (current < 0), it goes to the nearest one from fromLine: forward includes that line, backward does not.
export function stepFrom(hits, current, direction, fromLine) {
  if (!hits.length) return -1;
  if (current >= 0) return (current + direction + hits.length) % hits.length;
  let after = hits.findIndex((hit) => hit.line >= fromLine);
  if (after < 0) after = hits.length;
  return (direction > 0 ? after : after - 1 + hits.length) % hits.length;
}
