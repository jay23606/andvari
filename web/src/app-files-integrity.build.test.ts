import { mkdtempSync, readdirSync, readFileSync, rmSync, statSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, relative } from "node:path";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { buildTheApp, LOADED_BY_URL_NOT_BY_THE_PAGE } from "./webCacheSeam";
import { browserAccepts, loadingTags, sha384 } from "./webcache.testkit";

/**
 * The page the release ships checks every file of the app it loads: built as the release builds it (one build for the
 * whole file), the page's module entry, every module it preloads and every stylesheet carry the SHA-384 of the built
 * file, so that a file changed in place after the build (on the server, or at an edge cache in front of it) is refused
 * by the browser rather than run. Every script and stylesheet the build writes under `assets/` is loaded that way,
 * except the files the seam lists as started by URL, which the page never loads.
 */

let out = "";
let page = "";
const file = (path: string) => new Uint8Array(readFileSync(join(out, path)));

function filesUnder(dir: string): string[] {
  const all: string[] = [];
  const walk = (d: string) => {
    for (const n of readdirSync(d)) {
      const p = join(d, n);
      if (statSync(p).isDirectory()) walk(p);
      else all.push(relative(out, p).split("\\").join("/"));
    }
  };
  walk(dir);
  return all.sort();
}

beforeAll(async () => {
  out = mkdtempSync(join(tmpdir(), "andvari-web-build-"));
  await buildTheApp(out);
  page = readFileSync(join(out, "index.html"), "utf8");
}, 600_000);

afterAll(() => {
  if (out !== "") rmSync(out, { recursive: true, force: true });
});

describe("the built page and the app's files", () => {
  it("control: the build wrote the page, its module entry under assets/, and scripts there", () => {
    const tags = loadingTags(page);
    expect(tags.some((t) => t.kind === "script" && t.path.startsWith("assets/") && /\.js$/.test(t.path)), page).toBe(true);
    expect(filesUnder(join(out, "assets")).filter((p) => p.endsWith(".js")).length).toBeGreaterThan(1);
  });

  it("every tag that loads a file under assets/ carries the SHA-384 of the built file", () => {
    const tags = loadingTags(page).filter((t) => t.path.startsWith("assets/"));
    expect(tags.length).toBeGreaterThan(1);
    const unchecked = tags.filter((t) => t.integrity === null || !t.integrity.split(/\s+/).includes(`sha384-${sha384(file(t.path))}`));
    expect(unchecked.map((t) => t.tag), "tags that load an app file without its sha384").toEqual([]);
    for (const t of tags) expect(browserAccepts(t.integrity!, file(t.path)), t.path).toBe(true);
  });

  it("a built file changed by one byte is refused by the browser that loads the page", () => {
    const tags = loadingTags(page).filter((t) => t.path.startsWith("assets/"));
    expect(tags.filter((t) => t.integrity === null).map((t) => t.tag), "tags the browser would run unchecked").toEqual([]);
    for (const t of tags) {
      const changed = file(t.path);
      changed[changed.length >> 1] = changed[changed.length >> 1]! ^ 0x01;
      expect(browserAccepts(t.integrity!, changed), t.path).toBe(false);
    }
  });

  it("every script and stylesheet the build writes under assets/ is loaded by a checked tag, or is started by URL and never by the page", () => {
    const tags = loadingTags(page);
    const checked = new Set(tags.filter((t) => t.integrity !== null).map((t) => t.path));
    const loaded = new Set(tags.map((t) => t.path));
    const byUrl = (p: string) => LOADED_BY_URL_NOT_BY_THE_PAGE.some((r) => r.test(p));
    const built = filesUnder(join(out, "assets")).filter((p) => /\.(m?js|css)$/.test(p));
    expect(built.filter((p) => byUrl(p) && loaded.has(p)), "a file the seam lists as started by URL is loaded by the page").toEqual([]);
    expect(built.filter((p) => !byUrl(p) && !checked.has(p)), "built files no checked tag of the page loads").toEqual([]);
  });
});
