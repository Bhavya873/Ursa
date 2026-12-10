// Starts the page: the intro sentence from /api/health, the "/" shortcut, and the search.
import { cachedHealth } from "./api.js";
import { initSearch } from "./search.js";

// The numbers come from the server, so they are never made up.
async function showCollectionInfo() {
  try {
    const h = await cachedHealth();
    if (!h) return;
    document.querySelector("#collection").textContent = "Keyword search over " + h.numDocs.toLocaleString("en-US")
      + " Java and Scala files from " + h.numRepos + " open-source repositories" + (h.subset ? " (a subset, not all of GitHub)." : ".");
  } catch (err) {
    // the default sentence stays
  }
}

// "/" focuses the search field unless focus is already in a text field.
document.addEventListener("keydown", (event) => {
  if (event.key !== "/" || event.metaKey || event.ctrlKey || event.altKey) return;
  const target = event.target;
  const typing = target.isContentEditable || ["INPUT", "TEXTAREA", "SELECT"].includes(target.tagName);
  if (typing) return;
  event.preventDefault();
  const input = document.querySelector("#q");
  input.focus();
  input.select();
});

showCollectionInfo();
initSearch();
