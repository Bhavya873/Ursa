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
