import "fake-indexeddb/auto"; // the browser's IndexedDB
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { act, createElement } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClient } from "../api/client";
import { browserStorage } from "../api/devicesecret";
import { NONE } from "../crypto/trust/grammar";
import { kitDisplayForm } from "../crypto/trust/recoverykit";
import { initSodium } from "../crypto/sodium";
import { vector } from "../crypto/trust/vectors";
import type { OpenedAccount } from "../vault/accountopen";
import type { FreshKit } from "../vault/kitflow";
import { App } from "./App";
import { CREATE_ACCOUNT_HERE, KIT_TITLE, SIGN_IN, SIGN_IN_FORGOT } from "./copy";
import { buttonNamed, click, closePage, draw, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { createWebContext } from "./opensession";
import { webStorage } from "./restorestop.testkit";
import { loadSession, SESSION_STORAGE_KEY } from "./session";

/**
 * The hold of a sign-up and of a kit recovery exists from the first secret: it is made before the registration or the
 * commit is sent, and the sign-up's record step stands under it. Drawn with App whole, so App's own roads end it: Back
 * while the registration is in flight; a lock announced by another tab while the commit is in flight; a sign-out in another
 * tab (the session record's removal, a storage event) on the record step while its "Try again" is being written. Each
 * finds the answer's opened keys and kit secret zero on arrival, the flow's own session ended exactly once, the typed
 * password in no state and no field, no vault and no session record; the request itself is never cancelled.
 */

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

/** The account the sign-up registers or the kit recovery commits; each send is counted and answers once [go] settles. */
const made = vi.hoisted(() => ({ opened: null as unknown, kit: null as unknown, pin: null as unknown, go: Promise.resolve() as Promise<void>, sent: 0 }));
vi.mock("../vault/onboardflow", async (real) => ({
  ...(await real<typeof import("../vault/onboardflow")>()),
  startSignup: async () => ({ kind: "sent", pin: made.pin }),
  completeSignup: async () => {
    made.sent += 1;
    await made.go;
    return { kind: "registered", session: { accountKeys: KEYS }, opened: made.opened, recoverySecret: (made.kit as FreshKit).secret, recoveryPieceId: (made.kit as FreshKit).pieceId, wrap: WRAP };
  },
}));
vi.mock("../vault/kitflow", async (real) => ({
  ...(await real<typeof import("../vault/kitflow")>()),
  verifyKit: async () => ({ kind: "verified", verified: { email: EMAIL, userId: "u-1", ticket: "t", uvk: new Uint8Array(32), pin: made.pin } }),
  commitKitRecovery: async () => {
    made.sent += 1;
    await made.go;
    return { kind: "recovered", opened: made.opened, session: { accountKeys: KEYS }, wrap: WRAP, kit: made.kit };
  },
}));

/** The vault's entry (counted), and the sign-up's recovery record: the first write refused, a later one held by [go]. */
const entry = vi.hoisted(() => ({ started: 0 }));
const record = vi.hoisted(() => ({ writes: 0, go: Promise.resolve() as Promise<void> }));
vi.mock("./opensession", async (real) => ({
  ...(await real<typeof import("./opensession")>()),
  enterVault: async () => {
    entry.started += 1;
    (await import("./session")).saveSession({ baseUrl: "https://vault.example.org", userId: "u-1", personalVaultId: "v-1", email: "gil@example.org", tokens: { accessToken: "a", refreshToken: "r" } });
    return { account: { wipeVaultKeys: () => {} }, store: { close: () => {}, settled: async () => {} }, meta: {} };
  },
  writeSignupRecovery: async () => {
    record.writes += 1;
    if (record.writes === 1) return "not_written";
    await record.go;
    return "written";
  },
}));

const cards = vector("instancecard.json");
const BASE: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
const ORIGIN = "https://vault.example.org";
const EMAIL = "gil@example.org";
const PASSWORD = "correct horse Battery 9 staple";
const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 } as const;
const KEYS = { kdfSalt: "c2FsdA", kdfParams: KDF };
const WRAP = { kdfSalt: "c2FsdA", kdfParams: KDF, wrappedUvk: "d3JhcA" };
const rules = {
  minVersion: {}, kdfParams: KDF, autoLockSeconds: 300, clipboardClearSeconds: 30, offlineCacheAllowed: true, sessionAccessTtlSeconds: 3600, sessionRefreshTtlDays: 30,
  attachmentMaxBytes: 1_000_000, itemAttachmentsMaxBytes: 4_000_000, serverTime: Date.now(), signup: { mode: "open", full: false, powBits: 0, ageConfirmRequired: false }, totpRequired: false,
};

