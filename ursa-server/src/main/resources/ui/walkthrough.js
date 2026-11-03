// Illustrated walkthrough dialog: explains the flow of a search and of the demo example.
// It is an illustration with the person's own real values filled in. It never opens by itself
// and shows no execution timing of its own; measured times come from the browser or the server.
// Ursa is one server holding the index in memory: the diagrams only show parts that exist.
// Motion: dots travel only while Play is on; the CSS custom properties below are set through the
// CSSOM, which the page policy allows (inline style attributes are not allowed).
import { byId, clear, el, fixed } from "./dom.js";
import * as api from "./api.js";
import { fileName } from "./results.js";
import { session } from "./session.js";

const SVG = "http://www.w3.org/2000/svg";
const STEP_MS = 4500;
const dialog = byId("walkthrough");
const reducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)");

const state = { tab: "search", step: 0, playing: false, timer: null, opener: null };

/* ---------- svg drawing ---------- */
function svg(tag, attrs, children) {
  const node = document.createElementNS(SVG, tag);
  for (const [name, value] of Object.entries(attrs || {})) {
    if (name === "text") node.textContent = value;
    else node.setAttribute(name, value);
  }
  for (const child of children || []) node.append(child);
  return node;
}

function newDiagram() {
  const head = svg("path", { d: "M0,0 L10,5 L0,10 z", class: "arrow-head" });
  const marker = svg("marker", { id: "arrow-head", viewBox: "0 0 10 10", refX: "9", refY: "5", markerWidth: "7", markerHeight: "7", orient: "auto" }, [head]);
  return svg("svg", { viewBox: "0 0 520 190", class: "diagram", focusable: "false" }, [svg("defs", {}, [marker])]);
}

function box(diagram, x, y, w, h, label, sub, active) {
  const group = svg("g", { class: active ? "node active" : "node" }, [svg("rect", { x, y, width: w, height: h, rx: 4 })]);
  const baseline = y + h / 2 + (sub ? -3 : 5);
  group.append(svg("text", { x: x + w / 2, y: baseline, "text-anchor": "middle", class: "label", text: label }));
  if (sub) group.append(svg("text", { x: x + w / 2, y: baseline + 17, "text-anchor": "middle", class: "sublabel", text: sub }));
  diagram.append(group);
}

function arrow(diagram, x1, y1, x2, y2) {
  diagram.append(svg("line", { x1, y1, x2, y2, class: "arrow", "marker-end": "url(#arrow-head)" }));
}

function dot(diagram, x, y, dx, dy, delay) {
  const circle = svg("circle", { cx: x, cy: y, r: 4, class: "dot" });
  circle.style.setProperty("--dx", dx + "px");
  circle.style.setProperty("--dy", dy + "px");
  circle.style.setProperty("--delay", delay + "s");
  diagram.append(circle);
}

function flow(diagram, x1, y1, x2, y2, dots) {
  arrow(diagram, x1, y1, x2, y2);
  for (let i = 0; i < dots; i++) dot(diagram, x1, y1, x2 - x1 - 4, y2 - y1, i * 0.6);
}

function shorten(text, max) {
  text = String(text);
  return text.length > max ? text.substring(0, max - 1) + "…" : text;
}

// word boxes in two columns starting at (x, y)
function wordBoxes(diagram, words, x, y, limit) {
  words.slice(0, limit).forEach((word, i) => {
    box(diagram, x + (i % 2) * 126, y + Math.floor(i / 2) * 42, 118, 32, shorten(word, 12), null, true);
  });
  if (words.length > limit) {
    diagram.append(svg("text", { x, y: y + Math.ceil(limit / 2) * 42 + 8, class: "sublabel", text: "+" + (words.length - limit) + " more" }));
  }
}

/* ---------- the person's own values ---------- */
function topHit() {
  const s = session.search;
  return s && s.res.hits.length ? s.res.hits[0] : null;
}

function docCount(term) {
  const stats = session.search && session.search.res.termStats;
  const found = stats && stats.find((t) => t.term === term);
  return found ? found.df : null;
}

function plural(n, word) {
  return n + " " + word + (n === 1 ? "" : "s");
}

