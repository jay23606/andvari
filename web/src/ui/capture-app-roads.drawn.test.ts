import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { act, createElement } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClient } from "../api/client";
import { browserStorage } from "../api/devicesecret";
import type { AccountKeysV2 } from "../api/wire";
import { initSodium } from "../crypto/sodium";
import { vector } from "../crypto/trust/vectors";
import type { OpenedAccount } from "../vault/accountopen";
import { openVaultCache } from "../vault/idbcache";
import type { KitCaptureHold } from "../vault/kitcapture";
import type { FreshKit } from "../vault/kitflow";
import { buildRegistration } from "../vault/registration";
import { App } from "./App";
import { ANOTHER_ACCOUNT_SIGNED_IN, OPERATOR_NOT_ON_WEB } from "./copy";
import { buttonNamed, click, closePage, draw, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { KIT_IDLE_SECONDS } from "./KitCard";
import { createWebContext } from "./opensession";
import { webStorage } from "./restorestop.testkit";
import { loadSession, saveSession, SESSION_STORAGE_KEY } from "./session";

/** Every kit the capture made, with the opened account it was made over (the capture's own keys). */
let made: { opened: OpenedAccount; kit: FreshKit }[] = [];
vi.mock("../vault/kitflow", async (real) => {
  const r = await real<typeof import("../vault/kitflow")>();
  return {
    ...r,
    rotateKit: async (...a: Parameters<typeof r.rotateKit>) => {
      const kit = await r.rotateKit(...a);
      made.push({ opened: a[1] as OpenedAccount, kit });
      return kit;
    },
  };
});

/** Every kit capture hold made, so the test reads the event that ended it. */
const holds = vi.hoisted(() => ({ all: [] as unknown[] }));
vi.mock("../vault/kitcapture", async (real) => {
  const r = await real<typeof import("../vault/kitcapture")>();
  class Recorded extends r.KitCaptureHold {
    constructor(...a: ConstructorParameters<typeof r.KitCaptureHold>) {
      super(...a);
      holds.all.push(this);
    }
  }
  return { ...r, KitCaptureHold: Recorded };
});

/**
 * The vault's entry runs for real, then waits for [go] before it hands back (an end elsewhere lands meanwhile); with
 * [operator] it refuses the account as the operator's instead. [client]: the transport App made, for its hooks.
 */
const entry = vi.hoisted(() => ({ go: Promise.resolve() as Promise<void>, done: 0, operator: false, client: null as unknown }));
vi.mock("./opensession", async (real) => {
  const r = await real<typeof import("./opensession")>();
  return {
    ...r,
    createWebContext: (...a: Parameters<typeof r.createWebContext>) => {
      entry.client = a[0];
      return r.createWebContext(...a);
    },
    enterVault: async (...a: Parameters<typeof r.enterVault>) => {
      if (entry.operator) throw new r.OperatorAccountError();
      const got = await r.enterVault(...a);
      entry.done += 1;
      await entry.go;
      return got;
    },
  };
});

/**
 * The App roads that end a session while the unlock card's kit capture holds keys, drawn whole over the real transport,
 * its gate, the pin store and the real IndexedDB copy with a server double: the server's end seen in another tab, another
 * account signed in elsewhere (both during the entry), and the operator account refused at the entry, which App ends
 * through endByClient. Each reaches the capture's hold while its entry runs: no vault opens, the keys and the kit secret
 * are zeros, and the gate is gone.
 */
const cards = vector("instancecard.json");
const BASE: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
const ORIGIN = "https://vault.example.org";
const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 } as const;
const PASSWORD = "correct horse battery";
const rules = {
  minVersion: {}, kdfParams: KDF, autoLockSeconds: 300, clipboardClearSeconds: 30, offlineCacheAllowed: true, sessionAccessTtlSeconds: 3600, sessionRefreshTtlDays: 30,
  attachmentMaxBytes: 1_000_000, itemAttachmentsMaxBytes: 4_000_000, serverTime: Date.now(), signup: { mode: "open", full: false, powBits: 0, ageConfirmRequired: false }, totpRequired: false,
};
let keysBody: unknown = {};

function install(): void {
  vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
    const route = `${init?.method ?? "GET"} ${new URL(url, ORIGIN).pathname}`;
    const json = (body: unknown) => new Response(JSON.stringify(body), { status: 200, headers: { "Content-Type": "application/json" } });
    if (route === "GET /api/v1/instance") return json({ cards: BASE.slice(0, 2), rotations: [] });
    if (route === "GET /api/v1/client-policy") return json({ ...rules, serverTime: Date.now() });
    if (route === "GET /api/v1/account/keys") return json(keysBody);
    if (route === "POST /api/v1/account/challenge") return json({ nonce: "A".repeat(43), expiresAt: Date.now() + 60_000 });
    if (route === "PUT /api/v1/recovery/self-setup") return json({ pieceId: "piece-1" });
    return json({});
  });
  vi.stubGlobal(
    "WebSocket",
    class {
      send(): void {}
      close(): void {}
    },
  );
}

