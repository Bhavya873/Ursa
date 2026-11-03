// "Illustrated walkthrough": a popup that explains a search (or an added example) one step at a time.
// It is an illustration, not a live view of the server, and it shows no timing of its own.
// Ursa is one server holding the index in memory, so only parts that really exist are drawn.
import { clear, el, formatMs, plural } from "./dom.js";
import { healthApi } from "./api.js";
import { fileName } from "./results.js";
import { session } from "./session.js";

const SVG_NS = "http://www.w3.org/2000/svg";

const dialog = document.querySelector("#walkthrough");
const stepList = document.querySelector("#walk-steps");
const diagramBox = document.querySelector("#walk-diagram");

// ---- state ----
let steps = [];      // the steps of the walkthrough that is open
let stepNumber = 0;  // index of the visible step
let opener = null;   // the button that opened the popup, focused again on close

// ---- drawing helpers (basic SVG) ----

function svg(tag, attrs, children) {
  const node = document.createElementNS(SVG_NS, tag);
  for (const name in attrs || {}) {
    if (name === "text") node.textContent = attrs[name];
    else node.setAttribute(name, attrs[name]);
  }
  for (const child of children || []) node.append(child);
  return node;
}

function newDiagram() {
  const head = svg("path", { d: "M0,0 L10,5 L0,10 z", class: "arrow-head" });
  const marker = svg("marker", { id: "arrow-head", viewBox: "0 0 10 10", refX: "9", refY: "5", markerWidth: "7", markerHeight: "7", orient: "auto" }, [head]);
  return svg("svg", { viewBox: "0 0 520 190", class: "diagram", focusable: "false" }, [svg("defs", {}, [marker])]);
}

// A labelled box. The highlighted ones are the parts this step is about.
function drawBox(diagram, x, y, width, height, label, sublabel, highlighted) {
  const group = svg("g", { class: highlighted ? "box highlighted" : "box" }, [svg("rect", { x, y, width, height, rx: 4 })]);
  const baseline = y + height / 2 + (sublabel ? -3 : 5);
  group.append(svg("text", { x: x + width / 2, y: baseline, "text-anchor": "middle", class: "label", text: label }));
  if (sublabel) {
    group.append(svg("text", { x: x + width / 2, y: baseline + 17, "text-anchor": "middle", class: "sublabel", text: sublabel }));
  }
  diagram.append(group);
}

function drawArrow(diagram, x1, y1, x2, y2) {
  diagram.append(svg("line", { x1, y1, x2, y2, class: "arrow", "marker-end": "url(#arrow-head)" }));
}

// An arrow with a dot travelling along it (the CSS animation moves the dot).
function drawFlow(diagram, x1, y1, x2, y2) {
  drawArrow(diagram, x1, y1, x2, y2);
  const dot = svg("circle", { cx: x1, cy: y1, r: 4, class: "dot" });
  dot.style.setProperty("--dx", (x2 - x1 - 4) + "px");
  dot.style.setProperty("--dy", (y2 - y1) + "px");
  diagram.append(dot);
}

function shorten(text, max) {
  text = String(text);
  return text.length > max ? text.substring(0, max - 1) + "…" : text;
}

// Small boxes for a list of words, two per row.
function drawWords(diagram, words, x, y) {
  const limit = 6;
  words.slice(0, limit).forEach((word, i) => {
    drawBox(diagram, x + (i % 2) * 126, y + Math.floor(i / 2) * 42, 118, 32, shorten(word, 12), null, true);
  });
  if (words.length > limit) {
    diagram.append(svg("text", { x, y: y + 3 * 42 + 8, class: "sublabel", text: "+" + (words.length - limit) + " more" }));
  }
}

// ---- the steps ----
// Each step has a name, one sentence, a "fact" with the person's own values, technical details and a drawing.

