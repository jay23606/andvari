// Test support for the passkey relay tests (pkx-*.test.ts): not a test file, not bundled, not type-checked (tsconfig
// excludes src/testing). It drives a page's navigator.credentials call the whole way a browser carries it: the page's
// own world with the REAL page script (passkey-page.ts, bundled as build.mjs bundles it), the REAL relay content script
// (passkey-relay.ts, bundled the same way) in the frame's content-script world, and the REAL worker (background.ts)
// through testing/bgharness.ts. Messages between the relay and the worker are copied through JSON, as Chrome's runtime
// messaging copies them, and carry the sender the browser sets (tab, frame, origin, url), never anything the page says.
//
// What the rig stands in for:
// - the page: an EventTarget window, a CredentialsContainer whose own create and get record their calls and answer
//   fixed values (the browser's own passkey dialogs), and the WebAuthn classes a page has;
// - andvari's prompt window: a desk the tests answer (seam usePrompt);
// - the server's push route: normal, unreachable, held, or refusing a passkey's put with the row a test sets; every put
//   is recorded, and an applied put is held by the server from then on;
// - the browser's storage: reads of storage.session can be held (a cold worker whose load has not come back); writes
//   to lasting storage (storage.local, IndexedDB) can be held.
import { register } from "node:module";
import { after } from "node:test";
import * as esbuild from "esbuild";
import { sha256 } from "@noble/hashes/sha2.js";
import { Chain, connect, reached, settle, World } from "./bgharness.ts";
import { adItem, fromB64, open } from "../crypto.ts";
import { b64Encode, b64Strict } from "../statement.ts";
import { generateP256 } from "../passkey.ts";
import * as seam from "./pkxseam.ts";

// ---- the loader hook (the harness's own, registered once here too: this rig starts its worker lives itself) ----
const HOOK = `export async function resolve(spec, ctx, next) {
  if ((spec.startsWith("./") || spec.startsWith("../")) && !/\\.[^/.]+$/.test(spec) && ctx.parentURL && ctx.parentURL.includes("/extension/src/")) {
    try { return await next(spec + ".ts", ctx); } catch {}
  }
  return next(spec, ctx);
}`;
let hooked = false;
function hookOnce() {
  if (hooked) return;
  hooked = true;
  register("data:text/javascript," + encodeURIComponent(HOOK));
}

// ---- small helpers ----
export const b64u = (bytes) => b64Encode(bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes));
export const fromB64u = (text) => b64Strict(text);
export const rand = (n) => crypto.getRandomValues(new Uint8Array(n));
const utf8 = (s) => new TextEncoder().encode(s);
const jsonCopy = (v) => (v === undefined ? undefined : JSON.parse(JSON.stringify(v)));
export const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
/** A real-time wait, then the harness's settle: for "nothing happens" checks (timers the worker or page script set). */
export async function quiet(ms = 50) {
  await sleep(ms);
  await settle();
}
function slot() {
  const ls = [];
  return { listeners: ls, addListener: (f) => ls.push(f), removeListener: (f) => void ls.splice(ls.indexOf(f) >>> 0, 1), hasListener: (f) => ls.includes(f) };
}

// Every page channel the rig saw, closed after the file's last test (an open MessagePort keeps node from ending).
const openChannels = new Set();
after(() => {
  for (const ch of openChannels) {
    ch.port1.close();
    ch.port2.close();
  }
  openChannels.clear();
});

/** The fixed answers of the page's browser-owned create and get: the browser's own passkey dialogs. */
export const BROWSER_CREATE = "browser-create";
export const BROWSER_GET = "browser-get";

// ---- the content scripts, bundled as build.mjs bundles them (switch on, Chrome target) ----
const bundles = new Map();
async function bundled(entry) {
  if (!bundles.has(entry)) {
    const out = await esbuild.build({
      entryPoints: [new URL(`../${entry}`, import.meta.url).pathname],
      bundle: true,
      format: "esm",
      target: "es2022",
      minify: false,
      write: false,
      logLevel: "silent",
      define: {
        __ANDVARI_TARGET__: JSON.stringify("chrome"),
        __ANDVARI_UITEST_PROVIDER__: JSON.stringify(""),
        __ANDVARI_PROVIDER_TEST_HOSTS__: "false",
        __ANDVARI_CARDFILL__: "true",
        __ANDVARI_TEST_SERVER__: "null",
        __ANDVARI_CHROME_STORE__: "false",
        __ANDVARI_PASSKEYS_ENABLED__: "true",
      },
    });
    bundles.set(entry, out.outputFiles[0].text);
  }
  return bundles.get(entry);
}
/** Runs a bundled content script with the free names in `names` bound to `values` (its world's globals). */
function runScript(code, names, values) {
  const run = new Function(...names, `"use strict";\n${code}`);
  run(...values);
}

// ---- the worker side ----
let lives = 0;

/** The harness's world, with the worker lives started here (so the rig knows each life's module) and the browser
 *  parts these tests need: runtime ports, the frames' content scripts as message targets, held storage, a record of
 *  content-script registrations and of the windows the worker opens. */
