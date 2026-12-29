// The home page. The form and the examples are plain HTML; this adds the collection line and "/".
import { cachedHealth } from "./api.js";
import { homeCollectionText } from "./collection.js";
import { focusSearchOnSlash } from "./dom.js";

// With no answer the line stays hidden.
async function showCollectionInfo() {
  const h = await cachedHealth();
  if (!h) return;
  const line = document.querySelector("#collection");
  line.textContent = homeCollectionText(h);
  line.hidden = false;
}

focusSearchOnSlash();
showCollectionInfo();
