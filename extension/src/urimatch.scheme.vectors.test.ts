// Spec 02 section 3.1: only http, https (any letter case) or no scheme is a web address; a saved iosapp://,
// android://, ftp:// or any other scheme never matches a site. The extension's own run of the SAME
// spec/test-vectors/urimatch-scheme.json that core UriMatchSchemeVectorTest and web urimatch.scheme.test.ts grade,
// plus the live page road (matchLoginsAt), so the browser fill path is held too.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { test } from "node:test";
import { pslResolve } from "./psl.ts";
import { matches, matchLoginsAt, parseSavedUri, RESOLVE_UNKNOWN } from "./urimatch.ts";

const vectorsDir = fileURLToPath(new URL("../../spec/test-vectors/", import.meta.url));
const v = JSON.parse(readFileSync(vectorsDir + "urimatch-scheme.json", "utf-8"));

test("urimatch-scheme.json parse: web or not, and the host", () => {
  assert.ok(v.parse.length >= 10, "the bed");
  for (const c of v.parse) {
    const s = parseSavedUri(c.savedUri);
    assert.equal(s !== null && s.kind === "web", c.web, `web address? ${c.savedUri}`);
    if (c.web && s !== null && s.kind === "web") assert.equal(s.host, c.host, `host of ${c.savedUri}`);
  }
});

test("urimatch-scheme.json match: an address that is not a web address never matches a site (both resolvers)", () => {
  assert.ok(v.match.length >= 15, "the bed");
  for (const resolve of [pslResolve, RESOLVE_UNKNOWN]) {
    for (const c of v.match) {
      const saved = parseSavedUri(c.savedUri);
      const actual = saved !== null && matches(saved, { webHost: c.webHost ?? null, packageName: c.packageName }, resolve);
      assert.equal(actual, c.expected, `${c.savedUri} @ ${c.webHost}/${c.packageName}`);
    }
  }
});

test("the page road: an app address from another manager is never offered on a site", () => {
  const app = ["iosapp://com.acme.app", "android://Jzj5T2E45Hb33D-lk_EHZVCrb7a064dEicTwrTYQYGXO99Jq==@com.acme.app/"];
  for (const page of ["https://acme.app", "https://www.acme.app", "https://com.acme.app", "https://login.com.acme.app"]) {
    assert.equal(matchLoginsAt(app, page, pslResolve), false, `no app address matches ${page}`);
    assert.equal(matchLoginsAt(["https://acme.app/login"], page, pslResolve), true, `control: the site's own address matches ${page}`);
  }
});