export class PkxWorld extends World {
  constructor() {
    super();
    this.sessionHold = null; // a promise every storage.session read waits on, or null
    this.lastingHold = null; // a promise every storage.local write and IndexedDB write waits on, or null
    this.scripts = { registered: [], unregistered: [], left: [] };
    this.windowsOpened = [];
    this.frameTargets = null; // (tabId, msg, opts) => the answer of the frames' content scripts
    this.idbHold = (db, op) => (this.lastingHold && (op === "put" || op === "delete") ? this.lastingHold : null);
    this.tabAnswer = (tabId, msg, opts) => this.frameTargets?.(tabId, msg, opts);
  }
  install(life) {
    super.install(life);
    const c = globalThis.chrome;
    c.runtime.onConnect = slot();
    c.runtime.onConnectExternal = slot();
    const session = c.storage.session;
    const sessionGet = session.get;
    session.get = async (keys) => {
      if (this.sessionHold) await this.sessionHold;
      return sessionGet(keys);
    };
    const local = c.storage.local;
    for (const n of ["set", "remove"]) {
      const real = local[n];
      local[n] = async (arg) => {
        if (this.lastingHold) await this.lastingHold;
        return real(arg);
      };
    }
    const scripts = this.scripts;
    c.scripting = {
      registerContentScripts: async (list) => void scripts.registered.push(...structuredClone(list)),
      updateContentScripts: async () => {},
      unregisterContentScripts: async (filter) => {
        const ids = filter?.ids ?? scripts.left.map((s) => s.id);
        scripts.unregistered.push(...ids);
        scripts.left = scripts.left.filter((s) => !ids.includes(s.id));
      },
      getRegisteredContentScripts: async (filter) => structuredClone(scripts.left.filter((s) => !filter?.ids || filter.ids.includes(s.id))),
    };
    const opened = this.windowsOpened;
    c.windows = { onRemoved: slot(), onFocusChanged: slot(), create: async (info) => (opened.push(structuredClone(info ?? {})), { id: 700 + opened.length, tabs: [{ id: 800 + opened.length }] }), remove: async () => {}, update: async () => ({}), get: async (id) => ({ id }) };
  }
  /** A new worker life: a fresh evaluation of background.ts against this world's storage. `ping` false starts it with
   *  no message at all (World.start asks serverInfo first, which waits on the load). */
  async start({ ping = true } = {}) {
    hookOnce();
    const life = { onMessage: slot(), onAlarm: slot() };
    this.install(life);
    this.spec = `../background.ts?pkxlife=${++lives}`;
    await import(this.spec);
    const send = (msg, sender) =>
      new Promise((resolve) => {
        let answered = false;
        for (const l of life.onMessage.listeners) {
          const keep = l(msg, sender, (r) => {
            answered = true;
            resolve(r);
          });
          if (!keep && !answered) resolve(undefined);
        }
      });
    const popupSender = { url: "chrome-extension://harness/popup.html", id: "harness" };
    const w = {
      life,
      send,
      popup: (msg) => send(msg, popupSender),
      alarm: async (name) => {
        for (const l of life.onAlarm.listeners) await l({ name });
        await settle();
      },
    };
    if (ping) await w.popup({ type: "serverInfo" });
    return w;
  }
}

// ---- andvari's prompt, as the tests answer it ----
export class PromptDesk {
  constructor() {
    this.calls = []; // { call, answered, answer(a) }
    this.maxOpen = 0;
    this.auto = null; // (call) => an answer given at once, or null to hold the call for the test
    this.handler = (call) =>
      new Promise((resolve) => {
        const candidates = Array.isArray(call?.candidates) ? call.candidates.map((c) => ({ ref: c?.ref, accountName: c?.accountName })) : call?.candidates;
        const copy = { site: call?.site, rpId: call?.rpId, kind: call?.kind, accountName: call?.accountName, candidates, excluded: call?.excluded, verify: call?.verify, locked: call?.locked };
        const entry = { call: copy, raw: call, answered: false };
        entry.answer = (a) => {
          if (entry.answered) throw new Error("this prompt was answered already");
          entry.answered = true;
          resolve(a);
        };
        this.calls.push(entry);
        this.maxOpen = Math.max(this.maxOpen, this.open().length);
        const now = this.auto?.(entry.call);
        if (now) entry.answer(now);
      });
  }
  open() {
    return this.calls.filter((c) => !c.answered);
  }
  /** Waits for prompt call number `n` (from 1); fails with `what` if it does not come. */
  async nth(n, what) {
    await reached(() => this.calls.length >= n, what ?? `prompt call ${n}`);
    return this.calls[n - 1];
  }
}

// ---- the page ----
const STANDIN_CLASSES = () => {
  class Credential {}
  class PublicKeyCredential extends Credential {
    static isConditionalMediationAvailable() {
      return Promise.resolve(false);
    }
  }
  class AuthenticatorResponse {}
  class AuthenticatorAttestationResponse extends AuthenticatorResponse {}
  class AuthenticatorAssertionResponse extends AuthenticatorResponse {}
  return { Credential, PublicKeyCredential, AuthenticatorResponse, AuthenticatorAttestationResponse, AuthenticatorAssertionResponse };
};

