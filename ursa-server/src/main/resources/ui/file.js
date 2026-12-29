// The full-file page: /file.html?repo=..&path=..&q=..#L12
import { describeError, fileApi } from "./api.js";
import { el, focusSearchOnSlash, githubUrl, plural } from "./dom.js";
import { batches, renderLine } from "./file-view.js";
import { highlighter } from "./highlight.js";
import { hasTerms, hitsOf, selectionFor, stepFrom, stepKey } from "./match-nav.js";

const input = document.querySelector("#q");
const title = document.querySelector("#title");
const meta = document.querySelector("#meta");
const message = document.querySelector("#message");
const code = document.querySelector("#code");
const bar = document.querySelector("#bar");
const back = document.querySelector("#back");
const name = document.querySelector("#name");
const count = document.querySelector("#count");
const steps = document.querySelector("#steps");

const params = new URLSearchParams(location.search);
const q = (params.get("q") || "").trim();
const searching = hasTerms(q); // false for no q, or one with only filters: there is nothing to match

let hits = [];
let current = -1; // index into hits, -1 when none is selected
let addressLine = 0; // the line named by the address, 0 when there is none
let pending = false; // the place to show is not on the page yet
let scrolledTo = null; // where our last scroll left the window

function showCount() {
  if (!searching) return;
  count.classList.toggle("none", !hits.length);
  if (!hits.length) count.textContent = "No matches in this file for “" + q + "”";
  else if (current < 0) count.textContent = hits.length.toLocaleString("en-US") + (hits.length === 1 ? " match" : " matches");
  else count.textContent = (current + 1).toLocaleString("en-US") + " of " + hits.length.toLocaleString("en-US");
}

// Highlights the selected match or the line named by the address, and scrolls to it.
function reveal() {
  for (const node of code.querySelectorAll(".target, .current")) node.classList.remove("target", "current");
  const hit = current >= 0 ? hits[current] : null;
  const number = addressLine || (hit && hit.line);
  if (!number) {
    pending = false;
    return;
  }
  const line = document.getElementById("L" + number);
  pending = !line;
  if (!line) return;
  let goal = line;
  if (addressLine) line.classList.add("target");
  if (hit && hit.line === number) {
    goal = line.querySelectorAll("mark")[hit.nth];
    goal.classList.add("current");
  }
  goal.scrollIntoView({ block: "center" });
  scrolledTo = window.scrollY;
}

// Takes the selection from the address again, after it changed or its line number was clicked again.
function followAddress() {
  ({ addressLine, current } = selectionFor(hits, location.hash, false));
  showCount();
  reveal();
}

function step(direction) {
  if (!hits.length) return;
  current = stepFrom(hits, current, direction, addressLine);
  // the person has moved on from the line in the address; the address itself stays, so Back still works
  addressLine = 0;
  showCount();
  reveal();
}

// The results page the person came from keeps its filters; otherwise search for q again.
function resultsUrl() {
  try {
    const from = new URL(document.referrer);
    if (from.origin === location.origin && from.pathname === "/search.html" && from.searchParams.get("q") === q) {
      return from.pathname + from.search;
    }
  } catch (e) {
    // no referrer
  }
  return "/search.html?" + new URLSearchParams({ q }).toString();
}

function renderTitle(repo, path) {
  const slash = path.lastIndexOf("/") + 1;
  // a long path breaks after a slash, not inside a folder name
  const dir = el("span", { class: "dir" });
  for (const part of path.substring(0, slash).split(/(?<=\/)/)) dir.append(part, el("wbr"));
  title.replaceChildren(
    el("span", { class: "repo", text: repo }), " ",
    dir,
    el("span", { class: "file", text: path.substring(slash) }));
}

function renderHead(file) {
  renderTitle(file.repo, file.path);
  const lang = file.lang ? file.lang.charAt(0).toUpperCase() + file.lang.slice(1) : "";
  const facts = file.demo ? ["Temporary example"] : [lang, file.license];
  facts.push(plural(file.lines.length, "line"));
  meta.replaceChildren(facts.filter(Boolean).join(" · "));
  const url = githubUrl(file);
  if (url) meta.append(" · ", el("a", { href: url, target: "_blank", rel: "noopener noreferrer", text: "GitHub" }));
}

function renderCode(file) {
  const matchesOf = new Map(file.matches);
  const colour = highlighter(file.lang);
  code.style.setProperty("--gutter", String(file.lines.length).length + "ch");
  code.hidden = false;
  const ranges = batches(file.lines);
  let next = 0;
  const addBatch = () => {
    const [from, until] = ranges[next++];
    const part = document.createDocumentFragment();
    for (let i = from; i < until; i++) {
      part.append(renderLine(i + 1, file.lines[i], matchesOf.get(i + 1) || [], colour(file.lines[i])));
    }
    code.append(part);
    if (pending) reveal();
    if (next < ranges.length) setTimeout(addBatch, 0);
    // the first scroll can stop short while the lines below are missing; redo it unless the person has scrolled
    else if (window.scrollY === scrolledTo) reveal();
  };
  if (ranges.length) addBatch();
}

async function load() {
  input.value = q;
  const repo = params.get("repo") || "";
  const path = params.get("path") || "";
  if (path) {
    document.title = path.split("/").pop() + " - ursa";
    renderTitle(repo, path);
  }
  if (searching) {
    back.href = resultsUrl();
    back.hidden = false;
    bar.hidden = false;
  }
  try {
    const file = await fileApi(repo, path, q);
    renderHead(file);
    message.hidden = true;
    name.textContent = file.path.split("/").pop();
    name.hidden = false;
    hits = hitsOf(file.matches);
    steps.hidden = !hits.length;
    ({ addressLine, current } = selectionFor(hits, location.hash, true));
    showCount();
    pending = Boolean(addressLine) || current >= 0;
    renderCode(file);
  } catch (err) {
    message.className = "note error";
    message.setAttribute("role", "alert");
    bar.classList.add("bare");
    message.textContent = err.status === 404 || err.status === 400 ? "That file is not in this index." : describeError(err);
  }
}

document.querySelector("#prev").addEventListener("click", () => step(-1));
document.querySelector("#next").addEventListener("click", () => step(1));
document.addEventListener("keydown", (event) => {
  const direction = stepKey(event);
  if (!direction) return;
  event.preventDefault();
  step(direction);
});
// clicking the number of the line already in the address changes no hash, so follow it from the click
code.addEventListener("click", (event) => {
  const number = event.target.closest("a.gutter");
  if (!number || number.hash !== location.hash || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
  event.preventDefault();
  followAddress();
});
// the bar is taller on a narrow screen and with a long query; lines scrolled to must clear it
new ResizeObserver(() => code.style.setProperty("--bar", bar.offsetHeight + "px")).observe(bar);
// we place the window ourselves, so the browser must not restore an older position over it
history.scrollRestoration = "manual";
window.addEventListener("hashchange", followAddress);
focusSearchOnSlash();
load();
