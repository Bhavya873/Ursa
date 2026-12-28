// How it works page: the top-bar search, the index-format explorer, and the add-a-file demo.
import { clear, el, plural } from "./dom.js";
import { describeError, explainApi, wasCancelled } from "./api.js";
import { initDemo } from "./demo.js";

const MAX_BYTES = 20 * 1024;

// ---- top bar ----

document.querySelector("#search-form").addEventListener("submit", (event) => {
  event.preventDefault();
  const q = document.querySelector("#q").value.trim();
  location.href = q ? "/search.html?q=" + encodeURIComponent(q) : "/search.html";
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

const MAX_ROWS = 40;

function show(res) {
  const totals = res.totals;
  const detail = new Map(res.terms.map((t) => [t.term, t]));
  const counts = new Map(res.termFrequencies.map((t) => [t.term, t.tf]));
  // Terms with full detail come first, in the API's order (most lines first), then the rest by count.
  const order = res.terms.map((t) => t.term).concat(res.termFrequencies.map((t) => t.term).filter((t) => !detail.has(t)));
  const shown = order.slice(0, MAX_ROWS);

  document.querySelector("#tokens-intro").textContent =
    plural(res.tokenCount, "token") + " from " + plural(res.lineCount, "non-empty line") + ", " + plural(res.termCount, "distinct term")
    + ". Identifiers are split on camelCase, underscores and digits, and the whole identifier is kept too.";

  const note = [];
  if (shown.length < res.termCount) note.push("Showing " + shown.length + " of " + res.termCount + " terms.");
  if (res.terms.length < shown.length) note.push("The server returns postings, gaps and bytes for the " + res.terms.length + " terms found in the most lines; the rest show a dash.");
  document.querySelector("#table-note").textContent = note.join(" ");

  const dash = "–";
  table(document.querySelector("#explain-table"),
    [{ text: "Term" }, { text: "Count", num: true }, { text: "Postings (docId, tf)" }, { text: "Gaps" }, { text: "Bytes (hex)" }, { text: "Size", num: true }],
    shown.map((term) => {
      const t = detail.get(term);
      return [term, counts.has(term) ? counts.get(term) : dash,
        t ? t.postings.map((p) => "(" + p.docId + ", " + p.tf + ")").join(" ") : dash,
        t ? t.gaps.join(" ") : dash,
        t ? t.hex : dash,
        t ? t.sizes.gapVariable + " B" : dash];
    }), [0, 2, 3, 4]);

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