/** The page-visible form of a message on the page script's port: words (a code such as notMine or NotAllowedError),
 *  small whole numbers and booleans as they are; any other text and number by kind, so that two runs with fresh random
 *  values (a challenge, a token) compare equal. */
export function skeleton(v) {
  if (v === null || v === undefined) return v ?? null;
  if (typeof v === "string") return /^\p{L}\p{Ll}+(?:\p{Lu}\p{Ll}+)*$/u.test(v) && v.length <= 40 ? v : "<text>";
  if (typeof v === "number") return Number.isInteger(v) && v >= 0 && v <= 10000 ? v : "<number>";
  if (typeof v === "boolean") return v;
  if (Array.isArray(v)) return v.map(skeleton);
  if (ArrayBuffer.isView(v) || v instanceof ArrayBuffer) return "<bytes>";
  if (typeof v === "object") return Object.fromEntries(Object.keys(v).sort().map((k) => [k, skeleton(v[k])]));
  return `<${typeof v}>`;
}

export class PageFrame {
  /**
   * One frame: `url` its address, `origin` the origin the browser sets on its messages (default: the address's origin),
   * `secure` its window's isSecureContext (default: an https address), `topUrl` the address of its tab's top frame.
   * `scripts` false: no content script runs (as with the switch off, or a frame the scripts do not reach).
   * `senderOrigin` false: the browser sets no origin on its messages; `senderDocumentId` false: no documentId (as
   * Firefox before version 153). The page's own window keeps its origin either way.
   */
  constructor(rig, { url, origin, secure, tabId, frameId = 0, topUrl, scripts = true, senderOrigin = true, senderDocumentId = true }) {
    this.rig = rig;
    this.url = url;
    this.origin = origin ?? new URL(url).origin;
    this.tabId = tabId;
    this.frameId = frameId;
    this.topUrl = topUrl ?? url;
    this.documentId = `doc-${tabId}-${frameId}-${rig.frames.length}`;
    this.senderOrigin = senderOrigin;
    this.senderDocumentId = senderDocumentId;
    this.log = []; // what the page can see, in order
    this.asks = []; // every message the page script posted on its port
    this.relayed = []; // every message the relay sent the worker
    this.browserCalls = []; // every call of the browser's own create and get
    this.channels = [];
    this.ports = []; // runtime ports this frame's content script opened
    this.calls = [];
    const frame = this;
    const loc = new URL(url);
    const win = new EventTarget();
    const classes = STANDIN_CLASSES();
    class CredentialsContainer {}
    const own = {
      create(...args) {
        frame.browserCalls.push({ name: "create", self: this, args });
        frame.log.push({ ev: "browser", name: "create" });
        return Promise.resolve(BROWSER_CREATE);
      },
      get(...args) {
        frame.browserCalls.push({ name: "get", self: this, args });
        frame.log.push({ ev: "browser", name: "get" });
        return Promise.resolve(BROWSER_GET);
      },
    };
    for (const n of ["create", "get"]) Object.defineProperty(CredentialsContainer.prototype, n, { value: own[n], writable: true, enumerable: true, configurable: true });
    this.own = own;
    this.proto = CredentialsContainer.prototype;
    class RecordingChannel extends MessageChannel {
      constructor() {
        super();
        frame.onChannel(this);
      }
    }
    const credentials = new CredentialsContainer();
    this.credentials = credentials;
    Object.assign(win, {
      ...classes,
      CredentialsContainer,
      MessageChannel: RecordingChannel,
      MessageEvent,
      setTimeout,
      clearTimeout,
      isSecureContext: secure ?? loc.protocol === "https:",
      location: { href: url, origin: this.origin, protocol: loc.protocol, host: loc.host, hostname: loc.hostname },
      origin: this.origin,
      navigator: { credentials, userAgent: "Mozilla/5.0" },
      document: { readyState: "loading", documentElement: {} },
    });
    win.window = win;
    win.self = win;
    win.top = win;
    this.win = win;
    this.chrome = this.contentChrome();
    this.scripts = scripts;
  }
  /** Installs the relay, then the page script: the order the worker registers them in, both at document_start. */
  async load() {
    if (!this.scripts) return this;
    const w = this.win;
    runScript(await bundled("passkey-relay.ts"), ["window", "self", "globalThis", "chrome", "browser", "isSecureContext", "location", "document", "origin"], [w, w, w, this.chrome, this.chrome, w.isSecureContext, w.location, w.document, w.origin]);
    runScript(
      await bundled("passkey-page.ts"),
      ["window", "self", "globalThis", "navigator", "CredentialsContainer", "PublicKeyCredential", "AuthenticatorResponse", "AuthenticatorAttestationResponse", "AuthenticatorAssertionResponse", "Credential", "MessageChannel", "MessageEvent", "isSecureContext", "location", "document", "origin", "setTimeout", "clearTimeout"],
      [w, w, w, w.navigator, w.CredentialsContainer, w.PublicKeyCredential, w.AuthenticatorResponse, w.AuthenticatorAttestationResponse, w.AuthenticatorAssertionResponse, w.Credential, w.MessageChannel, w.MessageEvent, w.isSecureContext, w.location, w.document, w.origin, w.setTimeout, w.clearTimeout],
    );
    return this;
  }
  onChannel(ch) {
    this.channels.push(ch);
    openChannels.add(ch);
    const p = ch.port1;
    const post = p.postMessage;
    const asks = this.asks;
    p.postMessage = function (m, t) {
      asks.push(structuredClone(m));
      return post.call(p, m, t);
    };
    p.addEventListener("message", (e) => {
      this.log.push({ ev: "port", data: skeleton(e.data) });
      (this.portMessages ??= []).push(e.data);
    });
  }
  /** The page script's port, as a page that took it holds it (the first channel's near port). */
  get port() {
    return this.channels[0]?.port1 ?? null;
  }
  /** A page that holds the page script's port asks by itself: a copy of the ask the page script posted for the call
   *  made when `mark` asks had been posted, under a new number (or name), sent on `port` (this frame's by default). */
  forgeAsk(mark, k, port = this.port) {
    const ask = structuredClone(this.asks.slice(mark)[0]);
    if (ask === undefined) throw new Error("the page script posted no ask for that call");
    if (typeof ask?.id === "number") ask.id += k;
    else if (typeof ask?.id === "string") ask.id += `-${k}`;
    port.postMessage(ask);
  }
  /** The sender the browser sets on this frame's messages. */
  sender() {
    const s = { id: "harness", tab: { id: this.tabId, url: this.topUrl, active: true, windowId: 1 }, frameId: this.frameId, documentId: this.documentId, origin: this.origin, url: this.url };
    if (!this.senderOrigin) delete s.origin;
    if (!this.senderDocumentId) delete s.documentId;
    return s;
  }
  /** The chrome object of this frame's content-script world. */
  contentChrome() {
    const frame = this;
    const onMessage = slot();
    this.csOnMessage = onMessage;
    return {
      runtime: {
        id: "harness",
        getURL: (p) => "chrome-extension://harness/" + p,
        onMessage,
        sendMessage: (...a) => {
          const cb = typeof a[a.length - 1] === "function" ? a.pop() : null;
          const msg = jsonCopy(a[0]);
          frame.relayed.push(msg);
          const answer = frame.rig.w.send(jsonCopy(msg), frame.sender()).then(jsonCopy);
          if (cb) void answer.then(cb);
          else return answer;
        },
        connect: (info) => frame.rig.connectPort(frame, info?.name ?? ""),
      },
    };
  }
  /** Installs the relay alone (a frame where the page script finds nothing to wrap). */
  async loadRelay() {
    const w = this.win;
    runScript(await bundled("passkey-relay.ts"), ["window", "self", "globalThis", "chrome", "browser", "isSecureContext", "location", "document", "origin"], [w, w, w, this.chrome, this.chrome, w.isSecureContext, w.location, w.document, w.origin]);
    return this;
  }
  /** Starts the page's own create or get call; the outcome lands in the page log. `controller`: the AbortController
   *  whose signal the options carry (aborted when the page goes). */
  call(kind, options, controller) {
    const c = { kind, options, controller, settled: false, how: null, value: undefined, error: undefined };
    this.log.push({ ev: "call", kind });
    let ret;
    try {
      ret = kind === "create" ? this.credentials.create(options) : this.credentials.get(options);
    } catch (e) {
      ret = Promise.reject(e);
    }
    c.promise = Promise.resolve(ret).then(
      (v) => {
        Object.assign(c, { settled: true, how: "resolved", value: v });
        this.log.push({ ev: "settled", how: "resolved", value: v === BROWSER_CREATE || v === BROWSER_GET ? "browser" : v && typeof v === "object" && v.type === "public-key" ? "credential" : typeof v });
      },
      (e) => {
        Object.assign(c, { settled: true, how: "rejected", error: e });
        this.log.push({ ev: "settled", how: "rejected", name: e?.name ?? String(e) });
      },
    );
    this.calls.push(c);
    return c;
  }
  /** Every message that reached the page script's port so far, as it reached it. */
  messages() {
    return this.portMessages ?? [];
  }
  close() {
    for (const ch of this.channels) {
      ch.port1.close();
      ch.port2.close();
    }
    for (const p of this.ports) p.disconnect();
  }
}

