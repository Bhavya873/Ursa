// Starts the page: loads the other scripts and fills in the collection info.
import { healthApi } from "./api.js";
import { showWalkthrough } from "./walkthrough.js";
import { el } from "./dom.js";
import "./search.js";
import "./demo.js";

const howButton = document.querySelector("#how-button");
howButton.addEventListener("click", () => showWalkthrough("search", howButton));

// "Pilot collection" and the counts come from the server, so they are never made up.
async function showCollectionInfo() {
  try {
    const health = await healthApi();
    const scope = document.querySelector("#scope");
    const collection = document.querySelector("#collection");
    if (health.subset) scope.textContent += " · Pilot collection";
    collection.append(
      health.subset ? "In the pilot index: " : "In the index: ",
      el("strong", { text: health.numDocs.toLocaleString("en-US") }), " files in ",
      el("strong", { text: String(health.numRepos) }), " repositories"
    );
  } catch (err) {
    // the page works without this line
  }
}

showCollectionInfo();
