// node --test. The extension's run of spec/test-vectors/itemcounter.json, the same file core ItemCounterVectorsTest and the
// web's itemcounter.vectors.test.ts grade: the per-item counter's parse rule, the value a seal writes, and what the worker
// does with a delivered row, through the rules background.ts uses (testing/itemcounterseam.ts). The parse rows are also
// graded as a vault meta record's `metaV` (the key renamed, nothing else changed): the file states that the counter is read
// by the same rule as `metaV`, and the extension has no vector run of its own for `metaV`.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { test } from "node:test";
import { CEILING, K, next, parse, parseMetaV, verdict } from "./testing/itemcounterseam.ts";

const vectorsDir = fileURLToPath(new URL("../../spec/test-vectors/", import.meta.url));
const v = JSON.parse(readFileSync(vectorsDir + "itemcounter.json", "utf-8"));

test("itemcounter.json: the file's ceiling is the tests'", () => {
  assert.equal(v.ceiling, CEILING);
});

test("itemcounter.json: parse", () => {
  for (const c of v.parse) assert.equal(parse(c.docJson), c.expected, c.name);
});

test("itemcounter.json: next", () => {
  for (const c of v.next) assert.equal(next(c.mark, c.held, c.queued), c.expected, c.name);
});

test("itemcounter.json: verdict", () => {
  for (const c of v.verdict) assert.equal(verdict(c.mark, c.held, c.delivered, c.conflict), c.expected, c.name);
});

test("itemcounter.json: every verdict in the file is one of the five", () => {
  const five = new Set(["apply", "keep-held", "keep-deleted", "set-aside", "conflict-copy-held"]);
  for (const c of v.verdict) assert.ok(five.has(c.expected), c.name);
});

test("itemcounter.json's parse rows, read as a vault meta record's metaV, give the same values", () => {
  for (const c of v.parse) {
    const metaJson = c.docJson.split(`"${K}"`).join('"metaV"');
    assert.equal(parseMetaV(metaJson), c.expected, c.name);
  }
});