/** Whether a call's outcome is a credential andvari made (not the browser's own answer, not a refusal). */
export const gotCredential = (c) => c.settled && c.how === "resolved" && c.value !== BROWSER_CREATE && c.value !== BROWSER_GET && c.value !== undefined;
/** Whether a call ended at the browser's own function (its answer is the page's). */
export const wentToBrowser = (c) => c.settled && c.how === "resolved" && (c.value === BROWSER_CREATE || c.value === BROWSER_GET);

// ---- the rig ----
export class PkxRig {
  /**
   * A world with one server, one signed-in account (unlocked unless `signIn` is false), the seeded `passkeys` as logins
   * of the personal vault ({ rpId, userName, userHandle?, name? }), and the desk in place of andvari's prompt.
   */
  static async make({ passkeys = [], signIn = true, origin = "https://vault.example.org" } = {}) {
    const rig = new PkxRig();
    const world = new PkxWorld();
    const chain = new Chain({ origin, name: "Example Vault" });
    const server = world.serve(origin, chain);
    const acct = server.addAccount({ email: "sam@example.com" });
    Object.assign(rig, { world, chain, server, acct, origin });
    rig.seeded = [];
    for (const p of passkeys) rig.seeded.push(await rig.seedPasskey(p));
    world.frameTargets = (tabId, msg, opts) => rig.toTab(tabId, msg, opts);
    rig.installPush();
    rig.w = await world.start();
    await connect(rig.w, origin);
    if (signIn) {
      const r = await rig.w.popup({ type: "unlock", email: acct.email, password: acct.password });
      if (!r?.ok) throw new Error(`unlock: ${JSON.stringify(r)}`);
    }
    await seam.usePrompt(rig, rig.desk.handler);
    await settle();
    return rig;
  }
  constructor() {
    this.desk = new PromptDesk();
    this.frames = [];
    this.pushMode = "normal"; // "normal" | "down" | "hold" | "refuse"
    this.refuseWhen = null; // "refuse": (the put's document) => whether its passkey is refused (default: every one)
    this.refuseRow = { status: "rejected", reason: "item_too_large" }; // "refuse": the server's row for a refused put
    this.pushLog = []; // { body, rows: [{ mutationId, itemId, vaultId, status }] }
    this.pushReleases = [];
    this.tabCount = 0;
  }
  /** The module of the worker life that runs now (for the seam). */
  bg() {
    return import(this.world.spec);
  }
  /** A login of the personal vault holding a passkey made here; its key, ids and point are returned. */
  async seedPasskey({ rpId, userName, userHandle = rand(16), name = rpId }) {
    const key = await generateP256();
    const credentialId = rand(16);
    const record = { credentialId: b64u(credentialId), rpId, rpName: "Example", userHandle: b64u(userHandle), userName, userDisplayName: "Sam Example", alg: -7, privateKey: b64u(key.pkcs8), createdAt: Date.now() };
    const doc = { type: "login", name, login: { username: userName, password: "", uris: [`https://${rpId}/`], passkey: record } };
    const itemId = this.acct.addItem(this.acct.personalVaultId, doc);
    return { itemId, record, credentialId, userHandle, x: key.x, y: key.y };
  }
  /** A new frame (a page) loaded with the content scripts; a new tab unless `tabId` names one. */
  async frame(opts) {
    const tabId = opts.tabId ?? ++this.tabCount + 10;
    const f = new PageFrame(this, { ...opts, tabId });
    this.frames.push(f);
    this.world.tabs.set(tabId, { id: tabId, url: f.topUrl, active: true, windowId: 1 });
    return f.load();
  }
  /** The worker's chrome.tabs.sendMessage reaching the content scripts of a tab's frames. */
  async toTab(tabId, msg, opts) {
    const targets = this.frames.filter((f) => f.tabId === tabId && (opts?.frameId === undefined || f.frameId === opts.frameId) && (opts?.documentId === undefined || f.documentId === opts.documentId));
    for (const f of targets) {
      for (const l of f.csOnMessage.listeners) {
        const answer = await new Promise((resolve) => {
          let done = false;
          const keep = l(jsonCopy(msg), { id: "harness" }, (r) => {
            done = true;
            resolve(r);
          });
          if (keep !== true && !done) resolve(undefined);
        });
        if (answer !== undefined) return jsonCopy(answer);
      }
    }
    return undefined;
  }
  /** chrome.runtime.connect from a frame's content script: a port pair, messages copied through JSON. */
  connectPort(frame, name) {
    const mk = (sender) => ({ name, sender, onMessage: slot(), onDisconnect: slot(), gone: false });
    const near = mk(undefined);
    const far = mk(frame.sender());
    const wire = (a, b) => {
      a.postMessage = (m) => {
        if (a.gone) throw new Error("Attempting to use a disconnected port object");
        const copy = jsonCopy(m);
        setTimeout(() => {
          if (!b.gone) for (const l of b.onMessage.listeners) l(jsonCopy(copy), b);
        }, 0);
      };
      a.disconnect = () => {
        if (a.gone) return;
        a.gone = true;
        b.gone = true;
        setTimeout(() => {
          for (const l of b.onDisconnect.listeners) l(b);
        }, 0);
      };
    };
    wire(near, far);
    wire(far, near);
    frame.ports.push(near);
    for (const l of globalThis.chrome.runtime.onConnect.listeners) l(far);
    return near;
  }
  /**
   * The document in `frame`, a frame that is not its tab's top one, is replaced by a new document at `url` in the same
   * tab and frame (a navigation the tab's own events do not show): the old document's ports close and its content
   * scripts' listeners go with it. Returns the new document, loaded with the content scripts; it has a new documentId,
   * and its sender sets the same fields as the old one's.
   */
  async navigateFrame(frame, url) {
    frame.close();
    frame.csOnMessage.listeners.length = 0;
    const next = new PageFrame(this, { url, tabId: frame.tabId, frameId: frame.frameId, topUrl: frame.topUrl, senderOrigin: frame.senderOrigin, senderDocumentId: frame.senderDocumentId });
    this.frames.push(next);
    return next.load();
  }
  /** The page in `frame` stops waiting: its request's signal aborts, its tab goes, its ports close. */
  async leave(frame) {
    for (const c of frame.calls) c.controller?.abort(new DOMException("The page went away", "AbortError"));
    frame.close();
    this.world.tabs.delete(frame.tabId);
    for (const l of globalThis.chrome.tabs.onRemoved.listeners) l(frame.tabId, { windowId: 1, isWindowClosing: false });
    await settle();
  }
  /** A new worker life over the same storage. `browserRestart`: storage.session is gone, as after a browser start.
   *  `holdSession`: every storage.session read waits until the returned release is called; the life is started with no
   *  message. */
  async restart({ browserRestart = false, holdSession = false } = {}) {
    if (browserRestart) this.world.session.clear();
    let release = () => {};
    if (holdSession) this.world.sessionHold = new Promise((r) => (release = r));
    this.w = await this.world.start({ ping: !holdSession });
    if (browserRestart) for (const l of globalThis.chrome.runtime.onStartup.listeners) l();
    await seam.usePrompt(this, this.desk.handler);
    if (!holdSession) await settle();
    return () => {
      this.world.sessionHold = null;
      release();
    };
  }
  /** Holds every write to lasting storage (storage.local, IndexedDB) until the returned release is called. */
  holdLastingWrites() {
    let release = () => {};
    this.world.lastingHold = new Promise((r) => (release = r));
    return () => {
      this.world.lastingHold = null;
      release();
    };
  }
  /** The push route: recorded, answered per `pushMode`, an applied put held by the server from then on. */
  installPush() {
    const server = this.server;
    const acct = this.acct;
    server.override = (method, path, body) => {
      if (method !== "POST" || path !== "/api/v1/sync/push") return null;
      const entry = { body: structuredClone(body), rows: [] };
      this.pushLog.push(entry);
      const answer = (statusOf) => {
        const results = body.mutations.map((m) => {
          const s = statusOf(m);
          entry.rows.push({ mutationId: m.mutationId, itemId: m.itemId, vaultId: m.vaultId, status: s.status });
          if (s.status !== "applied") return { mutationId: m.mutationId, ...s };
          acct.rev += 1;
          const before = acct.items.find((i) => i.itemId === m.itemId);
          acct.items = acct.items.filter((i) => i.itemId !== m.itemId);
          if (m.op === "delete") {
            if (before) acct.items.push({ ...before, rev: acct.rev, deleted: true });
          } else if (m.item) {
            acct.items.push({ itemId: m.itemId, vaultId: m.vaultId, rev: acct.rev, deleted: false, formatVersion: m.item.formatVersion, blob: m.item.blob });
          }
          return { mutationId: m.mutationId, status: "applied", newItemRev: acct.rev };
        });
        return new Response(JSON.stringify({ rev: acct.rev, results }), { status: 200, headers: { "content-type": "application/json" } });
      };
      if (this.pushMode === "down") throw new TypeError("fetch failed");
      if (this.pushMode === "refuse") return answer((m) => (this.carriesPasskey(m) && (this.refuseWhen?.(this.openPut(m)) ?? true) ? structuredClone(this.refuseRow) : { status: "applied" }));
      if (this.pushMode === "hold") return new Promise((resolve) => this.pushReleases.push(() => resolve(answer(() => ({ status: "applied" })))));
      return answer(() => ({ status: "applied" }));
    };
  }
  releasePushes() {
    const rs = this.pushReleases.splice(0);
    for (const r of rs) r();
    return rs.length;
  }
  /** The document a put carries, opened with the vault's key, or null. */
  openPut(m) {
    if (!m.item) return null;
    try {
      const plain = open(this.acct.vaultKeys.get(m.vaultId), fromB64(m.item.blob), adItem(m.vaultId, m.itemId, m.item.formatVersion));
      return JSON.parse(new TextDecoder().decode(plain));
    } catch {
      return null;
    }
  }
  carriesPasskey(m) {
    const p = this.openPut(m)?.login?.passkey;
    return p !== null && typeof p === "object" && typeof p.credentialId === "string";
  }
  /** Every passkey record a put sent to the server carried, with the row's status. */
  pushedPasskeys() {
    const out = [];
    for (const e of this.pushLog) {
      for (const m of e.body.mutations) {
        const doc = this.openPut(m);
        const p = doc?.login?.passkey;
        if (p === null || typeof p !== "object" || typeof p.credentialId !== "string") continue;
        const row = e.rows.find((r) => r.mutationId === m.mutationId);
        out.push({ ...p, itemId: m.itemId, vaultId: m.vaultId, status: row?.status ?? "unanswered", doc });
      }
    }
    return out;
  }
  /** The passkey records the server holds now: every item not deleted, opened, whose login holds one. */
  serverPasskeys() {
    const out = [];
    for (const i of this.acct.items) {
      if (i.deleted) continue;
      const doc = this.openPut({ itemId: i.itemId, vaultId: i.vaultId, item: { blob: i.blob, formatVersion: i.formatVersion } });
      const p = doc?.login?.passkey;
      if (p !== null && typeof p === "object" && typeof p.credentialId === "string") out.push({ ...p, itemId: i.itemId, vaultId: i.vaultId, doc });
    }
    return out;
  }
  /** Whether the server holds a passkey whose credential id (base64url) is `credentialId`. */
  serverHolds(credentialId) {
    return this.serverPasskeys().some((p) => p.credentialId === credentialId);
  }
  /** Passkeys sent to the server (in any put, answered or not) that the seeded ones do not account for. */
  newPasskeysSent() {
    const seeded = new Set(this.seeded.map((s) => s.record.credentialId));
    return this.pushedPasskeys().filter((p) => !seeded.has(p.credentialId));
  }
  /** Passkeys the server holds now that the seeded ones do not account for. */
  newPasskeysHeld() {
    const seeded = new Set(this.seeded.map((s) => s.record.credentialId));
    return this.serverPasskeys().filter((p) => !seeded.has(p.credentialId));
  }
  async itemCount() {
    const r = await this.w.popup({ type: "allItems" });
    return Array.isArray(r?.items) ? r.items.length : -1;
  }
  close() {
    for (const f of this.frames) f.close();
  }
}

