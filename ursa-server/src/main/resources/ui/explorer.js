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
var SVGNS = "http://www.w3.org/2000/svg";
function svgEl(tag, attrs, text) {
  var n = document.createElementNS(SVGNS, tag);
  Object.keys(attrs || {}).forEach(function (k) { n.setAttribute(k, attrs[k]); });
  if (text !== undefined) n.textContent = text;
  return n;
}
function isObj(v) { return v !== null && typeof v === "object" && !Array.isArray(v); }
function isNum(v) { return typeof v === "number" && isFinite(v); }
function fmtInt(v) { return isNum(v) ? Math.round(v).toLocaleString("en-US") : String(v); }
function fmtNum(v, d) { return isNum(v) ? Number(v).toLocaleString("en-US", { maximumFractionDigits: d === undefined ? 2 : d }) : String(v); }
function fmtBytes(v) {
  if (!isNum(v)) return String(v);
  var units = ["B", "KiB", "MiB", "GiB", "TiB"], i = 0, x = v;
  while (x >= 1024 && i < units.length - 1) { x /= 1024; i++; }
  return (i === 0 ? fmtInt(x) : x.toFixed(x >= 100 ? 0 : 1)) + " " + units[i];
}
function humanName(s) {
  var t = s.replace(/[-_]/g, " ").replace(/^mr\b/, "MR");
  return t.charAt(0).toUpperCase() + t.slice(1);
}

function resultCard(item, inputLabel, children) {
  var head = el("div", { class: "rhead" }, [
    el("h3", { text: humanName(item.name) }),
    el("span", { class: "tag input-tag", text: "input: " + (inputLabel || "not recorded in file") })
  ]);
  return el("article", { class: "card rcard" }, [head].concat(children));
}
function note(text, cls) { return el("p", { class: "rnote" + (cls ? " " + cls : ""), text: text }); }
function statCard(label, value, sub) {
  return el("div", { class: "stat" }, [
    el("div", { class: "stat-v", text: String(value) }),
    el("div", { class: "stat-l", text: label }),
    sub ? el("div", { class: "stat-s", text: sub }) : null
  ]);
}
function statGrid(stats) { return el("div", { class: "stats" }, stats); }
function legend(entries) {
  return el("ul", { class: "rlegend", "aria-label": "Legend" }, entries.map(function (e) {
    return el("li", {}, [el("span", { class: "swatch " + e[1], "aria-hidden": "true" }), e[0]]);
  }));
}
// rows: [{label, value, cls, text, sub}] drawn as CSS bars; widths set via the CSS object model (CSP forbids style attributes)
function hbars(rows, max, ariaLabel) {
  var m = max || Math.max.apply(null, rows.map(function (r) { return r.value; })) || 1;
  var box = el("div", { class: "hbars", role: "list", "aria-label": ariaLabel || "Bar chart" });
  rows.forEach(function (r) {
    var fill = el("div", { class: "hfill " + (r.cls || "s1") });
    fill.style.setProperty("--w", Math.max(0.5, (r.value / m) * 100) + "%");
    fill.style.setProperty("width", Math.max(0.5, (r.value / m) * 100) + "%");
    var row = el("div", { class: "hrow", role: "listitem", title: r.title || "" }, [
      el("span", { class: "hlabel", text: r.label }),
      el("div", { class: "htrack" }, [fill]),
      el("span", { class: "hval" }, [r.text, r.sub ? el("small", { text: r.sub }) : null])
    ]);
    box.appendChild(row);
  });
  return box;
}
function simpleTable(headers, rows) {
  var head = el("tr", {}, headers.map(function (h, i) { return el("th", { scope: "col", class: i ? "num" : "", text: h }); }));
  var body = rows.map(function (r) {
    return el("tr", {}, r.map(function (c, i) { return el(i ? "td" : "th", i ? { class: "num", text: String(c) } : { scope: "row", class: "key", text: String(c) }); }));
  });
  return el("div", { class: "tablewrap" }, [el("table", {}, [el("thead", {}, [head]), el("tbody", {}, body)])]);
}

