// Contrast of the code colours on the full-file page, read out of style.css, light and dark.
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";

const css = readFileSync(new URL("../../main/resources/ui/style.css", import.meta.url), "utf8");
const [light, dark] = [...css.matchAll(/:root \{([^}]*)\}/g)].map((block) =>
  Object.fromEntries([...block[1].matchAll(/--([\w-]+): (#[0-9a-f]{6});/g)].map((m) => [m[1], m[2]])));

function luminance(hex) {
  const [r, g, b] = [1, 3, 5].map((i) => parseInt(hex.substring(i, i + 2), 16) / 255)
    .map((c) => (c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4));
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}

function contrast(a, b) {
  const [low, high] = [luminance(a), luminance(b)].sort((x, y) => x - y);
  return (high + 0.05) / (low + 0.05);
}

test("every code colour is at least 4.5:1 on the backgrounds it is read on", () => {
  for (const tokens of [light, dark]) {
    // inside a match only --text is used, see the next test
    const pairs = ["text", "muted", "kw", "str", "accent"].flatMap((colour) => [[colour, "code-bg"], [colour, "line-bg"]]);
    for (const [colour, background] of [...pairs, ["text", "mark"]]) {
      const ratio = contrast(tokens[colour], tokens[background]);
      assert.ok(ratio >= 4.5, `${colour} ${tokens[colour]} on ${background} ${tokens[background]} is ${ratio.toFixed(2)}`);
    }
  }
});

// there is no CSS engine here, so this compares specificity by counting classes and element names
test("a match drops its syntax colour", () => {
  const weight = (selector) => (selector.match(/\./g).length * 10) + (selector.match(/(^| )[a-z]+/g) || []).length;
  for (const kind of ["com", "str", "kw"]) {
    assert.match(css, new RegExp(`\\.file-code mark \\.${kind}\\b[^{}]*\\{ color: inherit; \\}`));
    assert.ok(weight(`.file-code mark .${kind}`) > weight(`.file-code .${kind}`));
  }
});
