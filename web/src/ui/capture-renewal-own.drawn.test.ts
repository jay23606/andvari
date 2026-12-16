import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { act, createElement } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClient } from "../api/client";
import { browserStorage } from "../api/devicesecret";
import { FakeLoginProofs } from "../api/fakeproofs.testkit";
import type { AccountKeysV2 } from "../api/wire";
import { fromB64 } from "../crypto/bytes";
import { initSodium } from "../crypto/sodium";
import { vector } from "../crypto/trust/vectors";
import type { OpenedAccount } from "../vault/accountopen";
import { openVaultCache } from "../vault/idbcache";
import type { KitCaptureHold } from "../vault/kitcapture";
import type { FreshKit } from "../vault/kitflow";
import { openFromCopy } from "../vault/onboardflow";
import { buildRegistration } from "../vault/registration";
import { App } from "./App";
import { KIT_TITLE } from "./copy";
import { buttonsNamed, closePage, draw, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { OtherDocument, type RecordChange } from "./o2renewal.rig.testkit";
import { writeAsSignIn } from "./o2renewal.seam.testkit";
import { createWebContext } from "./opensession";
import { webStorage } from "./restorestop.testkit";
import { loadSession, saveSession } from "./session";

/**
 * The account live in this tab signs in again in another tab while this tab runs its kit capture on the unlock road: App
 * drawn whole over the real transport, its gate, the pin store and the real IndexedDB copy, with a server double (the
 * set-up of capture-renewal-keeps.drawn.test.ts). The other document's sign-in write gives the record a new sign-in mark
 * for this tab's own account, and the capture ends as at a sign-in of any other account.
 */

/** Every kit a capture made, with the opened account it was made over. */
const kits = vi.hoisted(() => ({ made: [] as { opened: unknown; kit: unknown }[] }));
vi.mock("../vault/kitflow", async (real) => {
  const r = await real<typeof import("../vault/kitflow")>();
  return {
    ...r,
    rotateKit: async (...a: Parameters<typeof r.rotateKit>) => {
      const kit = await r.rotateKit(...a);
      kits.made.push({ opened: a[1], kit });
      return kit;
    },
  };
});

/** Every kit capture hold made, so the test reads its end and its password. */
const holds = vi.hoisted(() => ({ all: [] as { hold: unknown; copy: Uint8Array }[] }));
vi.mock("../vault/kitcapture", async (real) => {
  const r = await real<typeof import("../vault/kitcapture")>();
  class Recorded extends r.KitCaptureHold {
    constructor(...a: ConstructorParameters<typeof r.KitCaptureHold>) {
      super(...a);
      holds.all.push({ hold: this, copy: a[1] });
    }
  }
  return { ...r, KitCaptureHold: Recorded };
});

/** The vault's entry runs for real and is counted. */
const entry = vi.hoisted(() => ({ done: 0 }));
vi.mock("./opensession", async (real) => {
  const r = await real<typeof import("./opensession")>();
  return {
    ...r,
    enterVault: async (...a: Parameters<typeof r.enterVault>) => {
      const got = await r.enterVault(...a);
      entry.done += 1;
      return got;
    },
    writeSignupRecovery: async () => "written",
  };
});

const cards = vector("instancecard.json");
const BASE: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
const ORIGIN = "https://vault.example.org";
const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 } as const;
const EMAIL = "alice@example.com";
const TYPED = ["correct", "horse", "Battery", "9", "staple"].join(" ");
const rules = {
  minVersion: {}, kdfParams: KDF, autoLockSeconds: 300, clipboardClearSeconds: 30, offlineCacheAllowed: true, sessionAccessTtlSeconds: 3600, sessionRefreshTtlDays: 30,
  attachmentMaxBytes: 1_000_000, itemAttachmentsMaxBytes: 4_000_000, serverTime: Date.now(), signup: { mode: "open", full: false, powBits: 0, ageConfirmRequired: false }, totpRequired: false,
};

const server = {
  keys: null as AccountKeysV2 | null,
  userId: "",
  authPub: null as Uint8Array | null,
  proofs: new FakeLoginProofs(ORIGIN),
};