/* --- compression.json --- */
var FORMAT_LABELS = { rawLongs: "raw longs", gapFixed: "gap + fixed ints", gapVariable: "gap + VLong/VInt" };
var FORMAT_CLASS = { rawLongs: "s3", gapFixed: "s2", gapVariable: "s1" };
function renderCompression(item) {
  var d = item.data;
  var keys = Object.keys(d.formats);
  var rows = keys.map(function (k) {
    var f = d.formats[k];
    return {
      label: FORMAT_LABELS[k] || k, value: f.bytes, cls: FORMAT_CLASS[k] || "s1", text: fmtBytes(f.bytes),
      sub: fmtNum(f.bytesPerPosting) + " B/posting, " + fmtNum(f.ratioVsRaw) + "x vs raw",
      title: fmtInt(f.bytes) + " bytes"
    };
  });
  var best = keys.reduce(function (a, k) { return !a || d.formats[k].ratioVsRaw > d.formats[a].ratioVsRaw ? k : a; }, null);
  var kids = [hbars(rows, null, "Index size in bytes per posting format")];
  if (best && d.formats[best].ratioVsRaw > 1) {
    kids.push(note((FORMAT_LABELS[best] || best) + " is " + fmtNum(d.formats[best].ratioVsRaw) + "x smaller than " + (FORMAT_LABELS.rawLongs) + " (" +
      fmtBytes(d.formats[best].bytes) + " vs " + fmtBytes(d.formats.rawLongs ? d.formats.rawLongs.bytes : 0) + " for " + fmtInt(d.numPostings) + " postings across " + fmtInt(d.numTerms) + " terms).", "lead"));
  }
  return resultCard(item, d.input, kids);
}

/* --- joins.json --- */
function renderJoins(item) {
  var d = item.data;
  var res = d.results;
  var formats = [], questions = [], strategies = [];
  res.forEach(function (r) {
    if (formats.indexOf(r.format) < 0) formats.push(r.format);
    if (questions.indexOf(r.question) < 0) questions.push(r.question);
    if (strategies.indexOf(r.strategy) < 0) strategies.push(r.strategy);
  });
  var globalMax = Math.max.apply(null, res.map(function (r) { return r.medianMs; })) || 1;
  var cls = {}; strategies.forEach(function (s, i) { cls[s] = ["s1", "s2", "s4", "s3"][i % 4]; });
  var chart = el("div", { class: "joingroups" });
  var uid = "jf" + Math.random().toString(36).slice(2, 7);
  function draw(fmt) {
    clear(chart);
    questions.forEach(function (q) {
      var rows = res.filter(function (r) { return r.question === q && r.format === fmt; }).map(function (r) {
        return {
          label: r.strategy, value: r.medianMs, cls: cls[r.strategy], text: fmtInt(r.medianMs) + " ms",
          sub: r.resultRows !== undefined ? fmtInt(r.resultRows) + " rows" : "",
          title: "runs (ms): " + r.runsMs.join(", ")
        };
      });
      var rowsFor = res.filter(function (r) { return r.question === q && r.format === fmt; });
      var fastest = rowsFor.reduce(function (a, r) { return !a || r.medianMs < a.medianMs ? r : a; }, null);
      chart.appendChild(el("section", { class: "jgroup", "aria-label": "Question " + q }, [
        el("h4", { text: q + (fastest ? " (fastest: " + fastest.strategy + ")" : "") }),
        hbars(rows, globalMax, "Median ms per strategy for " + q + ", " + fmt)
      ]));
    });
  }
  var toggle = el("fieldset", { class: "toggle rtoggle" }, [el("legend", { class: "sr", text: "Input format" })]);
  formats.forEach(function (f, i) {
    var id = uid + i;
    var input = el("input", { type: "radio", name: uid, id: id, value: f });
    if (i === 0) input.checked = true;
    input.addEventListener("change", function () { draw(f); });
    toggle.appendChild(input);
    toggle.appendChild(el("label", { for: id, text: f }));
  });
  draw(formats[0]);
  var noteParts = ["Measured on input \"" + d.input + "\"" + (d.inputPath ? " (" + d.inputPath + ")" : "") + (isNum(d.cores) ? ", " + d.cores + " cores" : "") +
    (d.master ? " (" + d.master + ")" : "") + (isNum(d.runsPerMeasurement) ? ", median of " + d.runsPerMeasurement + " runs" : "") +
    ". These numbers describe this input only; they are not a claim about larger data."];
  var counts = isObj(d.rowCounts) ? Object.keys(d.rowCounts).map(function (k) { return fmtInt(d.rowCounts[k]) + " " + k; }).join(", ") : "";
  if (counts) noteParts.push("Table sizes: " + counts + ".");
  return resultCard(item, d.input, [
    el("div", { class: "rcontrols" }, [el("span", { class: "meta", text: "Input format:" }), toggle, legend(strategies.map(function (s) { return [s, cls[s]]; }))]),
    chart, note(noteParts.join(" ")),
    note("Lower is faster. Hover a bar to see the individual runs.", "muted")
  ]);
}

