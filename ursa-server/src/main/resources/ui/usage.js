// The class usage page: /usage.html?class=Splitter
import { usagesApi } from "./api.js";
import { appendMarked, el, fileUrl, focusSearchOnSlash, githubUrl, offerList } from "./dom.js";
import { fileName, pathParts } from "./results.js";
import { closeNote, copyText, countText, dedent, failureText, fileCount, firstUseLine, nothingText, otherNames, stateOf } from "./usage-view.js";

const OTHER_NAMES = 5;
// classes the 40-repo index has usages for
const EXAMPLES = ["Splitter", "ImmutableList", "LoggerFactory"];

const input = document.querySelector("#q");
const title = document.querySelector("#title");
const counts = document.querySelector("#counts");
const others = document.querySelector("#others");
const message = document.querySelector("#message");
const failure = document.querySelector("#failure");
const copied = document.querySelector("#copied");
const list = document.querySelector("#files");

const cls = (new URLSearchParams(location.search).get("class") || "").trim();

const usageUrl = (name) => "/usage.html?" + new URLSearchParams({ class: name }).toString();

function showTitle(name) {
  title.textContent = name;
  title.classList.add("mono");
}

function showStart() {
  message.textContent = "Type a Java or Scala class name to see how indexed projects use it. For example: ";
  EXAMPLES.forEach((name, i) => {
    message.append(i ? ", " : "", el("a", { class: "mono", href: usageUrl(name), text: name }));
  });
}

// Nothing to list: say why, offer close class names, then the code search for the simple name.
function showNothing(name, data) {
  const simple = name.slice(name.lastIndexOf(".") + 1);
  const search = el("a", { href: "/search.html?" + new URLSearchParams({ q: simple }).toString(), text: "Search the code for " + simple });
  if (!data.suggestions.length) {
    message.replaceChildren(nothingText(data, name), " ", search);
    return;
  }
  const rows = data.suggestions.map((s) => ({ link: el("a", { class: "mono", href: usageUrl(s.name), text: s.name }), note: closeNote(s) }));
  search.className = "offers-more";
  message.replaceChildren(nothingText(data, name), el("p", { class: "offers-label", text: "Close names:" }), offerList(rows), search);
}

function showOthers(data) {
  const { shown, left } = otherNames(data.matches, data.name, OTHER_NAMES);
  if (!shown.length) return;
  others.replaceChildren("Other classes with this name: ");
  shown.forEach((m, i) => {
    others.append(i ? ", " : "", el("a", { href: usageUrl(m.name), text: m.name }), " (" + fileCount(m.files) + ")");
  });
  if (left) others.append(", and " + left + " more not listed");
  others.hidden = false;
}

function renderCode(lines) {
  const pre = el("pre", { class: "code" });
  pre.style.setProperty("--gutter", String(lines[lines.length - 1].line).length + "ch");
  for (const line of lines) {
    const src = appendMarked(el("span", { class: "src" }), line.text, line.matches);
    // without this a selection by hand would drop the blank line
    if (!line.text) src.append(el("br"));
    pre.append(el("div", { class: "ln" }, [el("span", { class: "gutter", text: String(line.line) }), src]));
  }
  return pre;
}

// Selects the code alone, so the keyboard copy takes what the button would have.
function selectCode(pre) {
  const range = document.createRange();
  range.selectNodeContents(pre);
  getSelection().removeAllRanges();
  getSelection().addRange(range);
}

function announce(text) {
  // emptied first, so the same words are read again
  copied.textContent = "";
  setTimeout(() => { copied.textContent = text; }, 50);
}

function copyButton(file, lines, pre, note) {
  const name = fileName(file);
  const label = "Copy example from " + name;
  const button = el("button", { type: "button", class: "copy", "aria-label": label, text: "Copy" });
  let timer;
  button.addEventListener("click", async () => {
    try {
      // navigator.clipboard is missing on plain http outside localhost
      await navigator.clipboard.writeText(copyText(lines));
    } catch (e) {
      selectCode(pre);
      const mac = /Mac|iP(hone|ad)/.test(navigator.platform);
      note.textContent = "Could not copy. The code is selected: press " + (mac ? "⌘C" : "Ctrl+C") + ".";
      note.hidden = false;
      announce(note.textContent);
      return;
    }
    note.hidden = true;
    button.textContent = "Copied";
    button.setAttribute("aria-label", "Copied example from " + name);
    announce("Copied example from " + name);
    clearTimeout(timer);
    timer = setTimeout(() => {
      button.textContent = "Copy";
      button.setAttribute("aria-label", label);
    }, 2000);
  });
  return button;
}

function renderFile(file) {
  const line = firstUseLine(file);
  const path = el("a", { class: "hit-path", href: fileUrl(file, "", line) }, pathParts(file));
  const lang = file.lang ? file.lang.charAt(0).toUpperCase() + file.lang.slice(1) : "";
  const meta = el("span", { class: "hit-meta", text: [lang, file.license].filter(Boolean).join(" · ") });
  const url = githubUrl(file);
  if (url) meta.append(" · ", el("a", { href: url + "#L" + line, target: "_blank", rel: "noopener noreferrer", text: "GitHub" }));
  const actions = el("div", { class: "usage-actions" }, [meta]);
  const item = el("li", { class: "hit" }, [el("div", { class: "hit-head" }, [path, actions])]);
  if (!file.example) {
    item.append(el("p", { class: "hit-note", text: "Imported on line " + file.importLine + "; no line using it was found." }));
    return item;
  }
  const lines = dedent(file.example.lines);
  const pre = renderCode(lines);
  item.append(pre);
  if (file.example.complete) {
    const note = el("p", { class: "hit-note" });
    note.hidden = true;
    actions.append(copyButton(file, lines, pre, note));
    item.append(note);
  } else {
    item.append(el("p", { class: "hit-note", text: "This line is too long to show whole. Open the file to copy it." }));
  }
  return item;
}

function show(data) {
  const state = stateOf(data);
  if (state === "unknown") {
    showNothing(cls, data);
    return;
  }
  showTitle(data.name);
  if (state === "unused") {
    showNothing(data.name, data);
    return;
  }
  message.textContent = "";
  counts.textContent = countText(data.totalFiles, data.repos.length)
    + (data.totalFiles > data.files.length ? " Showing " + data.files.length + " of " + data.totalFiles.toLocaleString("en-US") + " files." : "");
  counts.hidden = false;
  showOthers(data);
  list.replaceChildren(...data.files.map(renderFile));
  list.hidden = false;
}

async function load(retried) {
  // the Retry button is about to go, so focus moves to the heading instead of dropping to the page
  if (retried) title.focus();
  failure.replaceChildren();
  message.textContent = "Finding files that import " + cls + "…";
  try {
    show(await usagesApi(cls));
  } catch (err) {
    const { text, retry } = failureText(err, cls);
    // what was typed is not a class, so it does not stay as the heading
    if (err.status === 400) {
      title.textContent = "Class usage";
      title.classList.remove("mono");
    }
    message.textContent = "";
    const note = el("p", { class: "error", text });
    failure.replaceChildren(note);
    if (retry) {
      const button = el("button", { type: "button", class: "linkish", text: "Retry" });
      button.addEventListener("click", () => load(true));
      note.append(" ", button);
      if (retried) button.focus();
    }
  }
}

focusSearchOnSlash();
input.value = cls;
if (cls) {
  document.title = cls + " usage - ursa";
  showTitle(cls);
  load(false);
} else {
  showStart();
}
