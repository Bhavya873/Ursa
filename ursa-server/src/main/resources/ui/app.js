"use strict";
/* Landing page: keyword search, the "See a live update" stepper, and the hooks for the walkthrough.
   The search box is keyword search (BM25 over identifier words), not semantic search.

   Example buttons, tested against the pilot index (5,433 files, 9 Java/Scala repos), mode=and, top 3:
     "rate limiter"  -> guava android/guava-tests/.../util/concurrent/RateLimiterTest.java,
                        guava/src/com/google/common/util/concurrent/RateLimiter.java,
                        android/guava/src/com/google/common/util/concurrent/RateLimiter.java
     "loading cache" -> android/guava/src/com/google/common/cache/LoadingCache.java,
                        .../cache/ForwardingLoadingCache.java, android/guava-tests/.../cache/EmptyCachesTest.java
     "splitter"      -> guava/src/com/google/common/base/Splitter.java,
                        android/guava/src/com/google/common/base/Splitter.java, android/guava-tests/.../base/SplitterTest.java
   Rejected after testing: "retry" (top hits are Striped64/LongAdder), "backoff" (no matches),
   "cache loader" (top hits are cache tests, not the loader). */

var EXAMPLES = [
  { label: "Limit requests", query: "rate limiter" },
  { label: "Cache data", query: "loading cache" },
  { label: "Split text", query: "splitter" }
];
var NAME_PATTERN = /^[A-Za-z][A-Za-z0-9_]{2,40}$/;

function el(tag, attrs, children) {
  var node = document.createElement(tag);
  Object.keys(attrs || {}).forEach(function (k) {
    if (k === "text") node.textContent = attrs[k];
    else node.setAttribute(k, attrs[k]);
  });
  (children || []).forEach(function (c) {
    node.appendChild(typeof c === "string" ? document.createTextNode(c) : c);
  });
  return node;
}
function $(id) { return document.getElementById(id); }
function clear(node) { while (node.firstChild) node.removeChild(node.firstChild); }
function fmt(x, d) { return Number(x).toFixed(d === undefined ? 2 : d); }

function getJson(url, options) {
  return fetch(url, options).then(function (r) {
    return r.json().then(function (body) {
      if (!r.ok) { var e = new Error(body && body.error ? body.error : "request failed"); e.status = r.status; throw e; }
      return body;
    }, function () { var e = new Error("request failed"); e.status = r.status; throw e; });
  });
}

// shared with walkthrough.js: the last real search and the last live update
window.UrsaLast = { search: null, live: null };

/* ---------- search ---------- */
var state = { query: "", mode: "and", lang: "" };
var form = $("search-form");
var input = $("q");
var results = $("results");

EXAMPLES.forEach(function (ex) {
  var b = el("button", { type: "button", class: "chip", text: ex.label });
  b.addEventListener("click", function () { input.value = ex.query; runSearch(ex.query); });
  $("examples").appendChild(b);
});

form.addEventListener("submit", function (e) {
  e.preventDefault();
  var q = input.value.trim();
  if (q) runSearch(q);
});
Array.prototype.forEach.call(document.querySelectorAll("input[name=mode], input[name=lang]"), function (r) {
  r.addEventListener("change", function () {
    state[r.name] = r.value;
    if (state.query) runSearch(state.query);
  });
});

function searchUrl(q, k, mode, lang) {
  return "/api/search?q=" + encodeURIComponent(q) + "&k=" + k + "&mode=" + mode + (lang ? "&lang=" + lang : "");
}

function runSearch(q) {
  state.query = q;
  clear(results);
  results.appendChild(el("p", { class: "placeholder", text: "Searching..." }));
  getJson(searchUrl(q, 8, state.mode, state.lang)).then(function (res) {
    window.UrsaLast.search = { query: q, mode: res.mode, lang: state.lang, res: res };
    renderResults(res);
  }).catch(function (err) {
    $("after").hidden = true;
    clear(results);
    var msg = err.status === 429 ? "Too many searches in a minute. Please wait a moment and try again."
      : err.status === 400 ? "That search could not be run. Try different words."
      : "Something went wrong. Please try again.";
    results.appendChild(el("p", { class: "error", role: "alert", text: msg }));
  });
}

function sourceHref(h) {
  if (h.demo || !/^[\w.-]+\/[\w.-]+$/.test(h.repo)) return null;
  return "https://github.com/" + h.repo + "/blob/HEAD/" + h.path.split("/").map(encodeURIComponent).join("/");
}

