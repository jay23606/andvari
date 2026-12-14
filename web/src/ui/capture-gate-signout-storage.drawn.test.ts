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
import type { FreshKit } from "../vault/kitflow";
import { buildRegistration } from "../vault/registration";
import { App } from "./App";
import { buttonNamed, click, closePage, draw, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { createWebContext } from "./opensession";
import { webStorage } from "./restorestop.testkit";
import { saveSession, SESSION_STORAGE_KEY, sessionRecordText } from "./session";

/** Every kit the capture made, with the opened account it was made over (the capture's own keys). */
let made: { opened: OpenedAccount; kit: FreshKit }[] = [];
/** The capture's proof: counted when it starts, then derived for real once [go] has settled (at once unless a cell holds it). */
const prover = vi.hoisted(() => ({ started: 0, go: Promise.resolve() as Promise<void> }));
vi.mock("../vault/kitflow", async (real) => {
  const r = await real<typeof import("../vault/kitflow")>();
  return {
    ...r,
    captureProver: async (...a: Parameters<typeof r.captureProver>) => {
      prover.started += 1;
      await prover.go;
      return r.captureProver(...a);
    },
    rotateKit: async (...a: Parameters<typeof r.rotateKit>) => {
      const kit = await r.rotateKit(...a);
      made.push({ opened: a[1] as OpenedAccount, kit });
      return kit;
    },
  };
});

/** The vault's entry runs for real, then waits for [go] before it hands back (a sign-out elsewhere lands meanwhile). */
const entry = vi.hoisted(() => ({ go: Promise.resolve() as Promise<void>, done: 0 }));
vi.mock("./opensession", async (real) => {
  const r = await real<typeof import("./opensession")>();
  return {
    ...r,
    enterVault: async (...a: Parameters<typeof r.enterVault>) => {
      const got = await r.enterVault(...a);
      entry.done += 1;
      await entry.go;
      return got;
    },
  };
});

/**
 * A sign-out in another tab, which reaches this tab as the removal of the session record (a storage event), while this
 * tab's unlock card is entering the vault after a capture's kit was confirmed, the offline copy on: the entry stops at its
 * hand-over, no vault opens, and the opened keys and the kit's secret are filled with zeros. App is drawn whole over the
 * real transport, its gate, the pin store and the real IndexedDB copy, with a server double.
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
let traffic: string[] = [];

function install(): void {
  vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
    const route = `${init?.method ?? "GET"} ${new URL(url, ORIGIN).pathname}`;
    traffic.push(route);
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
let otherTab: BroadcastChannel | null = null;

beforeAll(async () => {
  await initSodium();
  openPage();
});
beforeEach(() => {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  made = [];
  traffic = [];
  install();
});
afterEach(async () => {
  for (const d of drawn) await d.unmount();
  drawn = [];
  otherTab?.close();
  otherTab = null;
  vi.unstubAllGlobals();
});
afterAll(async () => {
  await closePage();
});

describe("a sign-out in another tab while the unlock card enters the vault after a capture's kit", () => {
  it("no vault opens, and the opened keys and the kit secret are zeros", async () => {
    let go: () => void = () => {};
    entry.go = new Promise<void>((resolve) => (go = resolve));
    entry.done = 0;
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
    const { opened, kit } = made[0]!;
    const bytes = [opened.uvk, opened.identity.privateKey, opened.signing.privateKey, opened.personalVk!, kit.secret];
    expect(bytes.some(zeros)).toBe(false);

    // The kit saved, typed back and confirmed: the entry runs and waits before its hand-over.
    const groups = [...app.page.querySelectorAll(".kit-secret span")].map((s) => (s.textContent ?? "").trim());
    await click(buttonNamed(app.page, "I've saved it"));
    const ask = [...app.page.querySelectorAll("p")].map((p) => p.textContent ?? "").find((t) => t.startsWith("Type groups")) ?? "";
    const asked = (ask.match(/\d+/g) ?? []).map(Number);
    const inputs = [...app.page.querySelectorAll("form input")] as HTMLInputElement[];
    for (let i = 0; i < asked.length; i++) await type(inputs[i]!, groups[asked[i]! - 1]!);
    await click(buttonNamed(app.page, "Confirm"));
    await vi.waitFor(() => expect(entry.done).toBe(1), { timeout: 60_000, interval: 10 });
    expect(bytes.slice(0, 4).some(zeros)).toBe(false);

    // The other tab signs out: the record's removal reaches this tab as a storage event.
    const old = localStorage.getItem(SESSION_STORAGE_KEY);
    localStorage.removeItem(SESSION_STORAGE_KEY);
    await act(async () => {
      window.dispatchEvent(new StorageEvent("storage", { key: SESSION_STORAGE_KEY, oldValue: old, newValue: null }));
    });
    await act(async () => go());
    await settle(20);
    await vi.waitFor(() => bytes.forEach((b, i) => expect(zeros(b), `array ${i}`).toBe(true)), { timeout: 15_000, interval: 10 });
    // No vault: the tab stays on the first screen with the sign-out's line (a vault opening would replace it).
    expect(app.page.textContent).toContain("Signed out in another tab.");
    expect(app.page.querySelector(".kit-document"), "the kit is gone").toBeNull();
  }, 120_000);
});

describe("a lock in another tab while the capture's proof is being derived", () => {
  it("the hold stands from before the derivation: the end is caught, no kit is made and no entry runs", async () => {
    entry.go = Promise.resolve();
    entry.done = 0;
    prover.started = 0;
    let derive: () => void = () => {};
    prover.go = new Promise<void>((resolve) => (derive = resolve));
    try {
      await keptSessionKitOwed();
      openPage().history.replaceState(null, "", "/");
      const app = await draw(createElement(App));
      drawn.push(app);
      await vi.waitFor(() => expect(app.page.querySelector('input[type="password"]')).not.toBeNull(), { timeout: 30_000, interval: 10 });
      const pw = app.page.querySelector('input[type="password"]') as HTMLInputElement;
      await type(pw, PASSWORD);
      await pressEnter(pw);
      await vi.waitFor(() => expect(prover.started).toBe(1), { timeout: 60_000, interval: 10 });
      const listener = new BroadcastChannel("andvari-lock");
      const heard = new Promise<void>((resolve) => (listener.onmessage = () => resolve()));
      otherTab = new BroadcastChannel("andvari-lock");
      otherTab.postMessage("locked");
      await heard;
      listener.close();
      await settle(20);
      await act(async () => derive());
      await settle(40);
      expect({ kits: made.length, kitShown: app.page.querySelector(".kit-document") !== null, entered: entry.done }).toEqual({ kits: 0, kitShown: false, entered: 0 });
    } finally {
      prover.go = Promise.resolve();
    }
  }, 120_000);
});

describe("another account signs in in another tab while a capture's kit is shown", () => {
  it("the capture ends (keys and kit zeros, no entry), and the other account's session record is left as it is", async () => {
    entry.go = Promise.resolve();
    entry.done = 0;
    await keptSessionKitOwed();
    openPage().history.replaceState(null, "", "/");
    const app = await draw(createElement(App));
    drawn.push(app);
    await vi.waitFor(() => expect(app.page.querySelector('input[type="password"]')).not.toBeNull(), { timeout: 30_000, interval: 10 });
    const pw = app.page.querySelector('input[type="password"]') as HTMLInputElement;
    await type(pw, PASSWORD);
    await pressEnter(pw);
    await vi.waitFor(() => expect(app.page.querySelector(".kit-document")).not.toBeNull(), { timeout: 60_000, interval: 10 });
    const { opened, kit } = made[0]!;
    const bytes = [opened.uvk, opened.identity.privateKey, opened.signing.privateKey, opened.personalVk!, kit.secret];
    expect(bytes.some(zeros)).toBe(false);

    // Bob signs in in another tab: the record now names his account with his pair, and reaches this tab as a storage event.
    const old = localStorage.getItem(SESSION_STORAGE_KEY);
    const bob = { baseUrl: ORIGIN, userId: "22222222-2222-4222-8222-222222222222", personalVaultId: "v-b", email: "bob@example.org", tokens: { accessToken: "ab", refreshToken: "rb" } };
    saveSession(bob);
    await act(async () => {
      window.dispatchEvent(new StorageEvent("storage", { key: SESSION_STORAGE_KEY, oldValue: old, newValue: localStorage.getItem(SESSION_STORAGE_KEY) }));
    });
    await settle(20);
    await vi.waitFor(() => bytes.forEach((b, i) => expect(zeros(b), `array ${i}`).toBe(true)), { timeout: 15_000, interval: 10 });
    expect({ kit: app.page.querySelector(".kit-document") === null, entered: entry.done, record: JSON.parse(localStorage.getItem(SESSION_STORAGE_KEY) ?? "null")?.userId }).toEqual({ kit: true, entered: 0, record: bob.userId });
  }, 120_000);

  it("the other account saved without the offline copy (its record carries no pair): the capture ends all the same", async () => {
    entry.go = Promise.resolve();
    entry.done = 0;
    await keptSessionKitOwed();
    openPage().history.replaceState(null, "", "/");
    const app = await draw(createElement(App));
    drawn.push(app);
    await vi.waitFor(() => expect(app.page.querySelector('input[type="password"]')).not.toBeNull(), { timeout: 30_000, interval: 10 });
    const pw = app.page.querySelector('input[type="password"]') as HTMLInputElement;
    await type(pw, PASSWORD);
    await pressEnter(pw);
    await vi.waitFor(() => expect(app.page.querySelector(".kit-document")).not.toBeNull(), { timeout: 60_000, interval: 10 });
    const { opened, kit } = made[0]!;
    const bytes = [opened.uvk, opened.identity.privateKey, opened.signing.privateKey, opened.personalVk!, kit.secret];
    expect(bytes.some(zeros)).toBe(false);

    // Bob signs in in ANOTHER document without the offline copy: that document's saveSession writes his record with no pair
    // (his pair stays in that document's own sessionStorage), and this tab hears it only as a storage event.
    const old = localStorage.getItem(SESSION_STORAGE_KEY);
    const bobRecord = JSON.stringify({ baseUrl: ORIGIN, userId: "33333333-3333-4333-8333-333333333333", personalVaultId: "v-b", email: "bob@example.org", tokens: null });
    localStorage.setItem(SESSION_STORAGE_KEY, bobRecord);
    const tabSlots = sessionStorage.length;
    await act(async () => {
      window.dispatchEvent(new StorageEvent("storage", { key: SESSION_STORAGE_KEY, oldValue: old, newValue: bobRecord }));
    });
    await settle(20);
    await vi.waitFor(() => bytes.forEach((b, i) => expect(zeros(b), `array ${i}`).toBe(true)), { timeout: 15_000, interval: 10 });
    // No vault: the vault's entry never ran. Bob's record stands as his document wrote it, and this tab held no pair of his.
    expect({ kit: app.page.querySelector(".kit-document") === null, entered: entry.done, record: localStorage.getItem(SESSION_STORAGE_KEY), tabSlots }).toEqual({
      kit: true, entered: 0, record: bobRecord, tabSlots: 0,
    });
  }, 120_000);

  it("the record named the other account before and names it again with a new pair (a fresh sign-in of it in another document): the capture ends all the same", async () => {
    entry.go = Promise.resolve();
    entry.done = 0;
    await keptSessionKitOwed();
    openPage().history.replaceState(null, "", "/");
    const app = await draw(createElement(App));
    drawn.push(app);
    await vi.waitFor(() => expect(app.page.querySelector('input[type="password"]')).not.toBeNull(), { timeout: 30_000, interval: 10 });
    const pw = app.page.querySelector('input[type="password"]') as HTMLInputElement;
    await type(pw, PASSWORD);
    await pressEnter(pw);
    await vi.waitFor(() => expect(app.page.querySelector(".kit-document")).not.toBeNull(), { timeout: 60_000, interval: 10 });
    const { opened, kit } = made[0]!;
    const bytes = [opened.uvk, opened.identity.privateKey, opened.signing.privateKey, opened.personalVk!, kit.secret];
    expect(bytes.some(zeros)).toBe(false);

    // The record named Bob with no pair (his session locked or ended); Bob signs in again in ANOTHER document, on a new
    // device with the offline copy on: the record names Bob again, with his new pair, and this tab hears only that change.
    const bobBefore = JSON.stringify({ baseUrl: ORIGIN, userId: "44444444-4444-4444-8444-444444444444", personalVaultId: "v-b", email: "bob@example.org", tokens: null });
    const bobAgain = JSON.stringify({ baseUrl: ORIGIN, userId: "44444444-4444-4444-8444-444444444444", personalVaultId: "v-b", email: "bob@example.org", tokens: { accessToken: "ab2", refreshToken: "rb2" } });
    localStorage.setItem(SESSION_STORAGE_KEY, bobAgain);
    await act(async () => {
      window.dispatchEvent(new StorageEvent("storage", { key: SESSION_STORAGE_KEY, oldValue: bobBefore, newValue: bobAgain }));
    });
    await settle(20);
    await vi.waitFor(() => bytes.forEach((b, i) => expect(zeros(b), `array ${i}`).toBe(true)), { timeout: 15_000, interval: 10 });
    expect({ kit: app.page.querySelector(".kit-document") === null, entered: entry.done, record: localStorage.getItem(SESSION_STORAGE_KEY) }).toEqual({ kit: true, entered: 0, record: bobAgain });
  }, 120_000);

  /** Draws App, enters the capture's kit, and answers the capture's own byte arrays (not yet zeros). */
  async function kitShown() {
    entry.go = Promise.resolve();
    entry.done = 0;
    await keptSessionKitOwed();
    openPage().history.replaceState(null, "", "/");
    const app = await draw(createElement(App));
    drawn.push(app);
    await vi.waitFor(() => expect(app.page.querySelector('input[type="password"]')).not.toBeNull(), { timeout: 30_000, interval: 10 });
    const pw = app.page.querySelector('input[type="password"]') as HTMLInputElement;
    await type(pw, PASSWORD);
    await pressEnter(pw);
    await vi.waitFor(() => expect(app.page.querySelector(".kit-document")).not.toBeNull(), { timeout: 60_000, interval: 10 });
    const { opened, kit } = made[0]!;
    const bytes = [opened.uvk, opened.identity.privateKey, opened.signing.privateKey, opened.personalVk!, kit.secret];
    expect(bytes.some(zeros)).toBe(false);
    return { app, bytes };
  }

  it("another document writes a session record this build refuses to read: it counts as another account, and the capture ends", async () => {
    const { app, bytes } = await kitShown();
    const old = localStorage.getItem(SESSION_STORAGE_KEY);
    // A record of a build from before the cut-over (it carries isAdmin): this build reads it as no session at all.
    const refused = JSON.stringify({ baseUrl: ORIGIN, userId: "55555555-5555-4555-8555-555555555555", personalVaultId: "v-b", email: "bob@example.org", tokens: null, isAdmin: false });
    localStorage.setItem(SESSION_STORAGE_KEY, refused);
    await act(async () => {
      window.dispatchEvent(new StorageEvent("storage", { key: SESSION_STORAGE_KEY, oldValue: old, newValue: refused }));
    });
    await settle(20);
    await vi.waitFor(() => bytes.forEach((b, i) => expect(zeros(b), `array ${i}`).toBe(true)), { timeout: 15_000, interval: 10 });
    expect({ kit: app.page.querySelector(".kit-document") === null, entered: entry.done, record: localStorage.getItem(SESSION_STORAGE_KEY) }).toEqual({ kit: true, entered: 0, record: refused });
  }, 120_000);

  it("the other account signs in again without the offline copy, after a record of its own with no pair: the new record's text differs (a storage event fires), and the capture ends", async () => {
    const { app, bytes } = await kitShown();
    const bob = { baseUrl: ORIGIN, userId: "66666666-6666-4666-8666-666666666666", personalVaultId: "v-b", email: "bob@example.org", tokens: null };
    // What Bob's other document writes, each time it saves his session (his pair stays in its own sessionStorage).
    const before = sessionRecordText(bob);
    const again = sessionRecordText(bob);
    localStorage.setItem(SESSION_STORAGE_KEY, again);
    // A browser fires the storage event only where the record's text changed: an identical write reaches no other tab.
    if (again !== before) {
      await act(async () => {
        window.dispatchEvent(new StorageEvent("storage", { key: SESSION_STORAGE_KEY, oldValue: before, newValue: again }));
      });
    }
    await settle(20);
    await vi.waitFor(() => bytes.forEach((b, i) => expect(zeros(b), `array ${i}`).toBe(true)), { timeout: 15_000, interval: 10 }).catch(() => {});
    expect({ differs: again !== before, zeros: bytes.map(zeros), kit: app.page.querySelector(".kit-document") === null, entered: entry.done }).toEqual({
      differs: true, zeros: bytes.map(() => true), kit: true, entered: 0,
    });
  }, 120_000);
});
