// The full-file page: /file.html?repo=..&path=..&q=..#L12
import { describeError, fileApi } from "./api.js";
import { el, focusSearchOnSlash, githubUrl, plural } from "./dom.js";
import { batches, renderLine } from "./file-view.js";

const title = document.querySelector("#title");
const meta = document.querySelector("#meta");
const message = document.querySelector("#message");
const code = document.querySelector("#code");

const params = new URLSearchParams(location.search);
const q = (params.get("q") || "").trim();

// Marks the line named by the URL and scrolls to it. False while that line is not on the page yet.
function showTarget() {
  const old = code.querySelector(".target");
  if (old) old.classList.remove("target");
  const wanted = /^#L(\d+)$/.exec(location.hash);
  if (!wanted) return true;
  const line = document.getElementById("L" + wanted[1]);
  if (!line) return false;
  line.classList.add("target");
  line.scrollIntoView({ block: "center" });
  return true;
}

function renderHead(file, matched) {
  const slash = file.path.lastIndexOf("/") + 1;
  title.replaceChildren(
    el("span", { class: "repo", text: file.repo }), " ",
    el("span", { class: "dir", text: file.path.substring(0, slash) }),
    el("span", { class: "file", text: file.path.substring(slash) }));
  const lang = file.lang ? file.lang.charAt(0).toUpperCase() + file.lang.slice(1) : "";
  const facts = file.demo ? ["Temporary example"] : [lang, file.license];
  facts.push(plural(file.lines.length, "line"));
  if (q) facts.push(plural(matched, "matching line"));
  meta.replaceChildren(facts.filter(Boolean).join(" · "));
  if (matched) meta.append(" · ", el("a", { href: "#L" + file.matches[0][0], text: "First match" }));
  const url = githubUrl(file);
  if (url) meta.append(" · ", el("a", { href: url, target: "_blank", rel: "noopener noreferrer", text: "GitHub" }));
}

function renderCode(file) {
  const matchesOf = new Map(file.matches);
  code.style.setProperty("--gutter", String(file.lines.length).length + "ch");
  code.hidden = false;
  const ranges = batches(file.lines);
  let next = 0;
  let waiting = true;
  let scrolledTo = null;
  const step = () => {
    const [from, until] = ranges[next++];
    const part = document.createDocumentFragment();
    for (let i = from; i < until; i++) part.append(renderLine(i + 1, file.lines[i], matchesOf.get(i + 1) || []));
    code.append(part);
    if (waiting && showTarget()) {
      waiting = false;
      scrolledTo = window.scrollY;
    }
    if (next < ranges.length) setTimeout(step, 0);
    // the first scroll can stop short while the lines below are missing; redo it unless the person has scrolled
    else if (window.scrollY === scrolledTo) showTarget();
  };
  if (ranges.length) step();
}

async function load() {
  input.value = q;
  const repo = params.get("repo") || "";
  const path = params.get("path") || "";
  document.title = path.split("/").pop() + " - ursa";
  try {
    const file = await fileApi(repo, path, q);
    renderHead(file, file.matches.length);
    message.hidden = true;
    renderCode(file);
  } catch (err) {
    message.className = "note error";
    message.setAttribute("role", "alert");
    message.textContent = err.status === 404 || err.status === 400 ? "That file is not in this index." : describeError(err);
  }
}

const input = document.querySelector("#q");
window.addEventListener("hashchange", showTarget);
focusSearchOnSlash();
load();
