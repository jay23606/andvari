import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { act, createElement } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClient } from "../api/client";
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
import { DELETION_MOST_LIKELY_DONE } from "./account-delete";
import { App } from "./App";
import { CREATE_ACCOUNT_HERE, KIT_TITLE, SIGN_IN, SIGN_IN_FORGOT } from "./copy";
import { buttonsNamed, click, closePage, draw, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { createWebContext } from "./opensession";
import { webStorage } from "./restorestop.testkit";
import { loadSession, saveSession, SESSION_STORAGE_KEY } from "./session";

/** The flows' own sessions a way out asked to end, counted, each still ended by tabsession's own call. */
const flows = vi.hoisted(() => ({ ended: 0 }));
vi.mock("./tabsession", async (real) => {
  const m = await real<typeof import("./tabsession")>();
  return {
    ...m,
    abandonSignIn: (...a: Parameters<typeof m.abandonSignIn>) => {
      flows.ended += 1;
      return m.abandonSignIn(...a);
    },
  };
});

/**
 * Every kit a capture made, with the opened account it was made over; and the account a sign-up registers or a kit
 * recovery commits (real keys, opened from the registration), which those two answer at once.
 */
const kits = vi.hoisted(() => ({ made: [] as { opened: unknown; kit: unknown }[] }));
const step = vi.hoisted(() => ({ opened: null as unknown, kit: null as unknown, pin: null as unknown, keys: null as unknown, wrap: null as unknown }));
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

/** Every kit capture hold made, with the sign copy it holds, so the test reads its end and its bytes. */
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

/** The vault's entry runs for real, then waits for [go] before it hands back (an end elsewhere lands meanwhile). */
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

/** The vault's own wipe at a lock (and at a stopped entry), counted, each still run by lockwipe's own call. */
const wipes = vi.hoisted(() => ({ count: 0 }));
vi.mock("../vault/lockwipe", async (real) => {
  const m = await real<typeof import("../vault/lockwipe")>();
  return {
    ...m,
    wipeAtLock: (...a: Parameters<typeof m.wipeAtLock>) => {
      wipes.count += 1;
      return m.wipeAtLock(...a);
    },
  };
});

/**
 * The capture matrix's App-whole cells: App drawn whole over the real transport, its gate, the pin store and the real
 * IndexedDB copy, with a server double, and each end arriving by its real road (a lock announced on App's lock channel by
 * another tab, a sign-out in another tab as the session record's removal, App's own Lock in the open vault).
 * The sign-in road is a real sign-in (prelogin and login with its proof checked); the unlock road is the unlock card of a
 * kept session; the sign-up and the kit recovery answer at once with real keys, so the real entry opens a real vault.
 */
const cards = vector("instancecard.json");
const BASE: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
const ORIGIN = "https://vault.example.org";
const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 } as const;
const EMAIL = "alice@example.org";
const TYPED = "correct horse Battery 9 staple";
const rules = {
  minVersion: {}, kdfParams: KDF, autoLockSeconds: 300, clipboardClearSeconds: 30, offlineCacheAllowed: true, sessionAccessTtlSeconds: 3600, sessionRefreshTtlDays: 30,
  attachmentMaxBytes: 1_000_000, itemAttachmentsMaxBytes: 4_000_000, serverTime: Date.now(), signup: { mode: "open", full: false, powBits: 0, ageConfirmRequired: false }, totpRequired: false,
};

/** The server double: what it serves for the account set up by the cell. */
const server = {
  keys: null as AccountKeysV2 | null,
  userId: "",
  authPub: null as Uint8Array | null,
  proofs: new FakeLoginProofs(ORIGIN),
  traffic: [] as string[],
  /** Routes answered 401 with the server's envelope (a refresh among them is the server's refusal). */
  refuse: new Set<string>(),
  /** The policy's KDF cost from now on (a stronger one makes the entry's quiet re-key due). */
  policyKdf: KDF as typeof KDF | { v: 1; alg: "argon2id13"; ops: number; memBytes: number },
  /** A route whose answer waits until the cell gives it (a request left in flight); the request's own signal still ends it. */
  hold: null as { route: string; answer: Promise<{ status: number; body: unknown }> } | null,
  /** How many requests reached the held route, and whether the held one was ended by its signal. */
  holdReached: 0,
  holdEnded: false,
};

