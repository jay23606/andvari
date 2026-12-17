// node --test. The Safari UI-test build records how the browser described the first sender from an extension page and
// the first from a web page (safari-boot.js), and the popup's Details shows those lines. Store builds leave the call out.
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import vm from "node:vm";
import * as esbuild from "esbuild";
import ts from "typescript";

const file = (f: string) => readFileSync(new URL(`../${f}`, import.meta.url), "utf8");

const BASE = "safari-web-extension://0A1B2C3D-4E5F-4A6B-8C7D-9E0F1A2B3C4D/";
const RUNTIME_ID = "com.example.andvari.Extension (ABCDE12345)";
const BODY = "a message body never recorded";

/** A background-page global with a storage.local that keeps what it is given, as safariboot.test.ts builds it. */
function page() {
  const kept: Record<string, unknown> = {};
  const self: Record<string, unknown> = {
    addEventListener: () => {},
    setTimeout,
    chrome: {
      storage: {
        local: {
          set: (items: Record<string, unknown>) => { Object.assign(kept, JSON.parse(JSON.stringify(items))); return Promise.resolve(); },
          get: (keys: string[], cb: (got: Record<string, unknown>) => void) => cb(Object.fromEntries(keys.filter((k) => k in kept).map((k) => [k, kept[k]]))),
        },
      },
    },
  };
  self.self = self;
  return { kept, self };
}

type Hook = (sender: unknown, base: string, id: string) => void;

function booted() {
  const p = page();
  vm.runInNewContext(file("safari-boot.js"), p.self);
  return { ...p, hook: p.self.__andvariBootSender as Hook };
}

test("the first sender of each kind is kept, a later one does not replace it, and the JSON keeps every shape", () => {
  const { kept, hook } = booted();
  const popup = { url: `${BASE}popup.html`, origin: "safari-web-extension://0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d/", id: "" };
  hook(popup, BASE, RUNTIME_ID);
  hook({ url: `${BASE}other.html`, origin: "later", id: "later" }, BASE, RUNTIME_ID);
  hook({ url: "https://Site.example/Path/Page?q=secret#frag", origin: "null", id: RUNTIME_ID, tab: { title: BODY }, frameId: 0 }, BASE, RUNTIME_ID);
  hook({ url: "http://second.example/", origin: "https://second.example", id: RUNTIME_ID }, BASE, RUNTIME_ID);
  hook({ id: RUNTIME_ID }, BASE, RUNTIME_ID);
  hook(undefined, BASE, RUNTIME_ID);

  const ext = kept["diag.sender.extension"] as string;
  const web = kept["diag.sender.web"] as string;
  const other = kept["diag.sender.other"] as string;
  assert.match(ext, /^\d{4}-\d\d-\d\dT[\d:.]+Z /);
  assert.ok(
    ext.endsWith(
      ` getURL("") "${BASE}"; runtime.id "${RUNTIME_ID}"; sender.origin "safari-web-extension://0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d/" (string); sender.url "${BASE}popup.html"; sender.id ""`,
    ),
    ext,
  );
  assert.ok(!ext.includes("later") && !ext.includes("other.html"), "a second extension sender does not replace the first");

  assert.ok(web.endsWith(` sender.origin "null" (string); sender.url "https://Site.example/Path/Page"; sender.id "${RUNTIME_ID}"`), web);
  assert.ok(!web.includes("secret") && !web.includes("frag") && !web.includes("?") && !web.includes("#"), "a web URL loses its query and fragment");
  assert.ok(!web.includes("second.example"), "a second web sender does not replace the first");

  assert.ok(other.endsWith(` sender.origin undefined (undefined); sender.url undefined; sender.id "${RUNTIME_ID}"`), other);

  for (const v of Object.values(kept)) assert.ok(!JSON.stringify(v).includes(BODY), "nothing beyond the five sender fields is recorded");
  assert.equal(hook.length, 3, "the hook is never given the message");
});

test("the hook never throws, whatever the sender", () => {
  const { hook } = booted();
  const hostile = { get url(): string { throw new Error("no"); } };
  assert.doesNotThrow(() => hook(hostile, BASE, RUNTIME_ID));
  const bare: Record<string, unknown> = { addEventListener: () => {} };
  bare.self = bare;
  vm.runInNewContext(file("safari-boot.js"), bare);
  assert.doesNotThrow(() => (bare.__andvariBootSender as Hook)({ url: `${BASE}popup.html` }, BASE, RUNTIME_ID));
});

