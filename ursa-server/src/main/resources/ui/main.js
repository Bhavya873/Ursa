import { byId } from "./dom.js";
import * as api from "./api.js";
import { openWalkthrough } from "./walkthrough.js";
import "./search.js";
import "./demo.js";

byId("how-button").addEventListener("click", () => openWalkthrough("search", byId("how-button")));

// the scope line says "Pilot collection" only when the server reports a subset index
api.health().then((h) => {
  if (h.subset) byId("scope").textContent += " · Pilot collection";
}).catch(() => {});
