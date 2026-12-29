// "Add a file and find it" on the How it works page.
// The file is a temporary document held in the server's memory (see docs/server.md).
import { clear, el, formatMs } from "./dom.js";
import { cachedHealth, demoAddApi, demoStatusApi, describeError, searchApi, startRequest, wasCancelled } from "./api.js";
import { foldHits, renderRow } from "./results.js";

const NAME_PATTERN = /^[A-Za-z][A-Za-z0-9_]{2,40}$/;
const MAX_TRIES = 5;
const RETRY_DELAY_MS = 150;

const checking = document.querySelector("#demo-checking");
const off = document.querySelector("#demo-off");
const controls = document.querySelector("#demo-controls");
const form = document.querySelector("#demo-form");
const nameInput = document.querySelector("#demo-name");
const addButton = document.querySelector("#demo-add");
const status = document.querySelector("#demo-status");
const freshButton = document.querySelector("#demo-fresh");
const retryButton = document.querySelector("#demo-retry");
const found = document.querySelector("#demo-found");
const resultList = document.querySelector("#demo-result");
const metrics = document.querySelector("#demo-metrics");
const link = document.querySelector("#demo-link");

let busy = false;
let retryAction = null;

function randomName() {
  const chars = "abcdefghijklmnopqrstuvwxyz0123456789";
  const bytes = crypto.getRandomValues(new Uint8Array(6));
  let name = "ursaDemo";
  for (const byte of bytes) name += chars[byte % chars.length];
  return name;
}

function pause(ms, signal) {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(resolve, ms);
    signal.addEventListener("abort", () => {
      clearTimeout(timer);
      reject(new DOMException("cancelled", "AbortError"));
    });
  });
}

function setStatus(text) {
  status.textContent = text;
}

function resetActions() {
  freshButton.hidden = true;
  retryButton.hidden = true;
  retryAction = null;
}

function syncButton() {
  addButton.disabled = busy || !NAME_PATTERN.test(nameInput.value.trim());
}

function useNewName() {
  nameInput.value = randomName();
  resetActions();
  setStatus("");
  syncButton();
}

nameInput.addEventListener("input", () => {
  resetActions();
  const name = nameInput.value.trim();
  setStatus(name && !NAME_PATTERN.test(name) ? "Use 3 to 41 characters: letters, digits or underscores, starting with a letter." : "");
  syncButton();
});

freshButton.addEventListener("click", () => {
  useNewName();
  nameInput.focus();
});

retryButton.addEventListener("click", () => {
  if (retryAction) retryAction();
});

form.addEventListener("submit", (event) => {
  event.preventDefault();
  if (!addButton.disabled) addFile();
});

async function addFile() {
  const name = nameInput.value.trim();
  const signal = startRequest();
  const started = performance.now();
  busy = true;
  syncButton();
  resetActions();
  found.hidden = true;
  setStatus("Adding the file.");
  let added;
  try {
    added = await demoAddApi(name, signal);
  } catch (err) {
    busy = false;
    syncButton();
    if (wasCancelled(err)) return;
    if (err.status === 409) {
      setStatus("That name is already taken, so nothing was added.");
      freshButton.hidden = false;
    } else if (err.status === 429 || err.status === "timeout") {
      setStatus(describeError(err) + " Nothing was added. Select Add file to try again.");
    } else {
      setStatus("The file was not added. " + describeError(err));
    }
    return;
  }
  await findFile(name, added, started);
}

// Searches for the new file until the hit with the returned docId shows up.
async function findFile(name, added, started) {
  const signal = startRequest();
  busy = true;
  syncButton();
  resetActions();
  setStatus("Added. Searching for it.");
  try {
    const health = await cachedHealth();
    for (let attempt = 1; attempt <= MAX_TRIES; attempt++) {
      const res = await searchApi(name, { signal });
      const hit = res.hits.find((h) => h.docId === added.docId);
      if (hit) {
        showFound(name, added, started, hit, res, health ? health.rankWeight : undefined);
        return;
      }
      if (attempt < MAX_TRIES) await pause(RETRY_DELAY_MS, signal);
    }
    setStatus("The file was added, but the search did not return it after " + MAX_TRIES + " tries.");
    link.href = "/search.html?q=" + encodeURIComponent(name);
  } catch (err) {
    if (wasCancelled(err)) return;
    setStatus("The file was added, but the search failed. " + describeError(err));
  }
  busy = false;
  syncButton();
  retryButton.hidden = false;
  retryAction = () => findFile(name, added, started);
}

function showFound(name, added, started, hit, res, rankWeight) {
  const row = foldHits([hit])[0];
  clear(resultList);
  resultList.append(renderRow(row, res.termStats, rankWeight, name));
  link.href = "/search.html?q=" + encodeURIComponent(name);
  found.hidden = false;
  clear(metrics);
  setStatus("Added and found.");
  // Measured in the browser from the click until the row is on screen.
  requestAnimationFrame(() => requestAnimationFrame(() => {
    const browserMs = performance.now() - started;
    metrics.textContent = "Found " + formatMs(browserMs) + " after you selected Add file, measured in your browser including the network. The server took " + formatMs(added.tookMs) + " to add it.";
  }));
  nameInput.value = randomName();
  busy = false;
  syncButton();
}

export async function initDemo() {
  try {
    const state = await demoStatusApi();
    if (!state || !state.enabled) throw Object.assign(new Error("disabled"), { status: 404 });
  } catch (err) {
    checking.hidden = true;
    if (err.status === 404) {
      off.hidden = false;
    } else {
      off.textContent = "Could not check whether adding files is available. Reload the page to try again.";
      off.hidden = false;
    }
    return;
  }
  checking.hidden = true;
  controls.hidden = false;
  nameInput.value = randomName();
  syncButton();
}
