// Markup for one search hit.
import { el } from "./dom.js";

export function fileName(hit) {
  return hit.path.split("/").pop();
}

function githubUrl(hit) {
  const repoLooksRight = /^[\w.-]+\/[\w.-]+$/.test(hit.repo);
  if (hit.demo || !repoLooksRight) return null;
  const path = hit.path.split("/").map(encodeURIComponent).join("/");
  return "https://github.com/" + hit.repo + "/blob/HEAD/" + path;
}

// The code snippet, with the matching words wrapped in <mark>.
function renderSnippet(lines) {
  const pre = el("pre", { class: "snippet", tabindex: "0", "aria-label": "Code snippet" });
  for (const line of lines) {
    const row = el("div", {}, [el("span", { class: "line-number", text: String(line.line) })]);
    let position = 0;
    for (const [start, end] of line.matches) {
      if (start > position) row.append(line.text.substring(position, start));
      row.append(el("mark", { text: line.text.substring(start, end) }));
      position = end;
    }
    row.append(line.text.substring(position) || " ");
    pre.append(row);
  }
  return pre;
}

export function renderHit(hit, highlighted) {
  const url = githubUrl(hit);
  const heading = el("h3", { text: fileName(hit) });
  let link;
  if (url) {
    link = el("a", { class: "hit-link", href: url, target: "_blank", rel: "noopener noreferrer", text: "View on GitHub" });
  } else {
    link = el("strong", { class: "hit-link temporary", text: "Temporary example (not from a repository)" });
  }
  const article = el("article", { class: highlighted ? "hit highlighted" : "hit", tabindex: "-1" }, [
    heading,
    el("p", { class: "where" }, [
      hit.repo + " / ", el("code", { text: hit.path }), " / " + hit.lang
    ]),
    renderSnippet(hit.snippet),
    link
  ]);
  return el("li", {}, [article]);
}
