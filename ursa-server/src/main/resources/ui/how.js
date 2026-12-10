// How it works page: the top-bar search, the index-format explorer, and the add-a-file demo.
import { clear, el, plural } from "./dom.js";
import { describeError, explainApi, wasCancelled } from "./api.js";
import { initDemo } from "./demo.js";

const MAX_BYTES = 20 * 1024;

// ---- top bar ----

document.querySelector("#search-form").addEventListener("submit", (event) => {
  event.preventDefault();
  const q = document.querySelector("#q").value.trim();
  location.href = q ? "/?q=" + encodeURIComponent(q) : "/";
});

// "/" focuses the search field unless focus is already in a text field.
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

// ---- explorer ----

const code = document.querySelector("#code");
const runButton = document.querySelector("#explain-run");
const explainStatus = document.querySelector("#explain-status");
const out = document.querySelector("#explain-out");
let explainRequest = null;

function table(node, headers, rows, monoColumns) {
  clear(node);
  const head = el("tr", {}, headers.map((h, i) => el("th", { scope: "col", class: h.num ? "num" : "", text: h.text })));
  const body = rows.map((row) => el("tr", {}, row.map((cell, i) => {
    const classes = [headers[i].num ? "num" : "", (monoColumns || []).includes(i) ? "mono" : ""].filter(Boolean).join(" ");
    return el("td", { class: classes, text: String(cell) });
  })));
  node.append(el("thead", {}, [head]), el("tbody", {}, body));
}

function show(res) {
  const terms = res.terms;
  const totals = res.totals;

  document.querySelector("#tokens-intro").textContent =
    plural(res.tokenCount, "token") + " from " + plural(res.lineCount, "non-empty line") + ", " + plural(res.termCount, "distinct term")
    + ". Identifiers are split on camelCase, underscores and digits, and the whole identifier is kept too."
    + (res.termFrequencies.length < res.termCount ? " The table shows the " + res.termFrequencies.length + " most frequent terms." : "");
  table(document.querySelector("#tokens-table"),
    [{ text: "Term" }, { text: "Count", num: true }],
    res.termFrequencies.map((t) => [t.term, t.tf]), [0]);

  document.querySelector("#postings-intro").textContent =
    "Each term maps to a list of (docId, tf) pairs sorted by docId, where tf is how often the term appears in that line."
    + (terms.length < totals.terms ? " Showing " + terms.length + " of " + totals.terms + " terms, those in the most lines first." : "");
  table(document.querySelector("#postings-table"),
    [{ text: "Term" }, { text: "Lines", num: true }, { text: "Postings (docId, tf)" }],
    terms.map((t) => [t.term, t.df, t.postings.map((p) => "(" + p.docId + ", " + p.tf + ")").join(" ")]), [0, 2]);

  table(document.querySelector("#gaps-table"),
    [{ text: "Term" }, { text: "docIds" }, { text: "Gaps" }],
    terms.map((t) => [t.term, t.postings.map((p) => p.docId).join(" "), t.gaps.join(" ")]), [0, 1, 2]);

  table(document.querySelector("#bytes-table"),
    [{ text: "Term" }, { text: "Bytes (hex)" }, { text: "Size", num: true }],
    terms.map((t) => [t.term, t.hex, t.sizes.gapVariable + " B"]), [0, 1]);

  const saved = totals.rawLongs > 0 ? Math.round((1 - totals.gapVariable / totals.rawLongs) * 100) : 0;
  document.querySelector("#size-line").textContent =
    "All " + plural(totals.terms, "term") + ": raw 8-byte ids take " + totals.rawLongs + " B, gaps as fixed ints take " + totals.gapFixed
    + " B, gaps as VLong and VInt take " + totals.gapVariable + " B"
    + (totals.rawLongs > 0 ? ", " + Math.abs(saved) + "% " + (saved >= 0 ? "smaller" : "larger") + " than raw." : ".");

  out.hidden = false;
}

async function run() {
  const text = code.value;
  if (!text.trim()) {
    out.hidden = true;
    explainStatus.textContent = "The box is empty. Paste some code, then select Run.";
    return;
  }
  if (new TextEncoder().encode(text).length > MAX_BYTES) {
    explainStatus.textContent = "That is more than 20 KB. Paste a shorter snippet.";
    return;
  }
  if (explainRequest) explainRequest.abort();
  explainRequest = new AbortController();
  runButton.disabled = true;
  explainStatus.textContent = "Running.";
  try {
    const res = await explainApi(text, explainRequest.signal);
    show(res);
    explainStatus.textContent = "Done.";
  } catch (err) {
    if (wasCancelled(err)) return;
    out.hidden = true;
    explainStatus.textContent = "Nothing was shown. " + describeError(err);
  }
  runButton.disabled = false;
}

runButton.addEventListener("click", run);

run();
initDemo();
