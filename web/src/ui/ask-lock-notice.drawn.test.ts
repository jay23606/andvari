import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { setFlagsFromString } from "node:v8";
import { runInNewContext } from "node:vm";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { createElement } from "react";
import type { KeyValue } from "../api/devicesecret";
import type { Mutation } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { vector } from "../crypto/trust/vectors";
import { Account } from "../vault/account";
import { ASK_LOCK_AFTER, askNoticeFor, askPlaceOf, WebAskGate } from "../vault/askgate";
import { resetRestoreStopHoldsForTest } from "../vault/restorestop";
import { showOrCopyAsk } from "./askanswer.testkit";
import { App } from "./App";
import { ASK_CONFIRM, EXPORT_ASK_LOCKED, LOCK_INTERRUPTED_WORK } from "./copy";
import { buttonNamed, buttonsNamed, click, closePage, draw, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { copyWithItems, type Course, INSTANCE_READ, ORIGIN, PASSWORD, POLICY_READ, PUSH, rules, start, WAITING } from "./restorestop-course.testkit";
import { LOCK_REVOKE_UNCONFIRMED, saveSession, tokensKeptAcrossLock } from "./session";

/**
 * The line of the web lock screen while an account's ask stands locked after five wrong answers, drawn on App whole: in
 * the tab where the fifth wrong answer was given, in another tab of the same browser that the lock brings along, and on
 * the unlock card after a reload. The line is read from what the browser keeps for the account, as a plain value: never
 * for another account, gone once the master password opened the vault again, and the lock screen keeps no gate. A plain
 * lock line followed by more (the server did not confirm the end of the tab's session, a lock cut off work on its way)
 * keeps what follows: only the plain lock line becomes the line that says why.
 */
const cards = vector("instancecard.json");
const BASE: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
const WRONG = "pw-x9";
const LOCKED = "Locked.";
const LOCKED_ELSEWHERE = "Locked in another tab.";

let course: Course | null = null;
let drawn: Drawn[] = [];
let otherTabs: BroadcastChannel[] = [];
/** The status the server answers a tab's end of its session with; null: its ordinary 200. */
let endSessionStatus: number | null = null;
/** While set, every sync waits until it is let go (a sync still on its way at the lock); how many are waiting. */
let syncHeld: Promise<void> | null = null;
let letSyncGo: () => void = () => {};
let syncsWaiting = 0;

function install(): void {
  vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
    const route = `${init?.method ?? "GET"} ${new URL(url, ORIGIN).pathname}`;
    const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
    if (route === INSTANCE_READ) return json({ cards: BASE.slice(0, 2), rotations: [] });
    if (route === POLICY_READ) return json(rules(undefined, true));
    if (route === "GET /api/v1/account/keys") return json(course!.keys);
    if (route === "POST /api/v1/auth/end-session" && endSessionStatus !== null) return json({ error: "unavailable" }, endSessionStatus);
    if (route === "GET /api/v1/sync" && syncHeld !== null) {
      syncsWaiting++;
      await syncHeld;
    }
    if (route === "GET /api/v1/sync") return json({ rev: course!.cursor, full: false, vaults: [], grants: [], items: [], removedGrants: [], removedGrantsInfo: [], lastJumpRev: 0 });
    if (route === PUSH) {
      const body = JSON.parse(String(init?.body)) as { mutations: Mutation[] };
      return json({ rev: course!.cursor + 1, results: body.mutations.map((m) => ({ mutationId: m.mutationId, status: "applied" })) });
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

const text = (d: Drawn): string => d.page.textContent ?? "";
/** The notice boxes on show. */
const boxes = (page: HTMLElement): string[] => [...page.querySelectorAll(".msg.info")].map((e) => e.textContent ?? "");
/** The polite regions that say a line aloud. */
const regions = (page: HTMLElement): Element[] => [...page.querySelectorAll('[role="status"][aria-live="polite"]')];

/** The kept session's unlock card, drawn as a page's start (a reload) after [course] was made. */
async function unlockCard(): Promise<Drawn> {
  const app = await start(drawn);
  await vi.waitFor(() => expect(app.page.querySelector('input[type="password"]')).not.toBeNull(), { timeout: 30_000, interval: 10 });
  return app;
}

/** Unlocks the drawn card with the master password, until the vault is open. */
async function unlockWithPassword(app: Drawn): Promise<void> {
  const pw = app.page.querySelector('input[type="password"]') as HTMLInputElement;
  await type(pw, PASSWORD);
  await pressEnter(pw);
  await vi.waitFor(() => expect(text(app)).toContain(WAITING), { timeout: 60_000, interval: 50 });
  await settle(20);
}

/** The lock screen after the vault's own Lock press. */
async function pressLock(app: Drawn): Promise<void> {
  const b = [...app.page.querySelectorAll("button")].find((x) => x.textContent === "Lock");
  expect(b, "the Lock press").toBeTruthy();
  await click(b!);
  await vi.waitFor(() => expect(app.page.querySelector('input[type="password"]')).not.toBeNull(), { timeout: 15_000, interval: 10 });
  await settle(20);
}

/** The browser's localStorage as another tab of the same browser sees it: the same values, its own page memory. */
function sameStorage(): KeyValue {
  return {
    get: (k) => localStorage.getItem(k),
    set: (k, v) => localStorage.setItem(k, v),
    remove: (k) => localStorage.removeItem(k),
  };
}

/**
 * Another tab of this browser, with [userId]'s vault open, answers its ask wrong five times with the account's real
 * gate (over its own page memory and the shared storage). As the app does, the tab where the fifth wrong answer was
 * given locks and brings every other tab along on the lock channel ([bringAlong]). Answers what the browser kept for
 * the account at the moment that tab locked.
 */
async function anotherTabLocks(userId: string, bringAlong: boolean): Promise<string | null> {
  const place = askPlaceOf(sameStorage());
  const gate = new WebAskGate(place, userId, async () => "wrong_password", { secret: () => "x", versionPassword: () => null });
  const channel = new BroadcastChannel("andvari-lock");
  otherTabs.push(channel);
  let keptAtLock: string | null = "not locked";
  gate.onAskLock((fromHere) => {
    if (!fromHere) return;
    // What a fresh page over the same storage reads: what this browser keeps, nothing of that tab's memory.
    keptAtLock = askNoticeFor(askPlaceOf(sameStorage()), userId);
    if (bringAlong) channel.postMessage("locked");
  });
  const asked = gate.requestSecret("item", "password", "show");
  for (let i = 0; i < ASK_LOCK_AFTER; i++) expect(await gate.answerAsk(WRONG)).toBe("wrong");
  expect(await asked).toBeNull();
  gate.endAtLock();
  return keptAtLock;
}

// A full collection on demand, without a flag on the test runner's command line.
setFlagsFromString("--expose-gc");
const fullGc = runInNewContext("gc") as () => void;
type Watch = { gone: boolean };
const finalized = new FinalizationRegistry<Watch>((w) => {
  w.gone = true;
});
/** Whether every watched object is collected: full collections between turns of the event loop, at most ten. */
async function collected(ws: Watch[]): Promise<boolean> {
  for (let i = 0; i < 10 && !ws.every((w) => w.gone); i++) {
    fullGc();
    await new Promise((r) => setTimeout(r, 10));
  }
  return ws.every((w) => w.gone);
}

/** The state App keeps its phase in, read from React's own tree (the hook whose value is the lock screen's phase). */
function lockPhase(page: HTMLElement): Record<string, unknown> {
  const key = Object.keys(page).find((k) => k.startsWith("__reactContainer$"));
  expect(key, "React's root on the page").toBeDefined();
  type Fiber = { type: unknown; child: Fiber | null; memoizedState: unknown; stateNode: { current: Fiber } };
  let f: Fiber | null = (page as unknown as Record<string, Fiber>)[key!]!.stateNode.current;
  for (let i = 0; f !== null && f.type !== App && i < 50; i++) f = f.child;
  expect(f, "App in the tree").not.toBeNull();
  let hook = f!.memoizedState as { memoizedState: unknown; next: unknown } | null;
  for (let i = 0; hook !== null && i < 500; i++) {
    const v = hook.memoizedState as Record<string, unknown> | null;
    if (v !== null && typeof v === "object" && v.kind === "unlock" && "session" in v) return v;
    hook = hook.next as typeof hook;
  }
  throw new Error("no lock phase in App's state");
}

/** Whether [target] can be reached from [from] through its fields, a bounded walk over plain objects and arrays. */
function reaches(from: unknown, target: object): boolean {
  const seen = new Set<unknown>();
  const walk = (v: unknown, depth: number): boolean => {
    if (v === target) return true;
    if (v === null || typeof v !== "object" || seen.has(v) || depth > 8) return false;
    seen.add(v);
    return Object.values(v as Record<string, unknown>).some((x) => walk(x, depth + 1));
  };
  return walk(from, 0);
}

/**
 * In the open vault, the waiting item's password Show, then its ask answered wrong five times, with the account's check
 * answering "wrong" for these answers only. Nothing of the page it pressed is kept once this returns.
 */
async function showAnsweredWrongFiveTimes(app: Drawn): Promise<void> {
  const row = [...app.page.querySelectorAll("button, [role='button'], li, a")].reverse().find((e) => (e.textContent ?? "").includes(WAITING));
  expect(row, "the waiting item's row").toBeTruthy();
  await click(row as HTMLElement);
  await settle(20);
  const show = [...app.page.querySelectorAll("button")].find((x) => x.classList.contains("reveal") && x.textContent === "Show");
  expect(show, "the password's Show").toBeTruthy();
  await click(show!);
  const wrong = vi.spyOn(Account.prototype, "checkPassword").mockResolvedValue("wrong_password");
  try {
    for (let i = 0; i < ASK_LOCK_AFTER; i++) {
      const ask = showOrCopyAsk(app.page);
      if (!ask) break;
      await type(ask.querySelector("input") as HTMLInputElement, WRONG);
      await click(buttonNamed(ask, ASK_CONFIRM));
      await settle(5);
    }
    expect(wrong).toHaveBeenCalledTimes(ASK_LOCK_AFTER);
  } finally {
    wrong.mockReset();
    wrong.mockRestore();
  }
}

/** Whether App's lock phase on [page] reaches any of the [gates] still alive. */
function phaseReachesAGate(page: HTMLElement, gates: WeakRef<WebAskGate>[]): boolean {
  const phase = lockPhase(page);
  return gates.some((ref) => {
    const g = ref.deref();
    return g !== undefined && reaches(phase, g);
  });
}

let page: ReturnType<typeof openPage> | null = null;
const realOnAskLock = WebAskGate.prototype.onAskLock;
beforeAll(async () => {
  await initSodium();
  page = openPage();
});
beforeEach(() => {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  course = null;
  install();
  vi.stubGlobal("Event", (page as unknown as { Event: typeof Event }).Event);
});
afterEach(async () => {
  for (const d of drawn) await d.unmount();
  drawn = [];
  for (const c of otherTabs) c.close();
  otherTabs = [];
  letSyncGo();
  syncHeld = null;
  syncsWaiting = 0;
  endSessionStatus = null;
  WebAskGate.prototype.onAskLock = realOnAskLock;
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
  resetRestoreStopHoldsForTest();
});
afterAll(async () => {
  await closePage();
});

describe("the lock screen's line while the account's ask stands locked", () => {
  it("another tab: the lock it brings this tab along with says why, in one box, said once", async () => {
    course = await copyWithItems(false);
    const app = await unlockCard();
    await unlockWithPassword(app);
    const before = regions(app.page);
    expect(before.some((r) => r.textContent === EXPORT_ASK_LOCKED)).toBe(false);
    const kept = await anotherTabLocks(course.userId, true);
    expect(kept, "the browser keeps the lock before the other tab brings this one along").toBe("ask-locked-after-wrong-answers");
    await vi.waitFor(() => expect(app.page.querySelector('input[type="password"]')).not.toBeNull(), { timeout: 15_000, interval: 10 });
    await settle(20);
    expect(boxes(app.page), "one box, the ask's line in place of the other tab's lock line").toEqual([EXPORT_ASK_LOCKED]);
    expect(text(app)).not.toContain(LOCKED_ELSEWHERE);
    expect(regions(app.page).filter((r) => r.textContent === EXPORT_ASK_LOCKED), "said by one region").toHaveLength(1);
  }, 240_000);

  it("a reload: the unlock card says why while the lock stands", async () => {
    course = await copyWithItems(false);
    expect(await anotherTabLocks(course.userId, false)).toBe("ask-locked-after-wrong-answers");
    const app = await unlockCard();
    await settle(20);
    expect(boxes(app.page)).toEqual([EXPORT_ASK_LOCKED]);
    expect(regions(app.page).filter((r) => r.textContent === EXPORT_ASK_LOCKED), "said by one region").toHaveLength(1);
  }, 240_000);

  it("another account: its card never says this account's line", async () => {
    course = await copyWithItems(false);
    const alice = course.userId;
    expect(await anotherTabLocks(alice, false)).toBe("ask-locked-after-wrong-answers");
    const own = await unlockCard();
    expect(boxes(own.page), "the account's own card says it").toEqual([EXPORT_ASK_LOCKED]);
    await own.unmount();
    drawn = drawn.filter((d) => d !== own);
    const bob = alice.slice(0, -1) + (alice.endsWith("a") ? "b" : "a");
    saveSession({ baseUrl: ORIGIN, userId: bob, personalVaultId: "pv-other", email: "bob@example.org", tokens: { accessToken: "a2", refreshToken: "r2" } });
    const app = await start(drawn);
    await settle(20);
    expect(lockPhase(app.page).session, "the card is the other account's").toMatchObject({ userId: bob });
    expect(text(app)).not.toContain(EXPORT_ASK_LOCKED);
    expect(regions(app.page).some((r) => r.textContent === EXPORT_ASK_LOCKED)).toBe(false);
  }, 240_000);

  it("after the master password opened the vault again, a later lock says Locked.", async () => {
    course = await copyWithItems(false);
    expect(await anotherTabLocks(course.userId, false)).toBe("ask-locked-after-wrong-answers");
    const app = await unlockCard();
    expect(boxes(app.page), "the card says why before the unlock").toEqual([EXPORT_ASK_LOCKED]);
    await unlockWithPassword(app);
    await pressLock(app);
    expect(boxes(app.page)).toEqual([LOCKED]);
    expect(text(app)).not.toContain(EXPORT_ASK_LOCKED);
  }, 240_000);

  it("this tab: the lock screen keeps no gate, and the closed vault's gate is collected", async () => {
    const gates: WeakRef<WebAskGate>[] = [];
    const watches: Watch[] = [];
    WebAskGate.prototype.onAskLock = function (this: WebAskGate, listener: (fromHere: boolean) => void) {
      const w: Watch = { gone: false };
      finalized.register(this, w);
      watches.push(w);
      gates.push(new WeakRef(this));
      return realOnAskLock.call(this, listener);
    };
    course = await copyWithItems(false);
    const app = await unlockCard();
    await unlockWithPassword(app);
    await showAnsweredWrongFiveTimes(app);
    await vi.waitFor(() => expect(boxes(app.page)).toEqual([EXPORT_ASK_LOCKED]), { timeout: 30_000, interval: 50 });
    await settle(20);
    expect(watches.length, "the open vault's gate was watched").toBeGreaterThan(0);
    expect(phaseReachesAGate(app.page, gates), "the lock phase does not reach the gate through its fields").toBe(false);
    expect(await collected(watches), "nothing on the lock screen keeps the closed vault's gate alive").toBe(true);
    expect(boxes(app.page)).toEqual([EXPORT_ASK_LOCKED]);
  }, 240_000);
});

describe("a lock line with more after it, while the account's ask stands locked: the plain lock line says why, the rest stays", () => {
  it("another tab, on a browser without the offline copy, whose end of this tab's session the server did not confirm", async () => {
    course = await copyWithItems(false);
    const alice = course.userId;
    const app = await unlockCard();
    await unlockWithPassword(app);
    // This browser no longer keeps the offline copy for her: the lock to come ends the tab's session at the server.
    localStorage.removeItem(`andvari.cacheOptIn.${alice}`);
    expect(tokensKeptAcrossLock(alice), "the lock to come is the per-tab lock").toBe(false);
    endSessionStatus = 503;
    expect(await anotherTabLocks(alice, true)).toBe("ask-locked-after-wrong-answers");
    await vi.waitFor(() => expect(text(app)).toContain(LOCK_REVOKE_UNCONFIRMED), { timeout: 30_000, interval: 20 });
    await settle(20);
    expect(app.page.querySelector('input[type="password"]'), "the card asks for the master password").not.toBeNull();
    expect(boxes(app.page), "one box: the ask's line, then the line that the server did not confirm the end").toEqual([`${EXPORT_ASK_LOCKED} ${LOCK_REVOKE_UNCONFIRMED}`]);
    expect(text(app)).not.toContain(LOCKED_ELSEWHERE);
    expect(regions(app.page).filter((r) => r.textContent === `${EXPORT_ASK_LOCKED} ${LOCK_REVOKE_UNCONFIRMED}`), "said by one region").toHaveLength(1);
  }, 240_000);

  it("this tab's own Lock while its first sync is still on its way: the line that work was cut off stays after it", async () => {
    course = await copyWithItems(false);
    const app = await unlockCard();
    // The session's first sync waits on the server, so it is still on its way at the lock.
    syncHeld = new Promise<void>((r) => (letSyncGo = r));
    const pw = app.page.querySelector('input[type="password"]') as HTMLInputElement;
    await type(pw, PASSWORD);
    await pressEnter(pw);
    await vi.waitFor(() => expect(buttonsNamed(app.page, "Lock"), "the vault is open").toHaveLength(1), { timeout: 60_000, interval: 20 });
    await vi.waitFor(() => expect(syncsWaiting, "a sync is on its way").toBeGreaterThan(0), { timeout: 15_000, interval: 10 });
    // Another tab locked the account's ask, and this tab has not been brought along yet.
    expect(await anotherTabLocks(course.userId, false)).toBe("ask-locked-after-wrong-answers");
    await pressLock(app);
    await vi.waitFor(() => expect(text(app)).toContain(LOCK_INTERRUPTED_WORK), { timeout: 15_000, interval: 20 });
    await settle(20);
    expect(boxes(app.page), "one box: the ask's line, then the line that work was cut off").toEqual([`${EXPORT_ASK_LOCKED} ${LOCK_INTERRUPTED_WORK}`]);
    expect(boxes(app.page).some((b) => b.startsWith(LOCKED)), "the plain lock line is not said").toBe(false);
    expect(regions(app.page).filter((r) => r.textContent === `${EXPORT_ASK_LOCKED} ${LOCK_INTERRUPTED_WORK}`), "said by one region").toHaveLength(1);
  }, 240_000);
});