function install(): void {
  vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
    const route = `${init?.method ?? "GET"} ${new URL(url, ORIGIN).pathname}`;
    server.traffic.push(route);
    const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
    if (server.refuse.has(route)) return json({ error: "unauthorized", message: "no" }, 401);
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
    if (route === "GET /api/v1/account/delete/preview") return json({ blockers: [], deletedVaults: [], leftVaults: [], memberships: [], totpRequired: false });
    if (route === "GET /api/v1/instance") return json({ cards: BASE.slice(0, 2), rotations: [] });
    if (route === "GET /api/v1/client-policy") return json({ ...rules, kdfParams: server.policyKdf, serverTime: Date.now() });
    if (route === "GET /api/v1/account/keys") return json(server.keys ?? {});
    if (route === "POST /api/v1/account/challenge") return json({ nonce: "A".repeat(43), expiresAt: Date.now() + 60_000 });
    if (route === "PUT /api/v1/recovery/self-setup") return json({ pieceId: "piece-1" });
    if (route === "POST /api/v1/signup/verify") return json({ signupTicket: "A".repeat(43), expiresAt: Date.now() + 600_000 });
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
  // The sign-up's and the kit recovery's answer: the same account, its keys opened from the password.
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

type Fiber = { type: unknown; memoizedState: unknown; child: Fiber | null; sibling: Fiber | null };

/** The typed password in any state hook of the drawn tree or in a field. */
function passwordHeld(page: HTMLElement): boolean {
  const key = Object.keys(page).find((k) => k.startsWith("__reactContainer$"));
  const root = key === undefined ? null : (page as unknown as Record<string, { stateNode: { current: Fiber } } | null>)[key];
  const all: Fiber[] = [];
  const walk = (f: Fiber | null) => {
    for (let n = f; n !== null; n = n.sibling) {
      all.push(n);
      walk(n.child);
    }
  };
  if (root != null) walk(root.stateNode.current);
  type Hook = { memoizedState: unknown; next: Hook | null };
  for (const f of all) {
    if (typeof f.type !== "function") continue;
    for (let h = f.memoizedState as Hook | null; h !== null && typeof h === "object" && "next" in h; h = h.next) {
      if (typeof h.memoizedState === "string" && h.memoizedState.includes(TYPED)) return true;
    }
  }
  return [...page.querySelectorAll("input")].some((i) => (i as HTMLInputElement).value.includes(TYPED));
}

const zeros = (a: Uint8Array) => a.every((x) => x === 0);
const kitShown = (page: HTMLElement) => (page.textContent ?? "").includes(KIT_TITLE) || page.querySelector(".kit-document") !== null;
const vaultShown = (page: HTMLElement) => buttonsNamed(page, "Lock").length > 0;
const waitFor = (holds: () => void, timeout = 30_000) => vi.waitFor(holds, { timeout, interval: 10 });
const openedBytesOf = (o: OpenedAccount): Uint8Array[] => [o.uvk, o.identity.privateKey, o.signing.privateKey, o.personalVk!];

let drawn: Drawn[] = [];
let otherTab: BroadcastChannel | null = null;

beforeAll(async () => {
  await initSodium();
  openPage();
});
beforeEach(() => {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  flows.ended = 0;
  kits.made = [];
  holds.all = [];
  entry.go = Promise.resolve();
  entry.done = 0;
  prover.started = 0;
  prover.go = Promise.resolve();
  wipes.count = 0;
  server.keys = null;
  server.authPub = null;
  server.traffic = [];
  server.refuse = new Set();
  server.policyKdf = KDF;
  server.hold = null;
  server.holdReached = 0;
  server.holdEnded = false;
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

/** A real sign-in from the first screen: the address and the password typed into the sign-in form, up to the kit. */
async function signInToKit(page: HTMLElement): Promise<void> {
  await waitFor(() => expect(buttonsNamed(page, SIGN_IN).length).toBeGreaterThan(0));
  await click(buttonsNamed(page, SIGN_IN)[0]!);
  await type(page.querySelector("input[type=email]") as HTMLInputElement, EMAIL);
  const pw = page.querySelector("input[type=password]") as HTMLInputElement;
  await type(pw, TYPED);
  await pressEnter(pw);
  await waitFor(() => expect(kitShown(page)).toBe(true), 60_000);
}

/** The unlock card of the kept session: the password typed, up to the kit. */
async function unlockToKit(page: HTMLElement): Promise<void> {
  await waitFor(() => expect(page.querySelector('input[type="password"]')).not.toBeNull());
  const pw = page.querySelector('input[type="password"]') as HTMLInputElement;
  await type(pw, TYPED);
  await pressEnter(pw);
  await waitFor(() => expect(kitShown(page)).toBe(true), 60_000);
}

/** The sign-up walked through App up to its kit step. */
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

/** The kit recovery walked through App up to its kit step. */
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

/** The kit saved, typed back and confirmed. */
async function confirmTheKit(page: HTMLElement, secret: Uint8Array): Promise<void> {
  await click(buttonsNamed(page, "I've saved it")[0]!);
  await settle();
  const all = kitGroups(secret);
  for (const label of [...page.querySelectorAll("label")]) {
    const m = /^Group (\d+)$/.exec(label.textContent ?? "");
    if (!m) continue;
    await type(page.querySelector(`#${CSS.escape(label.htmlFor)}`) as HTMLInputElement, all[Number(m[1]) - 1]!);
  }
  await click(buttonsNamed(page, "Confirm")[0]!);
  await settle();
}

/** A lock announced by another tab; a third tab hears the same message, and once it has, this tab's App has had it too. */
async function lockInAnotherTab(): Promise<void> {
  const listener = new BroadcastChannel("andvari-lock");
  const heard = new Promise<void>((resolve) => (listener.onmessage = () => resolve()));
  otherTab = new BroadcastChannel("andvari-lock");
  otherTab.postMessage("locked");
  await heard;
  listener.close();
  await settle(20);
}

/** A sign-out in another tab: the session record's removal reaches this tab as a storage event. */
async function signOutInAnotherTab(): Promise<void> {
  const old = localStorage.getItem(SESSION_STORAGE_KEY);
  localStorage.removeItem(SESSION_STORAGE_KEY);
  await act(async () => {
    window.dispatchEvent(new StorageEvent("storage", { key: SESSION_STORAGE_KEY, oldValue: old, newValue: null }));
  });
}

/** The bytes a capture holds on the sign-in and the unlock road: the opened keys, the kit secret and the sign copy. */
function captureBytes(): { bytes: Uint8Array[]; hold: KitCaptureHold; secret: Uint8Array } {
  expect(kits.made).toHaveLength(1);
  expect(holds.all).toHaveLength(1);
  const { opened, kit } = kits.made[0]! as { opened: OpenedAccount; kit: FreshKit };
  const { hold, copy } = holds.all[0]! as { hold: KitCaptureHold; copy: Uint8Array };
  return { bytes: [...openedBytesOf(opened), kit.secret, copy], hold, secret: kit.secret.slice() };
}

type Road = "lock in another tab" | "sign-out in another tab";
type Phase = "kit on show" | "during enter";

describe("App whole: the sign-in road's capture ends by another tab's lock and sign-out", () => {
  for (const road of ["lock in another tab", "sign-out in another tab"] as Road[]) {
    for (const phase of ["kit on show", "during enter"] as Phase[]) {
      it(`sign-in: ${road} x ${phase}: arrays zero, password dropped, no vault, no saved record, the sign-in ended once`, async () => {
        let go: () => void = () => {};
        if (phase === "during enter") entry.go = new Promise<void>((resolve) => (go = resolve));
        const page = await drawApp(false);
        await signInToKit(page);
        const { bytes, hold, secret } = captureBytes();
        expect(bytes.slice(0, 5).some(zeros)).toBe(false);
        if (phase === "during enter") {
          await confirmTheKit(page, secret);
          await waitFor(() => expect(entry.done).toBe(1), 60_000);
          expect(bytes.slice(0, 4).some(zeros)).toBe(false);
        }
        if (road === "lock in another tab") await lockInAnotherTab();
        else await signOutInAnotherTab();
        if (phase === "during enter") await act(async () => go());
        await waitFor(() => expect(bytes.map(zeros)).toEqual([true, true, true, true, true, true]), 15_000);
        await settle(20);
        expect({
          zeroed: bytes.map(zeros),
          password: passwordHeld(page),
          heldPassword: hold.password,
          vault: vaultShown(page),
          kitShown: kitShown(page),
          record: loadSession(),
          flows: flows.ended,
        }).toEqual({ zeroed: [true, true, true, true, true, true], password: false, heldPassword: null, vault: false, kitShown: false, record: null, flows: 1 });
      }, 120_000);
    }
  }
});

/**
 * A refused refresh on the sign-in road: the welcome screen holds no session of App's, so the end comes through App's
 * onRefreshRefused / onRevoked, which must reach the capture before anything else (no account is live here yet).
 */
describe("App whole: a refused refresh ends the sign-in road's capture", () => {
  const REFRESH = "POST /api/v1/auth/refresh";
  it("sign-in: kit on show, the confirm gets 401 and the refresh is refused: arrays zero, password dropped, no vault", async () => {
    const page = await drawApp(false);
    await signInToKit(page);
    const { bytes, hold, secret } = captureBytes();
    expect(bytes.slice(0, 5).some(zeros)).toBe(false);
    server.refuse = new Set(["POST /api/v1/recovery/self/confirm", REFRESH]);
    await confirmTheKit(page, secret);
    await waitFor(() => expect(server.traffic).toContain(REFRESH), 15_000);
    await waitFor(() => expect(bytes.map(zeros)).toEqual([true, true, true, true, true, true]), 15_000);
    await settle(20);
    expect({
      zeroed: bytes.map(zeros),
      password: passwordHeld(page),
      heldPassword: hold.password,
      vault: vaultShown(page),
      record: loadSession(),
      flows: flows.ended,
    }).toEqual({ zeroed: [true, true, true, true, true, true], password: false, heldPassword: null, vault: false, record: null, flows: 1 });
  }, 120_000);

  it("sign-in: during enter, the re-key challenge gets 401 and the refresh is refused: no vault on the ended session", async () => {
    const page = await drawApp(false);
    await signInToKit(page);
    const { bytes, hold, secret } = captureBytes();
    server.policyKdf = { ...KDF, ops: 4 };
    server.refuse = new Set(["POST /api/v1/account/challenge", REFRESH]);
    await confirmTheKit(page, secret);
    await waitFor(() => expect(entry.done).toBe(1), 60_000);
    await waitFor(() => expect(bytes.map(zeros)).toEqual([true, true, true, true, true, true]), 15_000);
    await settle(20);
    expect({
      challenged: server.traffic.includes("POST /api/v1/account/challenge"),
      refreshed: server.traffic.includes(REFRESH),
      zeroed: bytes.map(zeros),
      password: passwordHeld(page),
      heldPassword: hold.password,
      vault: vaultShown(page),
      record: loadSession(),
      flows: flows.ended,
    }).toEqual({ challenged: true, refreshed: true, zeroed: [true, true, true, true, true, true], password: false, heldPassword: null, vault: false, record: null, flows: 1 });
  }, 120_000);
});

/**
 * The welcome phase's own cells for two ends drawn elsewhere only on the unlock card: another account signed in in another
 * document while the sign-in screen's kit is on show, and an end while the sign-in screen's capture proof is being derived.
 */
describe("App whole: the sign-in screen's capture and the ends drawn on the unlock card", () => {
  it("sign-in: another account saved in another document (no pair in its record): arrays zero, no vault, its record left as written", async () => {
    const page = await drawApp(false);
    await signInToKit(page);
    const { bytes, hold } = captureBytes();
    expect(bytes.slice(0, 5).some(zeros)).toBe(false);
    const old = localStorage.getItem(SESSION_STORAGE_KEY);
    const bobRecord = JSON.stringify({ baseUrl: ORIGIN, userId: "33333333-3333-4333-8333-333333333333", personalVaultId: "v-b", email: "bob@example.org", tokens: null });
    localStorage.setItem(SESSION_STORAGE_KEY, bobRecord);
    await act(async () => {
      window.dispatchEvent(new StorageEvent("storage", { key: SESSION_STORAGE_KEY, oldValue: old, newValue: bobRecord }));
    });
    await waitFor(() => expect(bytes.map(zeros)).toEqual([true, true, true, true, true, true]), 15_000);
    await settle(20);
    expect({
      zeroed: bytes.map(zeros),
      password: passwordHeld(page),
      heldPassword: hold.password,
      vault: vaultShown(page),
      kitShown: kitShown(page),
      entered: entry.done,
      record: localStorage.getItem(SESSION_STORAGE_KEY),
    }).toEqual({ zeroed: [true, true, true, true, true, true], password: false, heldPassword: null, vault: false, kitShown: false, entered: 0, record: bobRecord });
  }, 120_000);

  for (const road of ["lock in another tab", "sign-out in another tab"] as Road[]) {
    it(`sign-in: ${road} while the capture's proof is being derived: no kit is made, no entry runs, no vault`, async () => {
      let derive: () => void = () => {};
      prover.go = new Promise<void>((resolve) => (derive = resolve));
      const page = await drawApp(false);
      await waitFor(() => expect(buttonsNamed(page, SIGN_IN).length).toBeGreaterThan(0));
      await click(buttonsNamed(page, SIGN_IN)[0]!);
      await type(page.querySelector("input[type=email]") as HTMLInputElement, EMAIL);
      const pw = page.querySelector("input[type=password]") as HTMLInputElement;
      await type(pw, TYPED);
      await pressEnter(pw);
      await waitFor(() => expect(prover.started).toBe(1), 60_000);
      if (road === "lock in another tab") await lockInAnotherTab();
      else await signOutInAnotherTab();
      await settle(20);
      await act(async () => derive());
      await settle(40);
      expect({ kits: kits.made.length, kitShown: kitShown(page), entered: entry.done, vault: vaultShown(page), password: passwordHeld(page) }).toEqual({
        kits: 0, kitShown: false, entered: 0, vault: false, password: false,
      });
    }, 120_000);
  }
});

/**
 * A refused refresh on the unlock card: the card holds the kept session, so the end comes through the transport's
 * onRefreshRefused into App's onRevoked, which ends the capture before the deletion watch can hold or drop the end.
 */
describe("App whole: a refused refresh ends the unlock card's capture", () => {
  const REFRESH = "POST /api/v1/auth/refresh";
  it("unlock: kit on show, the confirm gets 401 and the refresh is refused: arrays zero, password dropped, no vault", async () => {
    const page = await drawApp(true);
    await unlockToKit(page);
    const { bytes, hold, secret } = captureBytes();
    expect(bytes.slice(0, 5).some(zeros)).toBe(false);
    server.refuse = new Set(["POST /api/v1/recovery/self/confirm", REFRESH]);
    await confirmTheKit(page, secret);
    await waitFor(() => expect(server.traffic).toContain(REFRESH), 15_000);
    await waitFor(() => expect(bytes.map(zeros)).toEqual([true, true, true, true, true, true]), 15_000);
    await settle(20);
    expect({
      zeroed: bytes.map(zeros),
      password: passwordHeld(page),
      heldPassword: hold.password,
      vault: vaultShown(page),
      kitShown: kitShown(page),
      entered: entry.done,
      flows: flows.ended,
    }).toEqual({ zeroed: [true, true, true, true, true, true], password: false, heldPassword: null, vault: false, kitShown: false, entered: 0, flows: 0 });
  }, 120_000);
});

/**
 * The unlock road's two cells beside the ones drawn elsewhere (a lock from another tab with the kit on show; a sign-out in
 * another tab during the entry). The unlock road keeps its held session: a lock leaves the record for the unlock card, a
 * sign-out removes it, and no flow's own session is ended (the session is the kept one).
 */
describe("App whole: the unlock road's remaining another-tab cells", () => {
  const cells: [Road, Phase][] = [
    ["lock in another tab", "during enter"],
    ["sign-out in another tab", "kit on show"],
  ];
  for (const [road, phase] of cells) {
    it(`unlock: ${road} x ${phase}: arrays zero, password dropped, no vault`, async () => {
      let go: () => void = () => {};
      if (phase === "during enter") entry.go = new Promise<void>((resolve) => (go = resolve));
      const page = await drawApp(true);
      await unlockToKit(page);
      const { bytes, hold, secret } = captureBytes();
      expect(bytes.slice(0, 5).some(zeros)).toBe(false);
      if (phase === "during enter") {
        await confirmTheKit(page, secret);
        await waitFor(() => expect(entry.done).toBe(1), 60_000);
        expect(bytes.slice(0, 4).some(zeros)).toBe(false);
      }
      if (road === "lock in another tab") await lockInAnotherTab();
      else await signOutInAnotherTab();
      if (phase === "during enter") await act(async () => go());
      await waitFor(() => expect(bytes.map(zeros)).toEqual([true, true, true, true, true, true]), 15_000);
      await settle(20);
      expect({
        zeroed: bytes.map(zeros),
        password: passwordHeld(page),
        heldPassword: hold.password,
        vault: vaultShown(page),
        kitShown: kitShown(page),
        record: loadSession()?.userId ?? null,
        flows: flows.ended,
      }).toEqual({
        zeroed: [true, true, true, true, true, true],
        password: false,
        heldPassword: null,
        vault: false,
        kitShown: false,
        record: road === "lock in another tab" ? server.userId : null,
        flows: 0,
      });
    }, 120_000);
  }
});

/**
 * After the hand-over, on the sign-in, the sign-up and the kit recovery screens and on the unlock road: the vault is open
 * and its keys are the session's. App's own Lock, or a lock from another tab, locks the vault through its own path, whose
 * wipe zeroes the keys; the capture left nothing: its hold stays at its entry, its password and sign copy are gone.
 */
describe("App whole: after the hand-over, a lock goes through the vault's own path", () => {
  type Screen = "sign-in" | "sign-up" | "kit recovery" | "unlock";
  const screens: [Screen, (page: HTMLElement) => Promise<void>][] = [
    ["sign-in", signInToKit],
    ["sign-up", signUpToKit],
    ["kit recovery", recoverToKit],
    ["unlock", unlockToKit],
  ];
  for (const [screen, toKit] of screens) {
    for (const road of ["App own Lock", "lock in another tab"] as const) {
      it(`${screen}: ${road} x after hand-over: the vault locks and its own wipe zeroes the keys, no capture state left`, async () => {
        const page = await drawApp(screen === "unlock");
        await toKit(page);
        const captured = screen === "sign-in" || screen === "unlock";
        const opened = (captured ? (kits.made[0]!.opened as OpenedAccount) : (step.opened as OpenedAccount));
        const secret = (captured ? (kits.made[0]!.kit as FreshKit) : (step.kit as FreshKit)).secret.slice();
        expect(holds.all).toHaveLength(1);
        const { hold, copy } = holds.all[0]! as { hold: KitCaptureHold; copy: Uint8Array };
        await confirmTheKit(page, secret);
        await waitFor(() => expect(vaultShown(page)).toBe(true), 60_000);
        await settle(20);
        const bytes = openedBytesOf(opened);
        expect({ open: bytes.map(zeros), ended: hold.ended, password: hold.password, copy: zeros(copy), wipes: wipes.count }).toEqual({
          open: [false, false, false, false],
          ended: "used",
          password: null,
          copy: true,
          wipes: 0,
        });

        if (road === "App own Lock") await click(buttonsNamed(page, "Lock")[0]!);
        else await lockInAnotherTab();
        await waitFor(() => expect(vaultShown(page)).toBe(false), 15_000);
        await waitFor(() => expect(bytes.map(zeros)).toEqual([true, true, true, true]), 15_000);
        await settle(20);
        expect({
          zeroed: bytes.map(zeros),
          wiped: wipes.count >= 1,
          ended: hold.ended,
          password: hold.password,
          copy: zeros(copy),
          typed: passwordHeld(page),
          kitShown: kitShown(page),
          flows: flows.ended,
        }).toEqual({ zeroed: [true, true, true, true], wiped: true, ended: "used", password: null, copy: true, typed: false, kitShown: false, flows: 0 });
      }, 120_000);
    }
  }
});

/**
 * A deletion in flight across a lock: the vault is open, Settings sends Delete account and its answer is held. The vault
 * is locked, and the unlock card's capture of the kit owed is running when the session ends by a refused refresh. App's
 * onRevoked ends the capture first; the deletion watch then holds the end (the request is still in flight), and acts on
 * it when the request settles (its answer lost: the card that offers to forget the account).
 */
describe("App whole: a deletion in flight, then a lock and the unlock card's capture, ended by a refused refresh", () => {
  const REFRESH = "POST /api/v1/auth/refresh";
  const DELETE = "POST /api/v1/account/delete";
  for (const phase of ["kit on show", "during enter"] as Phase[]) {
    it(`unlock: deletion in flight x ${phase}: the capture ends first, arrays zero, password dropped, no vault; the held end then leaves no record`, async () => {
      let answer: (a: { status: number; body: unknown }) => void = () => {};
      server.hold = { route: DELETE, answer: new Promise((resolve) => (answer = resolve)) };
      const page = await drawApp(true);
      // The first opening: the kit is confirmed at the server, so the vault opens with no capture.
      server.keys = { ...server.keys!, recoveryConfirmed: true };
      await waitFor(() => expect(page.querySelector('input[type="password"]')).not.toBeNull());
      const pw = page.querySelector('input[type="password"]') as HTMLInputElement;
      await type(pw, TYPED);
      await pressEnter(pw);
      await waitFor(() => expect(vaultShown(page)).toBe(true), 60_000);
      const enteredBefore = entry.done;

      // Settings, Delete account: the request goes out and its answer is held.
      await click(page.querySelector('button[aria-label="Settings"]') as HTMLButtonElement);
      await waitFor(() => expect(buttonsNamed(page, "Delete my account…").length).toBe(1));
      await click(buttonsNamed(page, "Delete my account…")[0]!);
      await waitFor(() => expect(buttonsNamed(page, "Delete my account permanently").length).toBe(1));
      const form = buttonsNamed(page, "Delete my account permanently")[0]!.closest("form") as HTMLFormElement;
      await type(form.querySelector("input[type=email]") as HTMLInputElement, EMAIL);
      await type(form.querySelector("input[type=password]") as HTMLInputElement, TYPED);
      await click(buttonsNamed(page, "Delete my account permanently")[0]!);
      await waitFor(() => expect(server.holdReached).toBe(1), 60_000);

      // The lock, then the unlock with the kit owed (the server no longer counts it confirmed): the capture.
      server.keys = { ...server.keys!, recoveryConfirmed: false };
      await click(buttonsNamed(page, "Lock")[0]!);
      await waitFor(() => expect(vaultShown(page)).toBe(false), 15_000);
      await unlockToKit(page);
      const { bytes, hold, secret } = captureBytes();
      expect(bytes.slice(0, 5).some(zeros)).toBe(false);
      expect({ ended: server.holdEnded, record: loadSession()?.userId ?? null }).toEqual({ ended: false, record: server.userId });

      // The session ends by a refused refresh: with the kit on show at its confirm, during the entry at its re-key.
      if (phase === "kit on show") {
        server.refuse = new Set(["POST /api/v1/recovery/self/confirm", REFRESH]);
      } else {
        server.policyKdf = { ...KDF, ops: 4 };
        server.refuse = new Set(["POST /api/v1/account/challenge", REFRESH]);
      }
      await confirmTheKit(page, secret);
      if (phase === "during enter") await waitFor(() => expect(entry.done).toBe(enteredBefore + 1), 60_000);
      await waitFor(() => expect(server.traffic).toContain(REFRESH), 15_000);
      await waitFor(() => expect(bytes.map(zeros)).toEqual([true, true, true, true, true, true]), 15_000);
      await settle(20);
      // The capture ended first: the deletion is still in flight, so the watch holds the end and the record stays.
      expect({
        zeroed: bytes.map(zeros),
        password: passwordHeld(page),
        heldPassword: hold.password,
        vault: vaultShown(page),
        kitShown: kitShown(page),
        entered: entry.done - enteredBefore,
        inFlight: server.holdEnded === false,
        record: loadSession()?.userId ?? null,
        flows: flows.ended,
      }).toEqual({
        zeroed: [true, true, true, true, true, true],
        password: false,
        heldPassword: null,
        vault: false,
        kitShown: false,
        entered: phase === "during enter" ? 1 : 0,
        inFlight: true,
        record: server.userId,
        flows: 0,
      });

      // The deletion's answer is lost: the held end is acted on, onto the card that offers to forget the account.
      await act(async () => answer({ status: 502, body: { error: "bad_gateway", message: "no" } }));
      await waitFor(() => expect(page.textContent ?? "").toContain(DELETION_MOST_LIKELY_DONE), 15_000);
      await settle(20);
      expect({
        zeroed: bytes.map(zeros),
        password: passwordHeld(page),
        heldPassword: hold.password,
        vault: vaultShown(page),
        kitShown: kitShown(page),
        record: loadSession(),
        flows: flows.ended,
      }).toEqual({ zeroed: [true, true, true, true, true, true], password: false, heldPassword: null, vault: false, kitShown: false, record: null, flows: 0 });
    }, 120_000);
  }
});
