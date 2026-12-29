// The search page: the URL holds the query and filters, the page shows what the URL says.
// Keyword search (BM25) over Java and Scala code, not semantic search.
//
// Tested example queries on the 9-repo pilot index, all-words mode:
//   "rate limiter"  -> guava RateLimiterTest.java, RateLimiter.java (guava/src), RateLimiter.java (android/guava/src)
//   "loading cache" -> guava LoadingCache.java, ForwardingLoadingCache.java, EmptyCachesTest.java
//   "splitter"      -> guava Splitter.java (guava/src), Splitter.java (android/guava/src), SplitterTest.java
import { clear, el, offerList } from "./dom.js";
import { cachedHealth, describeError, relatedApi, searchApi, startRequest, wasCancelled } from "./api.js";
import { foldHits, renderRow } from "./results.js";
import { applySearch, emptyNote, helpRows, normaliseQuery, readFilters, stateFromSearch, urlFor, withFilter, withoutFilters } from "./query.js";

const input = document.querySelector("#q");
const intro = document.querySelector("#intro");
const area = document.querySelector("#search-area");
const countEl = document.querySelector("#count");
const relatedEl = document.querySelector("#related");
const message = document.querySelector("#message");
const list = document.querySelector("#results");
const filterForm = document.querySelector("#filters");
const fields = { repo: document.querySelector("#repo"), path: document.querySelector("#path") };
const clearButton = document.querySelector("#clear-filters");

// What the address says: the query, filters included, and the mode ("and" or "or").
let state = { q: "", mode: "and" };
// The count line of the results on screen, so a failed search can put it back.
let renderedCount = "";
// Repositories seen in results, offered as suggestions for the repository filter.
const seenRepos = new Set();

// Hiding or removing the focused element would drop keyboard focus to the page, so it moves to the box first.
function keepFocus(node) {
  if (node.contains(document.activeElement)) input.focus({ preventScroll: true });
}

function hide(node) {
  keepFocus(node);
  node.hidden = true;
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
  // read before the controls change: the browser drops focus from a control as soon as it is hidden
  const inResults = area.contains(document.activeElement);
  input.value = next.q;
  syncControls();
  if (next.q) {
    run();
  } else {
    startRequest();
    list.classList.remove("loading");
    keepFocus(list);
    clear(list);
    message.hidden = true;
    renderedCount = "";
    countEl.textContent = "";
    document.title = "Code search - ursa";
    // removing the only filter of a filters-only search hides the controls; keep the keyboard somewhere
    if (inResults) input.focus();
    intro.hidden = false;
    area.hidden = true;
  }
}

// The controls show what the query in the box says, also while it is being typed.
function syncControls() {
  const filters = readFilters(input.value);
  for (const button of document.querySelectorAll("[data-lang]")) {
    button.setAttribute("aria-pressed", String(button.dataset.lang === filters.lang));
  }
  for (const button of document.querySelectorAll("[data-mode]")) {
    button.setAttribute("aria-pressed", String(button.dataset.mode === state.mode));
  }
  for (const key in fields) {
    fields[key].value = filters[key];
    fields[key].setCustomValidity("");
  }
  if (filters.lang || filters.repo || filters.path) clearButton.hidden = false;
  else hide(clearButton);
}

// Searches for q when it differs from the search on screen.
function apply(q, mode = state.mode) {
  applySearch(state, q, mode, {
    search: navigate,
    reflect: (same) => {
      input.value = same;
      syncControls();
    }
  });
}

// Puts what a filter field says into the query. The server splits on spaces, so a value cannot hold one.
function applyField(key) {
  const field = fields[key];
  const value = field.value.trim().replace(new RegExp("^" + key + ":", "i"), "");
  field.setCustomValidity(/\s/.test(value) ? "A filter cannot contain spaces." : "");
  if (field.reportValidity()) apply(withFilter(input.value, key, value));
}

// The control that was used goes away, so focus moves to the first filter.
function focusFilters() {
  filterForm.querySelector("button").focus();
}

function clearFilters() {
  apply(withoutFilters(input.value));
  if (state.q) focusFilters();
}

// ---- events ----

document.querySelector("#search-form").addEventListener("submit", (event) => {
  event.preventDefault();
  const q = normaliseQuery(input.value);
  if (q) navigate({ ...state, q });
});
input.addEventListener("input", syncControls);

// Enter in a field, or leaving a changed field, applies it.
for (const key in fields) {
  fields[key].addEventListener("change", () => applyField(key));
  fields[key].addEventListener("input", () => fields[key].setCustomValidity(""));
  // Leaving a refused value behind puts the field back to what the box says. The wait lets
  // reportValidity keep the focus on the field first, while its message is showing.
  fields[key].addEventListener("blur", () => setTimeout(() => {
    if (document.activeElement !== fields[key] && !fields[key].validity.valid) syncControls();
  }, 0));
}
filterForm.addEventListener("submit", (event) => {
  event.preventDefault();
  const key = Object.keys(fields).find((k) => fields[k] === document.activeElement);
  if (key) applyField(key);
});
for (const button of document.querySelectorAll("[data-lang]")) {
  button.addEventListener("click", () => apply(withFilter(input.value, "lang", button.dataset.lang)));
}
for (const button of document.querySelectorAll("[data-mode]")) {
  button.addEventListener("click", () => apply(input.value, button.dataset.mode));
}
clearButton.addEventListener("click", clearFilters);