function install(): void {
  vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
    const route = `${init?.method ?? "GET"} ${new URL(url, ORIGIN).pathname}`;
    const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
    if (route === "GET /api/v1/instance") return json({ cards: BASE.slice(0, 2), rotations: [] });
    if (route === "GET /api/v1/client-policy") return json({ ...rules, serverTime: Date.now() });
    if (route === "GET /api/v1/account/keys") return json(server.keys ?? {});
    if (route === "POST /api/v1/account/challenge") return json({ nonce: "A".repeat(43), expiresAt: Date.now() + 60_000 });
    if (route === "PUT /api/v1/recovery/self-setup") return json({ pieceId: "piece-1" });
    if (route === "POST /api/v1/auth/prelogin" && server.keys !== null) return json(server.proofs.prelogin({ kdfSalt: server.keys.kdfSalt, kdfParams: server.keys.kdfParams }));
    if (route === "POST /api/v1/auth/login" && server.keys !== null) {
      const v = server.proofs.checkLogin(init, server.authPub);
      if (!v.ok) return json({ error: v.error }, v.status);
      return json({ userId: server.userId, deviceId: "dddddddd-dddd-4ddd-8ddd-dddddddddddd", accessToken: "QUFBQQ", refreshToken: "UlJSUg", accountKeys: server.keys, role: "member", totpEnrolled: false, mustEnrollTotp: false });
    }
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

/**
 * A browser that has trusted this server's card, and Alice's account at the server, her kit never confirmed, her session
 * kept here with the offline copy on and her keys in it (the unlock road).
 */
async function aliceAccountKept(): Promise<void> {
  vi.stubGlobal("localStorage", webStorage());
  vi.stubGlobal("sessionStorage", webStorage());
  localStorage.setItem("andvari.baseUrl", ORIGIN);
  const ctx = createWebContext(new ApiClient(ORIGIN), ORIGIN, browserStorage, null);
  const g = await ctx.pins.begin(ORIGIN);
  if (g.kind !== "needs_trust_gate") throw new Error(g.kind);
  ctx.pins.confirmTrustGate(g.ticket);
  const reg = await buildRegistration({
    email: EMAIL, displayName: "Alice", password: TYPED, kdfParams: KDF, signupTicket: "t", pin: ctx.pins.pinFor(ORIGIN)!, ageConfirmed: true,
    device: { platform: "web", name: "x", deviceSecret: "A".repeat(43) }, nowMs: 1_763_164_800_000,
  });
  const r = reg.request;
  const keys: AccountKeysV2 = { kdfSalt: r.kdfSalt, kdfParams: r.kdfParams, wrappedUvk: r.wrappedUvk, encryptedIdentitySeed: r.encryptedIdentitySeed, identityPub: r.identityPub, recoveryConfirmed: false, personalWrap: r.personalWrap, genesis: r.genesis };
  server.keys = keys;
  server.userId = reg.userId;
  server.authPub = fromB64(r.authPub);
  const copy = await openFromCopy({ keys, pins: ctx.pins, origin: ORIGIN, userId: reg.userId, password: TYPED, knownIdentityPub: null });
  if (copy.kind !== "opened") throw new Error(copy.kind);
  localStorage.setItem(`andvari.cacheOptIn.${reg.userId}`, "1");
  localStorage.setItem(`andvari.cacheConsentMigrated.${reg.userId}`, "1");
  saveSession({ baseUrl: ORIGIN, userId: reg.userId, personalVaultId: reg.personalVaultId, email: EMAIL, tokens: { accessToken: "a", refreshToken: "r" } });
  const cache = await openVaultCache(reg.userId);
  expect(await cache.setAccountKeysV2(keys)).toBe(true);
  cache.close();
}

const zeros = (a: Uint8Array) => a.every((x) => x === 0);
const kitShown = (page: HTMLElement) => (page.textContent ?? "").includes(KIT_TITLE) || page.querySelector(".kit-document") !== null;
const vaultShown = (page: HTMLElement) => buttonsNamed(page, "Lock").length > 0;
const waitFor = (holdsNow: () => void, timeout = 30_000) => vi.waitFor(holdsNow, { timeout, interval: 10 });
const openedBytesOf = (o: OpenedAccount): Uint8Array[] => [o.uvk, o.identity.privateKey, o.signing.privateKey, o.personalVk!];

let drawn: Drawn[] = [];

beforeAll(async () => {
  await initSodium();
  openPage();
});
beforeEach(() => {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  kits.made = [];
  holds.all = [];
  entry.done = 0;
  server.keys = null;
  server.authPub = null;
  install();
});
afterEach(async () => {
  for (const d of drawn) await d.unmount();
  drawn = [];
  vi.unstubAllGlobals();
});
afterAll(async () => {
  await closePage();
});

async function drawUnlockToKit(): Promise<HTMLElement> {
  await aliceAccountKept();
  openPage().history.replaceState(null, "", "/");
  const app = await draw(createElement(App));
  drawn.push(app);
  const page = app.page;
  await waitFor(() => expect(page.querySelector('input[type="password"]')).not.toBeNull());
  const pw = page.querySelector('input[type="password"]') as HTMLInputElement;
  await type(pw, TYPED);
  await pressEnter(pw);
  await waitFor(() => expect(kitShown(page)).toBe(true), 60_000);
  return page;
}

/** What the capture holds: the opened keys and the kit secret (the arrays every end zeroes), and its hold. */
function captured() {
  expect(holds.all).toHaveLength(1);
  const opened = kits.made[0]!.opened as OpenedAccount;
  const kit = kits.made[0]!.kit as FreshKit;
  const { hold } = holds.all[0]! as { hold: KitCaptureHold };
  return { bytes: [...openedBytesOf(opened), kit.secret], hold };
}

/** Each record change the other document made, as the storage event this tab's window gets for it. */
async function deliver(changes: readonly RecordChange[]): Promise<void> {
  for (const c of changes) {
    await act(async () => {
      window.dispatchEvent(new StorageEvent("storage", { key: c.key, oldValue: c.oldValue, newValue: c.newValue }));
    });
  }
  await settle(20);
}

describe("the account live here signs in again in another tab during its unlock-road capture", () => {
  it("unlock, offline copy on: Alice signs in again in the other tab, a new sign-in mark for this tab's own account: the capture ends", async () => {
    const page = await drawUnlockToKit();
    const c = captured();
    expect({ ended: c.hold.ended, password: c.hold.password !== null, zeroed: c.bytes.map(zeros), entered: entry.done }).toEqual({ ended: null, password: true, zeroed: c.bytes.map(() => false), entered: 0 });
    const held = loadSession();
    expect(held?.userId, "the record names Alice").toBe(server.userId);
    const again = await new OtherDocument().run(() => writeAsSignIn({ ...held!, tokens: { accessToken: "a2", refreshToken: "r2" } }));
    expect(again).toHaveLength(1);
    await deliver(again);
    await waitFor(() => expect(c.bytes.map(zeros)).toEqual(c.bytes.map(() => true)), 15_000);
    await settle(20);
    expect({ ended: c.hold.ended, password: c.hold.password, step: kitShown(page), entered: entry.done, vault: vaultShown(page) }).toEqual({
      ended: "sign_out",
      password: null,
      step: false,
      entered: 0,
      vault: false,
    });
  });
});
