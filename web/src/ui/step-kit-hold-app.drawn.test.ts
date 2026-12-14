import "fake-indexeddb/auto"; // the browser's IndexedDB
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { act, createElement } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClient } from "../api/client";
import { browserStorage } from "../api/devicesecret";
import { NONE } from "../crypto/trust/grammar";
import { kitDisplayForm, kitGroups } from "../crypto/trust/recoverykit";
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

/** The account the sign-up registers or the kit recovery commits: its opened keys, its first kit and the pin it names. */
const made = vi.hoisted(() => ({ opened: null as unknown, kit: null as unknown, pin: null as unknown }));
vi.mock("../vault/onboardflow", async (real) => ({
  ...(await real<typeof import("../vault/onboardflow")>()),
  startSignup: async () => ({ kind: "sent", pin: made.pin }),
  completeSignup: async () => ({ kind: "registered", session: { accountKeys: KEYS }, opened: made.opened, recoverySecret: (made.kit as FreshKit).secret, recoveryPieceId: (made.kit as FreshKit).pieceId, wrap: WRAP }),
}));
vi.mock("../vault/kitflow", async (real) => ({
  ...(await real<typeof import("../vault/kitflow")>()),
  verifyKit: async () => ({ kind: "verified", verified: { email: EMAIL, userId: "u-1", ticket: "t", uvk: new Uint8Array(32), pin: made.pin } }),
  commitKitRecovery: async () => ({ kind: "recovered", opened: made.opened, session: { accountKeys: KEYS }, wrap: WRAP, kit: made.kit }),
}));

/** The vault's entry: the session record written first, then a wait for [go] before it hands back. */
const entry = vi.hoisted(() => ({ go: Promise.resolve() as Promise<void>, started: 0, closed: 0, wiped: 0 }));
vi.mock("./opensession", async (real) => ({
  ...(await real<typeof import("./opensession")>()),
  enterVault: async () => {
    (await import("./session")).saveSession({ baseUrl: "https://vault.example.org", userId: "u-1", personalVaultId: "v-1", email: "gil@example.org", tokens: { accessToken: "a", refreshToken: "r" } });
    entry.started += 1;
    await entry.go;
    return { account: { wipeVaultKeys: () => void (entry.wiped += 1) }, store: { close: () => void (entry.closed += 1), settled: async () => {} }, meta: {} };
  },
  writeSignupRecovery: async () => "written",
}));

/**
 * The sign-up's and the kit recovery's kit step reached through App drawn whole, so App's own wiring is what ends the
 * step's hold: a lock announced by another tab arrives on App's lock channel while the sign-up's kit is on show; a
 * sign-out in another tab arrives as the session record's removal (a storage event) while the kit recovery's entry runs
 * and has not given the keys yet. Each finds the opened keys and the kit secret zero, the typed password in no state and
 * no field, and no vault opened. The registration and the commit answer at once; the rest is App's.
 */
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
let traffic: string[] = [];