function renderSnippet(lines) {
  var pre = el("pre", { class: "snip", tabindex: "0", "aria-label": "Code snippet" });
  lines.forEach(function (l) {
    var row = el("div", {}, [el("span", { class: "ln", text: String(l.line) })]);
    var pos = 0;
    l.matches.forEach(function (m) {
      if (m[0] > pos) row.appendChild(document.createTextNode(l.text.substring(pos, m[0])));
      row.appendChild(el("mark", { text: l.text.substring(m[0], m[1]) }));
      pos = m[1];
    });
    row.appendChild(document.createTextNode(l.text.substring(pos) || " "));
    pre.appendChild(row);
  });
  return pre;
}

function renderHit(h) {
  var name = h.path.split("/").pop();
  var title = el("h3", { text: name });
  if (h.demo) title.appendChild(el("span", { class: "badge", text: "demo example" }));
  var href = sourceHref(h);
  var link = href ? el("a", { class: "src", href: href, target: "_blank", rel: "noopener noreferrer", text: "View source" })
    : el("span", { class: "muted", text: "Added for this demo, so there is no source page." });
  return el("article", { class: "result" }, [
    title,
    el("p", { class: "meta", text: h.repo + " · " + h.path + " · " + h.lang }),
    renderSnippet(h.snippet),
    link
  ]);
}

function renderResults(res) {
  clear(results);
  var after = $("after");
  after.hidden = false;
  renderTech(res);
  if (res.hits.length === 0) {
    results.appendChild(el("p", { class: "empty", text: "No code matched. Try fewer or different words." }));
    $("how-found").hidden = true;
    return;
  }
  $("how-found").hidden = false;
  var shown = res.hits.length;
  results.appendChild(el("p", { class: "count-line", text: shown < res.total
    ? "Showing the best " + shown + " of " + res.total + " matching files" : res.total + " matching file" + (res.total === 1 ? "" : "s") }));
  res.hits.forEach(function (h) { results.appendChild(renderHit(h)); });
}

/* ---------- technical details ---------- */
function renderTech(res) {
  $("tech-summary").textContent = "Searched for " + res.terms.length + " word" + (res.terms.length === 1 ? "" : "s") + " ("
    + res.terms.join(", ") + ") in " + (res.mode === "and" ? "all-words" : "any-word") + " mode. "
    + res.total + " matching files, answered in " + fmt(res.tookMs) + " ms on the server.";
  var table = $("tech-table");
  clear(table);
  if (res.hits.length) {
    var head = el("tr", {}, ["File", "BM25", "Repo rank", "Final", "Matched words"].map(function (t) { return el("th", { scope: "col", text: t }); }));
    table.appendChild(el("thead", {}, [head]));
    var body = el("tbody");
    res.hits.forEach(function (h) {
      body.appendChild(el("tr", {}, [
        el("td", { text: h.path.split("/").pop() }),
        el("td", { class: "num", text: fmt(h.score.bm25) }),
        el("td", { class: "num", text: fmt(h.score.repoRank) }),
        el("td", { class: "num", text: fmt(h.score.final) }),
        el("td", { text: h.matchedTerms.join(", ") })
      ]));
    });
    table.appendChild(body);
  }
  loadStatus();
}
function loadStatus() {
  getJson("/api/health").then(function (h) {
    $("tech-status").textContent = "Server: " + h.numDocs + " files, " + h.numRepos + " repos, " + h.numTerms + " distinct terms in memory.";
  }).catch(function () { $("tech-status").textContent = "Server status is not available."; });
}

$("how-found").addEventListener("click", function () {
  window.UrsaWalk.open("search", { search: window.UrsaLast.search }, $("how-found"));
});
$("how-btn").addEventListener("click", function () {
  window.UrsaWalk.open("search", { search: window.UrsaLast.search, live: window.UrsaLast.live }, $("how-btn"));
});

/* ---------- live update stepper ---------- */
var live = $("live");
var nameInput = $("live-name");
var checkBtn = $("live-check");
var addBtn = $("live-add");
var checkStatus = $("live-check-status");
var addStatus = $("live-add-status");
var liveOut = $("live-out");

