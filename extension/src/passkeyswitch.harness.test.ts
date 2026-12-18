// node --test. Passkeys are switched at build time (build.mjs, the __ANDVARI_PASSKEYS_ENABLED__ define): on in the
// Chrome and Firefox builds, off in the Safari build. Off, the worker registers no page script and no relay, so
// navigator.credentials is never touched. On, as the tests below set it, both are registered on the autofill road,
// bounded by the same granted hosts and the same excluded vault origins, the page script in the page's own world at
// document_start. The real background.ts, through testing/bgharness.ts, and as esbuild bundles it.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import * as esbuild from "esbuild";
import { PASSKEYS_ENABLED } from "./passkeyflag.ts";
import { settle, World } from "./testing/bgharness.ts";

type Registered = { id: string; js?: string[]; world?: string; runAt?: string; allFrames?: boolean; matches?: string[]; excludeMatches?: string[] };

/** A world whose browser records every content script the worker registers. */
class Recorded extends World {
  registered: Registered[] = [];
  install(life: unknown): void {
    super.install(life);
    const g = globalThis as unknown as { chrome: { scripting: unknown } };
    g.chrome.scripting = {
      registerContentScripts: async (list: Registered[]) => void this.registered.push(...structuredClone(list)),
      updateContentScripts: async () => {},
      unregisterContentScripts: async () => {},
      getRegisteredContentScripts: async () => [],
    };
  }
}

const setSwitch = (on: boolean | undefined) => ((globalThis as { __ANDVARI_PASSKEYS_ENABLED__?: boolean }).__ANDVARI_PASSKEYS_ENABLED__ = on);

/** The Chrome worker as build.mjs bundles it, with the passkey switch [on] or off. */
async function chromeWorker(on: boolean): Promise<string> {
  const out = await esbuild.build({
    entryPoints: [new URL("./background.ts", import.meta.url).pathname],
    bundle: true,
    format: "esm",
    target: "es2022",
    minify: true,
    write: false,
    logLevel: "silent",
    define: {
      __ANDVARI_TARGET__: JSON.stringify("chrome"),
      __ANDVARI_UITEST_PROVIDER__: JSON.stringify(""),
      __ANDVARI_PROVIDER_TEST_HOSTS__: "false",
      __ANDVARI_CARDFILL__: "true",
      __ANDVARI_TEST_SERVER__: "null",
      __ANDVARI_CHROME_STORE__: "false",
      __ANDVARI_PASSKEYS_ENABLED__: JSON.stringify(on),
    },
  });
  return out.outputFiles[0]!.text;
}

test("switched off: the worker registers the autofill script only, and no script in the page's world", async () => {
  setSwitch(undefined);
  assert.equal(PASSKEYS_ENABLED, false, "unbundled, the switch reads off");
  const world = new Recorded();
  await world.start();
  await settle();
  assert.deepEqual(world.registered.map((r) => r.id), ["autofill"]);
  assert.ok(world.registered.every((r) => r.world === undefined || r.world === "ISOLATED"));
});

test("switched on in a test build: relay and page script registered with autofill's hosts, the page script in MAIN at document_start", async () => {
  setSwitch(true);
  try {
    const world = new Recorded();
    await world.start();
    await settle();
    const byId = new Map(world.registered.map((r) => [r.id, r]));
    assert.deepEqual([...byId.keys()].sort(), ["autofill", "passkey-page", "passkey-relay"]);
    const auto = byId.get("autofill")!;
    const page = byId.get("passkey-page")!;
    const relay = byId.get("passkey-relay")!;
    assert.deepEqual(page.js, ["passkey-page.js"]);
    assert.equal(page.world, "MAIN");
    assert.deepEqual(relay.js, ["passkey-relay.js"]);
    assert.ok(relay.world === undefined || relay.world === "ISOLATED");
    for (const r of [page, relay]) {
      assert.equal(r.runAt, "document_start");
      assert.equal(r.allFrames, true);
      assert.deepEqual(r.matches, auto.matches, "only where autofill may go: the granted hosts");
      assert.deepEqual(r.excludeMatches, auto.excludeMatches, "never into the vault's own pages");
    }
    // The relay is registered before the page script: the page script finds it listening.
    const ids = world.registered.map((r) => r.id);
    assert.ok(ids.indexOf("passkey-relay") < ids.indexOf("passkey-page"));
    // The worker answers a request with no options "not mine".
    const w = await world.start();
    assert.deepEqual(await w.page({ type: "passkeyRequest", kind: "get" }, 7, "https://site.example"), { outcome: "notMine" });
  } finally {
    setSwitch(undefined);
  }
});

test("a worker built with the switch off bundles no passkey registration, only the unregister of the two ids a switched-on build left; one built with it on does", async () => {
  const off = await chromeWorker(false);
  for (const marker of ["passkey-page.js", "passkey-relay.js", '"MAIN"', "andvari-passkey-request.", "andvari-passkey-prompt"]) assert.ok(!off.includes(marker), `the switched-off worker holds ${marker}`);
  for (const id of ["passkey-page", "passkey-relay"]) assert.equal(off.split(`"${id}"`).length - 1, 1, `the switched-off worker names ${id} once, in its unregister`);
  const on = await chromeWorker(true);
  for (const marker of ["passkey-page.js", "passkey-relay.js", '"MAIN"']) assert.ok(on.includes(marker), `the switched-on worker lacks ${marker}`);
});

test("the two passkey scripts bundle as plain content scripts: no export, no import left", async () => {
  for (const entry of ["passkey-page.ts", "passkey-relay.ts"]) {
    const out = await esbuild.build({ entryPoints: [new URL(`./${entry}`, import.meta.url).pathname], bundle: true, format: "esm", target: "es2022", minify: true, write: false, logLevel: "silent" });
    const text = out.outputFiles[0]!.text;
    assert.doesNotMatch(text, /(^|[;}\s])(export|import)\s*[{*]/, `${entry} bundles with a module statement`);
    assert.ok(text.includes("andvari-passkey-port"), `${entry} holds the handover`);
  }
});

test("build.mjs: the switch is on, the Safari build never has it, and a build without it ships no passkey file", () => {
  const build = readFileSync(new URL("../build.mjs", import.meta.url), "utf8");
  assert.match(build, /const PASSKEYS_ENABLED = true;/);
  assert.match(build, /const passkeys = PASSKEYS_ENABLED && target !== "safari";/);
  assert.match(build, /__ANDVARI_PASSKEYS_ENABLED__: JSON\.stringify\(passkeys\),/);
  assert.match(build, /if \(!passkeys && passkeyFiles\.length > 0\) throw new Error/);
});
