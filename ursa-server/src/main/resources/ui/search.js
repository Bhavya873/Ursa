// Search form, results list and "Technical details".
// The box is keyword search (BM25 over words found in identifiers and comments), not semantic search.
//
// Example buttons (written in index.html), tested on the pilot index (5,433 files, 9 Java/Scala
// repos), all-words mode, top 3 results:
//   "rate limiter"  -> guava RateLimiterTest.java, RateLimiter.java (guava/src), RateLimiter.java (android/guava/src)
//   "loading cache" -> guava LoadingCache.java, ForwardingLoadingCache.java, EmptyCachesTest.java
//   "splitter"      -> guava Splitter.java (guava/src), Splitter.java (android/guava/src), SplitterTest.java
// Rejected after testing: "retry" (top hits are Striped64 and LongAdder), "backoff" (no matches),
// "cache loader" (top hits are cache tests, not the loader).
import { clear, el, formatMs, plural } from "./dom.js";
import { describeError, healthApi, searchApi, startRequest, wasCancelled } from "./api.js";
import { renderHit } from "./results.js";
import { session } from "./session.js";

const searchForm = document.querySelector("#search-form");
const queryInput = document.querySelector("#q");
const filters = document.querySelector("#filters");
const status = document.querySelector("#status");
const message = document.querySelector("#message");
const resultList = document.querySelector("#results");
const technical = document.querySelector("#tech");
const howButton = document.querySelector("#how-button");

// The filters the person has chosen. They stay set between searches.
let mode = "and";
let language = "";

// ---- events ----

searchForm.addEventListener("submit", (event) => {
  event.preventDefault();
  const query = queryInput.value.trim();
  if (query) searchCode(query);
});

// An example button fills the box and searches straight away.
for (const button of document.querySelectorAll("[data-query]")) {
  button.addEventListener("click", () => {
    queryInput.value = button.dataset.query;
    searchCode(button.dataset.query);
  });
}

filters.addEventListener("submit", (event) => event.preventDefault());
for (const radio of filters.querySelectorAll("input[type=radio]")) {
  radio.addEventListener("change", () => {
    if (radio.name === "mode") mode = radio.value;
    if (radio.name === "language") language = radio.value;
    const query = queryInput.value.trim();
    if (query) searchCode(query);
  });
}

// ---- searching ----

export async function searchCode(query) {
  const signal = startRequest();
  filters.hidden = false;
  message.hidden = true;
  status.textContent = "Searching…";
  if (resultList.children.length) resultList.classList.add("loading");
  try {
    const res = await searchApi(query, { mode, lang: language, signal });
    session.search = { query, res };
    resultList.classList.remove("loading");
    renderResults(res);
  } catch (err) {
    if (wasCancelled(err)) return;
    resultList.classList.remove("loading");
    // earlier results stay on screen; the error is shown next to them
    showMessage("error", "Search failed. " + describeError(err), "Try again", () => searchCode(query));
    status.textContent = resultList.children.length ? "The results below are from your earlier search." : "";
  }
}

// ---- showing results ----

function showMessage(kind, text, buttonLabel, onClick) {
  clear(message);
  message.className = "message " + kind;
  message.setAttribute("role", kind === "error" ? "alert" : "status");
  message.append(el("p", { text }));
  const button = el("button", { type: "button", text: buttonLabel });
  button.addEventListener("click", onClick);
  message.append(button);
  message.hidden = false;
}

function renderResults(res) {
  message.hidden = true;
  clear(resultList);
  clear(status);
  technical.hidden = false;
  howButton.textContent = "How this search worked";

  if (res.hits.length === 0) {
    showMessage("empty", "No files matched. Try fewer words, or choose Any word.", "Edit search", () => {
      queryInput.focus();
      queryInput.select();
    });
    renderTechnicalDetails(res);
    return;
  }

  const shown = res.hits.length;
  const count = shown < res.total ? "Showing " + shown + " of " + res.total + " matching files" : plural(shown, "result");
  status.append(count + ". Search time: ", el("strong", { text: formatMs(res.tookMs) }));
  for (const hit of res.hits) {
    resultList.append(renderHit(hit, false));
  }
  renderTechnicalDetails(res);
}

// Used by the add-example flow: shows the search for the example, with the new document highlighted.
export function showExampleResult(res, docId) {
  message.hidden = true;
  clear(resultList);
  clear(status);
  filters.hidden = true;
  technical.hidden = true;
  status.textContent = "Your temporary example is highlighted below.";
  for (const hit of res.hits) {
    resultList.append(renderHit(hit, hit.docId === docId));
  }
  const highlighted = resultList.querySelector(".highlighted");
  if (highlighted) highlighted.focus();
}

// Goes back to the last search the person ran.
export function restoreSearch() {
  startRequest();
  queryInput.focus();
  if (session.search) {
    filters.hidden = false;
    renderResults(session.search.res);
  } else {
    clear(resultList);
    clear(status);
    message.hidden = true;
  }
}

function renderTechnicalDetails(res) {
  const modeName = res.mode === "and" ? "all words" : "any word";
  document.querySelector("#tech-summary").textContent = "Words searched: " + res.terms.join(", ") + " (" + modeName + "). "
    + res.total + " matching files. Search time is measured inside the server and does not include the network.";

  const table = document.querySelector("#tech-table");
  clear(table);
  if (res.hits.length > 0) {
    const headings = ["File", "Text score (BM25)", "Repo rank", "Final score", "Matched words"];
    table.append(el("thead", {}, [el("tr", {}, headings.map((text) => el("th", { scope: "col", text })))]));
    const body = el("tbody");
    for (const hit of res.hits) {
      body.append(el("tr", {}, [
        el("td", { text: hit.path.split("/").pop() }),
        el("td", { class: "number", text: hit.score.bm25.toFixed(2) }),
        el("td", { class: "number", text: hit.score.repoRank.toFixed(2) }),
        el("td", { class: "number", text: hit.score.final.toFixed(2) }),
        el("td", { text: hit.matchedTerms.join(", ") })
      ]));
    }
    table.append(body);
  }

  const server = document.querySelector("#tech-server");
  healthApi().then((h) => {
    server.textContent = "Server: " + h.numDocs + " files, " + h.numRepos + " repositories, " + h.numTerms + " distinct terms held in memory.";
  }).catch(() => {
    server.textContent = "Server status is not available.";
  });
}