// ---- options a page passes ----
// userVerification is "discouraged" unless a test names it: andvari's prompt asks for the master password whenever a
// site requires or prefers verification, so a test that allows without one has its site discourage verification.
export function createOptions({ rpId = "example.com", userName = "sam@example.com", userId = rand(16), challenge = rand(32), exclude = [], uv = "discouraged", signal } = {}) {
  const publicKey = {
    rp: { id: rpId, name: "Example" },
    user: { id: userId, name: userName, displayName: "Sam Example" },
    challenge,
    pubKeyCredParams: [{ type: "public-key", alg: -7 }],
    authenticatorSelection: { residentKey: "required", userVerification: uv },
    excludeCredentials: exclude.map((id) => ({ type: "public-key", id })),
    timeout: 60000,
    attestation: "none",
  };
  if (rpId === undefined) delete publicKey.rp.id;
  return signal ? { publicKey, signal } : { publicKey };
}
export function getOptions({ rpId = "example.com", challenge = rand(32), allow = [], uv = "discouraged", signal } = {}) {
  const publicKey = { rpId, challenge, allowCredentials: allow.map((id) => ({ type: "public-key", id })), userVerification: uv, timeout: 60000 };
  return signal ? { publicKey, signal } : { publicKey };
}

// ---- reading what the page got, as a site reads it, and checking it (with no code of the extension's) ----
const asBytes = (v, what) => {
  if (v instanceof ArrayBuffer) return new Uint8Array(v);
  if (ArrayBuffer.isView(v)) return new Uint8Array(v.buffer, v.byteOffset, v.byteLength);
  throw new Error(`${what} is not bytes: ${Object.prototype.toString.call(v)}`);
};
/** The members a site reads of a PublicKeyCredential. */
export function siteReads(cred) {
  const r = cred.response;
  const out = { id: cred.id, type: cred.type, rawId: asBytes(cred.rawId, "rawId"), clientDataJSON: asBytes(r.clientDataJSON, "response.clientDataJSON") };
  if (r.attestationObject !== undefined) out.attestationObject = asBytes(r.attestationObject, "response.attestationObject");
  if (r.authenticatorData !== undefined) out.authenticatorData = asBytes(r.authenticatorData, "response.authenticatorData");
  if (r.signature !== undefined) out.signature = asBytes(r.signature, "response.signature");
  if (r.userHandle !== undefined && r.userHandle !== null) out.userHandle = asBytes(r.userHandle, "response.userHandle");
  out.extensions = typeof cred.getClientExtensionResults === "function" ? cred.getClientExtensionResults() : undefined;
  return out;
}
/** A credential in JSON form (RegistrationResponseJSON / AuthenticationResponseJSON) as a site would read it. */
export function fromJsonForm(j) {
  const b = (s) => fromB64u(s).slice().buffer;
  const r = j.response;
  const response = { clientDataJSON: b(r.clientDataJSON) };
  for (const k of ["attestationObject", "authenticatorData", "signature", "userHandle"]) if (typeof r[k] === "string") response[k] = b(r[k]);
  return { id: j.id, type: j.type, rawId: b(j.rawId), response, getClientExtensionResults: () => j.clientExtensionResults ?? {} };
}