/* ---------- steps ---------- */
const searchSteps = [
  {
    title: "Read your search",
    sentence: "Your search is split into words. Names like getHttpResponse or rate_limiter are split into their parts too.",
    fact() {
      const s = session.search;
      if (!s) return "Run a search, then open this walkthrough again to see your own words.";
      const f = s.res.filters;
      const picked = ["lang", "repo", "path"].filter((k) => f[k]).map((k) => k + ":" + f[k]);
      return "You searched for “" + s.query + "”. Words used: " + s.res.terms.join(", ") + "."
        + (picked.length ? " Filters picked out: " + picked.join(", ") + "." : "");
    },
    tech: "Tokenizer: splits on anything that is not a letter, digit, underscore or hyphen, then on underscores, camelCase and digit boundaries, lower-cases, and also keeps the joined full identifier. Filters such as lang: are removed first.",
    draw(d) {
      const s = session.search;
      box(d, 10, 60, 150, 70, "Your search", shorten(s ? s.query : "your words", 18), true);
      flow(d, 160, 95, 250, 95, 3);
      wordBoxes(d, s ? s.res.terms : ["your", "words"], 262, 22, 6);
    }
  },
  {
    title: "Look up each word",
    sentence: "Each word has a compressed list of the files that contain it. Ursa looks up the list for every word.",
    fact() {
      const s = session.search;
      if (!s || !s.res.termStats) return "Run a search to see how many files each of your words appears in.";
      return s.res.termStats.slice(0, 6).map((t) => "“" + t.term + "” is in " + plural(t.df, "file")).join("; ") + ".";
    },
    tech: "Postings lists are stored as gap + VLong/VInt encoded bytes (PostingsCodec), held compressed in memory and decoded when a word is looked up. The number of files is the length of the list.",
    draw(d) {
      const terms = session.search ? session.search.res.terms : ["word"];
      terms.slice(0, 3).forEach((term, i) => {
        const y = 12 + i * 58;
        const df = docCount(term);
        box(d, 10, y, 130, 44, shorten(term, 12), null, true);
        flow(d, 140, y + 22, 300, y + 22, 2);
        box(d, 300, y, 210, 44, "List of files", df === null ? "for this word" : plural(df, "file"), true);
      });
      if (terms.length > 3) d.append(svg("text", { x: 10, y: 186, class: "sublabel", text: "+" + (terms.length - 3) + " more words" }));
    }
  },
  {
    title: "Keep and rank the matches",
    sentence: "Ursa keeps the files that fit your search, scores each for relevance, and gives a small boost to code that many projects depend on.",
    fact() {
      const s = session.search;
      const hit = topHit();
      if (!s) return "Run a search to see the score of your best match.";
      const rule = s.res.mode === "and" ? "All-words mode keeps only files that are in every list." : "Any-word mode keeps files that are in at least one list.";
      if (!hit) return rule + " Nothing matched your search.";
      return rule + " " + plural(s.res.total, "file") + " matched. Best match " + fileName(hit) + ": text relevance (BM25) "
        + fixed(hit.score.bm25) + ", repo boost value " + fixed(hit.score.repoRank) + ", final score " + fixed(hit.score.final) + ".";
    },
    tech: "BM25 with k1 = 1.2 and b = 0.75. final = bm25 x (1 + w x repoRank), where repoRank comes from PageRank over the import graph (computed offline with Spark) and w is a server setting.",
    draw(d) {
      const s = session.search;
      box(d, 10, 50, 140, 90, "Lists", "one per word", true);
      flow(d, 150, 95, 190, 95, 2);
      box(d, 190, 50, 140, 90, s && s.res.mode === "or" ? "Any word" : "All words", s ? plural(s.res.total, "file") : "keep matches", true);
      flow(d, 330, 95, 370, 95, 2);
      box(d, 370, 50, 140, 90, "Score", "relevance + boost", true);
    }
  },
  {
    title: "Show the code",
    sentence: "The best matches open as a short highlighted piece of code, with a link to the full file on GitHub.",
    fact() {
      const hit = topHit();
      return hit ? "Best match: " + fileName(hit) + " in " + hit.repo + "." : "Run a search to see your best match.";
    },
    tech: "Snippet = the line with the most query words, plus 2 lines either side. Offsets of the matching identifiers are sent with the text so the page can highlight them.",
    draw(d) {
      box(d, 10, 65, 130, 60, "Best matches", null, true);
      flow(d, 140, 95, 200, 95, 2);
      d.append(svg("rect", { x: 200, y: 15, width: 190, height: 160, rx: 4, class: "node-frame" }));
      for (let i = 0; i < 5; i++) {
        d.append(svg("rect", { x: 216, y: 33 + i * 28, width: i % 2 ? 120 : 150, height: 12, rx: 3, class: i === 2 ? "code-line match" : "code-line" }));
      }
      flow(d, 390, 95, 430, 95, 2);
      box(d, 430, 65, 80, 60, "GitHub", "source", true);
    }
  }
];

