// node --test. The 0.30.0 release check: package.mjs refused the Chrome and Firefox builds (dist/content.js over its
// cap) while scripts/verify.sh and CI were green, because neither built them the way the packaging does. Both now run
// the packaging's checks, `node package.mjs --check`: every target built as it ships, the cap applied, no zip.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { chromeStoreVersion } from "./storeversion.ts";

const read = (f: string): string => readFileSync(new URL(f, import.meta.url), "utf-8");

test("verify.sh and CI run the packaging's checks", () => {
  assert.match(read("../../scripts/verify.sh"), /\(cd "\$REPO_DIR\/extension" && node package\.mjs --check\)/);
  assert.match(read("../../.github/workflows/verify-js.yml"), /- name: Release packaging checks\s*working-directory: extension\s*run: node package\.mjs --check/);
});

test("the check builds every target as it ships and applies the cap, without the release gate or a zip", () => {
  const pkg = read("../package.mjs");
  assert.match(pkg, /const check = process\.argv\.includes\("--check"\);/);
  assert.match(pkg, /for \(const target of check \? \["firefox", "safari", "chrome-store", "chrome"\] : \["firefox", "chrome-store", "chrome"\]\) \{/);
  // As each target ships: the environment's CARDFILL is not passed to a checked build, and only the Chrome store
  // build is built with CHROMESTORE, whatever the environment holds.
  assert.match(pkg, /const \{ CARDFILL: _cardFill, \.\.\.defaultEnv \} = process\.env;/);
  assert.match(pkg, /const \{ CHROMESTORE: _store, \.\.\.base \} = check \? defaultEnv : process\.env;/);
  assert.match(pkg, /env: \{ \.\.\.base, RELEASE: "1", TARGET: target\.startsWith\("chrome"\) \? "" : target, \.\.\.\(target === "chrome-store" \? \{ CHROMESTORE: String\(CHROME_STORE_PACKAGE\) \} : \{\}\) \},/);
});

test("the store package's fourth version part is set in one place, and the package must be that release's", () => {
  const pkg = read("../package.mjs");
  assert.equal(pkg.match(/CHROME_STORE_PACKAGE = /g)?.length, 1, "one place");
  assert.match(pkg, /^const CHROME_STORE_PACKAGE = [1-9]\d*;$/m);
  assert.equal(pkg.match(/CHROMESTORE: String\(/g)?.length, 1, "passed to the store build only");
  // Checked on the built manifest, before the check moves on and before anything is zipped.
  const refuse = pkg.indexOf("const storeProblem = chromeStoreVersionProblem(JSON.parse(readFileSync(\"dist/manifest.json\", \"utf8\")), version, CHROME_STORE_PACKAGE);");
  assert.ok(refuse > -1);
  assert.ok(pkg.indexOf("if (storeProblem !== null) throw new Error(storeProblem);") > refuse);
  assert.ok(refuse < pkg.indexOf("if (check) {") && refuse < pkg.indexOf('execFileSync("zip"'));
  assert.match(pkg, /const zip = `artifacts\/andvari-extension-\$\{target\}-\$\{target === "chrome-store" \? chromeStoreVersion\(version, CHROME_STORE_PACKAGE\) : version\}\.zip`;/);
  const cap = pkg.indexOf("if (contentSize > CONTENT_JS_CAP) {");
  const skip = pkg.indexOf("if (check) {");
  assert.ok(cap > -1 && skip > cap, "the cap is applied to every checked build before it moves on");
  assert.ok(pkg.indexOf('execFileSync("zip"') > skip, "and nothing is zipped");
  // The public-instance release check (serverchoice.test.ts) and the test run stay the packaging's own.
  assert.match(pkg, /if \(!check\) \{\s*const baked = publicInstanceReleaseProblem\(\);/);
});

test("1.0.0's final store package is 1.0.0.2: its early package was 1.0.0.1", () => {
  const m = /^const CHROME_STORE_PACKAGE = (\d+);$/m.exec(read("../package.mjs"));
  assert.ok(m !== null, "package.mjs no longer names CHROME_STORE_PACKAGE the way this test reads it");
  assert.equal(chromeStoreVersion("1.0.0", Number(m[1])), "1.0.0.2");
});
