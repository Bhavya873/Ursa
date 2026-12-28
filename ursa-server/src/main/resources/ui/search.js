// The search page: the URL holds the query and filters, the page shows what the URL says.
// Keyword search (BM25) over Java and Scala code, not semantic search.
//
// Tested example queries on the 9-repo pilot index, all-words mode:
//   "rate limiter"  -> guava RateLimiterTest.java, RateLimiter.java (guava/src), RateLimiter.java (android/guava/src)
//   "loading cache" -> guava LoadingCache.java, ForwardingLoadingCache.java, EmptyCachesTest.java
//   "splitter"      -> guava Splitter.java (guava/src), Splitter.java (android/guava/src), SplitterTest.java
import { clear, el } from "./dom.js";
import { cachedHealth, describeError, relatedApi, searchApi, startRequest, wasCancelled } from "./api.js";
import { foldHits, renderRow } from "./results.js";

const input = document.querySelector("#q");
const intro = document.querySelector("#intro");
const area = document.querySelector("#search-area");
const countEl = document.querySelector("#count");
const relatedEl = document.querySelector("#related");
const message = document.querySelector("#message");
const list = document.querySelector("#results");

// What the URL says: query, language ("" = all) and mode ("and" or "or").
let state = { q: "", lang: "", mode: "and" };
// The count line of the results on screen, so a failed search can put it back.
let renderedCount = "";

function stateFromSearch(search) {
  const p = new URLSearchParams(search);
  const lang = p.get("lang");
  return { q: (p.get("q") || "").trim(), lang: lang === "java" || lang === "scala" ? lang : "", mode: p.get("mode") === "or" ? "or" : "and" };
}

// Defaults are left out of the URL.
function urlFor(s) {
  const p = new URLSearchParams();
  if (s.q) p.set("q", s.q);
  if (s.q && s.lang) p.set("lang", s.lang);
  if (s.q && s.mode === "or") p.set("mode", "or");
  const text = p.toString();
  return "/" + (text ? "?" + text : "");
}

// Searching pushes a history entry, so back and forward walk through earlier searches.
function navigate(next) {
  const url = urlFor(next);
  if (url === location.pathname + location.search) history.replaceState(null, "", url);
  else history.pushState(null, "", url);
  show(next);
}

function show(next) {
  state = next;
  input.value = next.q;
  syncToggles();
  if (next.q) {
    run();
  } else {
    startRequest();
    list.classList.remove("loading");
    clear(list);
    message.hidden = true;
    renderedCount = "";
    countEl.textContent = "";
    document.title = "ursa";
    intro.hidden = false;
    area.hidden = true;
  }
}

function syncToggles() {
  for (const button of document.querySelectorAll("[data-lang]")) {
    button.setAttribute("aria-pressed", String(button.dataset.lang === state.lang));
  }
  for (const button of document.querySelectorAll("[data-mode]")) {
    button.setAttribute("aria-pressed", String(button.dataset.mode === state.mode));
  }
}

// ---- events ----

document.querySelector("#search-form").addEventListener("submit", (event) => {
  event.preventDefault();
  const q = input.value.trim();
  if (q) navigate({ ...state, q });
});

for (const button of document.querySelectorAll("[data-lang]")) {
  button.addEventListener("click", () => navigate({ ...state, lang: button.dataset.lang }));
}
for (const button of document.querySelectorAll("[data-mode]")) {
  button.addEventListener("click", () => navigate({ ...state, mode: button.dataset.mode }));
}

// Links marked data-nav change the state without a page load.
document.addEventListener("click", (event) => {
  const link = event.target.closest("a[data-nav]");
  if (!link || event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
  event.preventDefault();
  navigate(stateFromSearch(new URL(link.href).search));
});

window.addEventListener("popstate", () => show(stateFromSearch(location.search)));

export function initSearch() {
  show(stateFromSearch(location.search));
}

// ---- searching ----

async function run() {
  const signal = startRequest();
  const s = state;
  document.title = s.q + " - ursa";
  intro.hidden = true;
  area.hidden = false;
  message.hidden = true;
  countEl.textContent = "Searching…";
  list.classList.add("loading");
  try {
    const res = await searchApi(s.q, { mode: s.mode, lang: s.lang, k: 10, signal });
    const health = await cachedHealth();
    if (signal.aborted) return;
    list.classList.remove("loading");
    render(res, signal, health ? health.rankWeight : undefined);
  } catch (err) {
    if (signal.aborted || wasCancelled(err)) return;
    list.classList.remove("loading");
    countEl.textContent = renderedCount;
    // earlier results stay on screen, with a short note
    showMessage(describeError(err) + (list.children.length ? " Showing the previous results." : ""), "Retry", run, true);
  }
}

function showMessage(text, actionLabel, onAction, isError) {
  clear(message);
  message.className = isError ? "note error" : "note";
  message.setAttribute("role", isError ? "alert" : "status");
  message.append(text);
  if (actionLabel) {
    const action = el("button", { type: "button", class: "linkish", text: actionLabel });
    action.addEventListener("click", onAction);
    message.append(" ", action);
  }
  message.hidden = false;
}

function render(res, signal, rankWeight) {
  message.hidden = true;
  clear(list);
  renderedCount = res.total.toLocaleString("en-US") + (res.total === 1 ? " file" : " files") + " · " + Math.round(res.tookMs) + " ms";
  countEl.textContent = renderedCount;
  for (const row of foldHits(res.hits)) {
    list.append(renderRow(row, res.termStats, rankWeight, state.q));
  }
  if (res.hits.length === 0) showEmpty();
  loadRelated(res, signal);
}

function showEmpty() {
  if (state.mode === "and") {
    showMessage("No files match all words.", "Try any word", () => navigate({ ...state, mode: "or" }), false);
  } else if (state.lang) {
    showMessage("No " + (state.lang === "java" ? "Java" : "Scala") + " files match.", "All languages", () => navigate({ ...state, lang: "" }), false);
  } else {
    showMessage("No files match.", "", null, false);
  }
}

// ---- related terms ----

// Related terms of the query's first two terms, merged by PMI, without words already in the query.
async function loadRelated(res, signal) {
  relatedEl.hidden = true;
  clear(relatedEl);
  const answers = await Promise.allSettled(res.terms.slice(0, 2).map((t) => relatedApi(t, signal)));
  if (signal.aborted) return;
  const inQuery = new Set(res.terms.map((t) => t.toLowerCase()));
  const best = new Map();
  for (const answer of answers) {
    if (answer.status !== "fulfilled" || !answer.value) continue;
    for (const r of answer.value.related || []) {
      if (inQuery.has(r.term.toLowerCase())) continue;
      if (!best.has(r.term) || best.get(r.term) < r.pmi) best.set(r.term, r.pmi);
    }
  }
  const top = [...best.entries()].sort((a, b) => b[1] - a[1]).slice(0, 4);
  if (top.length === 0) return;
  relatedEl.append("Related:");
  for (const [term] of top) {
    relatedEl.append(el("a", { href: urlFor({ ...state, q: term }), "data-nav": "", text: term }));
  }
  relatedEl.hidden = false;
}