function install(): void {
  vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
    const route = `${init?.method ?? "GET"} ${new URL(url, ORIGIN).pathname}`;
    const json = (body: unknown) => new Response(JSON.stringify(body), { status: 200, headers: { "Content-Type": "application/json" } });
    if (route === "GET /api/v1/instance") return json({ cards: BASE.slice(0, 2), rotations: [] });
    if (route === "GET /api/v1/client-policy") return json({ ...rules, serverTime: Date.now() });
    if (route === "POST /api/v1/signup/verify") return json({ signupTicket: "A".repeat(43), expiresAt: Date.now() + 600_000 });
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

/** A fresh browser that has trusted this server's card: no session, no account. */
async function trustedFreshBrowser(): Promise<void> {
  vi.stubGlobal("localStorage", webStorage());
  vi.stubGlobal("sessionStorage", webStorage());
  localStorage.setItem("andvari.baseUrl", ORIGIN);
  const ctx = createWebContext(new ApiClient(ORIGIN), ORIGIN, browserStorage, null);
  const g = await ctx.pins.begin(ORIGIN);
  if (g.kind !== "needs_trust_gate") throw new Error(g.kind);
  ctx.pins.confirmTrustGate(g.ticket);
  made.pin = { ...ctx.pins.pinFor(ORIGIN)!, recoveryFp: NONE };
}

function anOpened(): OpenedAccount {
  return {
    userId: "u-1",
    uvk: new Uint8Array(32).fill(1),
    identity: { publicKey: new Uint8Array(32).fill(9), privateKey: new Uint8Array(32).fill(2) },
    signing: { publicKey: new Uint8Array(32).fill(9), privateKey: new Uint8Array(64).fill(3) },
    genesis: {},
    personalVaultId: "v-1",
    personalVk: new Uint8Array(32).fill(4),
    accountId: "abcd-efgh",
  } as unknown as OpenedAccount;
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
      if (typeof h.memoizedState === "string" && h.memoizedState.includes(PASSWORD)) return true;
    }
  }
  return [...page.querySelectorAll("input")].some((i) => (i as HTMLInputElement).value.includes(PASSWORD));
}

const zeros = (a: Uint8Array) => a.every((x) => x === 0);
const kitShown = (page: HTMLElement) => (page.textContent ?? "").includes(KIT_TITLE);
const tryAgain = (page: HTMLElement) => [...page.querySelectorAll("button")].find((b) => b.textContent === "Try again") ?? null;
const waitFor = (holds: () => void, timeout = 30_000) => vi.waitFor(holds, { timeout, interval: 10 });
/** The answer's secrets: the opened keys and the kit secret it carries. */
const answerBytes = (): Uint8Array[] => {
  const o = made.opened as OpenedAccount;
  return [o.uvk, o.identity.privateKey, o.signing.privateKey, o.personalVk!, (made.kit as FreshKit).secret];
};

let drawn: Drawn[] = [];
let otherTab: BroadcastChannel | null = null;