const changeSteps = [
  {
    title: "Receive the change",
    sentence: "The page sends your example function to the Ursa server.",
    fact() {
      const e = session.example;
      return e ? "Your function: " + e.name + "." : "Add an example, then open this walkthrough from the result to see your own function.";
    },
    tech: "POST /api/demo/add with {\"name\": ...}. The name is validated, the request is rate limited and the body size is capped.",
    draw(d) {
      const e = session.example;
      box(d, 10, 65, 150, 60, "This page", shorten(e ? e.name : "yourFunction", 17), true);
      flow(d, 160, 95, 300, 95, 3);
      box(d, 300, 45, 210, 100, "Ursa server", "one process, index in memory", true);
    }
  },
  {
    title: "Prepare it for search",
    sentence: "The function name is split into words, and the words are counted.",
    fact() {
      const e = session.example;
      if (!e) return "";
      const counts = new Map((e.tokens || []).map((t) => [t.term, t.count]));
      return "Words from your function name: " + (e.nameTokens || []).map((t) =>
        t + (counts.has(t) ? " (" + counts.get(t) + " in the example file)" : "")).join(", ") + ".";
    },
    tech: "Tokenizer, the same code the batch job uses, runs over a fixed template file that contains your function name. A term count is kept per word.",
    draw(d) {
      const e = session.example;
      box(d, 10, 65, 150, 60, "New function", shorten(e ? e.name : "yourFunction", 17), true);
      flow(d, 160, 95, 250, 95, 3);
      const words = e && e.nameTokens ? [...new Set(e.nameTokens)] : ["your", "words"];
      wordBoxes(d, words, 262, 22, 6);
    }
  },
  {
    title: "Make it searchable",
    sentence: "The words go into a small extra index in memory. The server checks it together with the main index, so nothing restarts or rebuilds.",
    fact() {
      return "This is held in memory for this demo and is lost when the server restarts. The main index is not rebuilt.";
    },
    tech: "In-memory demo overlay: its postings are merged with the main index's postings at query time. BM25 N and average length come from the main index; document counts include the demo documents. At most 50 examples are kept (oldest dropped). Nothing is written to disk.",
    draw(d) {
      box(d, 10, 60, 110, 70, "Words", "and counts", true);
      flow(d, 120, 95, 180, 95, 2);
      box(d, 180, 60, 110, 70, "Ursa server", null, true);
      arrow(d, 290, 80, 340, 45);
      arrow(d, 290, 110, 340, 145);
      box(d, 340, 15, 170, 62, "Main index", "read-only", false);
      box(d, 340, 113, 170, 62, "Extra demo index", "in memory", true);
      dot(d, 290, 110, 46, 35, 0.4);
      dot(d, 290, 110, 46, 35, 1.0);
    }
  },
  {
    title: "Find the new code",
    sentence: "Searching for the name now finds your example straight away.",
    fact() {
      const e = session.example;
      if (!e) return "";
      return "Measured in your browser: " + e.ms + " ms from clicking Add until the result was shown. The server itself took "
        + fixed(e.serverMs) + " ms to add it.";
    },
    tech: "A search reads the main index postings plus the overlay postings and flags overlay results as demo examples.",
    draw(d) {
      const e = session.example;
      box(d, 10, 65, 140, 60, "Search", shorten(e ? e.name : "yourFunction", 16), true);
      flow(d, 150, 95, 190, 95, 2);
      box(d, 190, 45, 120, 100, "Ursa server", "both indexes", true);
      flow(d, 310, 95, 350, 95, 2);
      box(d, 350, 55, 160, 80, "Demo example", e ? shorten(e.name + ".java", 20) : "yourFunction.java", true);
    }
  }
];

const builtSteps = [
  "Spark reads the code files",
  "Splits and counts the words",
  "Sorts them and writes compressed lists (gap + variable-length bytes)",
  "The server loads the index into memory"
];
const builtTech = "A Spark job on HDFS uses the Tokenizer and writes postings as gap + VLong/VInt bytes in a SequenceFile; the server's IndexStore loads them into memory at startup. Rebuilding the main index means running this job again.";

/* ---------- controller ---------- */
function steps() {
  return state.tab === "search" ? searchSteps : changeSteps;
}