/** Alice's kept session, the offline copy on and her account keys in it, her kit never confirmed. */
async function keptSessionKitOwed(): Promise<void> {
  vi.stubGlobal("localStorage", webStorage());
  vi.stubGlobal("sessionStorage", webStorage());
  localStorage.setItem("andvari.baseUrl", ORIGIN);
  const ctx = createWebContext(new ApiClient(ORIGIN), ORIGIN, browserStorage, null);
  const g = await ctx.pins.begin(ORIGIN);
  if (g.kind !== "needs_trust_gate") throw new Error(g.kind);
  ctx.pins.confirmTrustGate(g.ticket);
  const reg = await buildRegistration({
    email: "alice@example.org", displayName: "Alice", password: PASSWORD, kdfParams: KDF, signupTicket: "t", pin: ctx.pins.pinFor(ORIGIN)!, ageConfirmed: true,
    device: { platform: "web", name: "x", deviceSecret: "A".repeat(43) }, nowMs: 1_763_164_800_000,
  });
  const r = reg.request;
  const keys: AccountKeysV2 = { kdfSalt: r.kdfSalt, kdfParams: r.kdfParams, wrappedUvk: r.wrappedUvk, encryptedIdentitySeed: r.encryptedIdentitySeed, identityPub: r.identityPub, recoveryConfirmed: false, personalWrap: r.personalWrap, genesis: r.genesis };
  localStorage.setItem(`andvari.cacheOptIn.${reg.userId}`, "1");
  localStorage.setItem(`andvari.cacheConsentMigrated.${reg.userId}`, "1");
  saveSession({ baseUrl: ORIGIN, userId: reg.userId, personalVaultId: reg.personalVaultId, email: "alice@example.org", tokens: { accessToken: "a", refreshToken: "r" } });
  const cache = await openVaultCache(reg.userId);
  expect(await cache.setAccountKeysV2(keys)).toBe(true);
  keysBody = keys;
}

const zeros = (a: Uint8Array) => a.every((x) => x === 0);
let drawn: Drawn[] = [];

/** App drawn over Alice's kept session; her password typed on the unlock card, the capture's kit saved, typed back and confirmed. */
async function confirmKitOnUnlockCard(): Promise<{ app: Drawn; bytes: Uint8Array[]; hold: KitCaptureHold }> {
  await keptSessionKitOwed();
  openPage().history.replaceState(null, "", "/");
  const app = await draw(createElement(App));
  drawn.push(app);
  await vi.waitFor(() => expect(app.page.querySelector('input[type="password"]')).not.toBeNull(), { timeout: 30_000, interval: 10 });
  const pw = app.page.querySelector('input[type="password"]') as HTMLInputElement;
  await type(pw, PASSWORD);
  await pressEnter(pw);
  await vi.waitFor(() => expect(app.page.querySelector(".kit-document")).not.toBeNull(), { timeout: 60_000, interval: 10 });
  expect(made).toHaveLength(1);
  expect(holds.all).toHaveLength(1);
  const { opened, kit } = made[0]!;
  const bytes = [opened.uvk, opened.identity.privateKey, opened.signing.privateKey, opened.personalVk!, kit.secret];
  expect(bytes.some(zeros)).toBe(false);
  const groups = [...app.page.querySelectorAll(".kit-secret span")].map((s) => (s.textContent ?? "").trim());
  await click(buttonNamed(app.page, "I've saved it"));
  const ask = [...app.page.querySelectorAll("p")].map((p) => p.textContent ?? "").find((t) => t.startsWith("Type groups")) ?? "";
  const asked = (ask.match(/\d+/g) ?? []).map(Number);
  const inputs = [...app.page.querySelectorAll("form input")] as HTMLInputElement[];
  for (let i = 0; i < asked.length; i++) await type(inputs[i]!, groups[asked[i]! - 1]!);
  await click(buttonNamed(app.page, "Confirm"));
  return { app, bytes, hold: holds.all[0] as KitCaptureHold };
}

/** The entry waits before its hand-over until the returned release is called. */
function holdTheEntry(): () => void {
  let go: () => void = () => {};
  entry.go = new Promise<void>((resolve) => (go = resolve));
  return go;
}