// Links marked data-nav change the state without a page load.
document.addEventListener("click", (event) => {
  const link = event.target.closest("a[data-nav]");
  if (!link || event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
  event.preventDefault();
  navigate(stateFromSearch(new URL(link.href).search));
});

window.addEventListener("popstate", () => show(stateFromSearch(location.search)));

export function initSearch() {
  const first = stateFromSearch(location.search);
  // an older or hand-written address is rewritten to the form the controls produce
  history.replaceState(null, "", urlFor(first) + location.hash);
  show(first);
}

// ---- searching ----

async function run() {
  const signal = startRequest();
  const s = state;
  document.title = s.q + " - ursa";
  hide(intro);
  area.hidden = false;
  hide(message);
  countEl.textContent = "Searching…";
  list.classList.add("loading");
  try {
    const res = await searchApi(s.q, { mode: s.mode, k: 10, signal });
    const health = await cachedHealth();
    if (signal.aborted) return;
    list.classList.remove("loading");
    render(res, signal, health ? health.rankWeight : undefined);
  } catch (err) {
    if (signal.aborted || wasCancelled(err)) return;
    list.classList.remove("loading");
    // a count and related terms belong to results; with none on screen they would describe another search
    countEl.textContent = list.children.length ? renderedCount : "";
    if (!list.children.length) hide(relatedEl);
    // earlier results stay on screen, with a short note
    showMessage(describeError(err) + (list.children.length ? " Showing the previous results." : ""), [["Retry", run]], true);
  }
}

// actions: [[label, onClick], ...], shown as buttons after the text.
function showMessage(text, actions, isError) {
  clear(message);
  message.className = isError ? "note error" : "note";
  message.setAttribute("role", isError ? "alert" : "status");
  message.append(text);
  for (const [label, onClick] of actions) {
    const action = el("button", { type: "button", class: "linkish", text: label });
    action.addEventListener("click", onClick);
    message.append(" ", action);
  }
  message.hidden = false;
}

function render(res, signal, rankWeight) {
  message.hidden = true;
  keepFocus(list);
  clear(list);
  // a query of filters alone has nothing to search for, so there is no count to show
  renderedCount = res.terms.length
    ? res.total.toLocaleString("en-US") + (res.total === 1 ? " file" : " files") + " · " + Math.round(res.tookMs) + " ms"
    : "";
  countEl.textContent = renderedCount;
  for (const row of foldHits(res.hits)) {
    list.append(renderRow(row, res.termStats, rankWeight, state.q));
  }
  suggestRepos(res.hits);
  if (res.hits.length === 0) showEmpty(res);
  // with nothing found, a related term under the same filters would mostly lead nowhere
  if (res.hits.length) loadRelated(res, signal);
  else hide(relatedEl);
}

function suggestRepos(hits) {
  for (const hit of hits) seenRepos.add(hit.repo);
  document.querySelector("#repos").replaceChildren(...[...seenRepos].sort().map((repo) => el("option", { value: repo })));
}

function showEmpty(res) {
  const note = emptyNote(state.q, res.terms, state.mode);
  const { close, remove } = helpRows(state.q, res);
  const link = (q, attrs, children) => el("a", { href: urlFor({ ...state, q }), "data-nav": "", ...attrs }, children);
  // Clear filters is in the filter row just above, so it is not repeated here
  const actions = [];
  if (note.anyWord) {
    actions.push(["Try any word", () => {
      apply(state.q, "or");
      focusFilters();
    }]);
  }
  const offered = close.length || remove.length;
  showMessage(note.text, offered ? [] : actions, false);
  if (!offered) return;
  if (close.length) {
    message.append(el("p", { class: "offers-label", text: "Close names:" }),
      offerList(close.map((row) => ({ link: link(row.query, { class: "mono", text: row.query }), note: row.note }))));
  }
  if (remove.length) {
    message.append(offerList(remove.map((row) => ({
      link: link(row.query, {}, ["Remove ", el("span", { class: "mono", text: row.removed })]),
      note: row.note
    }))));
  }
  // after the offers, which are known to find files
  for (const [label, onClick] of actions) {
    const action = el("button", { type: "button", class: "linkish offers-more", text: label });
    action.addEventListener("click", onClick);
    message.append(action);
  }
}

// ---- related terms ----

// Related terms of the query's first two terms, merged by PMI, without words already in the query.
async function loadRelated(res, signal) {
  hide(relatedEl);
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
    // a related term replaces the words and keeps the filters
    const q = Object.entries(readFilters(state.q)).reduce((text, [key, value]) => withFilter(text, key, value), term);
    relatedEl.append(el("a", { href: urlFor({ ...state, q }), "data-nav": "", text: term }));
  }
  relatedEl.hidden = false;
}
