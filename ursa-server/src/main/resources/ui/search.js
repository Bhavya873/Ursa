// The search form, the results list and the "Technical details" section.
// The box is keyword search (BM25 over identifier words), not semantic search.
//
// Example buttons (in index.html), tested against the pilot index (5,433 files, 9 Java/Scala repos),
// all-words mode, top 3 results:
//   "rate limiter"  -> guava RateLimiterTest.java (android/guava-tests), RateLimiter.java (guava/src),
//                      RateLimiter.java (android/guava/src)
//   "loading cache" -> guava LoadingCache.java, ForwardingLoadingCache.java, EmptyCachesTest.java
//   "splitter"      -> guava Splitter.java (guava/src), Splitter.java (android/guava/src), SplitterTest.java
// Rejected after testing: "retry" (top hits are Striped64/LongAdder), "backoff" (no matches),
// "cache loader" (top hits are cache tests, not the loader).
import { byId, clear, el, fixed } from "./dom.js";
import * as api from "./api.js";
import { renderHit } from "./results.js";
import { session } from "./session.js";
import { openWalkthrough } from "./walkthrough.js";

const form = byId("search-form");
const input = byId("q");
const filters = byId("filters");
const status = byId("status");
const list = byId("results");
const actions = byId("result-actions");
const tech = byId("tech");

const settings = { mode: "and", lang: "" };

form.addEventListener("submit", (event) => {
  event.preventDefault();
  const query = input.value.trim();
  if (query) runSearch(query);
});

for (const button of document.querySelectorAll("[data-query]")) {
  button.addEventListener("click", () => {
    input.value = button.dataset.query;
    runSearch(button.dataset.query);
  });
}

for (const radio of filters.querySelectorAll("input[type=radio]")) {
  radio.addEventListener("change", () => {
    settings[radio.name] = radio.value;
    if (session.search) runSearch(session.search.query);
  });
}
filters.addEventListener("submit", (event) => event.preventDefault());

function resetView() {
  clear(list);
  clear(actions);
  status.textContent = "";
  status.className = "";
}

async function runSearch(query) {
  const signal = api.newOperation();
  resetView();
  filters.hidden = false;
  tech.hidden = true;
  status.textContent = "Searching…";
  try {
    const res = await api.search(query, { mode: settings.mode, lang: settings.lang, signal });
    session.search = { query, res };
    showSearch(res);
  } catch (err) {
    if (api.isAbort(err)) return;
    showError(err, () => runSearch(query));
  }
}

function showError(err, retry) {
  resetView();
  const message = err.status === 429
    ? "Too many searches in a short time. Wait a minute, then try again."
    : err.status === 400
      ? "That search could not be run. Try different words."
      : "The search failed. Check your connection and try again.";
  list.append(el("p", { class: "error", role: "alert", text: message }));
  const button = el("button", { type: "button", text: "Try again" });
  button.addEventListener("click", retry);
  actions.append(button);
}

// Shows the last search the person ran.
export function showSearch(res) {
  resetView();
  filters.hidden = false;
  tech.hidden = false;
  if (res.hits.length === 0) {
    list.append(el("p", { class: "empty", text: "No code matched. Try fewer or different words." }));
    renderTechnical(res);
    return;
  }
  status.textContent = res.hits.length < res.total
    ? "Showing the best " + res.hits.length + " of " + res.total + " matching files"
    : res.total + " matching file" + (res.total === 1 ? "" : "s");
  list.append(el("ol", { class: "hits" }, res.hits.map((hit) => renderHit(hit, false))));
  const why = el("button", { type: "button", class: "text-button", text: "How did Ursa find these?" });
  why.addEventListener("click", () => openWalkthrough("search", why));
  actions.append(why);
  renderTechnical(res);
}

// Shows the result of searching for an added example, with the added document highlighted.
export function showExample(res, docId, onWhy) {
  resetView();
  filters.hidden = true;
  tech.hidden = true;
  list.append(el("ol", { class: "hits" }, res.hits.map((hit) => renderHit(hit, hit.docId === docId))));
  const why = el("button", { type: "button", class: "text-button", text: "How did this become searchable?" });
  why.addEventListener("click", () => onWhy(why));
  actions.append(why);
  if (session.search) {
    const back = el("button", { type: "button", class: "text-button", text: "Back to my results" });
    back.addEventListener("click", () => {
      api.newOperation();
      showSearch(session.search.res);
    });
    actions.append(back);
  }
  const highlighted = list.querySelector(".highlighted");
  if (highlighted) highlighted.focus();
}

export function setStatus(text) {
  status.textContent = text;
}

function renderTechnical(res) {
  byId("tech-summary").textContent = "Searched for " + res.terms.length + " word" + (res.terms.length === 1 ? "" : "s")
    + " (" + res.terms.join(", ") + ") in " + (res.mode === "and" ? "all-words" : "any-word") + " mode: "
    + res.total + " matching files, answered by the server in " + fixed(res.tookMs) + " ms.";
  const table = byId("tech-table");
  clear(table);
  if (res.hits.length) {
    const head = ["File", "BM25", "Repo rank", "Final", "Matched words"].map((text) => el("th", { scope: "col", text }));
    const rows = res.hits.map((hit) => el("tr", {}, [
      el("td", { text: hit.path.split("/").pop() }),
      el("td", { class: "num", text: fixed(hit.score.bm25) }),
      el("td", { class: "num", text: fixed(hit.score.repoRank) }),
      el("td", { class: "num", text: fixed(hit.score.final) }),
      el("td", { text: hit.matchedTerms.join(", ") })
    ]));
    table.append(el("thead", {}, [el("tr", {}, head)]), el("tbody", {}, rows));
  }
  api.health().then((h) => {
    byId("tech-server").textContent = "Server: " + h.numDocs + " files, " + h.numRepos + " repos, "
      + h.numTerms + " distinct terms held in memory.";
  }).catch(() => {
    byId("tech-server").textContent = "Server status is not available.";
  });
}