function install(): void {
  vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
    const route = `${init?.method ?? "GET"} ${new URL(url, ORIGIN).pathname}`;
    traffic.push(route);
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
const waitFor = (holds: () => void, timeout = 30_000) => vi.waitFor(holds, { timeout, interval: 10 });

async function confirmTheKit(page: HTMLElement, secret: Uint8Array): Promise<void> {
  await click(buttonNamed(page, "I've saved it"));
  await settle();
  const all = kitGroups(secret);
  for (const label of [...page.querySelectorAll("label")]) {
    const m = /^Group (\d+)$/.exec(label.textContent ?? "");
    if (!m) continue;
    await type(page.querySelector(`#${CSS.escape(label.htmlFor)}`) as HTMLInputElement, all[Number(m[1]) - 1]!);
  }
  await click(buttonNamed(page, "Confirm"));
  await settle();
}

let drawn: Drawn[] = [];
let otherTab: BroadcastChannel | null = null;

beforeAll(async () => {
  await initSodium();
  openPage();
});
beforeEach(() => {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  traffic = [];
  entry.go = Promise.resolve();
  entry.started = 0;
  entry.closed = 0;
  entry.wiped = 0;
  made.opened = anOpened();
  made.kit = { secret: new Uint8Array(32).map((_, i) => i + 7), pieceId: "piece-1" } satisfies FreshKit;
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

describe("App whole: the sign-up's and the kit recovery's kit step end with App's own lock and sign-out roads", () => {
  it("a lock from another tab while the sign-up's kit is on show: the keys and the kit are zeros, the password is gone, no vault", async () => {
    const page = await drawApp();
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
    await waitFor(() => expect(kitShown(page)).toBe(true));
    const opened = made.opened as OpenedAccount;
    const kit = made.kit as FreshKit;
    const bytes = [opened.uvk, opened.identity.privateKey, opened.signing.privateKey, opened.personalVk!, kit.secret];
    expect({ password: passwordHeld(page), zeroed: bytes.some(zeros) }).toEqual({ password: true, zeroed: false });

    // The other tab locks: its message reaches this tab's App over the lock channel.
    otherTab = new BroadcastChannel("andvari-lock");
    otherTab.postMessage("locked");
    await waitFor(() => expect(kitShown(page)).toBe(false), 15_000);
    await settle(20);
    expect({
      zeroed: bytes.map(zeros),
      password: passwordHeld(page),
      entered: entry.started,
      record: loadSession(),
      confirms: traffic.filter((t) => t === "POST /api/v1/recovery/self/confirm").length,
    }).toEqual({ zeroed: [true, true, true, true, true], password: false, entered: 0, record: null, confirms: 0 });
  }, 120_000);

  it("a sign-out in another tab while the kit recovery's entry runs before its hand-over: no vault, the keys and the kit are zeros, the password is gone", async () => {
    let go: () => void = () => {};
    entry.go = new Promise<void>((resolve) => (go = resolve));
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
    await waitFor(() => expect(kitShown(page)).toBe(true));
    const opened = made.opened as OpenedAccount;
    const kit = made.kit as FreshKit;
    const bytes = [opened.uvk, opened.identity.privateKey, opened.signing.privateKey, opened.personalVk!, kit.secret];
    expect(bytes.some(zeros)).toBe(false);

    // The kit saved, typed back and confirmed: the entry runs and waits before its hand-over.
    await confirmTheKit(page, kit.secret.slice());
    await waitFor(() => expect(entry.started).toBe(1));
    expect(bytes.slice(0, 4).some(zeros)).toBe(false);

    // The other tab signs out: the record's removal reaches this tab as a storage event.
    const old = localStorage.getItem(SESSION_STORAGE_KEY);
    localStorage.removeItem(SESSION_STORAGE_KEY);
    await act(async () => {
      window.dispatchEvent(new StorageEvent("storage", { key: SESSION_STORAGE_KEY, oldValue: old, newValue: null }));
    });
    await act(async () => go());
    await settle(20);
    await waitFor(() => expect(page.querySelector("textarea"), "the kit recovery's first step").not.toBeNull(), 15_000);
    expect({
      zeroed: bytes.map(zeros),
      password: passwordHeld(page),
      vault: { closed: entry.closed, wiped: entry.wiped },
      record: loadSession(),
    }).toEqual({ zeroed: [true, true, true, true, true], password: false, vault: { closed: 1, wiped: 1 }, record: null });
  }, 120_000);
});

/** The sign-up walked through App up to its kit step. */
async function signUpThroughApp(page: HTMLElement): Promise<void> {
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
  await waitFor(() => expect(kitShown(page)).toBe(true));
}

/** The kit recovery walked through App up to its kit step. */
async function recoverThroughApp(page: HTMLElement): Promise<void> {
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
  await waitFor(() => expect(kitShown(page)).toBe(true));
}

/**
 * The capture matrix's "another tab" rows through App drawn whole (not the call App makes): a lock announced on App's lock
 * channel, and a sign-out arriving as the session record's removal (a storage event), on the sign-up's and the kit
 * recovery's kit step, with the kit on show and while the entry runs before its hand-over. Each finds the opened keys and
 * the kit secret zero, the typed password in no state and no field, no vault opened and no session record left.
 */
describe("App whole: the another-tab rows on the sign-up's and the kit recovery's kit step", () => {
  const screens = [
    ["sign-up", signUpThroughApp],
    ["kit recovery", recoverThroughApp],
  ] as const;
  for (const [screen, walk] of screens) {
    for (const road of ["lock in another tab", "sign-out in another tab"] as const) {
      for (const phase of ["kit on show", "during enter"] as const) {
        it(`${screen}: ${road} x ${phase}`, async () => {
          let go: () => void = () => {};
          if (phase === "during enter") entry.go = new Promise<void>((resolve) => (go = resolve));
          const page = await drawApp();
          await walk(page);
          const opened = made.opened as OpenedAccount;
          const kit = made.kit as FreshKit;
          const bytes = [opened.uvk, opened.identity.privateKey, opened.signing.privateKey, opened.personalVk!, kit.secret];
          if (phase === "during enter") {
            await confirmTheKit(page, kit.secret.slice());
            await waitFor(() => expect(entry.started).toBe(1));
          }
          if (road === "lock in another tab") {
            // A third tab hears the same message: once it has, this tab's App has had it delivered too.
            const listener = new BroadcastChannel("andvari-lock");
            const heard = new Promise<void>((resolve) => (listener.onmessage = () => resolve()));
            otherTab = new BroadcastChannel("andvari-lock");
            otherTab.postMessage("locked");
            await heard;
            listener.close();
            await settle(20);
          } else {
            const old = localStorage.getItem(SESSION_STORAGE_KEY);
            localStorage.removeItem(SESSION_STORAGE_KEY);
            await act(async () => {
              window.dispatchEvent(new StorageEvent("storage", { key: SESSION_STORAGE_KEY, oldValue: old, newValue: null }));
            });
          }
          if (phase === "during enter") await act(async () => go());
          await waitFor(() => expect(bytes.map(zeros)).toEqual([true, true, true, true, true]), 15_000);
          await settle(20);
          expect({
            zeroed: bytes.map(zeros),
            password: passwordHeld(page),
            kitShown: kitShown(page),
            vault: phase === "during enter" ? { closed: entry.closed, wiped: entry.wiped } : null,
            record: loadSession(),
          }).toEqual({ zeroed: [true, true, true, true, true], password: false, kitShown: false, vault: phase === "during enter" ? { closed: 1, wiped: 1 } : null, record: null });
        }, 120_000);
      }
    }
  }
});