/** A small CBOR reader (definite lengths): numbers, byte strings, text, arrays and maps (as Map). */
export function cbor(bytes) {
  let pos = 0;
  const u = (n) => {
    let v = 0;
    for (let i = 0; i < n; i++) v = v * 256 + bytes[pos++];
    return v;
  };
  const read = () => {
    const ib = bytes[pos++];
    const major = ib >> 5;
    const ai = ib & 31;
    const len = ai < 24 ? ai : ai === 24 ? u(1) : ai === 25 ? u(2) : ai === 26 ? u(4) : ai === 27 ? u(8) : NaN;
    if (Number.isNaN(len)) throw new Error("cbor: indefinite or reserved length");
    if (major === 0) return len;
    if (major === 1) return -1 - len;
    if (major === 2) return bytes.slice(pos, (pos += len));
    if (major === 3) return new TextDecoder().decode(bytes.slice(pos, (pos += len)));
    if (major === 4) return Array.from({ length: len }, read);
    if (major === 5) {
      const m = new Map();
      for (let i = 0; i < len; i++) m.set(read(), read());
      return m;
    }
    throw new Error(`cbor: major type ${major}`);
  };
  const value = read();
  return { value, end: pos };
}

export const FLAG = { UP: 1, UV: 4, BE: 8, BS: 16, AT: 64 };
const same = (a, b) => a.length === b.length && a.every((x, i) => x === b[i]);

