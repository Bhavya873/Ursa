// GitHub links open the indexed commit. Run: node --test ursa-server/src/test/js/*.mjs
import assert from "node:assert/strict";
import { test } from "node:test";
import { githubUrl } from "../../main/resources/ui/dom.js";

const hit = { repo: "apache/commons", path: "src/a b/Http#1.java", demo: false };
const path = "/src/a%20b/Http%231.java";

test("a recorded commit is linked", () => {
  const commit = "a".repeat(40);
  assert.equal(githubUrl({ ...hit, commit }), "https://github.com/apache/commons/blob/" + commit + path);
});

test("an index without commits links HEAD", () => {
  for (const older of [hit, { ...hit, commit: null }, { ...hit, commit: "" }]) {
    assert.equal(githubUrl(older), "https://github.com/apache/commons/blob/HEAD" + path);
  }
});

test("demo files get no link", () => {
  assert.equal(githubUrl({ ...hit, demo: true, commit: null }), null);
});
