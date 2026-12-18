// Release packaging: build both browser targets (minified, no sourcemaps) and zip each
// → artifacts/andvari-extension-{chrome,firefox}-<version>.zip, ready for the server's
// /downloads dir (the web Devices hub links them via manifest.json `browserExtension`), and the
// Chrome Web Store's own package, artifacts/andvari-extension-chrome-store-<version>.<n>.zip.
// The zip roots the files directly (manifest.json at top level) — unzip → Load unpacked.
//
// `node package.mjs --check` (scripts/verify.sh and CI): every target built as it ships, Safari's too, with the
// packaging's refusals applied, and no zip. It skips the tests (the gate has just run them) and the public-instance
// release check (until the cut-over the tree carries the placeholders). The 0.30.0 release check found the packaging
// refusing the Chrome and Firefox builds while both gates were green, because neither built them this way.
import { execFileSync } from "node:child_process";
import { mkdirSync, readdirSync, readFileSync, rmSync, statSync } from "node:fs";
import { sep } from "node:path";
import { packagedFiles, publicInstanceReleaseProblem, releaseWordingProblem } from "./src/releasegate.ts";
import { chromeStoreVersion, chromeStoreVersionProblem } from "./src/storeversion.ts";

const check = process.argv.includes("--check");

// A person's test build (build.mjs TESTBUILD=1) is never a store package: the builds below inherit this environment, so
// the setting would make every package a test build. Refused before anything is built.
if (process.env.TESTBUILD !== undefined) {
  throw new Error("package.mjs packages the store builds and refuses to run with TESTBUILD set: a test build is never a store package");
}

const version = JSON.parse(readFileSync("manifest.json", "utf8")).version;
// The version lives in three hand-edited files; a forgotten bump would silently ship a
// firefox zip NAMED with the chrome version but CONTAINING the stale one. Refuse drift.
const ffVersion = JSON.parse(readFileSync("manifest.firefox.json", "utf8")).version;
const safariVersion = JSON.parse(readFileSync("manifest.safari.json", "utf8")).version;
const pkgVersion = JSON.parse(readFileSync("package.json", "utf8")).version;
if (version !== ffVersion || version !== safariVersion || version !== pkgVersion) {
  throw new Error(
    `version drift: manifest.json=${version} manifest.firefox.json=${ffVersion} manifest.safari.json=${safariVersion} package.json=${pkgVersion} — bump all four`,
  );
}
// Design 2026-11-15 §0.3: a store build must not ship while the baked public instance is a placeholder
// (src/releasegate.ts). Here, not in verify.sh: until the cut-over the tree carries the placeholders.
// Nor while any line a person reads still waits for its approved words (src/releasegate.ts, over every file of src and
// the pages, scripts, notes and manifests of this folder that the build copies).
if (!check) {
  const baked = publicInstanceReleaseProblem();
  if (baked !== null) throw new Error(baked);
  const wording = releaseWordingProblem(
    packagedFiles(
      readdirSync("src", { recursive: true }).map((f) => String(f).split(sep).join("/")),
      readdirSync("."),
    )
      .filter((f) => statSync(f).isFile())
      .map((file) => ({ file, text: readFileSync(file, "utf8") })),
  );
  if (wording !== null) throw new Error(wording);
  mkdirSync("artifacts", { recursive: true });

  // A7: refuse to zip a build whose tests fail — mirrors the version-drift refusal above.
  // (verify.sh also runs these, but package.mjs is callable standalone and must self-defend.)
  // Same GLOB as `npm test` — node expands it itself — so a future test file can never be
  // silently skipped here while npm test runs it.
  execFileSync(process.execPath, ["--test", "src/**/*.test.ts"], { stdio: "inherit" });
}

