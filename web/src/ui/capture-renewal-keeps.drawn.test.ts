import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { act, createElement } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClient, type Tokens } from "../api/client";
import { browserStorage } from "../api/devicesecret";
import { FakeLoginProofs } from "../api/fakeproofs.testkit";
import type { AccountKeysV2 } from "../api/wire";
import { fromB64 } from "../crypto/bytes";
import { NONE } from "../crypto/trust/grammar";
import { kitDisplayForm, kitGroups } from "../crypto/trust/recoverykit";
import { initSodium } from "../crypto/sodium";
import { vector } from "../crypto/trust/vectors";
import type { OpenedAccount } from "../vault/accountopen";
import { openVaultCache } from "../vault/idbcache";
import type { KitCaptureHold } from "../vault/kitcapture";
import type { FreshKit } from "../vault/kitflow";
import { openFromCopy } from "../vault/onboardflow";
import { buildRegistration } from "../vault/registration";
import { App } from "./App";
import { CREATE_ACCOUNT_HERE, KIT_TITLE, SIGN_IN, SIGN_IN_FORGOT } from "./copy";
import { buttonsNamed, click, closePage, draw, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { OtherDocument, type RecordChange, renewalServer, renewOverTheWire, uuidOf } from "./o2renewal.rig.testkit";
import { writeAsSignIn } from "./o2renewal.seam.testkit";
import { createWebContext } from "./opensession";
import { webStorage } from "./restorestop.testkit";
import { clearSession, loadSession, makeClient, saveSession, SESSION_STORAGE_KEY, TAB_TOKENS_KEY } from "./session";

/**
 * A routine renewal of another session in another tab, while this tab runs a kit capture: App drawn whole over the real
 * transport, its gate, the pin store and the real IndexedDB copy, with a server double (the set-up of
 * capture-app-matrix.drawn.test.ts). Bob is signed in in another document (another tab of the same browser: the one
 * localStorage, its own sessionStorage); his renewal there is the real one (his client's 401, the refresh with its mark,
 * the server's new pair through the rotation hook), and each record write it makes reaches this tab as the storage event
 * a browser fires. Rule 1: no renewal ends the capture. Rules 2, 3, 5: every sign-in, a change of account and an older
 * build's record still end it.
 */

/** Every kit a capture made, with the opened account it was made over; and what a sign-up or a kit recovery answers. */
const kits = vi.hoisted(() => ({ made: [] as { opened: unknown; kit: unknown }[] }));
const step = vi.hoisted(() => ({ opened: null as unknown, kit: null as unknown, pin: null as unknown, keys: null as unknown, wrap: null as unknown }));
vi.mock("../vault/kitflow", async (real) => {
  const r = await real<typeof import("../vault/kitflow")>();
  return {
    ...r,
    rotateKit: async (...a: Parameters<typeof r.rotateKit>) => {
      const kit = await r.rotateKit(...a);
      kits.made.push({ opened: a[1], kit });
      return kit;
    },
    verifyKit: async () => ({ kind: "verified", verified: { email: EMAIL, userId: (step.opened as OpenedAccount).userId, ticket: "t", uvk: new Uint8Array(32), pin: step.pin } }),
    commitKitRecovery: async () => ({ kind: "recovered", opened: step.opened, session: { accountKeys: step.keys }, wrap: step.wrap, kit: step.kit }),
  };
});
vi.mock("../vault/onboardflow", async (real) => ({
  ...(await real<typeof import("../vault/onboardflow")>()),
  startSignup: async () => ({ kind: "sent", pin: step.pin }),
  completeSignup: async () => ({
    kind: "registered",
    session: { accountKeys: step.keys },
    opened: step.opened,
    recoverySecret: (step.kit as FreshKit).secret,
    recoveryPieceId: (step.kit as FreshKit).pieceId,
    wrap: step.wrap,
  }),
}));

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

/** The vault's entry runs for real, then waits for [go] before it hands back. */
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
    writeSignupRecovery: async () => "written",
  };
});

