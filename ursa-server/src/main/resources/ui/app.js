"use strict";
// Ursa demo UI. Plain DOM calls only (no innerHTML), so server text can never inject markup.

function el(tag, attrs, children) {
  var node = document.createElement(tag);
  Object.keys(attrs || {}).forEach(function (k) {
    if (k === "class") node.className = attrs[k];
    else if (k === "text") node.textContent = attrs[k];
    else node.setAttribute(k, attrs[k]);
  });
  (children || []).forEach(function (c) {
    if (c !== null && c !== undefined) node.appendChild(typeof c === "string" ? document.createTextNode(c) : c);
  });
  return node;
}
function clear(node) { while (node.firstChild) node.removeChild(node.firstChild); }
function $(id) { return document.getElementById(id); }
function num(x, d) { return Number(x).toFixed(d === undefined ? 2 : d); }
var reduceMotion = window.matchMedia && window.matchMedia("(prefers-reduced-motion: reduce)").matches;

function getJson(url, options) {
  return fetch(url, options).then(function (r) {
    return r.json().then(function (body) {
      if (!r.ok) throw new Error(body && body.error ? body.error : "request failed (" + r.status + ")");
      return body;
    }, function () { throw new Error("request failed (" + r.status + ")"); });
  });
}

/* ---------- tabs ---------- */
var tabs = Array.prototype.slice.call(document.querySelectorAll("[role=tab]"));
var resultsLoaded = false;
function selectTab(tab) {
  tabs.forEach(function (t) {
    var on = t === tab;
    t.setAttribute("aria-selected", on ? "true" : "false");
    t.tabIndex = on ? 0 : -1;
    var panel = $(t.getAttribute("aria-controls"));
    panel.hidden = !on;
    panel.classList.toggle("active", on);
  });
  if (tab.id === "tab-results" && !resultsLoaded) loadResults();
}
tabs.forEach(function (t, i) {
  t.addEventListener("click", function () { selectTab(t); });
  t.addEventListener("keydown", function (e) {
    var next = null;
    if (e.key === "ArrowRight") next = tabs[(i + 1) % tabs.length];
    if (e.key === "ArrowLeft") next = tabs[(i + tabs.length - 1) % tabs.length];
    if (next) { e.preventDefault(); next.focus(); selectTab(next); }
  });
});

/* ---------- search ---------- */
var form = $("search-form");
form.addEventListener("submit", function (e) { e.preventDefault(); runSearch(); });

function runSearch() {
  var q = $("q").value.trim();
  if (!q) return;
  var mode = form.elements.mode.value;
  var meta = $("search-meta");
  meta.textContent = "Searching...";
  meta.className = "meta";
  var t0 = performance.now();
  getJson("/api/search?q=" + encodeURIComponent(q) + "&k=10&mode=" + mode).then(function (res) {
    var roundTrip = performance.now() - t0;
    renderSearch(res, roundTrip);
    loadRelated(res.terms);
  }).catch(function (err) {
    meta.textContent = err.message;
    meta.className = "meta error";
    clear($("search-results"));
    clear($("related"));
  });
}

function renderSearch(res, roundTrip) {
  var meta = $("search-meta");
  meta.className = "meta";
  clear(meta);
  meta.appendChild(document.createTextNode(res.total + " matching files, showing " + res.hits.length + " (" + res.mode.toUpperCase() + " mode) "));
  meta.appendChild(el("span", { class: "tag", title: "server time / round trip", text: num(res.tookMs, 1) + " ms server, " + num(roundTrip, 0) + " ms total" }));
  var box = $("search-results");
  clear(box);
  if (res.hits.length === 0) {
    box.appendChild(el("div", { class: "empty", text: "No files match. Try Any term mode or fewer words." }));
    return;
  }
  var maxScore = Math.max.apply(null, res.hits.map(function (h) { return h.score.final; })) || 1;
  res.hits.forEach(function (h, i) {
    var card = renderHit(h, maxScore);
    card.style.animationDelay = reduceMotion ? "0s" : (i * 40) + "ms";
    box.appendChild(card);
  });
}

function sourceLink(h) {
  var label = h.repo + " / " + h.path;
  if (/^[\w.-]+\/[\w.-]+$/.test(h.repo)) {
    var href = "https://github.com/" + h.repo + "/blob/HEAD/" + h.path.split("/").map(encodeURIComponent).join("/");
    return el("a", { href: href, target: "_blank", rel: "noopener noreferrer", text: label });
  }
  return document.createTextNode(label);
}

