import { mkdtempSync, readdirSync, readFileSync, rmSync, statSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, relative } from "node:path";
import { fileURLToPath } from "node:url";
import { loadConfigFromFile, type Plugin, type PluginOption, type UserConfig } from "vite";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { BUILD_SALT_VARIABLE } from "./buildSalt";
import { buildTheApp, LOADED_BY_URL_NOT_BY_THE_PAGE } from "./webCacheSeam";
import { loadingTags, sha384 } from "./webcache.testkit";

/**
 * The names of the app's built files, built as the release builds them. With the build salt empty (unset, or set to
 * nothing) the build is the one it has always been: the same files under the same names, so the chunks that change
 * rarely keep their names across releases and browsers download nothing new for them. With the salt set, every hashed
 * file under assets/ gets a new name, the vendored chunks and the proof-of-work worker included, and the page names the
 * integrity of the renamed files. In every build the page preloads its modules, each with its integrity, before the
 * entry script that imports them, and its unhashed boot files, theme-boot.js and boot-shell.css, keep their names and
 * carry their integrity too.
 *
 * That an empty salt is the build it has always been is read in the configuration itself: with the salt empty, the
 * resolved web/vite.config.ts holds no salt plugin, no worker plugin of the salt, and the build's own literal name
 * pattern for the files that are not scripts. The same reading with the salt set finds all three, so it can fail.
 */

const SALT = "a-new-release-salt";
const CONFIG_FILE = fileURLToPath(new URL("../vite.config.ts", import.meta.url));
const WEB_DIR = fileURLToPath(new URL("..", import.meta.url));
/** The name of the salt's plugin (buildSalt.ts saltedChunkNames). */
const SALT_PLUGIN = "andvari-build-salt";
/** The name pattern of the built files that are not scripts, as it was before the salt existed. */
const BUILDS_OWN_ASSET_NAMES = "assets/[name].[hash].[ext]";
const BOOT_FILE = "theme-boot.js";

interface Built {
  readonly dir: string;
  readonly page: string;
  readonly files: string[];
}

const builds: Built[] = [];
let unset: Built;
let empty: Built;
let salted: Built;

function filesUnder(root: string): string[] {
  const all: string[] = [];
  const walk = (d: string) => {
    for (const n of readdirSync(d)) {
      const p = join(d, n);
      if (statSync(p).isDirectory()) walk(p);
      else all.push(relative(root, p).split("\\").join("/"));
    }
  };
  walk(root);
  return all.sort();
}

async function buildWith(salt: string | undefined): Promise<Built> {
  const before = process.env[BUILD_SALT_VARIABLE];
  if (salt === undefined) delete process.env[BUILD_SALT_VARIABLE];
  else process.env[BUILD_SALT_VARIABLE] = salt;
  const dir = mkdtempSync(join(tmpdir(), "andvari-web-names-"));
  try {
    await buildTheApp(dir);
  } finally {
    if (before === undefined) delete process.env[BUILD_SALT_VARIABLE];
    else process.env[BUILD_SALT_VARIABLE] = before;
  }
  const b = { dir, page: readFileSync(join(dir, "index.html"), "utf8"), files: filesUnder(dir) };
  builds.push(b);
  return b;
}

const bytes = (b: Built, path: string) => new Uint8Array(readFileSync(join(b.dir, path)));
const hashed = (b: Built) => b.files.filter((p) => /^assets\/.+\.(m?js|css)$/.test(p));
/** The file's name without its hash: `assets/index.Cltw7iiU.js` and `assets/powworker-Dgxe6Mob.js` give `index js` and `powworker js`. */
function stem(path: string): string {
  const m = path.match(/^assets\/(.+?)[.-][A-Za-z0-9_-]{8}\.([a-z]+)$/);
  if (m === null) throw new Error(`not a hashed name: ${path}`);
  return `${m[1]} ${m[2]}`;
}
const byUrl = (p: string) => LOADED_BY_URL_NOT_BY_THE_PAGE.some((r) => r.test(p));

/** web/vite.config.ts as Vite resolves it for a release build, with the salt [salt] (undefined: the variable unset). */
async function configWith(salt: string | undefined): Promise<UserConfig> {
  const before = process.env[BUILD_SALT_VARIABLE];
  if (salt === undefined) delete process.env[BUILD_SALT_VARIABLE];
  else process.env[BUILD_SALT_VARIABLE] = salt;
  try {
    const loaded = await loadConfigFromFile({ command: "build", mode: "production" }, CONFIG_FILE, WEB_DIR, "silent");
    if (loaded === null) throw new Error(`no configuration in ${CONFIG_FILE}`);
    return loaded.config;
  } finally {
    if (before === undefined) delete process.env[BUILD_SALT_VARIABLE];
    else process.env[BUILD_SALT_VARIABLE] = before;
  }
}

/** The names of the plugins in [option], nested lists and promises included. */
async function pluginNames(option: PluginOption): Promise<string[]> {
  const v = await option;
  if (v === null || v === undefined || v === false) return [];
  if (Array.isArray(v)) return (await Promise.all(v.map(pluginNames))).flat();
  return [(v as Plugin).name];
}

/** Where the salt shows in [config]; empty when it shows nowhere. */
async function saltIn(config: UserConfig): Promise<string[]> {
  const found: string[] = [];
  if ((await pluginNames(config.plugins)).includes(SALT_PLUGIN)) found.push("the salt's plugin");
  const workerPlugins = config.worker?.plugins;
  if (workerPlugins !== undefined && (await pluginNames(workerPlugins())).includes(SALT_PLUGIN)) found.push("the salt's worker plugin");
  const output = config.build?.rollupOptions?.output;
  const outputs = Array.isArray(output) ? output : [output];
  if (outputs.some((o) => o?.assetFileNames !== BUILDS_OWN_ASSET_NAMES)) found.push("a name pattern other than the build's own");
  return found;
}