/* --- build.json / build-metrics.json --- */
function normalizeBuild(d) {
  var runs = [];
  if (Array.isArray(d.runs)) {
    d.runs.forEach(function (r) {
      var m = isObj(r.metrics) ? r.metrics : {};
      runs.push({ strategy: r.strategy || m.strategy, wallSeconds: r.wallSeconds, m: m });
    });
  } else {
    runs.push({ strategy: d.strategy, wallSeconds: d.wallSeconds, m: d });
  }
  return runs;
}
function renderBuild(item) {
  var d = item.data;
  var runs = normalizeBuild(d);
  var metrics = [
    ["Wall seconds (whole job)", function (r) { return r.wallSeconds; }, function (v) { return fmtNum(v, 2) + " s"; }],
    ["Build seconds", function (r) { return r.m.buildSeconds; }, function (v) { return fmtNum(v, 2) + " s"; }],
    ["Max held postings", function (r) { return r.m.maxHeldPostings; }, fmtInt],
    ["Peak execution memory", function (r) { return r.m.peakExecutionMemoryBytes; }, fmtBytes],
    ["Shuffle write", function (r) { return r.m.shuffleWriteBytes; }, fmtBytes],
    ["Documents", function (r) { return r.m.numDocs; }, fmtInt],
    ["Terms", function (r) { return r.m.numTerms; }, fmtInt]
  ].filter(function (mt) { return runs.some(function (r) { return isNum(mt[1](r)); }); });
  var kids = [];
  if (runs.length > 1) {
    kids.push(simpleTable(["metric"].concat(runs.map(function (r) { return r.strategy || "run"; })),
      metrics.map(function (mt) { return [mt[0]].concat(runs.map(function (r) { var v = mt[1](r); return isNum(v) ? mt[2](v) : "n/a"; })); })));
    var a = runs[0], b = runs[1];
    var held = metrics.filter(function (mt) { return mt[0] === "Max held postings"; })[0];
    if (held && isNum(held[1](a)) && isNum(held[1](b)) && held[1](a) !== held[1](b)) {
      var lo = held[1](a) < held[1](b) ? a : b, hi = lo === a ? b : a;
      kids.push(note(lo.strategy + " holds " + fmtInt(held[1](lo)) + " postings in memory at most, versus " + fmtInt(held[1](hi)) + " for " + hi.strategy + ".", "lead"));
    }
  } else {
    var r = runs[0];
    kids.push(el("p", { class: "rnote lead", text: "Single run, strategy: " + (r.strategy || "unknown") }));
    kids.push(statGrid(metrics.filter(function (mt) { return isNum(mt[1](r)); }).map(function (mt) { return statCard(mt[0], mt[2](mt[1](r))); })));
    kids.push(note("Only one strategy was recorded in this file, so there is nothing to compare it against.", "muted"));
  }
  return resultCard(item, d.input, kids);
}

