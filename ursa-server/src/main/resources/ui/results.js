// Rendering of one search hit, shared by the search view and the added-example view.
import { el } from "./dom.js";

export function fileName(hit) {
  return hit.path.split("/").pop();
}

function githubUrl(hit) {
  if (hit.demo || !/^[\w.-]+\/[\w.-]+$/.test(hit.repo)) return null;
  return "https://github.com/" + hit.repo + "/blob/HEAD/" + hit.path.split("/").map(encodeURIComponent).join("/");
}

function renderSnippet(lines) {
  const pre = el("pre", { class: "snippet", tabindex: "0", "aria-label": "Code snippet" });
  for (const line of lines) {
    const row = el("div", {}, [el("span", { class: "line-no", text: String(line.line) })]);
    let pos = 0;
    for (const [start, end] of line.matches) {
      if (start > pos) row.append(line.text.substring(pos, start));
      row.append(el("mark", { text: line.text.substring(start, end) }));
      pos = end;
    }
    row.append(line.text.substring(pos) || " ");
    pre.append(row);
  }
  return pre;
}

export function renderHit(hit, highlighted) {
  const url = githubUrl(hit);
  const source = url
    ? el("a", { href: url, target: "_blank", rel: "noopener noreferrer", text: "View on GitHub" })
    : el("span", { class: "demo-label", text: "Temporary demo content, no source page" });
  const article = el("article", { class: highlighted ? "hit highlighted" : "hit", tabindex: "-1" }, [
    el("h3", { text: fileName(hit) }),
    el("p", { class: "where", text: hit.repo + " · " + hit.path + " · " + hit.lang }),
    renderSnippet(hit.snippet),
    source
  ]);
  return el("li", {}, [article]);
}
