// The sentence saying what is indexed, from /api/health. The numbers come from the server, so they are never made up.

const count = (n) => n.toLocaleString("en-US");

// "12 files in your folder", for an index made by `ursa open`
const ownFolder = (h) => count(h.numDocs) + (h.numDocs === 1 ? " file" : " files") + " in your folder";

export function homeCollectionText(h) {
  if (h.ownFolder) return "Searches " + ownFolder(h) + ".";
  return "Searches " + count(h.numDocs) + " files from " + h.numRepos
    + " open-source repositories" + (h.subset ? ", a subset and not all of GitHub." : ".");
}

export function searchCollectionText(h) {
  if (h.ownFolder) return "Keyword search over " + ownFolder(h) + ".";
  return "Keyword search over " + count(h.numDocs) + " Java and Scala files from " + h.numRepos
    + " open-source repositories" + (h.subset ? " (a subset, not all of GitHub)." : ".");
}
