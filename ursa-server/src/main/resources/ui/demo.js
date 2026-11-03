const form = document.getElementById("search-form");
const queryInput = document.getElementById("query");
const statusLine = document.getElementById("status");
const results = document.getElementById("results");
const slider = document.getElementById("weight");
const weightValue = document.getElementById("weight-value");

let hits = [];

async function search(q, mode, k) {
  const url = `/api/search?q=${encodeURIComponent(q)}&k=${k}&mode=${mode}`;
  const response = await fetch(url);
  if (!response.ok) {
    throw new Error(`Search failed (${response.status}). Try again in a minute.`);
  }
  return response.json();
}

form.addEventListener("submit", async (event) => {
  event.preventDefault();
  const q = queryInput.value.trim();
  if (!q) return;

  const mode = form.elements.mode.value;
  const other = mode === "and" ? "or" : "and";

  statusLine.textContent = "Searching...";
  try {
    // One search for the ranked list, one for the other match count.
    const [main, alt] = await Promise.all([
      search(q, mode, 20),
      search(q, other, 1),
    ]);

    hits = main.hits;
    document.getElementById("count-and").textContent = mode === "and" ? main.total : alt.total;
    document.getElementById("count-or").textContent = mode === "or" ? main.total : alt.total;

    statusLine.textContent = "";
    results.hidden = false;
    render();
  } catch (err) {
    statusLine.textContent = err.message;
  }
});

// Same formula the server uses: final = bm25 * (1 + w * repoRank).
function weightedScore(hit, w) {
  return hit.score.bm25 * (1 + w * hit.score.repoRank);
}

function fillList(list, sorted, valueOf) {
  list.replaceChildren();
  for (const hit of sorted) {
    const item = document.createElement("li");

    const path = document.createElement("span");
    path.className = "path";
    path.textContent = `${hit.repo} ${hit.path}`;

    const value = document.createElement("span");
    value.className = "value";
    value.textContent = valueOf(hit).toFixed(2);

    item.append(path, value);
    list.append(item);
  }
}

function render() {
  const w = Number(slider.value);
  weightValue.textContent = w.toFixed(1);

  const textOnly = [...hits].sort((a, b) => b.score.bm25 - a.score.bm25);
  const weighted = [...hits].sort((a, b) => weightedScore(b, w) - weightedScore(a, w));

  fillList(document.getElementById("list-text"), textOnly, (h) => h.score.bm25);
  fillList(document.getElementById("list-weighted"), weighted, (h) => weightedScore(h, w));
}

slider.addEventListener("input", render);
