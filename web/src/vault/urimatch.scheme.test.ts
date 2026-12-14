import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import { pslResolve } from "./psl";
import { matches, parseSavedUri, RESOLVE_UNKNOWN } from "./urimatch";

// Spec 02 section 3.1: only http, https (any letter case) or no scheme is a web address; a saved iosapp://,
// android://, ftp:// or any other scheme never matches a site. Consumes the SAME spec/test-vectors/urimatch-scheme.json
// that core UriMatchSchemeVectorTest and the extension's urimatch.scheme.vectors.test.ts grade.
const vectorsDir = fileURLToPath(new URL("../../../spec/test-vectors/", import.meta.url));
// eslint-disable-next-line @typescript-eslint/no-explicit-any
const v: any = JSON.parse(readFileSync(vectorsDir + "urimatch-scheme.json", "utf-8"));

describe("urimatch-scheme.json: only http, https or no scheme is a web address", () => {
  it("parse: web or not, and the host", () => {
    expect(v.parse.length).toBeGreaterThanOrEqual(10);
    for (const c of v.parse) {
      const s = parseSavedUri(c.savedUri);
      expect(s !== null && s.kind === "web", `web address? ${c.savedUri}`).toBe(c.web);
      if (c.web && s !== null && s.kind === "web") expect(s.host, `host of ${c.savedUri}`).toBe(c.host);
    }
  });

  for (const [label, resolve] of [["real resolver", pslResolve], ["RESOLVE_UNKNOWN", RESOLVE_UNKNOWN]] as const) {
    it(`match: an address that is not a web address never matches a site (${label})`, () => {
      expect(v.match.length).toBeGreaterThanOrEqual(15);
      for (const c of v.match) {
        const saved = parseSavedUri(c.savedUri);
        const actual = saved !== null && matches(saved, { webHost: c.webHost ?? null, packageName: c.packageName }, resolve);
        expect(actual, `${c.savedUri} @ ${c.webHost}/${c.packageName}`).toBe(c.expected);
      }
    });
  }
});