function randomName() {
  var chars = "abcdefghijklmnopqrstuvwxyz0123456789";
  var bytes = new Uint8Array(6);
  (window.crypto || window.msCrypto).getRandomValues(bytes);
  var s = "ursaDemo";
  for (var i = 0; i < bytes.length; i++) s += chars.charAt(bytes[i] % chars.length);
  return s;
}
function resetLive() {
  nameInput.value = randomName();
  nameInput.disabled = false;
  checkBtn.disabled = false;
  addBtn.disabled = true;
  checkStatus.textContent = "";
  addStatus.textContent = "";
  clear(liveOut);
}
$("live-btn").addEventListener("click", function () {
  var open = live.hidden;
  live.hidden = !open;
  this.setAttribute("aria-expanded", open ? "true" : "false");
  if (open) {
    if (!nameInput.value) resetLive();
    nameInput.focus();
    live.scrollIntoView({ block: "nearest" });
  }
});
nameInput.addEventListener("input", function () {
  addBtn.disabled = true;
  checkStatus.textContent = "";
});
checkBtn.addEventListener("click", function () {
  var name = nameInput.value.trim();
  if (!NAME_PATTERN.test(name)) {
    checkStatus.textContent = "Use 3 to 41 letters, digits or underscores, starting with a letter.";
    checkStatus.className = "status bad";
    return;
  }
  checkStatus.className = "status";
  checkStatus.textContent = "Checking...";
  getJson(searchUrl(name, 1, "and", "")).then(function (res) {
    if (res.total === 0) {
      checkStatus.textContent = "Not found yet.";
      addBtn.disabled = false;
    } else {
      checkStatus.textContent = "That name already exists in the index. Please pick another name.";
      checkStatus.className = "status bad";
    }
  }).catch(function () {
    checkStatus.textContent = "Could not check. Please try again.";
    checkStatus.className = "status bad";
  });
});
addBtn.addEventListener("click", function () {
  var name = nameInput.value.trim();
  addBtn.disabled = true;
  checkBtn.disabled = true;
  nameInput.disabled = true;
  addStatus.className = "status";
  addStatus.textContent = "Adding...";
  clear(liveOut);
  var t0 = performance.now();
  var added = null;
  getJson("/api/demo/add", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ name: name }) })
    .then(function (a) { added = a; return getJson(searchUrl(name, 1, "and", "")); })
    .then(function (res) {
      if (!res.hits.length) throw new Error("not found after adding");
      clear(liveOut);
      var card = renderHit(res.hits[0]);
      var timing = el("p", { class: "timing", text: "Searchable after … ms" });
      liveOut.appendChild(card);
      liveOut.appendChild(timing);
      // measured from the click until the card has been painted
      requestAnimationFrame(function () {
        requestAnimationFrame(function () {
          var ms = Math.round(performance.now() - t0);
          timing.textContent = "Searchable after " + ms + " ms";
          addStatus.textContent = "";
          window.UrsaLast.live = { name: name, ms: ms, serverMs: added.tookMs, docId: added.docId,
            nameTokens: added.nameTokens, tokens: added.tokens, hit: res.hits[0] };
          liveOut.appendChild(el("p", { text: "Your example is now searchable. No full rebuild needed." }));
          liveOut.appendChild(el("p", { class: "muted small", text: "Held in memory for this demo. The full Spark pipeline is not re-run, and the example disappears when the server restarts." }));
          var again = el("button", { type: "button", class: "secondary", text: "Try another name" });
          again.addEventListener("click", function () { resetLive(); nameInput.focus(); });
          var how = el("button", { type: "button", class: "link", text: "How did this become searchable?" });
          how.addEventListener("click", function () {
            window.UrsaWalk.open("change", { search: window.UrsaLast.search, live: window.UrsaLast.live }, how);
          });
          liveOut.appendChild(el("p", { class: "row" }, [how, again]));
          card.scrollIntoView({ block: "nearest" });
        });
      });
    })
    .catch(function (err) {
      clear(liveOut);
      addStatus.className = "status bad";
      addStatus.textContent = err.status === 409 ? "That name is already in the demo. Try another name."
        : err.status === 429 ? "Too many requests. Please wait a moment."
        : "Could not add the example. Please try again.";
      nameInput.disabled = false;
      checkBtn.disabled = false;
    });
});

// the live update needs the demo overlay; hide the button when the server has it switched off
getJson("/api/demo/status").catch(function (err) {
  if (err.status === 404) $("live-btn").hidden = true;
});
resetLive();