/* --- importgraph-stats.json --- */
function renderImportGraph(item) {
  var d = item.data;
  var spec = [
    ["Files", "files", fmtInt], ["Import statements", "importStatements", fmtInt], ["Resolved edges", "resolvedEdges", fmtInt],
    ["Coverage", "coverage", function (v) { return (v * 100).toFixed(1) + "%"; }],
    ["Unresolved external", "unresolvedExternal", fmtInt], ["Unresolved wildcard", "unresolvedWildcard", fmtInt],
    ["Unresolved ambiguous", "unresolvedAmbiguous", fmtInt], ["Self imports", "selfImports", fmtInt],
    ["Distinct file edges", "distinctFileEdges", fmtInt], ["Distinct repo edges", "distinctRepoEdges", fmtInt]
  ];
  var stats = spec.filter(function (s) { return isNum(d[s[1]]); }).map(function (s) { return statCard(s[0], s[2](d[s[1]])); });
  return resultCard(item, d.input, [statGrid(stats),
    note("Coverage is low on purpose: imports of external code (java.*, third-party libraries) can never resolve to a file in this corpus, yet they still count against coverage.", "muted")]);
}

/* --- mr-*.json --- */
function mrNum(job, key) { return isObj(job) && isNum(job[key]) ? job[key] : null; }
function renderMr(item) {
  var d = item.data;
  var pairs = isObj(d.pairs) ? d.pairs : (d.tool === "pairs" ? d : null);
  var stripes = isObj(d.stripes) ? d.stripes : (d.tool === "stripes" ? d : null);
  var meta = [];
  if (d.runner) meta.push(d.runner);
  if (isNum(d.lines)) meta.push(fmtInt(d.lines) + " lines");
  if (isNum(d.input_bytes)) meta.push(fmtBytes(d.input_bytes));
  if (isNum(d.threshold)) meta.push("threshold " + d.threshold);
  var kids = [];
  if (pairs && stripes) {
    var spec = [
      ["Job 2 wall seconds", "wall_seconds", function (v) { return fmtNum(v, 2) + " s"; }],
      ["MAP_OUTPUT_RECORDS (job 2)", "MAP_OUTPUT_RECORDS", fmtInt],
      ["MAP_OUTPUT_BYTES (job 2)", "MAP_OUTPUT_BYTES", fmtBytes]
    ];
    spec.forEach(function (s) {
      var p = mrNum(pairs.job2, s[1]), st = mrNum(stripes.job2, s[1]);
      if (p === null || st === null) return;
      var chart = hbars([
        { label: "pairs", value: p, cls: "s2", text: s[2](p) },
        { label: "stripes", value: st, cls: "s1", text: s[2](st) }
      ], null, s[0] + ", pairs versus stripes");
      var cmp = p === st ? "equal" : (st < p ? "stripes is " + fmtNum(p / st) + "x lower" : "pairs is " + fmtNum(st / p) + "x lower");
      kids.push(el("section", { class: "jgroup" }, [el("h4", { text: s[0] + " (" + cmp + ")" }), chart]));
    });
    kids.unshift(el("div", { class: "rcontrols" }, [legend([["pairs", "s2"], ["stripes", "s1"]])]));
    kids.push(note("Lower is better for all three." + (meta.length ? " Setup: " + meta.join(", ") + "." : "") + " Wall time on a local runner does not reflect a cluster.", "muted"));
  } else {
    var one = pairs || stripes || d;
    kids.push(el("p", { class: "rnote lead", text: "Single tool recorded: " + (one.tool || "unknown") + ". No pairs-versus-stripes comparison is possible from this file." }));
    var stats = [];
    [["Job 1 wall seconds", one.job1, "wall_seconds", function (v) { return fmtNum(v, 2) + " s"; }],
      ["Job 2 wall seconds", one.job2, "wall_seconds", function (v) { return fmtNum(v, 2) + " s"; }],
      ["Job 2 MAP_OUTPUT_RECORDS", one.job2, "MAP_OUTPUT_RECORDS", fmtInt],
      ["Job 2 MAP_OUTPUT_BYTES", one.job2, "MAP_OUTPUT_BYTES", fmtBytes],
      ["Job 2 REDUCE_OUTPUT_RECORDS", one.job2, "REDUCE_OUTPUT_RECORDS", fmtInt]
    ].forEach(function (s) { var v = mrNum(s[1], s[2]); if (v !== null) stats.push(statCard(s[0], s[3](v))); });
    kids.push(statGrid(stats));
  }
  return resultCard(item, d.input, kids);
}

