// Starts the page: the intro sentence from /api/health, the "/" shortcut, and the search.
import { cachedHealth } from "./api.js";
import { searchCollectionText } from "./collection.js";
import { focusSearchOnSlash } from "./dom.js";
import { initSearch } from "./search.js";

async function showCollectionInfo() {
  try {
    const h = await cachedHealth();
    if (!h) return;
    document.querySelector("#collection").textContent = searchCollectionText(h);
  } catch (err) {
    // the default sentence stays
  }
}

focusSearchOnSlash();
showCollectionInfo();
initSearch();