function render() {
  const step = steps()[state.step];
  const holder = byId("walk-diagram");
  clear(holder);
  const diagram = newDiagram();
  step.draw(diagram);
  holder.append(diagram);
  holder.classList.toggle("playing", state.playing);

  byId("walk-sentence").textContent = (state.step + 1) + ". " + step.title + ". " + step.sentence;
  byId("walk-fact").textContent = step.fact();
  byId("walk-tech-text").textContent = step.tech;
  byId("walk-count").textContent = "Step " + (state.step + 1) + " of " + steps().length;
  byId("walk-back").disabled = state.step === 0;
  byId("walk-next").disabled = state.step === steps().length - 1;
  byId("walk-play").textContent = state.playing ? "Pause" : "Play";
  byId("walk-play").hidden = reducedMotion.matches;
  byId("walk-replay").hidden = reducedMotion.matches;
  byId("walk-built").hidden = state.tab !== "change";
  for (const [tab, id] of [["search", "walk-tab-search"], ["change", "walk-tab-change"]]) {
    const button = byId(id);
    button.setAttribute("aria-selected", String(state.tab === tab));
    button.tabIndex = state.tab === tab ? 0 : -1;
  }
  byId("walk-context").textContent = contextLine();
  schedule();
}

function contextLine() {
  const s = session.search;
  const e = session.example;
  if (state.tab === "search") {
    return s
      ? "Using your search “" + s.query + "” (" + (s.res.mode === "or" ? "any word" : "all words") + ", "
        + plural(s.res.total, "match") + ", answered by the server in " + fixed(s.res.tookMs) + " ms)."
      : "A general illustration. Run a search to see your own words and numbers here.";
  }
  return e
    ? "Using your example “" + e.name + "” (searchable after " + e.ms + " ms, measured in your browser)."
    : "A general illustration. Add an example to see your own function and numbers here.";
}

// Play advances one step at a time and stops on the last step. Manual Back and Next stop it.
function schedule() {
  clearTimeout(state.timer);
  state.timer = null;
  if (!state.playing || !dialog.open) return;
  state.timer = setTimeout(() => {
    if (state.step < steps().length - 1) {
      state.step++;
    } else {
      state.playing = false;
    }
    render();
  }, STEP_MS);
}

function go(step) {
  state.playing = false;
  state.step = Math.max(0, Math.min(steps().length - 1, step));
  render();
}

function selectTab(tab) {
  state.tab = tab;
  state.step = 0;
  state.playing = false;
  render();
}

byId("walk-back").addEventListener("click", () => go(state.step - 1));
byId("walk-next").addEventListener("click", () => go(state.step + 1));
byId("walk-play").addEventListener("click", () => {
  if (!state.playing && state.step === steps().length - 1) state.step = 0;
  state.playing = !state.playing;
  render();
});
byId("walk-replay").addEventListener("click", () => {
  state.step = 0;
  state.playing = true;
  render();
});
byId("walk-close").addEventListener("click", () => dialog.close());
// a click on the dimmed backdrop lands on the dialog element itself
dialog.addEventListener("click", (event) => {
  if (event.target === dialog) dialog.close();
});
dialog.addEventListener("close", () => {
  clearTimeout(state.timer);
  state.playing = false;
  if (state.opener && state.opener.isConnected) state.opener.focus();
});
reducedMotion.addEventListener("change", () => {
  if (reducedMotion.matches) state.playing = false;
  if (dialog.open) render();
});

const tabButtons = [byId("walk-tab-search"), byId("walk-tab-change")];
tabButtons.forEach((button, i) => {
  button.addEventListener("click", () => selectTab(i === 0 ? "search" : "change"));
  button.addEventListener("keydown", (event) => {
    if (event.key === "ArrowRight" || event.key === "ArrowLeft") {
      event.preventDefault();
      const other = 1 - i;
      selectTab(other === 0 ? "search" : "change");
      tabButtons[other].focus();
    }
  });
});

for (const text of builtSteps) byId("built-steps").append(el("li", { text }));
byId("built-tech").textContent = builtTech;

function showIndexFacts() {
  const line = byId("walk-index");
  api.health().then((h) => {
    line.textContent = "The index right now: " + plural(h.numDocs, "file") + " from " + plural(h.numRepos, "repo") + ".";
  }).catch(() => {
    line.textContent = "";
  });
}

// tab is "search" or "change"; opener gets focus back when the dialog closes
export function openWalkthrough(tab, opener) {
  state.tab = tab;
  state.step = 0;
  state.playing = false;
  state.opener = opener;
  if (!dialog.open) dialog.showModal();
  render();
  showIndexFacts();
}
