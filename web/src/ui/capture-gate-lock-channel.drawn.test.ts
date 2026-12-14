import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { createElement } from "react";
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
import { closePage, draw, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { createWebContext } from "./opensession";
import { webStorage } from "./restorestop.testkit";
import { saveSession } from "./session";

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

/**
 * A lock that comes from another tab while this tab shows the kit of a capture on its unlock card, the offline copy on:
 * App's lock channel carries the message, App locks this tab, and its unlock card stays where it is (nothing was
 * unlocked). The capture's hold ends there, and at that end, with the card still on the page, the opened keys (the UVK,
 * the identity and signing private keys, the personal vault key) and the kit's secret are filled with zeros, and the
 * card's own form comes back in place of the kit. App is drawn whole over the real transport, its gate, the pin store
 * and the real IndexedDB copy, with a server double; the other tab is a second channel of the same name.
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

describe("a lock from another tab while the unlock card shows a capture's kit", () => {
  it("the opened keys and the kit secret are zeros at the lock, and the card's form is back in place of the kit", async () => {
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

    // The other tab locks: its message reaches this tab's App over the lock channel.
    otherTab = new BroadcastChannel("andvari-lock");
    otherTab.postMessage("locked");
    await vi.waitFor(() => expect(app.page.querySelector(".kit-document")).toBeNull(), { timeout: 15_000, interval: 10 });
    await settle(20);
    bytes.forEach((b, i) => expect(zeros(b), `array ${i}`).toBe(true));
    expect(app.page.querySelector('input[type="password"]'), "the unlock card's form").not.toBeNull();
    expect(traffic.filter((t) => t === "POST /api/v1/recovery/self/confirm")).toEqual([]);
  }, 120_000);
});
