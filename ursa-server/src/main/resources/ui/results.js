// Markup for one search hit, and folding of copies.
import { appendMarked, el, fileUrl, githubUrl } from "./dom.js";

export function fileName(hit) {
  return hit.path.split("/").pop();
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

// The code snippet: line numbers that open the file there, matched ranges wrapped in <mark>.
function renderSnippet(hit, q) {
  const pre = el("pre", { class: "code" });
  const widest = Math.max(...hit.snippet.map((l) => String(l.line).length), 1);
  pre.style.setProperty("--gutter", widest + "ch");
  for (const line of hit.snippet) {
    pre.append(el("div", { class: "ln" }, [
      el("a", { class: "gutter", href: fileUrl(hit, q, line.line), text: String(line.line) }),
      appendMarked(el("span", { class: "src" }), line.text, line.matches)
    ]));
  }
  return pre;
}

export function pathParts(hit) {
  const slash = hit.path.lastIndexOf("/");
  const dir = slash >= 0 ? hit.path.substring(0, slash + 1) : "";
  return [
    el("span", { class: "repo", text: hit.repo }),
    " ",
    el("span", { class: "dir", text: dir }),
    el("span", { class: "file", text: fileName(hit) })
  ];
}

function renderHead(hit, q) {
  const path = el("a", { class: "hit-path", href: fileUrl(hit, q) }, pathParts(hit));
  const lang = hit.lang ? hit.lang.charAt(0).toUpperCase() + hit.lang.slice(1) : "";
  const meta = el("span", { class: "hit-meta", text: (hit.demo ? ["Temporary example"] : [lang, hit.license]).filter(Boolean).join(" · ") });
  const url = githubUrl(hit);
  if (url) meta.append(" · ", el("a", { href: url, target: "_blank", rel: "noopener noreferrer", text: "GitHub" }));
  return el("div", { class: "hit-head" }, [path, meta]);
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

function renderCopies(copies, q) {
  const p = el("p", { class: "copies muted", text: copies.length + " more cop" + (copies.length === 1 ? "y:" : "ies:") });
  for (const copy of copies) p.append(el("a", { href: fileUrl(copy, q), text: copy.path }));
  return p;
}

export function renderRow(row, termStats, rankWeight, q) {
  const li = el("li", { class: "hit" }, [
    renderHead(row.hit, q),
    renderSnippet(row.hit, q),
    renderWhy(row.hit, termStats, rankWeight)
  ]);
  if (row.copies.length) li.append(renderCopies(row.copies, q));
  return li;
}
