import { describe, expect, it } from "vitest";
import { withIntegrity } from "./webCacheSeam";
import { browserAccepts, loadingTags, sha384 } from "./webcache.testkit";

/**
 * The app's own files are checked by the browser before they run: the built page names, on every tag that loads a file
 * under `assets/` (the module entry, each module it preloads, each stylesheet), the SHA-384 of exactly that file. A
 * file changed in place on the server or at an edge cache, even by one byte, is then refused by the browser instead of
 * run, and a browser that kept such a file for a year (the hashed files are served long-cached and immutable) refuses
 * it at every load. The page itself is served for revalidation, so its integrity values are always the server's
 * current ones.
 *
 * This file checks the build's step on a page shaped as Vite writes it; app-files-integrity.build.test.ts checks the
 * real build's output.
 */

const enc = new TextEncoder();

/** A built page as Vite writes it: the classic theme script, the module entry, two preloaded modules, a stylesheet. */
const PAGE = [
  "<!doctype html>",
  '<html lang="en">',
  "  <head>",
  '    <link rel="icon" href="/favicon.svg" type="image/svg+xml" />',
  '    <link rel="manifest" href="/manifest.webmanifest" />',
  '    <script src="/theme-boot.js"></script>',
  '    <script type="module" crossorigin src="/assets/index.abcd.js"></script>',
  '    <link rel="modulepreload" crossorigin href="/assets/react.bcde.js">',
  '    <link rel="modulepreload" crossorigin href="/assets/sodium.cdef.js">',
  '    <link rel="stylesheet" crossorigin href="/assets/index.defa.css">',
  "  </head>",
  '  <body><div id="root"></div></body>',
  "</html>",
].join("\n");

const FILES = new Map<string, Uint8Array>([
  ["assets/index.abcd.js", enc.encode('import "./react.bcde.js"; import "./sodium.cdef.js"; console.log("app");')],
  ["assets/react.bcde.js", enc.encode("export const react = 1;")],
  ["assets/sodium.cdef.js", enc.encode("export const sodium = 2;")],
  ["assets/index.defa.css", enc.encode("html { background: #14120e; }")],
  ["theme-boot.js", enc.encode("void 0;")],
]);

const read = (files: Map<string, Uint8Array>) => (path: string) => files.get(path) ?? null;
const assetTags = (page: string) => loadingTags(page).filter((t) => t.path.startsWith("assets/"));

describe("the build's integrity step", () => {
  it("names on every tag that loads a file under assets/ the SHA-384 of exactly that file", () => {
    const out = withIntegrity(PAGE, read(FILES));
    const tags = assetTags(out);
    expect(tags.map((t) => `${t.kind} ${t.path}`).sort(), "the rig: the four tags are read").toEqual([
      "modulepreload assets/react.bcde.js",
      "modulepreload assets/sodium.cdef.js",
      "script assets/index.abcd.js",
      "stylesheet assets/index.defa.css",
    ]);
    const without = tags.filter((t) => t.integrity === null || !t.integrity.split(/\s+/).includes(`sha384-${sha384(FILES.get(t.path)!)}`));
    expect(without.map((t) => t.tag), "tags without the file's sha384").toEqual([]);
    for (const t of tags) expect(browserAccepts(t.integrity!, FILES.get(t.path)!), t.path).toBe(true);
  });

  it("a file changed by one byte after the build is refused by the browser, whichever file it is", () => {
    const out = withIntegrity(PAGE, read(FILES));
    const tags = assetTags(out);
    expect(tags.filter((t) => t.integrity === null).map((t) => t.tag), "tags the browser would run unchecked").toEqual([]);
    for (const t of tags) {
      const original = FILES.get(t.path)!;
      for (const at of [0, Math.floor(original.length / 2), original.length - 1]) {
        const changed = original.slice();
        changed[at] = changed[at]! ^ 0x01;
        expect(browserAccepts(t.integrity!, changed), `${t.path} changed at byte ${at}`).toBe(false);
      }
    }
  });

  it("refuses to write a page that loads a file under assets/ that the build did not make", () => {
    const missing = new Map(FILES);
    missing.delete("assets/sodium.cdef.js");
    expect(() => withIntegrity(PAGE, read(missing))).toThrow();
  });

  it("control: the tags that load nothing under assets/ are left as they are", () => {
    const out = withIntegrity(PAGE, read(FILES));
    for (const line of PAGE.split("\n").filter((l) => /<(script|link)\b/.test(l) && !l.includes("/assets/"))) expect(out).toContain(line.trim());
  });
});