/** authenticatorData's parts; at creation also the credential id and the public key point. */
export function parseAuthData(ad) {
  if (ad.length < 37) throw new Error(`authenticatorData is ${ad.length} bytes`);
  const out = { rpIdHash: ad.slice(0, 32), flags: ad.at(32), counter: new DataView(ad.buffer, ad.byteOffset + 33, 4).getUint32(0), rest: ad.length - 37 };
  if (out.flags & FLAG.AT) {
    const idLen = (ad.at(53) << 8) | ad.at(54);
    out.aaguid = ad.slice(37, 53);
    out.credentialId = ad.slice(55, 55 + idLen);
    const key = cbor(ad.slice(55 + idLen));
    const k = key.value;
    out.coseKey = { kty: k.get(1), alg: k.get(3), crv: k.get(-1), x: k.get(-2), y: k.get(-3) };
    out.rest = ad.length - (55 + idLen + key.end);
  }
  return out;
}

function derToRaw(der) {
  let p = 0;
  if (der[p++] !== 0x30) throw new Error("signature: not a DER sequence");
  p++; // length (short form for P-256 signatures)
  const int = () => {
    if (der[p++] !== 0x02) throw new Error("signature: not a DER integer");
    const len = der[p++];
    let v = der.slice(p, (p += len));
    while (v.length > 32 && v[0] === 0) v = v.slice(1);
    const out = new Uint8Array(32);
    out.set(v, 32 - v.length);
    return out;
  };
  const r = int();
  const s = int();
  const raw = new Uint8Array(64);
  raw.set(r);
  raw.set(s, 32);
  return raw;
}
async function es256Verifies(x, y, message, der) {
  const pub = new Uint8Array(65);
  pub[0] = 4;
  pub.set(x, 1);
  pub.set(y, 33);
  const key = await crypto.subtle.importKey("raw", pub, { name: "ECDSA", namedCurve: "P-256" }, false, ["verify"]);
  return crypto.subtle.verify({ name: "ECDSA", hash: "SHA-256" }, key, derToRaw(der), message);
}

