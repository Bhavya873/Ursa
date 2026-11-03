"use strict";
/* Illustrated walkthrough dialog. It explains the flow of a search and of the demo live update.
   It is an illustration with the person's own real values filled in; it does not show real execution timing.
   Ursa is one server holding the index in memory: no shards, no replicas, no queue, no cache.
   Animation is done in CSS (classes); the only dynamic style is CSS custom properties set through the CSSOM
   (allowed by the page policy, unlike inline style attributes). */

(function () {
  var NS = "http://www.w3.org/2000/svg";
  var dialog = document.getElementById("walk");
  var reduced = window.matchMedia("(prefers-reduced-motion: reduce)");
  var STEP_MS = 5000;

  var ctx = { tab: "search", step: 0, playing: true, tech: false, data: {}, opener: null, timer: null };

  function $(id) { return document.getElementById(id); }
  function clear(n) { while (n.firstChild) n.removeChild(n.firstChild); }
  function trunc(s, n) { s = String(s); return s.length > n ? s.substring(0, n - 1) + "…" : s; }
  function fmt(x, d) { return Number(x).toFixed(d === undefined ? 2 : d); }

  /* ---------- svg helpers ---------- */
  function s(tag, attrs, children) {
    var node = document.createElementNS(NS, tag);
    Object.keys(attrs || {}).forEach(function (k) {
      if (k === "text") node.textContent = attrs[k]; else node.setAttribute(k, attrs[k]);
    });
    (children || []).forEach(function (c) { node.appendChild(c); });
    return node;
  }
  function newSvg() {
    var svg = s("svg", { viewBox: "0 0 520 220", class: "diagram", focusable: "false", "aria-hidden": "true" });
    var marker = s("marker", { id: "ah", viewBox: "0 0 10 10", refX: "9", refY: "5", markerWidth: "7", markerHeight: "7", orient: "auto-start-reverse" },
      [s("path", { d: "M0,0 L10,5 L0,10 z", class: "ahead" })]);
    svg.appendChild(s("defs", {}, [marker]));
    return svg;
  }
  function box(svg, x, y, w, h, label, sub, hl) {
    var g = s("g", { class: "box" + (hl ? " hl" : "") });
    g.appendChild(s("rect", { x: x, y: y, width: w, height: h, rx: 10 }));
    var cy = y + h / 2 + (sub ? -4 : 5);
    g.appendChild(s("text", { x: x + w / 2, y: cy, "text-anchor": "middle", class: "lbl", text: label }));
    if (sub) g.appendChild(s("text", { x: x + w / 2, y: cy + 18, "text-anchor": "middle", class: "sub", text: sub }));
    svg.appendChild(g);
  }
  function arrow(svg, x1, y1, x2, y2) {
    svg.appendChild(s("line", { x1: x1, y1: y1, x2: x2, y2: y2, class: "arrow", "marker-end": "url(#ah)" }));
  }
  // a dot that travels (dx, dy) from (x, y); the distance and delay are CSS custom properties
  function dot(svg, x, y, dx, dy, delay) {
    var c = s("circle", { cx: x, cy: y, r: 5, class: "dot" });
    c.style.setProperty("--dx", dx + "px");
    c.style.setProperty("--dy", dy + "px");
    c.style.setProperty("--delay", delay + "s");
    svg.appendChild(c);
  }
  function flow(svg, x1, y1, x2, y2, n) {
    arrow(svg, x1, y1, x2, y2);
    for (var i = 0; i < (n || 3); i++) dot(svg, x1, y1, x2 - x1 - 4, y2 - y1, i * 0.6);
  }
  // small word chips in two columns at (x, y), returns nothing
  function chips(svg, items, x, y, maxItems) {
    var shown = items.slice(0, maxItems);
    shown.forEach(function (t, i) {
      var cx = x + (i % 2) * 126;
      var cy = y + Math.floor(i / 2) * 44;
      box(svg, cx, cy, 118, 34, trunc(t, 13), null, true);
    });
    if (items.length > shown.length) {
      svg.appendChild(s("text", { x: x, y: y + Math.ceil(shown.length / 2) * 44 + 10, class: "sub", text: "+" + (items.length - shown.length) + " more" }));
    }
  }

  /* ---------- data from the person's own actions ---------- */
  function searchData() { return ctx.data.search; }
  function liveData() { return ctx.data.live; }
  function topHit() {
    var sd = searchData();
    return sd && sd.res.hits.length ? sd.res.hits[0] : null;
  }
  function fileName(h) { return h.path.split("/").pop(); }
  function dfOf(term) {
    var sd = searchData();
    if (!sd || !sd.res.termStats) return null;
    var found = sd.res.termStats.filter(function (t) { return t.term === term; })[0];
    return found ? found.df : null;
  }

  /* ---------- steps ---------- */
  var searchSteps = [
    {
      title: "Read your search",
      sentence: "Your search is split into words. Names like getHttpResponse or rate_limiter are split into their parts too.",
      fact: function () {
        var sd = searchData();
        if (!sd) return "Run a search, then open this walkthrough again to see your own words here.";
        var f = sd.res.filters, picked = [];
        if (f.lang) picked.push("lang:" + f.lang);
        if (f.repo) picked.push("repo:" + f.repo);
        if (f.path) picked.push("path:" + f.path);
        return "You searched for “" + sd.query + "”. Words used: " + sd.res.terms.join(", ") + "."
          + (picked.length ? " Filters picked out: " + picked.join(", ") + "." : "");
      },
      tech: "Tokenizer: splits on anything that is not a letter, digit, underscore or hyphen, then on underscores, camelCase and digit boundaries, lower-cases, and also keeps the joined full identifier. Filters such as lang: are removed before this.",
      draw: function () {
        var sd = searchData();
        var svg = newSvg();
        box(svg, 10, 70, 150, 70, "Your search", trunc(sd ? sd.query : "your words", 18), true);
        flow(svg, 160, 105, 250, 105, 3);
        chips(svg, sd ? sd.res.terms : ["your", "words"], 262, 30, 6);
        return svg;
      }
    },
    {
      title: "Look up each word",
      sentence: "Each word has a compressed list of the files that contain it. Ursa looks up the list for every word.",
      fact: function () {
        var sd = searchData();
        if (!sd || !sd.res.termStats) return "Run a search to see how many files each of your words appears in.";
        return sd.res.termStats.slice(0, 6).map(function (t) { return "“" + t.term + "” is in " + t.df + " file" + (t.df === 1 ? "" : "s"); }).join("; ") + ".";
      },
      tech: "Postings lists are stored as gap + VLong/VInt encoded bytes (PostingsCodec). They are held compressed in memory and decoded when a word is looked up. The number of files is the length of the list.",
      draw: function () {
        var sd = searchData();
        var terms = sd ? sd.res.terms : ["word"];
        var svg = newSvg();
        terms.slice(0, 3).forEach(function (t, i) {
          var y = 20 + i * 62;
          box(svg, 10, y, 130, 46, trunc(t, 12), null, true);
          var df = dfOf(t);
          flow(svg, 140, y + 23, 300, y + 23, 2);
          box(svg, 300, y, 210, 46, "List of files", df === null ? "for this word" : df + " file" + (df === 1 ? "" : "s"), true);
        });
        if (terms.length > 3) svg.appendChild(s("text", { x: 10, y: 214, class: "sub", text: "+" + (terms.length - 3) + " more words" }));
        return svg;
      }
    },
    {
      title: "Keep and rank the matches",
      sentence: function () {
        var sd = searchData();
        var base = "Ursa keeps the files that fit your search, scores each one for relevance, and gives a small boost to code that many other projects depend on.";
        return base;
      },
      fact: function () {
        var sd = searchData(), h = topHit();
        if (!sd) return "Run a search to see the score of your best match here.";
        var rule = sd.res.mode === "and" ? "All-words mode keeps only files that are in every list." : "Any-word mode keeps files that are in at least one list.";
        if (!h) return rule + " Nothing matched your search.";
        return rule + " " + sd.res.total + " file" + (sd.res.total === 1 ? "" : "s") + " matched. Best match " + fileName(h)
          + ": text relevance (BM25) " + fmt(h.score.bm25) + ", repo boost value " + fmt(h.score.repoRank) + ", final score " + fmt(h.score.final) + ".";
      },
      tech: "BM25 with k1 = 1.2 and b = 0.75. final = bm25 x (1 + w x repoRank), where repoRank comes from PageRank over the import graph (computed offline with Spark) and w is a server setting.",
      draw: function () {
        var sd = searchData();
        var svg = newSvg();
        box(svg, 10, 60, 140, 100, "Lists", "one per word", true);
        flow(svg, 150, 110, 190, 110, 2);
        box(svg, 190, 60, 140, 100, sd && sd.res.mode === "or" ? "Any word" : "All words", sd ? sd.res.total + " files" : "keep matches", true);
        flow(svg, 330, 110, 370, 110, 2);
        box(svg, 370, 60, 140, 100, "Score", "relevance + boost", true);
        return svg;
      }
    },
    {
      title: "Show the code",
      sentence: "The best matches open up as a short highlighted piece of code, with a link to the full file on GitHub.",
      fact: function () {
        var h = topHit();
        if (!h) return "Run a search to see your best match here.";
        return "Best match: " + fileName(h) + " in " + h.repo + ".";
      },
      tech: "Snippet = the line with the most query words, plus 2 lines either side. Offsets of the matching identifiers are sent with the text so the page can highlight them.",
      draw: function () {
        var svg = newSvg();
        box(svg, 10, 75, 130, 70, "Best matches", null, true);
        flow(svg, 140, 110, 200, 110, 2);
        var g = s("g", { class: "box hl" });
        g.appendChild(s("rect", { x: 200, y: 20, width: 190, height: 180, rx: 10 }));
        svg.appendChild(g);
        for (var i = 0; i < 5; i++) {
          svg.appendChild(s("rect", { x: 216, y: 40 + i * 32, width: i % 2 ? 120 : 150, height: 14, rx: 4, class: i === 2 ? "line mark" : "line" }));
        }
        flow(svg, 390, 110, 430, 110, 2);
        box(svg, 430, 80, 80, 60, "GitHub", "source", true);
        return svg;
      }
    }
  ];

  var changeSteps = [
    {
      title: "Receive the change",
      sentence: "The demo page sends your new example function to the Ursa server.",
      fact: function () {
        var l = liveData();
        return l ? "Your function: " + l.name + "." : "Use “See a live update”, then open this walkthrough from the result to see your own function here.";
      },
      tech: "POST /api/demo/add with {\"name\": ...}. The name is validated, the request is rate limited and the body size is capped.",
      draw: function () {
        var l = liveData();
        var svg = newSvg();
        box(svg, 10, 80, 150, 60, "Demo page", trunc(l ? l.name : "yourFunction", 17), true);
        flow(svg, 160, 110, 300, 110, 3);
        box(svg, 300, 60, 210, 100, "Ursa server", "one process, index in memory", true);
        return svg;
      }
    },
    {
      title: "Prepare it for search",
      sentence: "The function name is split into words, and the words are counted.",
      fact: function () {
        var l = liveData();
        if (!l) return "";
        var counts = {};
        (l.tokens || []).forEach(function (t) { counts[t.term] = t.count; });
        return "Words from your function name: " + (l.nameTokens || []).map(function (t) {
          return t + (counts[t] !== undefined ? " (" + counts[t] + " in the example file)" : "");
        }).join(", ") + ".";
      },
      tech: "Tokenizer, the same code the batch job uses, runs over a fixed template file that contains your function name. A term count is kept per word.",
      draw: function () {
        var l = liveData();
        var svg = newSvg();
        box(svg, 10, 80, 150, 60, "New function", trunc(l ? l.name : "yourFunction", 17), true);
        flow(svg, 160, 110, 250, 110, 3);
        var words = l && l.nameTokens ? l.nameTokens.filter(function (t, i, a) { return a.indexOf(t) === i; }) : ["your", "words"];
        chips(svg, words, 262, 30, 6);
        return svg;
      }
    },
    {
      title: "Make it searchable",
      sentence: "The words go into a small extra index in memory. The server checks it together with the main index, so nothing is restarted or rebuilt.",
      fact: function () {
        return "This is held in memory for this demo and is lost when the server restarts. The main index is not rebuilt.";
      },
      tech: "In-memory demo overlay: its postings are merged with the main index's postings at query time. BM25 N and average length come from the main index; document counts include the demo documents. Capped at 50 examples (oldest dropped). Nothing is written to disk.",
      draw: function () {
        var svg = newSvg();
        box(svg, 10, 75, 110, 70, "Words", "and counts", true);
        flow(svg, 120, 110, 180, 110, 2);
        box(svg, 180, 75, 110, 70, "Ursa server", null, true);
        arrow(svg, 290, 95, 340, 55);
        arrow(svg, 290, 125, 340, 165);
        box(svg, 340, 20, 170, 70, "Main index", "read-only", false);
        box(svg, 340, 130, 170, 70, "Extra demo index", "in memory", true);
        dot(svg, 290, 125, 46, 36, 0.4);
        dot(svg, 290, 125, 46, 36, 1.0);
        return svg;
      }
    },
    {
      title: "Find the new code",
      sentence: "Searching for the name now finds your example straight away.",
      fact: function () {
        var l = liveData();
        if (!l) return "";
        return "Measured in your browser: " + l.ms + " ms from the click until the result was shown (the server itself took " + fmt(l.serverMs) + " ms to add it).";
      },
      tech: "A search reads the main index postings plus the overlay postings and flags overlay results as demo examples.",
      draw: function () {
        var l = liveData();
        var svg = newSvg();
        box(svg, 10, 80, 140, 60, "Search", trunc(l ? l.name : "yourFunction", 16), true);
        flow(svg, 150, 110, 190, 110, 2);
        box(svg, 190, 60, 120, 100, "Ursa server", "both indexes", true);
        flow(svg, 310, 110, 350, 110, 2);
        box(svg, 350, 70, 160, 80, "demo example", l ? trunc(l.name + ".java", 20) : "yourFunction.java", true);
        return svg;
      }
    }
  ];

  var built = [
    "Spark reads the code files",
    "Splits and counts the words",
    "Sorts them and writes compressed lists (gap + variable-length bytes)",
    "The server loads the index into memory"
  ];
  var builtTech = "Spark job on HDFS, using the Tokenizer, writes postings as gap + VLong/VInt bytes in a SequenceFile; the server's IndexStore loads them into memory at startup. Rebuilding the main index means running this job again.";

  /* ---------- controller ---------- */
  function steps() { return ctx.tab === "search" ? searchSteps : changeSteps; }
  function text(v) { return typeof v === "function" ? v() : v; }

  function render() {
    var list = steps();
    var st = list[ctx.step];
    var scene = $("walk-scene");
    clear(scene);
    var svg = st.draw();
    scene.appendChild(svg);
    scene.className = "scene" + (ctx.playing && !reduced.matches ? " playing" : "") + (!ctx.playing && !reduced.matches ? " paused" : "");
    scene.setAttribute("aria-label", "Diagram for step " + (ctx.step + 1) + ": " + st.title);
    $("walk-sentence").textContent = (ctx.step + 1) + ". " + st.title + ": " + text(st.sentence);
    $("walk-fact").textContent = text(st.fact);
    $("walk-tech").textContent = st.tech;
    dialog.classList.toggle("show-tech", ctx.tech);
    $("w-tech").setAttribute("aria-pressed", ctx.tech ? "true" : "false");
    $("w-tech").textContent = ctx.tech ? "Hide technical details" : "Show technical details";
    $("w-count").textContent = "Step " + (ctx.step + 1) + " of " + list.length;
    $("w-back").disabled = ctx.step === 0;
    $("w-next").disabled = ctx.step === list.length - 1;
    $("w-play").textContent = ctx.playing ? "Pause" : "Play";
    var rm = reduced.matches;
    $("w-play").hidden = rm;
    $("w-replay").hidden = rm;
    $("walk-built").hidden = ctx.tab !== "change";
    $("wt-search").setAttribute("aria-selected", ctx.tab === "search" ? "true" : "false");
    $("wt-search").tabIndex = ctx.tab === "search" ? 0 : -1;
    $("wt-change").setAttribute("aria-selected", ctx.tab === "change" ? "true" : "false");
    $("wt-change").tabIndex = ctx.tab === "change" ? 0 : -1;
    renderContext();
    schedule();
  }

  function renderContext() {
    var c = $("walk-context");
    var sd = searchData(), l = liveData();
    if (ctx.tab === "search") {
      c.textContent = sd ? "Using your search “" + sd.query + "” (" + (sd.res.mode === "or" ? "any word" : "all words") + ", "
        + sd.res.total + " matches, " + fmt(sd.res.tookMs) + " ms on the server)."
        : "A general illustration. Do a search and use “How did Ursa find these?” to see your own numbers.";
    } else {
      c.textContent = l ? "Using your example function “" + l.name + "” (" + l.ms + " ms, measured in your browser)."
        : "A general illustration. Use “See a live update”, then “How did this become searchable?” to see your own numbers.";
    }
  }

  function schedule() {
    clearTimeout(ctx.timer);
    ctx.timer = null;
    if (ctx.playing && !reduced.matches && dialog.open) {
      if (ctx.step < steps().length - 1) {
        ctx.timer = setTimeout(function () { ctx.step++; render(); }, STEP_MS);
      } else {
        // after the last step the animation keeps looping on that step; Play restarts from step 1
        ctx.timer = setTimeout(function () { ctx.playing = false; render(); }, STEP_MS);
      }
    }
  }

  function go(n) {
    ctx.step = Math.max(0, Math.min(steps().length - 1, n));
    render();
  }
  function setTab(tab, keepFocus) {
    ctx.tab = tab;
    ctx.step = 0;
    ctx.playing = !reduced.matches;
    render();
    if (keepFocus) $(tab === "search" ? "wt-search" : "wt-change").focus();
  }

  $("w-back").addEventListener("click", function () { ctx.playing = false; go(ctx.step - 1); });
  $("w-next").addEventListener("click", function () { ctx.playing = false; go(ctx.step + 1); });
  $("w-play").addEventListener("click", function () {
    if (!ctx.playing && ctx.step === steps().length - 1) ctx.step = 0;
    ctx.playing = !ctx.playing;
    render();
  });
  $("w-replay").addEventListener("click", function () { ctx.step = 0; ctx.playing = true; render(); });
  $("w-tech").addEventListener("click", function () { ctx.tech = !ctx.tech; render(); });
  $("walk-close").addEventListener("click", function () { dialog.close(); });
  // a click on the dimmed backdrop lands on the dialog element itself
  dialog.addEventListener("click", function (e) { if (e.target === dialog) dialog.close(); });
  dialog.addEventListener("close", function () {
    clearTimeout(ctx.timer);
    if (ctx.opener && document.contains(ctx.opener)) ctx.opener.focus();
  });
  reduced.addEventListener("change", function () { if (dialog.open) { ctx.playing = !reduced.matches; render(); } });

  var tabButtons = [$("wt-search"), $("wt-change")];
  tabButtons.forEach(function (b, i) {
    b.addEventListener("click", function () { setTab(i === 0 ? "search" : "change", false); });
    b.addEventListener("keydown", function (e) {
      if (e.key === "ArrowRight" || e.key === "ArrowLeft") {
        e.preventDefault();
        var j = (i + 1) % 2;
        setTab(j === 0 ? "search" : "change", true);
      }
    });
  });

  // static "how the main index is built" list
  built.forEach(function (t) {
    var li = document.createElement("li");
    li.textContent = t;
    $("built-steps").appendChild(li);
  });
  $("built-tech").textContent = builtTech;

  function loadIndexFacts() {
    var line = $("walk-live");
    fetch("/api/health").then(function (r) { return r.json(); }).then(function (h) {
      var parts = ["The index right now: " + h.numDocs + " files from " + h.numRepos + " repos."];
      var l = window.UrsaLast && window.UrsaLast.live;
      if (l) parts.push("Last live update on this page: searchable after " + l.ms + " ms.");
      line.textContent = parts.join(" ");
    }).catch(function () { line.textContent = ""; });
  }

  window.UrsaWalk = {
    open: function (tab, data, opener) {
      ctx.data = data || {};
      ctx.opener = opener || document.activeElement;
      ctx.tab = tab === "change" ? "change" : "search";
      ctx.step = 0;
      ctx.playing = !reduced.matches;
      if (!dialog.open) dialog.showModal();
      render();
      loadIndexFacts();
      $("w-next").focus();
    }
  };
})();