/* --- scaling.json: {input, runs:[{workers, cores, medianSeconds, runsSeconds:[..]}]} --- */
function renderScaling(item) {
  var d = item.data;
  var runs = d.runs.slice().sort(function (a, b) { return a.workers - b.workers; });
  var W = 640, H = 280, L = 56, R = 20, T = 20, B = 52;
  var maxY = Math.max.apply(null, runs.map(function (r) { return Math.max(r.medianSeconds, Math.max.apply(null, r.runsSeconds || [0])); })) * 1.15 || 1;
  var minX = runs[0].workers, maxX = runs[runs.length - 1].workers;
  function x(w) { return maxX === minX ? (L + (W - L - R) / 2) : L + (w - minX) / (maxX - minX) * (W - L - R); }
  function y(s) { return T + (1 - s / maxY) * (H - T - B); }
  var svg = svgEl("svg", { viewBox: "0 0 " + W + " " + H, class: "chart linechart", role: "img",
    "aria-label": "Median seconds versus workers: " + runs.map(function (r) { return r.workers + " workers " + fmtNum(r.medianSeconds) + " s"; }).join("; ") });
  for (var i = 0; i <= 4; i++) {
    var v = maxY * i / 4;
    svg.appendChild(svgEl("line", { x1: L, x2: W - R, y1: y(v), y2: y(v), class: "grid" }));
    svg.appendChild(svgEl("text", { x: L - 8, y: y(v) + 4, "text-anchor": "end" }, fmtNum(v, 1)));
  }
  svg.appendChild(svgEl("text", { x: 14, y: T + (H - T - B) / 2, "text-anchor": "middle", transform: "rotate(-90 14 " + (T + (H - T - B) / 2) + ")" }, "seconds (median)"));
  svg.appendChild(svgEl("text", { x: L + (W - L - R) / 2, y: H - 8, "text-anchor": "middle" }, "workers"));
  svg.appendChild(svgEl("polyline", { class: "line", points: runs.map(function (r) { return x(r.workers) + "," + y(r.medianSeconds); }).join(" ") }));
  runs.forEach(function (r) {
    (r.runsSeconds || []).forEach(function (s) { svg.appendChild(svgEl("circle", { cx: x(r.workers), cy: y(s), r: 3, class: "runpt" })); });
    svg.appendChild(svgEl("circle", { cx: x(r.workers), cy: y(r.medianSeconds), r: 5, class: "pt" }));
    svg.appendChild(svgEl("text", { x: x(r.workers), y: H - B + 18, "text-anchor": "middle" }, String(r.workers)));
    svg.appendChild(svgEl("text", { x: x(r.workers), y: y(r.medianSeconds) - 10, "text-anchor": "middle", class: "ptlabel" }, fmtNum(r.medianSeconds) + " s"));
  });
  var cores = runs.map(function (r) { return r.cores; }).filter(isNum);
  return resultCard(item, d.input, [
    el("p", { class: "rnote caveat", role: "note", text: "Caveat: single host, shared cores. Workers here share one machine's CPU" + (cores.length ? " (" + cores[0] + " cores)" : "") + ", so this is not cluster scaling." }),
    svg,
    legend([["median", "s1"]]),
    note("Large dots are medians; small dots are the individual runs.", "muted")
  ]);
}

