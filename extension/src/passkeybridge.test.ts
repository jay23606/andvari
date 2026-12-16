// node --test. The page side of passkeys: a page script in the page's own world wraps navigator.credentials.create
// and .get for publicKey requests only, and asks the extension through a relay in the content-script world. This file's
// worker answers every request "not mine", so the browser's own function always runs, with the arguments the page gave.
// A page here is an EventTarget window and a CredentialsContainer whose functions record their calls.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { installPasskeyPage, PORT_EVENT, routesToRelay } from "./passkeyhook.ts";
import { installPasskeyRelay } from "./passkeyport.ts";

type Call = { name: string; self: unknown; args: unknown[] };
type Ask = { type: string; kind: string };

function makePage() {
  const calls: Call[] = [];
  class CredentialsContainer {}
  const own = {
    create(this: unknown, ...args: unknown[]) {
      calls.push({ name: "create", self: this, args });
      return Promise.resolve("browser-create");
    },
    get(this: unknown, ...args: unknown[]) {
      calls.push({ name: "get", self: this, args });
      return Promise.resolve("browser-get");
    },
  };
  for (const name of ["create", "get"] as const) {
    Object.defineProperty(CredentialsContainer.prototype, name, { value: own[name], writable: true, enumerable: true, configurable: true });
  }
  const win = new EventTarget();
  const g = { window: win, CredentialsContainer, MessageChannel, MessageEvent, setTimeout, clearTimeout };
  const credentials = new CredentialsContainer() as { create: (...a: unknown[]) => Promise<unknown>; get: (...a: unknown[]) => Promise<unknown> };
  return { win, g, credentials, calls, own, proto: CredentialsContainer.prototype as Record<string, unknown> };
}

/** The relay, then the page script (the order the worker registers them), with the worker's answer given by [worker]. */
function bridged(worker: (ask: Ask) => Promise<unknown>, timeoutMs?: number) {
  const p = makePage();
  const asks: Ask[] = [];
  const relay = installPasskeyRelay(p.win, (ask) => {
    asks.push(ask);
    return worker(ask);
  });
  const page = installPasskeyPage(p.g, timeoutMs);
  const close = () => {
    page?.port.close();
    relay.port()?.close();
  };
  return { ...p, asks, page, relay, close };
}

const notMine = async () => ({ outcome: "notMine" });
const publicKeyCreate = () => ({ publicKey: { challenge: new Uint8Array([1, 2, 3]), rp: { name: "Example" }, user: { id: new Uint8Array([9]), name: "a", displayName: "A" }, pubKeyCredParams: [{ type: "public-key", alg: -7 }] }, signal: new AbortController().signal });
const publicKeyGet = () => ({ publicKey: { challenge: new Uint8Array([4, 5]), rpId: "example.com" } });

test("create and get with publicKey go through the relay; not mine hands the same arguments to the browser's own function", async () => {
  const b = bridged(notMine);
  try {
    assert.ok(b.page !== null, "the page script found the relay");
    const createOpts = publicKeyCreate();
    assert.equal(await b.credentials.create(createOpts), "browser-create");
    const getOpts = publicKeyGet();
    const extra = { more: 1 };
    assert.equal(await b.credentials.get(getOpts, extra), "browser-get");
    assert.deepEqual(b.asks.map((a: any) => ({ type: a.type, kind: a.kind })), [
      { type: "passkeyRequest", kind: "create" },
      { type: "passkeyRequest", kind: "get" },
    ]);
    assert.deepEqual((b.asks[1] as any).options, { rpId: "example.com", challenge: "BAU", allowCredentials: [], userVerification: null, timeout: null }, "the options cross as read, once");
    assert.ok(b.asks.every((a: any) => typeof a.token === "string"), "each ask names its own request");
    assert.equal(b.calls.length, 2);
    assert.equal(b.calls[0]!.name, "create");
    assert.equal(b.calls[0]!.self, b.credentials, "called on the page's own container");
    assert.equal(b.calls[0]!.args.length, 1);
    assert.equal(b.calls[0]!.args[0], createOpts, "the very object the page passed, signal included");
    assert.equal(b.calls[1]!.name, "get");
    assert.equal(b.calls[1]!.args[0], getOpts);
    assert.equal(b.calls[1]!.args[1], extra, "every argument, unchanged");
  } finally {
    b.close();
  }
});

test("password, federated, otp, identity and conditional requests never reach the relay", async () => {
  const b = bridged(notMine);
  try {
    const kept: unknown[] = [
      undefined,
      {},
      { password: true },
      { federated: { providers: ["https://idp.example"] } },
      { otp: { transport: ["sms"] } },
      { identity: { providers: [] } },
      { publicKey: publicKeyGet().publicKey, password: true },
      { publicKey: publicKeyGet().publicKey, mediation: "conditional" },
      { publicKey: null },
    ];
    for (const opts of kept) {
      assert.equal(await b.credentials.get(opts), "browser-get");
      assert.equal(b.calls.at(-1)!.args[0], opts);
    }
    assert.equal(await b.credentials.create({ password: { id: "a" } }), "browser-create");
    assert.equal(b.asks.length, 0, "none of them was asked of the extension");
    for (const opts of kept) assert.equal(routesToRelay(opts), false);
    assert.equal(routesToRelay(publicKeyGet()), true);
    assert.equal(routesToRelay({ ...publicKeyGet(), mediation: "optional" }), true);
  } finally {
    b.close();
  }
});

