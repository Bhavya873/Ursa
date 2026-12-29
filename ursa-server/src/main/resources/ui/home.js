// The home page. The form and the examples are plain HTML; this adds the collection line and "/".
import { cachedHealth } from "./api.js";
import { focusSearchOnSlash } from "./dom.js";

// The numbers come from the server, so they are never made up. With no answer the line stays hidden.
async function showCollectionInfo() {
  const h = await cachedHealth();
  if (!h) return;
  const line = document.querySelector("#collection");
  line.textContent = "Searches " + h.numDocs.toLocaleString("en-US") + " files from " + h.numRepos
    + " open-source repositories" + (h.subset ? ", a subset and not all of GitHub." : ".");
  line.hidden = false;
}

focusSearchOnSlash();
showCollectionInfo();