const cards = vector("instancecard.json");
const BASE: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
const ORIGIN = "https://vault.example.org";
const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 } as const;
const EMAIL = "alice@example.com";
const TYPED = ["correct", "horse", "Battery", "9", "staple"].join(" ");
const BOB = uuidOf("2");
const CAROL = uuidOf("3");
const FIRST: Tokens = { accessToken: "ab0", refreshToken: "rb0" };
const CONFIRM = "POST /api/v1/recovery/self/confirm";
const rules = {
  minVersion: {}, kdfParams: KDF, autoLockSeconds: 300, clipboardClearSeconds: 30, offlineCacheAllowed: true, sessionAccessTtlSeconds: 3600, sessionRefreshTtlDays: 30,
  attachmentMaxBytes: 1_000_000, itemAttachmentsMaxBytes: 4_000_000, serverTime: Date.now(), signup: { mode: "open", full: false, powBits: 0, ageConfirmRequired: false }, totpRequired: false,
};

const server = {
  keys: null as AccountKeysV2 | null,
  userId: "",
  authPub: null as Uint8Array | null,
  proofs: new FakeLoginProofs(ORIGIN),
  traffic: [] as string[],
  /** A route whose answer waits until the cell gives it; the request's own signal still ends it. */
  hold: null as { route: string; answer: Promise<{ status: number; body: unknown }> } | null,
  holdReached: 0,
  holdEnded: false,
  /** Bob's side of his renewals. */
  renewal: renewalServer(FIRST.refreshToken),
};