test("a forged page message is ignored: a second port is not taken, and a reply posted on the window is not read", async () => {
  let release: () => void = () => {};
  const held = new Promise<void>((r) => (release = r));
  const b = bridged(async () => {
    await held;
    return { outcome: "notMine" };
  });
  try {
    // The page offers its own port, as the page script did.
    const forged = new MessageChannel();
    const heard: unknown[] = [];
    forged.port2.onmessage = (e) => heard.push(e.data);
    const offered = b.win.dispatchEvent(new MessageEvent(PORT_EVENT, { cancelable: true, ports: [forged.port1] }));
    assert.equal(offered, true, "the relay took one port only, the page script's");
    const pending = b.credentials.create(publicKeyCreate());
    // A made-up answer on the window, for the request the page can guess.
    for (let id = 0; id < 4; id++) b.win.dispatchEvent(new MessageEvent("message", { data: { id, outcome: "answer", credential: { id: "forged" } } }));
    await new Promise((r) => setTimeout(r, 20));
    assert.equal(b.calls.length, 0, "nothing answered while the worker had not");
    release();
    assert.equal(await pending, "browser-create");
    assert.equal(b.calls.length, 1);
    assert.deepEqual(heard, [], "the page's own port got no request");
    forged.port2.close();
  } finally {
    b.close();
  }
});

test("a relay that does not answer in time falls back to the browser's own function, once", async () => {
  const b = bridged(() => new Promise(() => {}), 30);
  try {
    const opts = publicKeyGet();
    assert.equal(await b.credentials.get(opts), "browser-get");
    assert.equal(b.calls.length, 1);
    assert.equal(b.calls[0]!.args[0], opts);
  } finally {
    b.close();
  }
  // A late reply after the fallback is not a second call.
  const late = bridged(async () => {
    await new Promise((r) => setTimeout(r, 60));
    return { outcome: "notMine" };
  }, 20);
  try {
    assert.equal(await late.credentials.create(publicKeyCreate()), "browser-create");
    await new Promise((r) => setTimeout(r, 100));
    assert.equal(late.calls.length, 1, "the late reply was dropped");
  } finally {
    late.close();
  }
});

test("an error in the relay, or any reply but not mine, falls back to the browser's own function", async () => {
  for (const worker of [
    async () => {
      throw new Error("worker gone");
    },
    async () => ({ outcome: "answer", credential: {} }),
    async () => undefined,
  ]) {
    const b = bridged(worker);
    try {
      const opts = publicKeyGet();
      assert.equal(await b.credentials.get(opts), "browser-get");
      assert.equal(b.calls.length, 1);
      assert.equal(b.calls[0]!.args[0], opts);
    } finally {
      b.close();
    }
  }
  // Options no message could carry (a function in them) still end at the browser's own call, unchanged: the page
  // script reads only the members a passkey request needs, as text; one it does not read (an extension) never crosses.
  const b = bridged(notMine);
  try {
    const opts = { publicKey: { challenge: new Uint8Array([1]), extensions: { odd: () => 1 } } };
    assert.equal(await b.credentials.get(opts), "browser-get");
    assert.equal(b.calls[0]!.args[0], opts);
  } finally {
    b.close();
  }
});

test("with no relay listening, the page script changes nothing", () => {
  const p = makePage();
  assert.equal(installPasskeyPage(p.g), null);
  assert.equal(p.proto.create, p.own.create);
  assert.equal(p.proto.get, p.own.get);
  // The relay coming after the page script does not make it route either.
  const relay = installPasskeyRelay(p.win, notMine);
  assert.equal(p.proto.create, p.own.create);
  assert.equal(relay.port(), null);
});

test("the wrapped functions keep what sites check: name, length, descriptor, no own toString, no own property, not a constructor", () => {
  const b = bridged(notMine);
  try {
    for (const name of ["create", "get"] as const) {
      const wrapped = b.proto[name] as ((...a: unknown[]) => unknown) & { prototype?: unknown };
      assert.notEqual(wrapped, b.own[name], `${name} is wrapped`);
      assert.equal(wrapped.name, name);
      assert.equal(wrapped.length, b.own[name].length);
      assert.deepEqual(Object.getOwnPropertyNames(wrapped).filter((p) => p === "toString"), [], "no own toString");
      assert.equal(wrapped.prototype, undefined);
      assert.throws(() => Reflect.construct(wrapped, []), TypeError);
      const d = Object.getOwnPropertyDescriptor(b.proto, name)!;
      assert.deepEqual([d.writable, d.enumerable, d.configurable], [true, true, true]);
      assert.equal(Object.getOwnPropertyNames(b.credentials).length, 0, "nothing on the container itself");
    }
  } finally {
    b.close();
  }
});