beforeAll(async () => {
  await initSodium();
  openPage();
});
beforeEach(() => {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  made = [];
  holds.all = [];
  entry.done = 0;
  entry.operator = false;
  entry.go = Promise.resolve();
  install();
});
afterEach(async () => {
  for (const d of drawn) await d.unmount();
  drawn = [];
  vi.useRealTimers();
  vi.unstubAllGlobals();
});
afterAll(async () => {
  await closePage();
});

describe("App roads that end the session during an unlock card's capture entry", () => {
  it("the server's end seen in another tab: no vault opens, the keys and the kit secret are zeros, the gate is gone", async () => {
    const go = holdTheEntry();
    const { app, bytes, hold } = await confirmKitOnUnlockCard();
    await vi.waitFor(() => expect(entry.done).toBe(1), { timeout: 60_000, interval: 10 });
    expect(bytes.slice(0, 4).some(zeros)).toBe(false);

    // Another tab saw the server end the shared session: the record stays, its pair goes (the offline copy is on).
    const old = localStorage.getItem(SESSION_STORAGE_KEY);
    const record = loadSession()!;
    expect(record.tokens).not.toBeNull();
    saveSession({ ...record, tokens: null });
    await act(async () => {
      window.dispatchEvent(new StorageEvent("storage", { key: SESSION_STORAGE_KEY, oldValue: old, newValue: localStorage.getItem(SESSION_STORAGE_KEY) }));
    });
    await act(async () => go());
    await settle(20);
    await vi.waitFor(() => bytes.forEach((b, i) => expect(zeros(b), `array ${i}`).toBe(true)), { timeout: 15_000, interval: 10 });
    expect(hold.ended).toBe("sign_out");
    expect(app.page.querySelector(".auth-shell"), "no vault: the card stays").not.toBeNull();
    expect(app.page.querySelector(".kit-document"), "the kit is gone").toBeNull();
  }, 120_000);

  it("another account signed in elsewhere: no vault opens for the first account, the keys and the kit secret are zeros, the gate is gone", async () => {
    const go = holdTheEntry();
    const { app, bytes, hold } = await confirmKitOnUnlockCard();
    await vi.waitFor(() => expect(entry.done).toBe(1), { timeout: 60_000, interval: 10 });
    expect(bytes.slice(0, 4).some(zeros)).toBe(false);

    // Another tab signed Bob in; this tab's transport finds the shared session gone from the record and says so.
    saveSession({ baseUrl: ORIGIN, userId: "33333333-3333-4333-8333-333333333333", personalVaultId: "", email: "bob@example.org", tokens: { accessToken: "b", refreshToken: "rb" } });
    const client = entry.client as ApiClient;
    expect(client.onEndedElsewhere).toBeDefined();
    await act(async () => client.onEndedElsewhere!());
    await act(async () => go());
    await settle(20);
    await vi.waitFor(() => bytes.forEach((b, i) => expect(zeros(b), `array ${i}`).toBe(true)), { timeout: 15_000, interval: 10 });
    expect(hold.ended).toBe("sign_out");
    expect(app.page.textContent).toContain(ANOTHER_ACCOUNT_SIGNED_IN);
    expect(app.page.querySelector(".kit-document"), "the kit is gone").toBeNull();
    expect(loadSession()?.email, "the other account's record stays").toBe("bob@example.org");
  }, 120_000);
});

describe("the operator account refused at an unlock card's capture entry, ended through App's endByClient", () => {
  it("the hold is reached while the entry runs, its gate's end runs, and no second time-out follows later", async () => {
    vi.useFakeTimers({ toFake: ["setInterval", "clearInterval", "Date"], now: Date.now(), shouldAdvanceTime: true });
    entry.operator = true;
    const { app, bytes, hold } = await confirmKitOnUnlockCard();
    await vi.waitFor(() => expect(app.page.textContent).toContain(OPERATOR_NOT_ON_WEB), { timeout: 60_000, interval: 10 });
    await settle(20);
    // The sign-out the end makes reached the hold while the entry ran: it ended there, and the gate's own end (which
    // fills the kit secret, then drops the capture) ran.
    await vi.waitFor(() => expect(hold.ended).toBe("sign_out"), { timeout: 15_000, interval: 10 });
    bytes.forEach((b, i) => expect(zeros(b), `array ${i}`).toBe(true));
    expect(app.page.querySelector(".kit-document"), "the kit is gone").toBeNull();
    // Past the retry view's idle limit: nothing of the capture is left to time out a second time.
    await act(async () => {
      vi.advanceTimersByTime((KIT_IDLE_SECONDS + 1) * 1_000);
    });
    await settle(20);
    expect(app.page.textContent).not.toContain("Timed out for your security");
    expect(app.page.textContent).toContain(OPERATOR_NOT_ON_WEB);
  }, 120_000);
});
