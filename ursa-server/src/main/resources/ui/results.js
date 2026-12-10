// Markup for one search hit, and folding of copies.
import { el } from "./dom.js";

export function fileName(hit) {
  return hit.path.split("/").pop();
}

export function githubUrl(hit) {
  const repoLooksRight = /^[\w.-]+\/[\w.-]+$/.test(hit.repo);
  if (hit.demo || !repoLooksRight) return null;
  const path = hit.path.split("/").map(encodeURIComponent).join("/");
  return "https://github.com/" + hit.repo + "/blob/HEAD/" + path;
}

// Same repo, same file name and identical snippet lines as an earlier hit: that hit is a copy.
// Returns rows [{ hit, copies: [hit, ...] }] in the original order.
// The row shows the copy with the shortest path; the others become its "more copies".
// A snippet that is empty or only blank and brace lines says nothing, so such hits are never folded.
export function foldHits(hits) {
  const rows = [];
  const seen = new Map();
  for (const hit of hits) {
    const key = hit.repo + "\n" + hit.lang + "\n" + fileName(hit) + "\n" + hit.snippet.map((l) => l.text).join("\n");
    const meaningful = hit.snippet.some((l) => !["", "{", "}"].includes(l.text.trim()));
    const earlier = hit.demo || !meaningful ? null : seen.get(key);
    if (earlier) {
      if (hit.path.length < earlier.hit.path.length) {
        earlier.copies.push(earlier.hit);
        earlier.hit = hit;
      } else {
        earlier.copies.push(hit);
      }
    } else {
      const row = { hit, copies: [] };
      seen.set(key, row);
      rows.push(row);
    }
  }
  return rows;
}

// The code snippet: a line-number gutter, matched ranges wrapped in <mark>.
function renderSnippet(lines) {
  const pre = el("pre", { class: "code" });
  const widest = Math.max(...lines.map((l) => String(l.line).length), 1);
  pre.style.setProperty("--gutter", widest + "ch");
  for (const line of lines) {
    const src = el("span", { class: "src" });
    let position = 0;
    for (const [start, end] of line.matches) {
      if (start > position) src.append(line.text.substring(position, start));
      src.append(el("mark", { text: line.text.substring(start, end) }));
      position = end;
    }
    src.append(line.text.substring(position));
    pre.append(el("div", { class: "ln" }, [el("span", { class: "gutter", text: String(line.line) }), src]));
  }
  return pre;
}

function pathParts(hit) {
  const slash = hit.path.lastIndexOf("/");
  const dir = slash >= 0 ? hit.path.substring(0, slash + 1) : "";
  return [
    el("span", { class: "repo", text: hit.repo }),
    " ",
    el("span", { class: "dir", text: dir }),
    el("span", { class: "file", text: fileName(hit) })
  ];
}

function renderHead(hit) {
  const url = githubUrl(hit);
  const path = url
    ? el("a", { class: "hit-path", href: url, target: "_blank", rel: "noopener noreferrer" }, pathParts(hit))
    : el("span", { class: "hit-path" }, pathParts(hit));
  const lang = hit.lang ? hit.lang.charAt(0).toUpperCase() + hit.lang.slice(1) : "";
  const meta = (hit.demo ? ["Temporary example"] : [lang, hit.license]).filter(Boolean).join(" · ");
  return el("div", { class: "hit-head" }, [path, el("span", { class: "hit-meta", text: meta })]);
}

function countText(df) {
  return "in " + df.toLocaleString("en-US") + (df === 1 ? " file" : " files");
}

function formatWeight(w) {
  if (typeof w !== "number") return "w";
  return Number.isInteger(w) ? w.toFixed(1) : String(w);
}

function renderWhy(hit, termStats, rankWeight) {
  const s = hit.score;
  const dfOf = new Map((termStats || []).map((t) => [t.term, t.df]));
  const body = el("div", { class: "why-body" }, [
    el("p", { text: "text match (BM25) " + s.bm25.toFixed(2) }),
    el("p", { text: "repo rank (PageRank) " + s.repoRank.toFixed(2) }),
    el("p", { text: "final " + s.final.toFixed(2) + " = " + s.bm25.toFixed(2) + " × (1 + " + formatWeight(rankWeight) + " × " + s.repoRank.toFixed(2) + ")" })
  ]);
  const matched = hit.matchedTerms.map((t) => (dfOf.has(t) ? t + " " + countText(dfOf.get(t)) : t));
  if (matched.length) body.append(el("p", { text: "matched: " + matched.join(", ") }));
  return el("details", { class: "why" }, [el("summary", { text: "Why this rank" }), body]);
}

function renderCopies(copies) {
  const p = el("p", { class: "copies muted", text: copies.length + " more cop" + (copies.length === 1 ? "y:" : "ies:") });
  for (const copy of copies) {
    const url = githubUrl(copy);
    p.append(url
      ? el("a", { href: url, target: "_blank", rel: "noopener noreferrer", text: copy.path })
      : el("span", { class: "mono", text: copy.path }));
  }
  return p;
}

export function renderRow(row, termStats, rankWeight) {
  const li = el("li", { class: "hit" }, [
    renderHead(row.hit),
    renderSnippet(row.hit.snippet),
    renderWhy(row.hit, termStats, rankWeight)
  ]);
  if (row.copies.length) li.append(renderCopies(row.copies));
  return li;
}
