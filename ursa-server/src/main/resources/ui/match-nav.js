// Whether q holds anything to look for. lang:, repo: and path: only filter, and the tokenizer drops a
// lone letter, so this follows parseQuery in Searcher.scala and keepSingle in Tokenizer.scala.
export function hasTerms(q) {
  return q.split(/\s+/)
    .filter((word) => !/^(lang|repo|path):./i.test(word))
    .some((word) => (word.match(/[\p{L}\p{Nd}_-]+/gu) || [])
      .some((id) => /^(\p{Nd}|.{2,})$/u.test(id.replace(/[_-]/g, ""))));
}

// The match to select when the address names a line: the first one on it, else none (-1).
export function hitOnLine(hits, line) {
  return hits.findIndex((hit) => hit.line === line);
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
