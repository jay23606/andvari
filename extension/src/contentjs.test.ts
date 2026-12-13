// node --test. content.js runs in every page a person opens, so two things are checked on the bundle itself, as
// build.mjs makes it: no build's content.js carries the public suffix list (only the worker reads it, through psl.ts),
// and a build without card fill (the release Safari build, a desktop build made with CARDFILL=0) carries none of the
// in-page card fill code. Each word looked for is shown to be real: it is in the bundle that should hold it.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { test } from "node:test";
import { fileURLToPath } from "node:url";
import * as esbuild from "esbuild";

const read = (f: string): string => readFileSync(new URL(f, import.meta.url), "utf8");
const here = (f: string): string => fileURLToPath(new URL(f, import.meta.url));

type Build = { target: "chrome" | "firefox" | "safari"; cardFill: boolean; uitest?: boolean; chromeStore?: boolean; debug?: boolean };

/** Every content script build.mjs can make, by name. */
const BUILDS: Record<string, Build> = {
  chrome: { target: "chrome", cardFill: true },
  "chrome store": { target: "chrome", cardFill: true, chromeStore: true },
  firefox: { target: "firefox", cardFill: true },
  "chrome without card fill": { target: "chrome", cardFill: false },
  "firefox without card fill": { target: "firefox", cardFill: false },
  safari: { target: "safari", cardFill: false },
  "safari with card fill": { target: "safari", cardFill: true },
  "safari UI test": { target: "safari", cardFill: true, uitest: true },
  "chrome debug": { target: "chrome", cardFill: true, debug: true },
};

/** An entry as build.mjs bundles it, with the defines it gives that build, and the source files it took in, as
 *  absolute paths: esbuild names them relative to the folder node runs in, so the same file reads differently from
 *  extension/ and from extension/src/. */
async function bundle(entry: string, b: Build): Promise<{ js: string; inputs: string[] }> {
  const out = await esbuild.build({
    entryPoints: [new URL(entry, import.meta.url).pathname],
    bundle: true,
    format: b.target === "safari" ? "iife" : "esm",
    target: "es2022",
    minify: b.debug !== true,
    write: false,
    metafile: true,
    logLevel: "silent",
    define: {
      __ANDVARI_TARGET__: JSON.stringify(b.target),
      __ANDVARI_UITEST_PROVIDER__: JSON.stringify(b.uitest === true ? "https://pay.andvari-uitest.test:8443" : ""),
      __ANDVARI_PROVIDER_TEST_HOSTS__: JSON.stringify(b.debug === true || b.uitest === true),
      __ANDVARI_CARDFILL__: JSON.stringify(b.cardFill),
      __ANDVARI_TEST_SERVER__: "null",
      __ANDVARI_CHROME_STORE__: JSON.stringify(b.chromeStore === true),
      __ANDVARI_PASSKEYS_ENABLED__: "false",
    },
  });
  return { js: out.outputFiles[0]!.text, inputs: Object.keys(out.metafile!.inputs).map((f) => resolve(f)) };
}

/** The suffix list's two source files, as absolute paths. */
const SUFFIX_LIST_FILES = [here("./pslData.ts"), here("./psl.ts")];

/** Rules of the public suffix list that no source of content.js names. */
const SUFFIX_LIST = ["city.kitakyushu.jp", "code-builder-stg.platform.salesforce.com", "0emm.com"];

/** Words only the fill in cardfill.ts carries into content.js: its test for a four-digit year placeholder and the two
 *  year fields it writes from. The card detection that every build keeps (TABLES, fold) holds none of them. */
const CARD_FILL = ["yyyy", "expYear4", "expYear2"];

/** The packaging cap on content.js, read from package.mjs's own line (importing package.mjs would run the packaging). */
const CONTENT_JS_CAP = ((): number => {
  const m = /const CONTENT_JS_CAP = (\d+) \* 1024;/.exec(read("../package.mjs"));
  assert.ok(m !== null, "package.mjs no longer names CONTENT_JS_CAP the way this test reads it");
  return Number(m[1]) * 1024;
})();

test("no build's content.js carries the public suffix list, and the worker's does", async () => {
  for (const [name, b] of Object.entries(BUILDS)) {
    const { js, inputs } = await bundle("./content.ts", b);
    assert.ok(!inputs.some((f) => SUFFIX_LIST_FILES.includes(f)), `${name}: content.js takes in the suffix list`);
    for (const rule of SUFFIX_LIST) assert.ok(!js.includes(rule), `${name}: content.js holds the suffix list's ${rule}`);
  }
  const worker = await bundle("./background.ts", BUILDS.safari!);
  for (const f of SUFFIX_LIST_FILES) assert.ok(worker.inputs.includes(f), `the worker's bundle does not take in ${f}`);
  for (const rule of SUFFIX_LIST) assert.ok(worker.js.includes(rule), `the worker's bundle lacks the suffix list's ${rule}`);
});

test("content.js without card fill holds no card fill code, and with card fill holds every word looked for", async () => {
  for (const [name, b] of Object.entries(BUILDS)) {
    const { js } = await bundle("./content.ts", b);
    for (const word of CARD_FILL) {
      if (b.cardFill) assert.ok(js.includes(word), `${name}: content.js lacks the card fill's ${word}`);
      else assert.ok(!js.includes(word), `${name}: content.js holds the card fill's ${word}`);
    }
  }
});

test("every release build's content.js stays within the packaging cap", async () => {
  for (const [name, b] of Object.entries(BUILDS)) {
    if (b.debug === true) continue; // never packaged
    const { js } = await bundle("./content.ts", b);
    const bytes = Buffer.byteLength(js, "utf8");
    assert.ok(bytes <= CONTENT_JS_CAP, `${name}: content.js is ${bytes} bytes, over ${CONTENT_JS_CAP}`);
  }
});
