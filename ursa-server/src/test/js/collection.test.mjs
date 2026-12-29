// The sentence saying what is indexed. Run: node --test ursa-server/src/test/js/*.mjs
import assert from "node:assert/strict";
import { test } from "node:test";
import { homeCollectionText, searchCollectionText } from "../../main/resources/ui/collection.js";

const publicIndex = { numDocs: 5433, numRepos: 9, subset: true, ownFolder: false };
const folder = { numDocs: 1200, numRepos: 1, subset: false, ownFolder: true };

test("the public index is described as open-source repositories and a subset", () => {
  assert.equal(homeCollectionText(publicIndex), "Searches 5,433 files from 9 open-source repositories, a subset and not all of GitHub.");
  assert.equal(searchCollectionText(publicIndex),
    "Keyword search over 5,433 Java and Scala files from 9 open-source repositories (a subset, not all of GitHub).");
});

test("your own folder is not called an open-source repository", () => {
  assert.equal(homeCollectionText(folder), "Searches 1,200 files in your folder.");
  assert.equal(searchCollectionText(folder), "Keyword search over 1,200 files in your folder.");
  assert.equal(homeCollectionText({ ...folder, numDocs: 1 }), "Searches 1 file in your folder.");
});