function renderHit(h, maxScore) {
  var s = h.score;
  var pct = Math.max(2, (s.final / maxScore) * 100);
  // the bar is the final score; its two parts are bm25 and the pagerank boost bm25 * w * rank
  var boost = s.final - s.bm25;
  var bm25Share = s.final > 0 ? (s.bm25 / s.final) * pct : 0;
  var rankShare = pct - bm25Share;
  // widths are set through the CSS object model because the page policy forbids inline style attributes
  var partB = el("span", { class: "b" });
  var partR = el("span", { class: "r" });
  partB.style.width = bm25Share + "%";
  partR.style.width = rankShare + "%";
  var bar = el("div", { class: "bar", role: "img", "aria-label": "BM25 " + num(s.bm25) + " plus rank boost " + num(boost) + " equals " + num(s.final) }, [partB, partR]);
  var legend = el("div", { class: "legend" }, [
    "final ", el("b", { text: num(s.final) }), " = BM25 ", el("b", { text: num(s.bm25) }),
    " x (1 + w x repoRank ", el("b", { text: num(s.repoRank) }), ")"
  ]);
  var subs = el("div", { class: "sub" }, [
    el("span", { class: "tag", text: h.lang }),
    h.license ? el("span", { class: "tag", text: h.license }) : el("span", { class: "tag", text: "license unknown" }),
    el("span", { text: "matched: " + h.matchedTerms.join(", ") })
  ]);
  return el("article", { class: "card" }, [
    el("h3", {}, [sourceLink(h)]), subs, renderSnippet(h.snippet), bar, legend
  ]);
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

function loadRelated(terms) {
  var box = $("related");
  clear(box);
  if (!terms || terms.length === 0) return;
  getJson("/api/related?term=" + encodeURIComponent(terms[0])).then(function (res) {
    if (res.related.length === 0) return;
    box.appendChild(el("span", { class: "meta", text: "Related to " + res.term + ":" }));
    res.related.slice(0, 10).forEach(function (r) {
      var chip = el("button", { class: "chip", type: "button", title: "PMI " + num(r.pmi), text: r.term });
      chip.addEventListener("click", function () {
        $("q").value = $("q").value.trim() + " " + r.term;
        runSearch();
      });
      box.appendChild(chip);
    });
  }).catch(function () { /* related terms are optional */ });
}

/* ---------- pipeline explorer ---------- */
$("explain-btn").addEventListener("click", function () {
  var btn = $("explain-btn");
  var status = $("explain-status");
  btn.disabled = true;
  status.textContent = "Running...";
  status.className = "meta";
  getJson("/api/explain", { method: "POST", headers: { "Content-Type": "text/plain" }, body: $("code").value })
    .then(function (res) { status.textContent = ""; renderStages(res); })
    .catch(function (err) { status.textContent = err.message; status.className = "meta error"; })
    .then(function () { btn.disabled = false; });
});

function table(headers, rows) {
  var head = el("tr", {}, headers.map(function (h) { return el("th", { scope: "col", text: h }); }));
  var body = rows.map(function (r) {
    return el("tr", {}, r.map(function (c) { return el("td", { class: typeof c === "number" ? "num" : "", text: String(c) }); }));
  });
  return el("table", {}, [el("thead", {}, [head]), el("tbody", {}, body)]);
}

function hexBytes(text) {
  var pre = el("pre", { class: "hex" });
  text.split(" ").forEach(function (b) { if (b) pre.appendChild(el("span", { class: "byte", text: b })); });
  return pre;
}

function sizeBars(sizes) {
  var max = Math.max(sizes.rawLongs, sizes.gapFixed, sizes.gapVariable) || 1;
  var items = [["raw 8-byte ids", sizes.rawLongs, false], ["gap + fixed ints", sizes.gapFixed, false], ["gap + VLong/VInt", sizes.gapVariable, true]];
  var box = el("div", { class: "sizebars" });
  items.forEach(function (it) {
    var fill = el("div", { class: "fill" + (it[2] ? " small" : "") });
    fill.dataset.width = (it[1] / max * 100) + "%";
    box.appendChild(el("div", { class: "sizebar" }, [
      el("span", { text: it[0] }), el("div", { class: "track", role: "img", "aria-label": it[0] + " " + it[1] + " bytes" }, [fill]), el("span", { text: it[1] + " B" })
    ]));
  });
  return box;
}

function renderStages(res) {
  var list = $("stages");
  clear(list);
  var stages = [];
  var tokens = el("div", {}, res.tokens.map(function (t) { return el("span", { class: "token", text: t }); }));
  stages.push(["Tokens", res.tokenCount + " tokens from " + res.lineCount + " lines. Identifiers are split on camelCase, underscores and digits, and the whole identifier is kept too." +
    (res.tokensTruncated ? " (first " + res.tokens.length + " shown)" : ""), [tokens]]);


  stages.push(["Term frequencies", res.termCount + " distinct terms, most frequent first.",
    [table(["term", "tf"], res.termFrequencies.map(function (t) { return [t.term, t.tf]; }))]]);

  var postingsNodes = [el("p", { text: res.postingsNote })];
  res.terms.forEach(function (t) {
    postingsNodes.push(el("p", {}, [el("b", { text: t.term }), " (df " + t.df + "): ", t.postings.map(function (p) { return "(" + p.docId + ", " + p.tf + ")"; }).join(" ")]));
  });
  stages.push(["Postings", "Each term maps to a list of (docId, tf) sorted by docId.", postingsNodes]);

  var gapRows = res.terms.map(function (t) { return [t.term, t.postings.map(function (p) { return p.docId; }).join(", "), t.gaps.join(", ")]; });
  stages.push(["Gaps", "Store the difference from the previous docId. Small gaps need fewer bytes.", [table(["term", "docIds", "gaps"], gapRows)]]);

  var hexNodes = [];
  res.terms.forEach(function (t) {
    hexNodes.push(el("p", {}, [el("b", { text: t.term }), " gap as VLong then tf as VInt, per posting: " + t.postingHex.join("  |  ")]));
    hexNodes.push(hexBytes(t.hex));
  });
  stages.push(["Variable-length bytes (hex)", "Values under 128 take one byte. These bytes decode back to the postings with the same codec the batch job writes.", hexNodes]);

  var tot = res.totals;
  var saved = tot.rawLongs > 0 ? Math.round((1 - tot.gapVariable / tot.rawLongs) * 100) : 0;
  stages.push(["Size comparison", "All " + tot.terms + " terms of your input. Variable-length gaps are " + saved + "% smaller than raw 8-byte ids.", [sizeBars(tot)]]);

  stages.forEach(function (s, i) {
    var li = el("li", { class: "stage" }, [el("h3", { text: s[0] }), el("p", { text: s[1] })].concat(s[2]));
    list.appendChild(li);
    setTimeout(function () {
      li.classList.add("in");
      li.querySelectorAll(".fill").forEach(function (f) { f.style.width = f.dataset.width; });
    }, reduceMotion ? 0 : 250 * i + 30);
  });
}

/* ---------- results ---------- */
function loadResults() {
  var body = $("results-body");
  getJson("/api/results").then(function (items) {
    resultsLoaded = true;
    clear(body);
    if (!items.length) {
      body.appendChild(el("div", { class: "empty", text: "No results yet. Run the pipeline to populate." }));
      return;
    }
    items.forEach(function (item) { body.appendChild(renderResult(item)); });
  }).catch(function (err) {
    clear(body);
    body.appendChild(el("p", { class: "error", text: err.message }));
  });
}

function renderResult(item) {
  var card = el("article", { class: "card" }, [el("h3", { text: item.name.replace(/[-_]/g, " ") })]);
  var data = item.data;
  if (Array.isArray(data) && data.length && typeof data[0] === "object" && data[0] !== null) {
    var cols = Object.keys(data[0]);
    card.appendChild(table(cols, data.map(function (r) { return cols.map(function (c) { return formatCell(r[c]); }); })));
    var labelCol = cols.filter(function (c) { return typeof data[0][c] === "string"; })[0];
    var valueCol = cols.filter(function (c) { return typeof data[0][c] === "number"; })[0];
    if (labelCol && valueCol && data.length <= 30) {
      card.appendChild(barChart(data.map(function (r) { return [String(r[labelCol]), Number(r[valueCol])]; }), valueCol));
    }
  } else if (data && typeof data === "object" && !Array.isArray(data)) {
    var keys = Object.keys(data);
    var allNumbers = keys.length > 0 && keys.every(function (k) { return typeof data[k] === "number"; });
    card.appendChild(table(["key", "value"], keys.map(function (k) { return [k, formatCell(data[k])]; })));
    if (allNumbers) card.appendChild(barChart(keys.map(function (k) { return [k, data[k]]; }), "value"));
  } else {
    card.appendChild(el("pre", { class: "hex", text: JSON.stringify(data, null, 2) }));
  }
  return card;
}

function formatCell(v) {
  if (typeof v === "number") return Number.isInteger(v) ? v : Number(v.toFixed(4));
  if (v !== null && typeof v === "object") return JSON.stringify(v);
  return v === null || v === undefined ? "" : v;
}

function barChart(pairs, valueLabel) {
  var ns = "http://www.w3.org/2000/svg";
  var rowH = 28, left = 150, width = 640, h = pairs.length * rowH + 24;
  var max = Math.max.apply(null, pairs.map(function (p) { return p[1]; })) || 1;
  var svg = document.createElementNS(ns, "svg");
  svg.setAttribute("viewBox", "0 0 " + width + " " + h);
  svg.setAttribute("class", "chart");
  svg.setAttribute("role", "img");
  svg.setAttribute("aria-label", "Bar chart of " + valueLabel);
  pairs.forEach(function (p, i) {
    var y = 12 + i * rowH;
    var label = document.createElementNS(ns, "text");
    label.setAttribute("x", left - 8); label.setAttribute("y", y + 15); label.setAttribute("text-anchor", "end");
    label.textContent = p[0].length > 22 ? p[0].slice(0, 21) + "…" : p[0];
    var w = Math.max(1, (p[1] / max) * (width - left - 70));
    var rect = document.createElementNS(ns, "rect");
    rect.setAttribute("class", "barfill");
    rect.setAttribute("x", left); rect.setAttribute("y", y); rect.setAttribute("height", rowH - 8); rect.setAttribute("width", w); rect.setAttribute("rx", 3);
    var val = document.createElementNS(ns, "text");
    val.setAttribute("x", left + w + 6); val.setAttribute("y", y + 15);
    val.textContent = String(formatCell(p[1]));
    svg.appendChild(label); svg.appendChild(rect); svg.appendChild(val);
  });
  return svg;
}