/* --- generic fallback --- */
function flatten(obj, depth, out) {
  Object.keys(obj).forEach(function (k) {
    var v = obj[k];
    if (isObj(v)) { out.push({ k: k, depth: depth, group: true }); flatten(v, depth + 1, out); }
    else out.push({ k: k, depth: depth, v: v });
  });
  return out;
}
function genericValue(v) {
  if (Array.isArray(v)) return v.every(function (x) { return !x || typeof x !== "object"; }) ? v.map(function (x) { return String(x); }).join(", ") : JSON.stringify(v);
  if (typeof v === "number") return Number.isInteger(v) ? fmtInt(v) : String(Number(v.toFixed(4)));
  return v === null || v === undefined ? "" : String(v);
}
function formatCell(v) {
  if (typeof v === "number") return Number.isInteger(v) ? v : Number(v.toFixed(4));
  if (v !== null && typeof v === "object") return JSON.stringify(v);
  return v === null || v === undefined ? "" : v;
}
function renderGeneric(item) {
  var data = item.data, kids = [], input = isObj(data) && typeof data.input === "string" ? data.input : null;
  if (Array.isArray(data) && data.length && isObj(data[0])) {
    var cols = Object.keys(data[0]);
    var head = el("tr", {}, cols.map(function (c) { return el("th", { scope: "col", text: c }); }));
    var body = data.map(function (r) { return el("tr", {}, cols.map(function (c) { var v = formatCell(r[c]); return el("td", { class: typeof v === "number" ? "num" : "", text: String(v) }); })); });
    kids.push(el("div", { class: "tablewrap" }, [el("table", {}, [el("thead", {}, [head]), el("tbody", {}, body)])]));
    var labelCol = cols.filter(function (c) { return typeof data[0][c] === "string"; })[0];
    var valueCol = cols.filter(function (c) { return typeof data[0][c] === "number"; })[0];
    if (labelCol && valueCol && data.length <= 30) {
      kids.push(hbars(data.map(function (r) { return { label: String(r[labelCol]), value: Number(r[valueCol]), text: String(formatCell(r[valueCol])) }; }), null, "Bar chart of " + valueCol));
    }
  } else if (isObj(data)) {
    var rows = flatten(data, 0, []);
    var trs = rows.map(function (r) {
      var th = el("th", { scope: "row", class: "key d" + Math.min(r.depth, 4), text: r.k });
      return el("tr", { class: r.group ? "grp" : "" }, [th, el("td", { class: "", text: r.group ? "" : genericValue(r.v) })]);
    });
    kids.push(el("div", { class: "tablewrap" }, [el("table", { class: "kv" }, [el("tbody", {}, trs)])]));
    var keys = Object.keys(data);
    if (keys.length > 1 && keys.every(function (k) { return isNum(data[k]); })) {
      kids.push(hbars(keys.map(function (k) { return { label: k, value: data[k], text: fmtNum(data[k]) }; }), null, "Bar chart of values"));
    }
  } else {
    kids.push(el("pre", { class: "hex", text: JSON.stringify(data, null, 2) }));
  }
  return resultCard(item, input, kids);
}

/* --- dispatch by file name; any shape mismatch falls back to the generic table --- */
function has(d, keys) { return isObj(d) && keys.every(function (k) { return d[k] !== undefined && d[k] !== null; }); }
function renderResult(item) {
  var name = String(item.name).replace(/\.json$/, ""), d = item.data;
  var view = null;
  try {
    if (name === "compression" && isObj(d.formats) && Object.keys(d.formats).length) view = renderCompression;
    else if (name === "joins" && Array.isArray(d.results) && d.results.length && d.results.every(function (r) { return isNum(r.medianMs) && Array.isArray(r.runsMs); })) view = renderJoins;
    else if ((name === "build-metrics" || name === "build") && isObj(d) && (Array.isArray(d.runs) ? d.runs.length : d.strategy)) view = renderBuild;
    else if (name === "importgraph-stats" && has(d, ["files", "importStatements"])) view = renderImportGraph;
    else if (/^mr-/.test(name) && (has(d, ["pairs", "stripes"]) || (isObj(d) && isObj(d.job2)))) view = renderMr;
    else if (name === "scaling" && Array.isArray(d.runs) && d.runs.length && d.runs.every(function (r) { return isNum(r.workers) && isNum(r.medianSeconds); })) view = renderScaling;
    if (view) return view({ name: name, data: d });
  } catch (e) { /* malformed for the special view: show the generic table instead */ }
  return renderGeneric({ name: name, data: d });
}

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

// deep link from the landing page: /explorer.html#results opens the Results tab
if (location.hash === "#results") selectTab($("tab-results"));
