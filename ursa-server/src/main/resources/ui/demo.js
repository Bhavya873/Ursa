// "Add a searchable example": adds a temporary in-memory example through the demo endpoint,
// then searches for it and highlights the document the server returned (matched by docId).
import { byId, clear, el } from "./dom.js";
import * as api from "./api.js";
import { session } from "./session.js";
import { setStatus, showExample } from "./search.js";
import { openWalkthrough } from "./walkthrough.js";

const NAME_PATTERN = /^[A-Za-z][A-Za-z0-9_]{2,40}$/;
const MAX_TRIES = 5;
const RETRY_DELAY_MS = 150;

const toggle = byId("example-toggle");
const panel = byId("example");
const form = byId("example-form");
const nameInput = byId("example-name");
const submit = byId("example-submit");
const message = byId("example-status");
const retryArea = byId("example-retry");

function randomName() {
  const chars = "abcdefghijklmnopqrstuvwxyz0123456789";
  const bytes = crypto.getRandomValues(new Uint8Array(6));
  return "ursaDemo" + Array.from(bytes, (b) => chars[b % chars.length]).join("");
}

function say(text) {
  message.textContent = text;
}

function wait(ms, signal) {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(resolve, ms);
    signal.addEventListener("abort", () => {
      clearTimeout(timer);
      reject(new DOMException("aborted", "AbortError"));
    }, { once: true });
  });
}

toggle.addEventListener("click", () => {
  const opening = panel.hidden;
  panel.hidden = !opening;
  toggle.setAttribute("aria-expanded", String(opening));
  if (opening) nameInput.focus();
});

form.addEventListener("submit", (event) => {
  event.preventDefault();
  addExample();
});

async function addExample() {
  const name = nameInput.value.trim();
  clear(retryArea);
  if (!NAME_PATTERN.test(name)) {
    say("Use 3 to 41 letters, digits or underscores, starting with a letter.");
    return;
  }
  const signal = api.newOperation();
  submit.disabled = true;
  say("Adding…");
  const started = performance.now();
  let added;
  try {
    added = await api.demoAdd(name, signal);
  } catch (err) {
    if (api.isAbort(err)) return;
    submit.disabled = false;
    say(err.status === 409 ? "That name is already used in this demo. Choose another."
      : err.status === 429 ? "Too many requests. Wait a minute, then try again."
        : "The example could not be added. Please try again.");
    return;
  }
  submit.disabled = false;
  nameInput.value = randomName();
  await confirm(name, added, started, signal);
}

// Searches for the new example until the document with the returned docId is in the results.
async function confirm(name, added, started, signal) {
  say("Added. Searching for it…");
  try {
    for (let attempt = 1; attempt <= MAX_TRIES; attempt++) {
      const res = await api.search(name, { mode: "and", signal });
      if (res.hits.some((hit) => hit.docId === added.docId)) {
        present(name, added, started, res);
        return;
      }
      if (attempt < MAX_TRIES) await wait(RETRY_DELAY_MS, signal);
    }
  } catch (err) {
    if (api.isAbort(err)) return;
  }
  say("The example was added, but it did not appear in search results.");
  const retry = el("button", { type: "button", text: "Retry search" });
  retry.addEventListener("click", () => {
    clear(retryArea);
    confirm(name, added, started, api.newOperation());
  });
  retryArea.append(retry);
}

function present(name, added, started, res) {
  showExample(res, added.docId, (opener) => openWalkthrough("change", opener));
  // measured in the browser from the click on Add until the result has been painted
  requestAnimationFrame(() => requestAnimationFrame(() => {
    const ms = Math.round(performance.now() - started);
    session.example = { name, ms, serverMs: added.tookMs, nameTokens: added.nameTokens, tokens: added.tokens };
    say("Searchable after " + ms + " ms, measured in this browser.");
    setStatus("Your temporary example is highlighted below.");
  }));
}

nameInput.value = randomName();
// the demo needs the overlay; hide the feature when the server has it switched off
api.demoStatus().catch((err) => {
  if (err.status === 404) toggle.hidden = true;
});