/** clientDataJSON as a site checks it; returns the parsed object. */
export function clientData(bytes) {
  return JSON.parse(new TextDecoder().decode(bytes));
}

/**
 * A creation answer as a relying party checks it: the attestation's shape, the rpId hash, the flags, the key; returns
 * { credentialId, flags, x, y, clientData }. Throws a message naming the first thing that is wrong.
 */
export function checkAttestation(cred, { rpId }) {
  const att = cbor(cred.attestationObject).value;
  if (!(att instanceof Map) || att.get("fmt") !== "none") throw new Error("attestation: fmt is not none");
  if (!(att.get("attStmt") instanceof Map) || att.get("attStmt").size !== 0) throw new Error("attestation: attStmt is not empty");
  const ad = parseAuthData(att.get("authData"));
  if (!same(ad.rpIdHash, sha256(utf8(rpId)))) throw new Error(`attestation: rpIdHash is not the hash of ${rpId}`);
  if (!(ad.flags & FLAG.UP) || !(ad.flags & FLAG.AT)) throw new Error(`attestation: flags ${ad.flags} lack UP or AT`);
  if (!ad.credentialId || !same(ad.credentialId, cred.rawId)) throw new Error("attestation: credential id is not rawId");
  const k = ad.coseKey;
  if (k.kty !== 2 || k.alg !== -7 || k.crv !== 1 || k.x?.length !== 32 || k.y?.length !== 32) throw new Error("attestation: the key is not an ES256 key");
  return { credentialId: b64u(ad.credentialId), flags: ad.flags, x: k.x, y: k.y, clientData: clientData(cred.clientDataJSON) };
}

/** A sign-in answer as a relying party checks it against the passkey's point; returns { flags, clientData }. */
export async function checkAssertion(cred, { rpId, x, y }) {
  const ad = parseAuthData(cred.authenticatorData);
  if (!same(ad.rpIdHash, sha256(utf8(rpId)))) throw new Error(`assertion: rpIdHash is not the hash of ${rpId}`);
  if (!(ad.flags & FLAG.UP)) throw new Error("assertion: UP is not set");
  const message = new Uint8Array(cred.authenticatorData.length + 32);
  message.set(cred.authenticatorData);
  message.set(sha256(cred.clientDataJSON), cred.authenticatorData.length);
  if (!(await es256Verifies(x, y, message, cred.signature))) throw new Error("assertion: the signature does not verify");
  return { flags: ad.flags, clientData: clientData(cred.clientDataJSON) };
}