function install(): void {
  vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
    const route = `${init?.method ?? "GET"} ${new URL(url, ORIGIN).pathname}`;
    server.traffic.push(route);
    const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
    const renewed = server.renewal.answer(route, init);
    if (renewed !== null) return renewed;
    const held = server.hold;
    if (held !== null && route === held.route) {
      server.holdReached += 1;
      const a = await new Promise<{ status: number; body: unknown }>((resolve, reject) => {
        const signal = init?.signal;
        const end = () => {
          server.holdEnded = true;
          reject(signal?.reason ?? new DOMException("aborted", "AbortError"));
        };
        if (signal?.aborted) return end();
        signal?.addEventListener("abort", end, { once: true });
        void held.answer.then(resolve);
      });
      return json(a.body, a.status);
    }
    if (route === "GET /api/v1/instance") return json({ cards: BASE.slice(0, 2), rotations: [] });
    if (route === "GET /api/v1/client-policy") return json({ ...rules, serverTime: Date.now() });
    if (route === "GET /api/v1/account/keys") return json(server.keys ?? {});
    if (route === "POST /api/v1/account/challenge") return json({ nonce: "A".repeat(43), expiresAt: Date.now() + 60_000 });
    if (route === "PUT /api/v1/recovery/self-setup") return json({ pieceId: "piece-1" });
    if (route === "POST /api/v1/signup/verify") return json({ signupTicket: "A".repeat(43), expiresAt: Date.now() + 600_000 });
    if (route === "POST /api/v1/auth/prelogin" && server.keys !== null) return json(server.proofs.prelogin({ kdfSalt: server.keys.kdfSalt, kdfParams: server.keys.kdfParams }));
    if (route === "POST /api/v1/auth/login" && server.keys !== null) {
      const v = server.proofs.checkLogin(init, server.authPub);
      if (!v.ok) return json({ error: v.error }, v.status);
      return json({ userId: server.userId, deviceId: uuidOf("d"), accessToken: "QUFBQQ", refreshToken: "UlJSUg", accountKeys: server.keys, role: "member", totpEnrolled: false, mustEnrollTotp: false });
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
 * A browser that has trusted this server's card, and Alice's account at the server, her kit never confirmed. [kept]: her
 * session kept here with the offline copy on and her keys in it (the unlock road); otherwise no session (the first screen).
 */
async function aliceAccount(kept: boolean): Promise<void> {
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
  step.opened = copy.opened;
  step.keys = keys;
  step.wrap = copy.wrap;
  step.pin = { ...ctx.pins.pinFor(ORIGIN)!, recoveryFp: NONE };
  step.kit = { secret: new Uint8Array(32).map((_, i) => i + 7), pieceId: "piece-1" } satisfies FreshKit;
  if (!kept) return;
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
let otherTab: BroadcastChannel | null = null;

beforeAll(async () => {
  await initSodium();
  openPage();
});
beforeEach(() => {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  kits.made = [];
  holds.all = [];
  entry.go = Promise.resolve();
  entry.done = 0;
  server.keys = null;
  server.authPub = null;
  server.traffic = [];
  server.hold = null;
  server.holdReached = 0;
  server.holdEnded = false;
  server.renewal = renewalServer(FIRST.refreshToken);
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

async function drawApp(kept: boolean): Promise<HTMLElement> {
  await aliceAccount(kept);
  openPage().history.replaceState(null, "", "/");
  const app = await draw(createElement(App));
  drawn.push(app);
  return app.page;
}

async function signInToKit(page: HTMLElement): Promise<void> {
  await waitFor(() => expect(buttonsNamed(page, SIGN_IN).length).toBeGreaterThan(0));
  await click(buttonsNamed(page, SIGN_IN)[0]!);
  await type(page.querySelector("input[type=email]") as HTMLInputElement, EMAIL);
  const pw = page.querySelector("input[type=password]") as HTMLInputElement;
  await type(pw, TYPED);
  await pressEnter(pw);
  await waitFor(() => expect(kitShown(page)).toBe(true), 60_000);
}

async function unlockToKit(page: HTMLElement): Promise<void> {
  await waitFor(() => expect(page.querySelector('input[type="password"]')).not.toBeNull());
  const pw = page.querySelector('input[type="password"]') as HTMLInputElement;
  await type(pw, TYPED);
  await pressEnter(pw);
  await waitFor(() => expect(kitShown(page)).toBe(true), 60_000);
}

async function signUpToKit(page: HTMLElement): Promise<void> {
  await waitFor(() => expect(buttonsNamed(page, CREATE_ACCOUNT_HERE).length).toBe(1));
  await click(buttonsNamed(page, CREATE_ACCOUNT_HERE)[0]!);
  const email = page.querySelector("input[type=email]") as HTMLInputElement;
  await type(email, EMAIL);
  await pressEnter(email);
  await waitFor(() => expect(page.querySelector("input[autocomplete=one-time-code]")).not.toBeNull());
  const code = page.querySelector("input[autocomplete=one-time-code]") as HTMLInputElement;
  await type(code, "123456");
  await pressEnter(code);
  await waitFor(() => expect(page.querySelectorAll("input[type=password]")).toHaveLength(2));
  await type(page.querySelector("input[autocomplete=name]") as HTMLInputElement, "Alice");
  const [pw, again] = [...page.querySelectorAll("input[type=password]")] as HTMLInputElement[];
  await type(pw!, TYPED);
  await type(again!, TYPED);
  await pressEnter(again);
  await waitFor(() => expect(kitShown(page)).toBe(true));
}

async function recoverToKit(page: HTMLElement): Promise<void> {
  await waitFor(() => expect(buttonsNamed(page, SIGN_IN).length).toBeGreaterThan(0));
  await click(buttonsNamed(page, SIGN_IN)[0]!);
  await click(buttonsNamed(page, SIGN_IN_FORGOT)[0]!);
  await type(page.querySelector("textarea") as unknown as HTMLInputElement, kitDisplayForm(new Uint8Array(32).map((_, i) => i + 40)));
  await type(page.querySelector("input[type=email]") as HTMLInputElement, EMAIL);
  await click(buttonsNamed(page, "Continue")[0]!);
  await click(buttonsNamed(page, "Continue")[0]!);
  await waitFor(() => expect(page.querySelectorAll("input[type=password]")).toHaveLength(2));
  const [pw, again] = [...page.querySelectorAll("input[type=password]")] as HTMLInputElement[];
  await type(pw!, TYPED);
  await type(again!, TYPED);
  await pressEnter(again);
  await waitFor(() => expect(kitShown(page)).toBe(true));
}

async function confirmTheKit(page: HTMLElement, secret: Uint8Array): Promise<void> {
  await click(buttonsNamed(page, "I've saved it")[0]!);
  await settle();
  const groups = kitGroups(secret);
  for (const label of [...page.querySelectorAll("label")]) {
    const m = /^Group (\d+)$/.exec(label.textContent ?? "");
    if (!m) continue;
    await type(page.querySelector(`#${CSS.escape(label.htmlFor)}`) as HTMLInputElement, groups[Number(m[1]) - 1]!);
  }
  await click(buttonsNamed(page, "Confirm")[0]!);
  await settle();
}

type Screen = "sign-in" | "unlock" | "sign-up" | "kit recovery";
type Copy = "on" | "off";
const SCREENS: [Screen, (page: HTMLElement) => Promise<void>][] = [
  ["sign-in", signInToKit],
  ["unlock", unlockToKit],
  ["sign-up", signUpToKit],
  ["kit recovery", recoverToKit],
];

/** What the capture holds: the opened keys and the kit secret (the arrays every end zeroes), its hold, the secret's copy. */
function captured(screen: Screen) {
  expect(holds.all).toHaveLength(1);
  const madeHere = screen === "sign-in" || screen === "unlock";
  const opened = (madeHere ? kits.made[0]!.opened : step.opened) as OpenedAccount;
  const kit = (madeHere ? kits.made[0]!.kit : step.kit) as FreshKit;
  const { hold } = holds.all[0]! as { hold: KitCaptureHold };
  const keys = openedBytesOf(opened);
  return { keys, bytes: [...keys, kit.secret], hold, secret: kit.secret.slice() };
}
type Captured = ReturnType<typeof captured>;

/** Each record change the other document made, as the storage event this tab's window gets for it. */
async function deliver(changes: readonly RecordChange[]): Promise<void> {
  for (const c of changes) {
    await act(async () => {
      window.dispatchEvent(new StorageEvent("storage", { key: c.key, oldValue: c.oldValue, newValue: c.newValue }));
    });
  }
  await settle(20);
}

const bobAt = (tokens: Tokens | null) => ({ baseUrl: ORIGIN, userId: BOB, personalVaultId: "v-b", email: "bob@example.com", tokens });

/** Bob signs in in the other document (his sign-in's real write), with or without the offline copy there. */
async function bobSignsIn(doc: OtherDocument, copy: Copy, tokens: Tokens = FIRST): Promise<void> {
  if (copy === "on") {
    localStorage.setItem(`andvari.cacheOptIn.${BOB}`, "1");
    localStorage.setItem(`andvari.cacheConsentMigrated.${BOB}`, "1");
  }
  server.renewal = renewalServer(tokens.refreshToken);
  const changes = await doc.run(() => writeAsSignIn(bobAt(tokens)));
  expect(changes).toHaveLength(1);
  await deliver(changes);
}

/** Bob's routine renewal in the other document, over the wire; every record write it made reaches this tab. */
async function bobRenews(doc: OtherDocument): Promise<void> {
  const before = server.renewal.state.rotations;
  const changes = await doc.run(() => renewOverTheWire(ORIGIN));
  expect({ renewed: server.renewal.state.rotations - before, refused: server.renewal.state.refused, heard: changes.length >= 2 }).toEqual({ renewed: 1, refused: 0, heard: true });
  await deliver(changes);
}

/** The capture stands: not ended, its password held, its keys and kit secret as they were, its step on screen. */
function expectKept(page: HTMLElement, c: Captured, onScreen = true): void {
  expect({ ended: c.hold.ended, password: c.hold.password !== null, zeroed: c.bytes.map(zeros), step: onScreen ? kitShown(page) : true, entered: entry.done }).toEqual({
    ended: null,
    password: true,
    zeroed: c.bytes.map(() => false),
    step: true,
    entered: 0,
  });
}

/**
 * The capture ended as at a sign-out (or, for a lock in another tab, as at a lock): its arrays zeros, its password
 * dropped, its step gone, no entry, no vault.
 */
async function expectEnded(page: HTMLElement, c: Captured, kind: "sign_out" | "lock" = "sign_out"): Promise<void> {
  await waitFor(() => expect(c.bytes.map(zeros)).toEqual(c.bytes.map(() => true)), 15_000);
  await settle(20);
  expect({ ended: c.hold.ended, password: c.hold.password, step: kitShown(page), entered: entry.done, vault: vaultShown(page) }).toEqual({
    ended: kind,
    password: null,
    step: false,
    entered: 0,
    vault: false,
  });
}

/** The capture runs to its end: the kit confirmed, the vault opens, the hold used. */
async function runsToTheVault(page: HTMLElement, c: Captured, confirmed = false): Promise<void> {
  if (!confirmed) await confirmTheKit(page, c.secret);
  await waitFor(() => expect(vaultShown(page)).toBe(true), 60_000);
  expect(c.hold.ended).toBe("used");
}

async function lockInAnotherTab(): Promise<void> {
  const listener = new BroadcastChannel("andvari-lock");
  const heard = new Promise<void>((resolve) => (listener.onmessage = () => resolve()));
  otherTab = new BroadcastChannel("andvari-lock");
  otherTab.postMessage("locked");
  await heard;
  listener.close();
  await settle(20);
}

describe("rule 1: Bob's renewal in another tab while the kit is on show keeps the capture", () => {
  for (const [screen, toKit] of SCREENS) {
    for (const copy of ["on", "off"] as Copy[]) {
      it(`${screen}, Bob's offline copy ${copy}: the capture stays, the step stays on screen, and the kit's confirmation opens the vault`, async () => {
        const page = await drawApp(screen === "unlock");
        const doc = new OtherDocument();
        await bobSignsIn(doc, copy); // before this tab's capture began: nothing to end yet
        await toKit(page);
        const c = captured(screen);
        expectKept(page, c);
        await bobRenews(doc);
        expectKept(page, c);
        await bobRenews(doc);
        expectKept(page, c);
        await runsToTheVault(page, c);
      }, 120_000);
    }
  }
});

describe("rule 1: Bob's renewal while the kit's confirmation is on its way, right before the entry, keeps the capture", () => {
  for (const [screen, toKit] of SCREENS.filter(([s]) => s === "sign-in" || s === "unlock")) {
    for (const copy of ["on", "off"] as Copy[]) {
      it(`${screen}, Bob's offline copy ${copy}: the confirmation is not stopped, the keys stay, and the entry opens the vault`, async () => {
        let answer: (a: { status: number; body: unknown }) => void = () => {};
        server.hold = { route: CONFIRM, answer: new Promise((resolve) => (answer = resolve)) };
        const page = await drawApp(screen === "unlock");
        const doc = new OtherDocument();
        await bobSignsIn(doc, copy);
        await toKit(page);
        const c = captured(screen);
        await confirmTheKit(page, c.secret);
        await waitFor(() => expect(server.holdReached).toBe(1), 15_000);
        await bobRenews(doc);
        expect({ ended: c.hold.ended, password: c.hold.password !== null, keys: c.keys.map(zeros), stopped: server.holdEnded, entered: entry.done }).toEqual({
          ended: null,
          password: true,
          keys: [false, false, false, false],
          stopped: false,
          entered: 0,
        });
        await act(async () => answer({ status: 200, body: {} }));
        await runsToTheVault(page, c, true);
      }, 120_000);
    }
  }
});

describe("control: once the entry has written its own record, Bob's renewal hook writes nothing", () => {
  it("sign-in, Bob's offline copy on: his client renews after the entry's record write; the record stays the entry's, no event, and the vault opens", async () => {
    let go: () => void = () => {};
    entry.go = new Promise<void>((resolve) => (go = resolve));
    const page = await drawApp(false);
    const doc = new OtherDocument();
    await bobSignsIn(doc, "on");
    const bob = { client: null as ApiClient | null };
    await doc.run(() => {
      bob.client = makeClient(loadSession(), ORIGIN);
    });
    await signInToKit(page);
    const c = captured("sign-in");
    await confirmTheKit(page, c.secret);
    await waitFor(() => expect(entry.done).toBe(1), 60_000);
    const written = localStorage.getItem(SESSION_STORAGE_KEY);
    expect(JSON.parse(written ?? "null")?.userId).toBe(server.userId);
    const changes = await doc.run(() => bob.client!.setTokens({ accessToken: "ab5", refreshToken: "rb5" }));
    expect({ changes, record: localStorage.getItem(SESSION_STORAGE_KEY) }).toEqual({ changes: [], record: written });
    await act(async () => go());
    await runsToTheVault(page, c, true);
  }, 120_000);
});

describe("rule 2: every sign-in still ends it", () => {
  for (const copy of ["on", "off"] as Copy[]) {
    it(`sign-in, Bob's offline copy ${copy}: Bob signs in again in the other tab and the server serves the very same answer: the capture ends`, async () => {
      const page = await drawApp(false);
      const doc = new OtherDocument();
      await bobSignsIn(doc, copy);
      await signInToKit(page);
      const c = captured("sign-in");
      await deliver(await doc.run(() => writeAsSignIn(bobAt(FIRST))));
      await expectEnded(page, c);
    }, 120_000);
  }

  type Then = "Bob signs in again" | "another account signs in" | "a sign-out in another tab" | "a lock in another tab" | "a record this build cannot read";
  const THEN: Then[] = ["Bob signs in again", "another account signs in", "a sign-out in another tab", "a lock in another tab", "a record this build cannot read"];
  async function afterwards(road: Then, doc: OtherDocument): Promise<void> {
    switch (road) {
      case "Bob signs in again":
        return deliver(await doc.run(() => writeAsSignIn(bobAt({ accessToken: "ab9", refreshToken: "rb9" }))));
      case "another account signs in":
        return deliver(await doc.run(() => writeAsSignIn({ ...bobAt({ accessToken: "ac0", refreshToken: "rc0" }), userId: CAROL, personalVaultId: "v-c", email: "carol@example.com" })));
      case "a sign-out in another tab":
        return deliver(await doc.run(() => clearSession()));
      case "a lock in another tab":
        return lockInAnotherTab();
      case "a record this build cannot read":
        return deliver(await doc.run(() => localStorage.setItem(SESSION_STORAGE_KEY, JSON.stringify({ ...JSON.parse(localStorage.getItem(SESSION_STORAGE_KEY)!), isAdmin: false }))));
    }
  }
  for (const road of THEN) {
    it(`sign-in, Bob's offline copy off: a renewal keeps the capture, then ${road}: it ends`, async () => {
      const page = await drawApp(false);
      const doc = new OtherDocument();
      await bobSignsIn(doc, "off");
      await signInToKit(page);
      const c = captured("sign-in");
      await bobRenews(doc);
      expectKept(page, c);
      await afterwards(road, doc);
      await expectEnded(page, c, road === "a lock in another tab" ? "lock" : "sign_out");
    }, 120_000);
  }

  it("unlock, Bob's offline copy on: a renewal keeps the capture, then Bob signs in again: it ends", async () => {
    const page = await drawApp(true);
    const doc = new OtherDocument();
    await bobSignsIn(doc, "on");
    await unlockToKit(page);
    const c = captured("unlock");
    await bobRenews(doc);
    expectKept(page, c);
    await afterwards("Bob signs in again", doc);
    await expectEnded(page, c);
  }, 120_000);
});

describe("rule 3: a write that changes the account the record names is never a renewal", () => {
  it("sign-in, Bob's offline copy on: the record rewritten to name another account, every other field (any mark included) copied from Bob's: the capture ends", async () => {
    const page = await drawApp(false);
    const doc = new OtherDocument();
    await bobSignsIn(doc, "on");
    await signInToKit(page);
    const c = captured("sign-in");
    const renamed = { ...JSON.parse(localStorage.getItem(SESSION_STORAGE_KEY)!), userId: CAROL, email: "carol@example.com", w: "w2" };
    await deliver(await doc.run(() => localStorage.setItem(SESSION_STORAGE_KEY, JSON.stringify(renamed))));
    await expectEnded(page, c);
  }, 120_000);
});

describe("rule 5: Bob's record as an older build of this release line wrote it (no mark), then his renewal: the capture ends", () => {
  for (const copy of ["on", "off"] as Copy[]) {
    it(`sign-in, Bob's offline copy ${copy}: fail toward ending`, async () => {
      const page = await drawApp(false);
      const doc = new OtherDocument();
      if (copy === "on") {
        localStorage.setItem(`andvari.cacheOptIn.${BOB}`, "1");
        localStorage.setItem(`andvari.cacheConsentMigrated.${BOB}`, "1");
      }
      const older = await doc.run(() => {
        localStorage.setItem(SESSION_STORAGE_KEY, JSON.stringify({ ...bobAt(copy === "on" ? FIRST : null), w: "w-old" }));
        if (copy === "off") sessionStorage.setItem(TAB_TOKENS_KEY, JSON.stringify({ tabId: "t-old", userId: BOB, tokens: FIRST }));
      });
      await deliver(older);
      await signInToKit(page);
      const c = captured("sign-in");
      await bobRenews(doc);
      await expectEnded(page, c);
    }, 120_000);
  }
});