beforeAll(async () => {
  await initSodium();
  openPage();
});
beforeEach(() => {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  flows.ended = 0;
  made.opened = anOpened();
  made.kit = { secret: new Uint8Array(32).map((_, i) => i + 7), pieceId: "piece-1" } satisfies FreshKit;
  made.go = Promise.resolve();
  made.sent = 0;
  entry.started = 0;
  record.writes = 0;
  record.go = Promise.resolve();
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

async function drawApp(): Promise<HTMLElement> {
  await trustedFreshBrowser();
  openPage().history.replaceState(null, "", "/");
  const app = await draw(createElement(App));
  drawn.push(app);
  return app.page;
}

/** The sign-up walked as a person does, up to the registration's send. */
async function signUpToSend(page: HTMLElement): Promise<void> {
  await waitFor(() => expect(buttonNamed(page, CREATE_ACCOUNT_HERE)).toBeTruthy());
  await click(buttonNamed(page, CREATE_ACCOUNT_HERE));
  const email = page.querySelector("input[type=email]") as HTMLInputElement;
  await type(email, EMAIL);
  await pressEnter(email);
  await waitFor(() => expect(page.querySelector("input[autocomplete=one-time-code]")).not.toBeNull());
  const code = page.querySelector("input[autocomplete=one-time-code]") as HTMLInputElement;
  await type(code, "123456");
  await pressEnter(code);
  await waitFor(() => expect(page.querySelectorAll("input[type=password]")).toHaveLength(2));
  await type(page.querySelector("input[autocomplete=name]") as HTMLInputElement, "Gil");
  const [pw, again] = [...page.querySelectorAll("input[type=password]")] as HTMLInputElement[];
  await type(pw!, PASSWORD);
  await type(again!, PASSWORD);
  await pressEnter(again);
}

describe("App whole: the sign-up's and the kit recovery's hold stands from before the request is sent", () => {
  it("Back while the registration is in flight: the recovery record is written, then the answer is wiped, the flow ended once, no vault", async () => {
    let answer: () => void = () => {};
    made.go = new Promise<void>((resolve) => (answer = resolve));
    const page = await drawApp();
    await signUpToSend(page);
    await waitFor(() => expect(made.sent).toBe(1));
    expect(passwordHeld(page)).toBe(true);

    // Back is shown while the registration is in flight: the person leaves the screen.
    await click(buttonNamed(page, "Back"));
    await waitFor(() => expect(buttonNamed(page, CREATE_ACCOUNT_HERE)).toBeTruthy());
    await act(async () => answer());
    await settle(20);
    expect({
      zeroed: answerBytes().map(zeros),
      flows: flows.ended,
      password: passwordHeld(page),
      entered: entry.started,
      record: loadSession(),
      kit: kitShown(page),
      recordWrites: record.writes,
    }).toEqual({ zeroed: [true, true, true, true, true], flows: 1, password: false, entered: 0, record: null, kit: false, recordWrites: 1 });
  }, 120_000);

  it("a lock from another tab while the kit recovery's commit is in flight: the answer is wiped on arrival, the flow ended once, no vault", async () => {
    let answer: () => void = () => {};
    made.go = new Promise<void>((resolve) => (answer = resolve));
    const page = await drawApp();
    await waitFor(() => expect(buttonNamed(page, SIGN_IN)).toBeTruthy());
    await click(buttonNamed(page, SIGN_IN));
    await click(buttonNamed(page, SIGN_IN_FORGOT));
    await type(page.querySelector("textarea") as unknown as HTMLInputElement, kitDisplayForm(new Uint8Array(32).map((_, i) => i + 40)));
    await type(page.querySelector("input[type=email]") as HTMLInputElement, EMAIL);
    await click(buttonNamed(page, "Continue"));
    await click(buttonNamed(page, "Continue"));
    await waitFor(() => expect(page.querySelectorAll("input[type=password]")).toHaveLength(2));
    const [pw, again] = [...page.querySelectorAll("input[type=password]")] as HTMLInputElement[];
    await type(pw!, PASSWORD);
    await type(again!, PASSWORD);
    await pressEnter(again);
    await waitFor(() => expect(made.sent).toBe(1));

    // The other tab locks: its message reaches this tab's App over the lock channel while the commit is in flight.
    otherTab = new BroadcastChannel("andvari-lock");
    otherTab.postMessage("locked");
    await waitFor(() => expect(passwordHeld(page)).toBe(false), 15_000);
    await act(async () => answer());
    await settle(20);
    await waitFor(() => expect(page.querySelector("textarea"), "the kit recovery's first step").not.toBeNull(), 15_000);
    expect({
      zeroed: answerBytes().map(zeros),
      flows: flows.ended,
      password: passwordHeld(page),
      entered: entry.started,
      record: loadSession(),
      kit: kitShown(page),
    }).toEqual({ zeroed: [true, true, true, true, true], flows: 1, password: false, entered: 0, record: null, kit: false });
  }, 120_000);

  it("a sign-out in another tab on the sign-up's record step while its Try again is written: wiped, no vault, and Try again does nothing", async () => {
    let written: () => void = () => {};
    record.go = new Promise<void>((resolve) => (written = resolve));
    const page = await drawApp();
    await signUpToSend(page);
    await waitFor(() => expect(tryAgain(page)).not.toBeNull());
    expect({ password: passwordHeld(page), zeroed: answerBytes().some(zeros) }).toEqual({ password: true, zeroed: false });

    // Try again: the second write of the recovery choice is in flight when the other tab signs out.
    const stale = tryAgain(page)!;
    await click(stale);
    await waitFor(() => expect(record.writes).toBe(2));
    const old = JSON.stringify({ tokens: { accessToken: "a", refreshToken: "r" } });
    await act(async () => {
      window.dispatchEvent(new StorageEvent("storage", { key: SESSION_STORAGE_KEY, oldValue: old, newValue: null }));
    });
    await act(async () => written());
    await settle(20);
    await waitFor(() => expect(buttonNamed(page, "Send me a code"), "the sign-up's first step").toBeTruthy(), 15_000);

    // The button that stood before the end: pressed again, it opens nothing and makes no fresh hold.
    await click(stale);
    await settle(20);
    expect({
      zeroed: answerBytes().map(zeros),
      flows: flows.ended,
      password: passwordHeld(page),
      entered: entry.started,
      record: loadSession(),
      kit: kitShown(page),
      tryAgain: tryAgain(page),
      recordWrites: record.writes,
    }).toEqual({ zeroed: [true, true, true, true, true], flows: 1, password: false, entered: 0, record: null, kit: false, tryAgain: null, recordWrites: 2 });
  }, 120_000);
});
