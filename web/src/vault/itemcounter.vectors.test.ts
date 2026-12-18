import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import { CEILING, type Mark, next, parse, verdict } from "./itemCounterSeam";

/**
 * Consumes spec/test-vectors/itemcounter.json, the same file core ItemCounterVectorsTest and the extension grade: the
 * per-item counter's parse rule, the value a push seal writes, and what a browser does with a delivered row, through the
 * one rule the web's seal and store use. One rule on every engine, or one device keeps what another shows.
 */

type V = {
  ceiling: number;
  parse: { name: string; docJson: string; expected: number }[];
  next: { name: string; mark: Mark | null; held: number | null; queued: number | null; expected: number }[];
  verdict: { name: string; mark: Mark | null; held: number | null; delivered: number; conflict: boolean; expected: string }[];
};
const v = JSON.parse(readFileSync(fileURLToPath(new URL("../../../spec/test-vectors/itemcounter.json", import.meta.url)), "utf8")) as V;

describe("itemcounter.json: the per-item counter on the web", () => {
  it("the file's ceiling is the tests'", () => {
    expect(v.ceiling).toBe(CEILING);
    expect(Number.isSafeInteger(v.ceiling), "the ceiling is the largest whole number a JSON number reads exactly here").toBe(true);
  });

  for (const c of v.parse) it(`parse: ${c.name}`, () => expect(parse(c.docJson)).toBe(c.expected));

  for (const c of v.next) it(`next: ${c.name}`, () => expect(next(c.mark, c.held, c.queued)).toBe(c.expected));

  for (const c of v.verdict) it(`verdict: ${c.name}`, () => expect(verdict(c.mark, c.held, c.delivered, c.conflict)).toBe(c.expected));

  it("every verdict in the file is one of the five", () => {
    const five = new Set(["apply", "keep-held", "keep-deleted", "set-aside", "conflict-copy-held"]);
    for (const c of v.verdict) expect(five.has(c.expected), c.name).toBe(true);
  });
});
