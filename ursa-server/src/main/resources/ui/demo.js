// "Add a searchable example" in three stages: Choose a name, Add example, Find it.
// The example is a temporary document held in the server's memory (see docs/server.md).
import { clear, el, formatMs } from "./dom.js";
import { demoAddApi, demoStatusApi, describeError, searchApi, startRequest, wasCancelled } from "./api.js";
import { restoreSearch, showExampleResult } from "./search.js";
import { session } from "./session.js";
import { showWalkthrough } from "./walkthrough.js";

const NAME_PATTERN = /^[A-Za-z][A-Za-z0-9_]{2,40}$/;
const MAX_TRIES = 5;
const RETRY_DELAY_MS = 150;

const openButton = document.querySelector("#example-toggle");
const demoNote = document.querySelector("#example-note");
const panel = document.querySelector("#example");
const nameInput = document.querySelector("#example-name");
const nameStatus = document.querySelector("#name-status");
const addButton = document.querySelector("#example-add");
const findStatus = document.querySelector("#find-status");
const findMetrics = document.querySelector("#find-metrics");
const findActions = document.querySelector("#find-actions");

let nameIsFree = false;
let nameCheck = null; // AbortController of the running name check
let nameTimer = null;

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

// ---- stage 1: choose a name ----

openButton.addEventListener("click", () => {
  panel.hidden = !panel.hidden;
  openButton.setAttribute("aria-expanded", String(!panel.hidden));
  if (!panel.hidden) {
    nameInput.focus();
    checkName();
  }
});

nameInput.addEventListener("input", () => {
  nameIsFree = false;
  addButton.disabled = true;
  nameStatus.textContent = "";
  clearTimeout(nameTimer);
  nameTimer = setTimeout(checkName, 500);
});

// Looks for the name in the index so a name that already exists is never added.
async function checkName() {
  const name = nameInput.value.trim();
  nameIsFree = false;
  addButton.disabled = true;
  clear(nameStatus);
  if (!NAME_PATTERN.test(name)) {
    nameStatus.textContent = "Use 3 to 41 letters, digits or underscores, starting with a letter.";
    return;
  }
  if (nameCheck) nameCheck.abort();
  nameCheck = new AbortController();
  nameStatus.textContent = "Checking name…";
  try {
    const res = await searchApi(name, { k: 1, signal: nameCheck.signal });
    if (res.total === 0) {
      nameIsFree = true;
      addButton.disabled = false;
      nameStatus.textContent = "Name is free.";
    } else {
      offerFreshName("That name is already used.");
    }
  } catch (err) {
    if (wasCancelled(err)) return;
    nameStatus.textContent = describeError(err);
  }
}

function offerFreshName(text) {
  clear(nameStatus);
  const button = el("button", { type: "button", text: "Use a new name" });
  button.addEventListener("click", () => {
    nameInput.value = randomName();
    checkName();
  });
  nameStatus.append(text + " ", button);
}

// ---- stage 2: add example ----

addButton.addEventListener("click", addDemoExample);

async function addDemoExample() {
  const name = nameInput.value.trim();
  const signal = startRequest();
  const started = performance.now();
  addButton.disabled = true;
  clear(findActions);
  clear(findMetrics);
  findStatus.textContent = "Adding…";
  let added;
  try {
    added = await demoAddApi(name, signal);
  } catch (err) {
    if (wasCancelled(err)) return;
    if (err.status === 409) {
      offerFreshName("That name was just taken.");
      findStatus.textContent = "Nothing was added.";
    } else {
      findStatus.textContent = "Error: " + describeError(err);
      addRetryButton("Retry", addDemoExample);
    }
    addButton.disabled = !NAME_PATTERN.test(name);
    return;
  }
  nameInput.value = randomName();
  nameIsFree = false;
  checkName();
  await findExample(name, added, started);
}

// ---- stage 3: find it ----

// Searches for the new example until the document with the returned docId is in the results.
async function findExample(name, added, started) {
  const signal = startRequest();
  clear(findActions);
  findStatus.textContent = "Added. Searching for it…";
  try {
    for (let attempt = 1; attempt <= MAX_TRIES; attempt++) {
      const res = await searchApi(name, { signal });
      if (res.hits.some((hit) => hit.docId === added.docId)) {
        showFound(name, added, started, res);
        return;
      }
      if (attempt < MAX_TRIES) await pause(RETRY_DELAY_MS, signal);
    }
    findStatus.textContent = "The example was added, but it did not show up in the search.";
  } catch (err) {
    if (wasCancelled(err)) return;
    findStatus.textContent = "Error: " + describeError(err);
  }
  addRetryButton("Retry search", () => findExample(name, added, started));
}

function showFound(name, added, started, res) {
  showExampleResult(res, added.docId);
  findStatus.textContent = "Success: your example was added and found. It is highlighted in the results.";
  // measured in the browser: from clicking Add until the result is on screen
  requestAnimationFrame(() => requestAnimationFrame(() => {
    const browserMs = performance.now() - started;
    session.example = { name, browserMs, serverMs: added.tookMs, nameTokens: added.nameTokens, tokens: added.tokens };
    clear(findMetrics);
    findMetrics.append(
      "Added and found in ", el("strong", { text: formatMs(browserMs) }),
      " (measured in your browser, including the network round trip). The server itself needed ",
      el("strong", { text: formatMs(added.tookMs) }), " to add it."
    );
  }));
  const how = el("button", { type: "button", text: "How did this work?" });
  how.addEventListener("click", () => showWalkthrough("change", how));
  const back = el("button", { type: "button", text: "Back to search" });
  back.addEventListener("click", () => {
    clear(findActions);
    clear(findMetrics);
    findStatus.textContent = "";
    restoreSearch();
  });
  findActions.append(how, back);
}

function addRetryButton(label, onClick) {
  const button = el("button", { type: "button", text: label });
  button.addEventListener("click", onClick);
  findActions.append(button);
}

// ---- start ----

// Without the demo overlay on the server the feature is switched off: say so instead of hiding it.
async function checkDemoEnabled() {
  try {
    const status = await demoStatusApi();
    if (!status.enabled) throw new Error("disabled");
  } catch (err) {
    if (err.status === 404 || err.message === "disabled") {
      openButton.disabled = true;
      demoNote.textContent = "Adding examples is turned off on this server.";
    }
  }
}

nameInput.value = randomName();
checkDemoEnabled();