// A8: content.js is injected into EVERY page — it must never carry the ~144 KB PSL blob
// (pslData is imported ONLY by psl.ts, which only background.ts uses). Cap it well below
// blob size so a future import-chain slip fails the package, not the users' page loads.
// 96 KiB since the card-release rules (rounds 5 to 13: the choice, viewport and frame-count checks ride in content.js)
// took it to ~72 KiB: still far below the blob, so a leak fails the package as it did.
const CONTENT_JS_CAP = 96 * 1024; // a ceiling that catches a leak of the list, not a size goal

// firefox first, chrome last: dist/ is left holding the CHROME build, which is what the
// README's "Load + verify" (chrome://extensions → Load unpacked → extension/dist) assumes. The check builds Safari's
// too (packaged with the app, not here): its content.js is injected into every page just the same. It builds each
// target as it ships by default, whatever CARDFILL the environment holds, so no build is checked without the card code
// it carries; the packaging itself passes CARDFILL through (a CARDFILL=0 release of the desktop builds).
// The Chrome Web Store build's fourth version part, set here and nowhere else. The store refuses an upload whose
// version is not higher than the last one it took, while the extension's version is the release's three parts; so
// the store package is `<release>.<this>` (src/storeversion.ts), showing the release as its version_name. Raise it by
// one for each further upload of the same release (1 for the first package, 2 for the next); a new release may start
// at 1 again. Only the store package carries it.
// 1.0.0's early package was 1.0.0.1, so its final one is 1.0.0.2.
const CHROME_STORE_PACKAGE = 2;

// The Chrome Web Store package ("chrome-store", build.mjs CHROMESTORE) is the Chrome build without the self-update
// channel: the store updates it. The plain Chrome zip stays the sideload package for the server's /downloads.
const { CARDFILL: _cardFill, ...defaultEnv } = process.env;
for (const target of check ? ["firefox", "safari", "chrome-store", "chrome"] : ["firefox", "chrome-store", "chrome"]) {
  const { CHROMESTORE: _store, ...base } = check ? defaultEnv : process.env;
  execFileSync(process.execPath, ["build.mjs"], {
    stdio: "inherit",
    env: { ...base, RELEASE: "1", TARGET: target.startsWith("chrome") ? "" : target, ...(target === "chrome-store" ? { CHROMESTORE: String(CHROME_STORE_PACKAGE) } : {}) },
  });
  if (target === "chrome-store") {
    // The store package is this release's, whatever the build wrote: its first three parts are the extension's version.
    const storeProblem = chromeStoreVersionProblem(JSON.parse(readFileSync("dist/manifest.json", "utf8")), version, CHROME_STORE_PACKAGE);
    if (storeProblem !== null) throw new Error(storeProblem);
  }
  const contentSize = statSync("dist/content.js").size;
  if (contentSize > CONTENT_JS_CAP) {
    throw new Error(
      `dist/content.js is ${contentSize} bytes (> ${CONTENT_JS_CAP}) — did the PSL blob leak into the per-page bundle? (design A8)`,
    );
  }
  if (check) {
    console.log(`checked the ${target} release build (content.js ${(contentSize / 1024).toFixed(1)} KiB, cap ${CONTENT_JS_CAP / 1024} KiB)`);
    continue;
  }
  const zip = `artifacts/andvari-extension-${target}-${target === "chrome-store" ? chromeStoreVersion(version, CHROME_STORE_PACKAGE) : version}.zip`;
  rmSync(zip, { force: true });
  // -X: no extended attrs; cwd=dist so manifest.json sits at the zip root.
  execFileSync("zip", ["-rX", `../${zip}`, "."], { cwd: "dist", stdio: "inherit" });
  console.log(`packaged ${zip} (${(statSync(zip).size / 1024).toFixed(0)} KiB, content.js ${(contentSize / 1024).toFixed(1)} KiB)`);
}
if (check) process.exit(0);
console.log(`\nextension ${version} packaged. The chrome-store zip goes to the Chrome Web Store only. Publish the other two zips to the server's downloads directory`);
console.log("(ANDVARI_DOWNLOADS_DIR) and merge a browserExtension entry into its manifest.json —");
console.log("keep the existing linux/windows entries and bump only browserExtension.version + the urls.");
