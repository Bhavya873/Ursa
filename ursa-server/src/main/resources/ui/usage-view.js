// What the class usage page shows, worked out from an /api/usages answer. No DOM here, so Node can test it.
import { describeError } from "./api.js";
import { plural } from "./dom.js";

// Removes the whitespace every non-blank line starts with; the marked ranges move left with the text.
export function dedent(lines) {
  let shared = null;
  for (const { text } of lines) {
    if (!text.trim()) continue;
    const indent = text.match(/^\s*/)[0];
    if (shared === null) shared = indent;
    while (!indent.startsWith(shared)) shared = shared.slice(0, -1);
  }
  const cut = shared ? shared.length : 0;
  return lines.map((l) => l.text.trim()
    ? { line: l.line, text: l.text.slice(cut), matches: l.matches.map(([start, end]) => [start - cut, end - cut]) }
    : { line: l.line, text: "", matches: [] });
}

export function copyText(lines) {
  return lines.map((l) => l.text).join("\n");
}

export function firstUseLine(file) {
  // a line cut before the class name has no marks but is still the line shown
  const used = file.example && (file.example.lines.find((l) => l.matches.length) || file.example.lines[0]);
  return used ? used.line : file.importLine;
}

export function countText(files, repos) {
  return "Imported by " + files.toLocaleString("en-US") + (files === 1 ? " file" : " files")
    + " in " + repos.toLocaleString("en-US") + (repos === 1 ? " repository." : " repositories.");
}

// The other classes with the same simple name that some file imports.
export function otherNames(matches, name, max) {
  const others = matches.filter((m) => m.name !== name && m.files > 0);
  return { shown: others.slice(0, max), left: Math.max(others.length - max, 0) };
}

export function stateOf(data) {
  if (data.name === null) return "unknown";
  return data.totalFiles ? "found" : "unused";
}

// What the page says when there are no files to list. With close names on offer, they are the hint.
export function nothingText(data, cls) {
  if (stateOf(data) === "unused") return data.name + " is in the index, but no indexed file imports it.";
  return "No indexed file imports or declares " + cls + "."
    + (data.suggestions.length ? "" : " Check the capital letters, or type the full name with its package.");
}

export function closeNote({ files, repos }) {
  return files.toLocaleString("en-US") + (files === 1 ? " file" : " files")
    + " in " + repos.toLocaleString("en-US") + (repos === 1 ? " repository" : " repositories");
}

export function fileCount(count) {
  return plural(count, "file");
}

// Plain wording for a failed request, and whether asking again could help.
export function failureText(err, cls) {
  if (err.status === 400) {
    return { text: "“" + cls + "” is not a class name. Use a name like Splitter or com.google.common.base.Splitter.", retry: false };
  }
  if (err.status === 404) return { text: "This index was built without import data.", retry: false };
  return { text: describeError(err), retry: true };
}
