// Small helpers shared by the page scripts.

// Creates an element. attrs may include text (set with textContent, never innerHTML).
export function el(tag, attrs, children) {
  const node = document.createElement(tag);
  for (const name in attrs || {}) {
    if (name === "text") node.textContent = attrs[name];
    else node.setAttribute(name, attrs[name]);
  }
  for (const child of children || []) {
    node.append(child);
  }
  return node;
}

export function clear(node) {
  node.replaceChildren();
}

export function formatMs(ms) {
  return ms < 10 ? Number(ms).toFixed(1) + " ms" : Math.round(ms) + " ms";
}

export function plural(count, word) {
  return count + " " + word + (count === 1 ? "" : "s");
}

// Appends text to node as text nodes, with the [start, end] ranges wrapped in <mark>.
export function appendMarked(node, text, matches) {
  let position = 0;
  for (const [start, end] of matches) {
    if (start > position) node.append(text.substring(position, start));
    node.append(el("mark", { text: text.substring(start, end) }));
    position = end;
  }
  node.append(text.substring(position));
  return node;
}

// A list of things to try under an empty result; each row is a link and what following it would show.
export function offerList(rows) {
  return el("ul", { class: "offers" }, rows.map(({ link, note }) =>
    el("li", {}, [link, el("span", { class: "muted small", text: note })])));
}

// The address of the full-file page; q highlights matches, line scrolls to a line.
export function fileUrl(hit, q, line) {
  const p = new URLSearchParams({ repo: hit.repo, path: hit.path });
  if (q) p.set("q", q);
  return "/file.html?" + p.toString() + (line ? "#L" + line : "");
}

export function githubUrl(hit) {
  const repoLooksRight = /^[\w.-]+\/[\w.-]+$/.test(hit.repo);
  if (hit.demo || !repoLooksRight) return null;
  const path = hit.path.split("/").map(encodeURIComponent).join("/");
  return "https://github.com/" + hit.repo + "/blob/" + (hit.commit || "HEAD") + "/" + path;
}

// "/" focuses the search field unless focus is already in a text field.
export function focusSearchOnSlash() {
  document.addEventListener("keydown", (event) => {
    if (event.key !== "/" || event.metaKey || event.ctrlKey || event.altKey) return;
    const target = event.target;
    const typing = target.isContentEditable || ["INPUT", "TEXTAREA", "SELECT"].includes(target.tagName);
    if (typing) return;
    event.preventDefault();
    const input = document.querySelector("#q");
    input.focus();
    input.select();
  });
}