test("the worker calls the hook first in its message listener, with the sender only, in the UI-test build only", () => {
  const bg = readFileSync(new URL("./background.ts", import.meta.url), "utf8");
  const head = 'atLoad("runtime.onMessage", () => chrome.runtime.onMessage.addListener((msg: Req, sender, sendResponse) => {\n';
  const at = bg.indexOf(head);
  assert.ok(at >= 0);
  const body = bg.slice(at + head.length);
  const code = body.split("\n").filter((l) => !/^\s*\/\//.test(l));
  assert.equal(code[0], '  if (typeof __ANDVARI_UITEST_PROVIDER__ === "string" && __ANDVARI_UITEST_PROVIDER__ !== "") {');
  assert.equal(code[1], "    try {");
  assert.match(code[2]!, /\.__andvariBootSender\?\.\(sender, chrome\.runtime\.getURL\(""\), chrome\.runtime\.id\);$/);
  const call = body.indexOf("__andvariBootSender");
  assert.ok(call < body.indexOf('=== "serverDiag"') && call < body.indexOf("dispatch"), "before any verdict");
});

/** The Safari worker as build.mjs bundles it, with the UI-test provider or without it. */
async function safariWorker(uitestProvider: string): Promise<string> {
  const out = await esbuild.build({
    entryPoints: [new URL("./background.ts", import.meta.url).pathname],
    bundle: true,
    format: "iife",
    target: "es2022",
    minify: true,
    write: false,
    logLevel: "silent",
    define: {
      __ANDVARI_TARGET__: JSON.stringify("safari"),
      __ANDVARI_UITEST_PROVIDER__: JSON.stringify(uitestProvider),
      __ANDVARI_PROVIDER_TEST_HOSTS__: JSON.stringify(uitestProvider !== ""),
      __ANDVARI_CARDFILL__: "true",
      __ANDVARI_TEST_SERVER__: "null",
      __ANDVARI_CHROME_STORE__: "false",
      __ANDVARI_PASSKEYS_ENABLED__: "false",
      __ANDVARI_HARNESS_HOOKS__: "false",
    },
  });
  return out.outputFiles[0]!.text;
}

test("the call is bundled in the UI-test worker and left out of the store worker", async () => {
  const count = (s: string) => s.split("__andvariBootSender").length - 1;
  assert.ok(count(await safariWorker("https://pay.andvari-uitest.test:8443")) >= 1);
  assert.equal(count(await safariWorker("")), 0);
});

/** popup.ts's two Details functions, run as they are written, with the popup's other calls stood in for. */
function popupDetails(stored: Record<string, unknown>, workerAnswers: boolean) {
  const sf = ts.createSourceFile("popup.ts", readFileSync(new URL("./popup.ts", import.meta.url), "utf8"), ts.ScriptTarget.Latest, true);
  const wanted = new Set(["fillServerDetails", "backgroundBootLines"]);
  const source = sf.statements
    .filter((s): s is ts.FunctionDeclaration => ts.isFunctionDeclaration(s) && !!s.name && wanted.has(s.name.text))
    .map((s) => s.getText(sf))
    .join("\n");
  assert.ok(source.includes("async function fillServerDetails") && source.includes("async function backgroundBootLines"));
  const js = ts.transpileModule(source, { compilerOptions: { target: ts.ScriptTarget.ES2022 } }).outputText;

  const { kept, self } = page();
  vm.runInNewContext(file("safari-boot.js"), self);
  Object.assign(kept, stored);
  self.document = {
    createElement: () => ({}) as Record<string, unknown>,
    head: { append: (tag: { onload: () => void }) => { vm.runInNewContext(file("safari-diag.js"), self); setTimeout(() => tag.onload(), 0); } },
  };
  // The reader's own 3 s time limit is not waited out here; the script tag still loads on the next turn.
  self.setTimeout = (fn: () => void, ms: number) => (ms > 0 ? 0 : setTimeout(fn, 0));
  self.ask = async () => (workerAnswers ? { stage: "ready", store: true, url: "https://vault.example", native: "ok" } : null);
  self.askAppServerDetailed = async () => ({ call: "ok", answer: { kind: "none" } });
  self.nativeSender = () => ({});
  self.IOS_APP_BUNDLE_ID = "app";
  vm.runInNewContext(js, self);
  return async (): Promise<string[]> => {
    const body = { textContent: "" };
    await (self.fillServerDetails as (b: unknown, silent: boolean) => Promise<void>)(body, false);
    return body.textContent.split("\n");
  };
}

const RECORDED = {
  "diag.sender.extension": `T getURL("") "${BASE}"; sender.origin "x" (string)`,
  "diag.sender.web": 'T sender.url "https://site.example/"',
};

test("the Details show a Sender line only for a key that was recorded, whether or not the worker answers", async () => {
  for (const answers of [false, true]) {
    const none = await popupDetails({}, answers)();
    assert.deepEqual(none.filter((l) => l.includes("Sender (")), [], "no key, no Sender line");
  }

  const unanswered = await popupDetails(RECORDED, false)();
  assert.deepEqual(unanswered.filter((l) => l.startsWith("Sender (")), [`Sender (extension): ${RECORDED["diag.sender.extension"]}`, `Sender (web): ${RECORDED["diag.sender.web"]}`]);
  assert.ok(unanswered.some((l) => l.startsWith("Background loaded at: ")));

  const answered = await popupDetails(RECORDED, true)();
  assert.deepEqual(answered.filter((l) => l.startsWith("Sender (")), [`Sender (extension): ${RECORDED["diag.sender.extension"]}`, `Sender (web): ${RECORDED["diag.sender.web"]}`]);
  assert.ok(!answered.some((l) => l.startsWith("Background ")), "the answered Details add the Sender lines and nothing else of the record");
  assert.ok(answered.some((l) => l.startsWith("Worker start: ready")));
});