beforeAll(async () => {
  unset = await buildWith(undefined);
  empty = await buildWith("");
  salted = await buildWith(SALT);
}, 900_000);

afterAll(() => {
  for (const b of builds) rmSync(b.dir, { recursive: true, force: true });
});

describe("the build salt", () => {
  it("control: each build wrote the page, the vendored chunks and the proof-of-work worker", () => {
    for (const b of [unset, empty, salted]) {
      const stems = hashed(b).map(stem);
      for (const s of ["index js", "index css", "react js", "sodium js", "psl js", "powworker js"]) expect(stems, s).toContain(s);
    }
  });

  it("empty or unset: the resolved configuration holds no salt plugin, no worker plugin of the salt, and the build's own name pattern", async () => {
    for (const salt of [undefined, ""]) expect(await saltIn(await configWith(salt)), `salt ${JSON.stringify(salt)}`).toEqual([]);
  });

  it("control: with the salt set, the same reading of the configuration finds all three", async () => {
    expect(await saltIn(await configWith(SALT))).toEqual([
      "the salt's plugin",
      "the salt's worker plugin",
      "a name pattern other than the build's own",
    ]);
  });

  it("empty: the same files under the same names, byte for byte, as with the variable unset", () => {
    expect(empty.files).toEqual(unset.files);
    expect(empty.files.filter((p) => sha384(bytes(empty, p)) !== sha384(bytes(unset, p))), "files that differ").toEqual([]);
  });

  it("set: every hashed file under assets/ gets a new name, the vendored chunks and the worker included", () => {
    const before = hashed(empty);
    const after = hashed(salted);
    expect(after.map(stem).sort(), "the same files, renamed").toEqual(before.map(stem).sort());
    expect(after.filter((p) => before.includes(p)), "names that did not change").toEqual([]);
    expect(after.filter(byUrl).length, "the worker is there under its new name").toBe(1);
  });

  it("set: the app code starts the worker under its new name", () => {
    const workerName = (b: Built) => hashed(b).find(byUrl)!.slice("assets/".length);
    const entryCode = (b: Built) => readFileSync(join(b.dir, hashed(b).find((p) => stem(p) === "index js")!), "utf8");
    expect(entryCode(empty).includes(workerName(empty)), "control: the entry chunk names the worker in the build without the salt").toBe(true);
    expect(workerName(salted)).not.toBe(workerName(empty));
    expect(entryCode(salted).includes(workerName(salted)), "the salted entry chunk names the renamed worker").toBe(true);
    expect(entryCode(salted).includes(workerName(empty)), "the salted entry chunk still names the worker's old name").toBe(false);
  });

  it("set: the page names the integrity of the renamed files, and loads every one of them but the worker", () => {
    const tags = loadingTags(salted.page).filter((t) => t.path.startsWith("assets/"));
    expect(tags.length).toBeGreaterThan(1);
    expect(tags.filter((t) => !salted.files.includes(t.path)).map((t) => t.path), "tags that load a file the build did not write").toEqual([]);
    expect(tags.filter((t) => t.integrity !== `sha384-${sha384(bytes(salted, t.path))}`).map((t) => t.tag), "tags without the file's sha384").toEqual([]);
    const loaded = new Set(tags.map((t) => t.path));
    expect(hashed(salted).filter((p) => !byUrl(p) && !loaded.has(p)), "built files the page does not load").toEqual([]);
  });
});

describe("the order of the page's tags", () => {
  it("every module preload comes before the entry script and carries the integrity of its file", () => {
    for (const b of [empty, salted]) {
      const entry = b.page.search(/<script\b[^>]*\btype\s*=\s*["']?module["']?[^>]*\bsrc\s*=\s*["']?\/?assets\//i);
      expect(entry, "the entry script").toBeGreaterThan(-1);
      const preloads = [...b.page.matchAll(/<link\b[^>]*\brel\s*=\s*["']?modulepreload["']?[^>]*>/gi)];
      expect(preloads.length, "the vendored chunks are preloaded").toBeGreaterThanOrEqual(3);
      expect(preloads.filter((m) => m.index! > entry).map((m) => m[0]), "preloads after the entry script").toEqual([]);
      const tags = loadingTags(b.page).filter((t) => t.kind === "modulepreload");
      expect(tags.filter((t) => t.integrity !== `sha384-${sha384(bytes(b, t.path))}`).map((t) => t.tag), "preloads without the file's sha384").toEqual([]);
    }
  });
});

describe("the boot file", () => {
  it("with the salt empty and set, theme-boot.js keeps its name and its tag carries the SHA-384 of the built file", () => {
    for (const b of [empty, salted]) {
      expect(b.files, "the build wrote the boot file under its name").toContain(BOOT_FILE);
      const boot = loadingTags(b.page).filter((t) => t.path === BOOT_FILE);
      expect(boot.map((t) => t.kind), "the page loads it with one classic script tag").toEqual(["script"]);
      expect(boot[0]!.integrity, boot[0]!.tag).toBe(`sha384-${sha384(bytes(b, BOOT_FILE))}`);
    }
  });

  it("with the salt empty and set, every script and stylesheet tag of the page carries the SHA-384 of its file", () => {
    for (const b of [empty, salted]) {
      const tags = loadingTags(b.page);
      expect(tags.length, "the rig: the page's tags are read").toBeGreaterThan(4);
      expect(tags.filter((t) => t.integrity !== `sha384-${sha384(bytes(b, t.path))}`).map((t) => t.tag), "tags without the file's sha384").toEqual([]);
    }
  });
});
