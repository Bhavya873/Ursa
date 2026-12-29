// The home page and the links between pages. Run: node --test ursa-server/src/test/js/*.mjs
import assert from "node:assert/strict";
import { existsSync, readdirSync, readFileSync } from "node:fs";
import { test } from "node:test";

const ui = new URL("../../main/resources/ui/", import.meta.url);
const read = (name) => readFileSync(new URL(name, ui), "utf8");
const home = read("index.html");

test("the home page has one form, for a class name, going to the usage page", () => {
  const forms = home.match(/<form\b[^>]*>/g);
  assert.equal(forms.length, 1);
  assert.match(forms[0], /action="\/usage\.html"/);
  const inputs = home.match(/<input\b[^>]*>/g);
  assert.equal(inputs.length, 1);
  assert.match(inputs[0], /name="class"/);
});

test("every example has found an expected answer in the recorded usage score", () => {
  const score = JSON.parse(readFileSync(new URL("../../../../results/usage-score-after.json", import.meta.url), "utf8"));
  const found = new Set(score.questions.filter((q) => q.found > 0).map((q) => q.class));
  const examples = [...home.matchAll(/href="\/usage\.html\?class=([\w.]+)"/g)].map((m) => m[1]);
  assert.ok(examples.length >= 4);
  for (const name of examples) assert.ok(found.has(name), name);
});

test("every local link and form action in the pages names a file that exists", () => {
  for (const page of readdirSync(ui).filter((name) => name.endsWith(".html"))) {
    for (const [, , target] of read(page).matchAll(/\b(href|action)="\/([^"#?]*)/g)) {
      assert.ok(existsSync(new URL(target || "index.html", ui)), page + " -> /" + target);
    }
  }
});