function searchSteps(search) {
  const res = search ? search.res : null;
  const best = res && res.hits.length > 0 ? res.hits[0] : null;
  const words = res ? res.terms : ["your", "words"];
  return [
    {
      name: "Read your search",
      sentence: "Ursa splits what you typed into separate words.",
      fact: search ? "You searched for “" + search.query + "”. Words used: " + words.join(", ") + "." : "",
      detail: "The Tokenizer splits on anything that is not a letter, digit, underscore or hyphen, then on underscores, camelCase and digit boundaries, and lower-cases. It also keeps the joined full identifier. Filters such as lang: are taken out first.",
      draw(d) {
        drawBox(d, 10, 60, 150, 70, "Your search", shorten(search ? search.query : "your words", 18), true);
        drawFlow(d, 160, 95, 250, 95);
        drawWords(d, words, 262, 22);
      }
    },
    {
      name: "Find matching files",
      sentence: "Ursa looks up which files contain each word, then keeps the files that fit your search.",
      fact: res ? (res.mode === "and" ? "All words: only files containing every word. " : "Any word: files containing at least one word. ") + plural(res.total, "file") + " matched." : "",
      detail: "Each word has a postings list: the files that contain it, stored as gap + VLong/VInt encoded bytes and decoded when looked up. All words keeps the files present in every list; any word keeps files present in at least one list.",
      draw(d) {
        drawBox(d, 10, 60, 130, 70, "Each word", "has a list of files", true);
        drawFlow(d, 140, 95, 200, 95);
        drawBox(d, 200, 60, 130, 70, res && res.mode === "or" ? "Any word" : "All words", "keep matching files", true);
        drawFlow(d, 330, 95, 390, 95);
        drawBox(d, 390, 60, 120, 70, "Matches", res ? plural(res.total, "file") : "", true);
      }
    },
    {
      name: "Rank matches",
      sentence: "Ursa puts the best matches first: files that use your words more, and code that many projects depend on.",
      fact: best ? "Best match: " + fileName(best) + " in " + best.repo + "." : "",
      detail: "Text score is BM25 (k1 = 1.2, b = 0.75). Final score = BM25 x (1 + w x repo rank), where repo rank comes from PageRank over the import graph (computed offline with Spark) and w is a server setting." + (best ? " For the best match: BM25 " + best.score.bm25.toFixed(2) + ", repo rank " + best.score.repoRank.toFixed(2) + ", final " + best.score.final.toFixed(2) + "." : ""),
      draw(d) {
        drawBox(d, 10, 60, 130, 70, "Matches", null, false);
        drawFlow(d, 140, 95, 200, 95);
        drawBox(d, 200, 60, 130, 70, "Score", "text + repo boost", true);
        drawFlow(d, 330, 95, 390, 95);
        drawBox(d, 390, 60, 120, 70, "Best first", null, true);
      }
    },
    {
      name: "Show code",
      sentence: "Each match shows a short piece of code with your words highlighted, and a link to the file.",
      fact: best ? "Top result: " + fileName(best) + "." : "",
      detail: "The snippet is the line with the most of your words plus 2 lines either side. The server sends the positions of the matching words so the page can highlight them.",
      draw(d) {
        drawBox(d, 10, 65, 130, 60, "Best matches", null, false);
        drawFlow(d, 140, 95, 200, 95);
        d.append(svg("rect", { x: 200, y: 15, width: 190, height: 160, rx: 4, class: "frame" }));
        for (let i = 0; i < 5; i++) {
          d.append(svg("rect", { x: 216, y: 33 + i * 28, width: i % 2 ? 120 : 150, height: 12, rx: 3, class: i === 2 ? "code-line match" : "code-line" }));
        }
        drawFlow(d, 390, 95, 430, 95);
        drawBox(d, 430, 65, 80, 60, "GitHub", "source", true);
      }
    }
  ];
}

