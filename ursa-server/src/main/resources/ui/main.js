// Starts the page: the intro sentence from /api/health, the "/" shortcut, and the search.
import { cachedHealth } from "./api.js";
import { focusSearchOnSlash } from "./dom.js";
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

focusSearchOnSlash();
showCollectionInfo();
initSearch();
