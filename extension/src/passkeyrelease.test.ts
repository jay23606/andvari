// node --test. Passkeys for sites ship switched on in the release builds for Chrome (and Edge) and Firefox: build.mjs,
// run as a release build of each target in a copy of this folder, bundles the worker's registration of the two passkey
// scripts and ships both scripts with andvari's passkey prompt window. The Safari build has none of them: the iPhone's
// passkeys go through the andvari app. This is the real build.mjs, its own checks at the end included.
import { strict as assert } from "node:assert";
import { execFileSync } from "node:child_process";
import { cpSync, existsSync, mkdtempSync, readFileSync, rmSync, symlinkSync, unlinkSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { test } from "node:test";
import { fileURLToPath } from "node:url";

const extension = resolve(fileURLToPath(new URL("..", import.meta.url)));
/** What build.mjs ships for passkeys: the two content scripts and the prompt window. */
const PASSKEY_FILES = ["passkey-page.js", "passkey-relay.js", "passkey-prompt.html", "passkey-prompt.js"];
/** What only a worker that registers the passkey scripts holds: their files, and the page script's own world. */
const REGISTRATION = ["passkey-page.js", "passkey-relay.js", '"MAIN"'];
/** The settings that make a build something other than a plain release build; none reaches the builds below. */
const NOT_PLAIN = ["DEBUG", "UITEST", "CARDFILL", "TESTBUILD", "CHROMESTORE", "RELEASE", "TARGET"];

type Built = { ships: (file: string) => boolean; worker: string };

/** build.mjs run as the release build of [target], with [extra] settings, in a fresh copy of this folder. */
function releaseBuild(target: "chrome" | "firefox" | "safari", extra: Record<string, string> = {}): Built {
  const copy = mkdtempSync(join(tmpdir(), "andvari-ext-release-"));
  const modules = join(copy, "node_modules");
  try {
    cpSync(extension, copy, { recursive: true, filter: (src) => src !== join(extension, "node_modules") && src !== join(extension, "dist") });
    symlinkSync(join(extension, "node_modules"), modules, "dir");
    const env: Record<string, string | undefined> = { ...process.env };
    for (const name of NOT_PLAIN) delete env[name];
    try {
      execFileSync(process.execPath, ["build.mjs"], { cwd: copy, env: { ...env, TARGET: target, ...extra }, stdio: "pipe" });
    } catch (e) {
      assert.fail(`the ${target} release build failed: ${String((e as { stderr?: unknown }).stderr ?? e)}`);
    }
    const dist = join(copy, "dist");
    const shipped = new Set(PASSKEY_FILES.filter((f) => existsSync(join(dist, f))));
    return { ships: (f) => shipped.has(f), worker: readFileSync(join(dist, "background.js"), "utf8") };
  } finally {
    try {
      unlinkSync(modules); // the link only, never the folder it names
    } catch {
      /* never made */
    }
    rmSync(copy, { recursive: true, force: true });
  }
}

for (const [name, target, extra] of [
  ["Chrome", "chrome", {}],
  ["Firefox", "firefox", {}],
  ["Chrome Web Store", "chrome", { CHROMESTORE: "1" }],
] as const) {
  test(`the ${name} release build registers the passkey scripts and ships them with the prompt window`, () => {
    const built = releaseBuild(target, extra);
    for (const f of PASSKEY_FILES) assert.ok(built.ships(f), `the ${name} release build lacks ${f}`);
    for (const m of REGISTRATION) assert.ok(built.worker.includes(m), `the ${name} release worker lacks ${m}`);
  });
}

test("control: the Safari release build ships no passkey file and registers no passkey script", () => {
  const built = releaseBuild("safari");
  for (const f of PASSKEY_FILES) assert.ok(!built.ships(f), `the Safari release build ships ${f}`);
  for (const m of ["passkey-page.js", "passkey-relay.js"]) assert.ok(!built.worker.includes(m), `the Safari release worker names ${m}`);
});