function exampleSteps(example) {
  const counts = new Map();
  if (example && example.tokens) {
    for (const token of example.tokens) counts.set(token.term, token.count);
  }
  const words = example && example.nameTokens ? Array.from(new Set(example.nameTokens)) : ["your", "words"];
  return [
    {
      name: "Send the example",
      sentence: "The page sends your example function name to the Ursa server.",
      fact: example ? "Your function name: " + example.name + "." : "",
      detail: "POST /api/demo/add with {\"name\": ...}. The server checks the name, limits how often it can be called and caps the request size.",
      draw(d) {
        drawBox(d, 10, 65, 150, 60, "This page", shorten(example ? example.name : "yourFunction", 17), true);
        drawFlow(d, 160, 95, 300, 95);
        drawBox(d, 300, 45, 210, 100, "Ursa server", "one process", true);
      }
    },
    {
      name: "Split into words",
      sentence: "The server splits the name into words and counts them.",
      fact: example ? "Words: " + words.map((w) => w + (counts.has(w) ? " (" + counts.get(w) + ")" : "")).join(", ") + "." : "",
      detail: "The same Tokenizer the offline index build uses runs over a small fixed Java file that contains your function name. A count is kept per word.",
      draw(d) {
        drawBox(d, 10, 65, 150, 60, "New function", shorten(example ? example.name : "yourFunction", 17), true);
        drawFlow(d, 160, 95, 250, 95);
        drawWords(d, words, 262, 22);
      }
    },
    {
      name: "Add to the extra index",
      sentence: "The words go into a small extra index in memory that the server checks together with the main index.",
      fact: "Temporary example. It is removed when the server restarts. It is not a repository commit and not a streaming pipeline update, and the main index is not rebuilt.",
      detail: "An in-memory demo overlay. Its postings are merged with the main index postings at query time. BM25 uses the main index for the document count and average length; document frequency includes the demo documents. At most 50 examples are kept (the oldest is dropped) and nothing is written to disk.",
      draw(d) {
        drawBox(d, 10, 60, 110, 70, "Words", "and counts", true);
        drawFlow(d, 120, 95, 180, 95);
        drawBox(d, 180, 60, 110, 70, "Ursa server", null, false);
        drawArrow(d, 290, 80, 340, 45);
        drawFlow(d, 290, 110, 340, 145);
        drawBox(d, 340, 15, 170, 62, "Main index", "not changed", false);
        drawBox(d, 340, 113, 170, 62, "Extra index", "in memory", true);
      }
    },
    {
      name: "Find it",
      sentence: "A search for the name now finds your example straight away.",
      fact: example ? "Measured in your browser: " + formatMs(example.browserMs) + " from clicking Add until the result appeared, including the network round trip. Server processing for the add: " + formatMs(example.serverMs) + "." : "",
      detail: "A search reads the main index postings plus the overlay postings. Results from the overlay are flagged as demo examples.",
      draw(d) {
        drawBox(d, 10, 65, 140, 60, "Search", shorten(example ? example.name : "yourFunction", 16), true);
        drawFlow(d, 150, 95, 190, 95);
        drawBox(d, 190, 45, 120, 100, "Ursa server", "both indexes", true);
        drawFlow(d, 310, 95, 350, 95);
        drawBox(d, 350, 55, 160, 80, "Your example", "temporary", true);
      }
    }
  ];
}

const builtSteps = [
  "Spark reads the code files",
  "Splits and counts the words",
  "Sorts them and writes compressed lists (gap + variable-length bytes)",
  "The server loads the index into memory"
];

// ---- showing a step ----

function showStep() {
  const step = steps[stepNumber];
  clear(diagramBox);
  const diagram = newDiagram();
  step.draw(diagram);
  diagramBox.append(diagram);

  clear(stepList);
  steps.forEach((s, i) => {
    const item = el("li", { text: s.name });
    if (i === stepNumber) item.setAttribute("aria-current", "step");
    stepList.append(item);
  });

  document.querySelector("#walk-title").textContent = step.name;
  document.querySelector("#walk-sentence").textContent = step.sentence;
  document.querySelector("#walk-fact").textContent = step.fact;
  document.querySelector("#walk-detail").textContent = step.detail;
  document.querySelector("#walk-count").textContent = "Step " + (stepNumber + 1) + " of " + steps.length;
  document.querySelector("#walk-back").disabled = stepNumber === 0;
  document.querySelector("#walk-next").disabled = stepNumber === steps.length - 1;
}

function goToStep(number) {
  stepNumber = number;
  showStep();
}

// flow is "search" or "change"; button is focused again when the popup closes
export function showWalkthrough(flow, button) {
  opener = button;
  stepNumber = 0;
  const context = document.querySelector("#walk-context");
  if (flow === "search") {
    const search = session.search;
    steps = searchSteps(search);
    context.textContent = search ? "Your search: “" + search.query + "”" : "An example search. Run a search to see your own words here.";
  } else {
    steps = exampleSteps(session.example);
    context.textContent = session.example ? "Your example: " + session.example.name : "";
  }
  document.querySelector("#walk-built").hidden = flow !== "change";
  showStep();
  showIndexSize();
  if (!dialog.open) dialog.showModal();
}

async function showIndexSize() {
  const line = document.querySelector("#walk-index");
  try {
    const health = await healthApi();
    line.textContent = "In the pilot index: " + health.numDocs.toLocaleString("en-US") + " files in " + health.numRepos + " repositories" + ".";
  } catch (err) {
    line.textContent = "";
  }
}

// ---- buttons ----

document.querySelector("#walk-back").addEventListener("click", () => goToStep(stepNumber - 1));
document.querySelector("#walk-next").addEventListener("click", () => goToStep(stepNumber + 1));
document.querySelector("#walk-replay").addEventListener("click", () => goToStep(0));
document.querySelector("#walk-close").addEventListener("click", () => dialog.close());

// A click on the dimmed area around the popup lands on the dialog element itself.
dialog.addEventListener("click", (event) => {
  if (event.target === dialog) dialog.close();
});
dialog.addEventListener("close", () => {
  if (opener && opener.isConnected) opener.focus();
});

for (const text of builtSteps) {
  document.querySelector("#built-steps").append(el("li", { text }));
}
