import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { createElement } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClient } from "../api/client";
import { browserStorage, memoryStorage } from "../api/devicesecret";
import type { ItemDoc } from "../api/types";
import type { AccountKeysV2 } from "../api/wire";
import { initSodium } from "../crypto/sodium";
import { vector } from "../crypto/trust/vectors";
import { openBackup } from "../export/export";
import { EMPTY_DOCUMENT } from "../vault/accountdoc";
import { browser, FakeSyncServer, seedOfKeys } from "../vault/fakesyncserver.testkit";
import { openVaultCache, readWaiting, vaultDbName } from "../vault/idbcache";
import { openFromCopy } from "../vault/onboardflow";
import { COPY_BEING_REMOVED_PREFIX, copyIsBeingRemoved, keepPolicyWipeNotice, ORG_CACHE_OFF_KEY, senderForCopy } from "../vault/policywipe";
import { buildRegistration } from "../vault/registration";
import { markRestoreStop, RESTORE_STOP_PREFIX, resetRestoreStopHoldsForTest, restoreStopped } from "../vault/restorestop";
import type { VaultStore } from "../vault/store";
import { App } from "./App";
import { FORKED_COPY_OPEN, FORKED_NO_COPY, RESTORED_ASK_OPERATOR, RESTORED_KEEP_SAVES, RESTORED_STOPPED } from "./copy";
import { buttonNamed, buttonsNamed, click, closePage, draw, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { answerExportAsk } from "./exportask.testkit";
import { cachedAccountKeys, createWebContext, enterVault, START_STOP_READ_MS, type WebContext } from "./opensession";
import { filesWritten } from "./removal.testkit";
import { cardReadsCarriedNothing, login, markAt, RESTORE_JUMP, watchCardReads, webStorage } from "./restorestop.testkit";
import { applyOrgOfflineCachePolicy, copyChosenHere, policyWipeQuestion, saveSession, webCacheEnabled, WIPE_OWED_PREFIX } from "./session";
import { SIGN_OUT_ARMED_LABEL, SIGN_OUT_LABEL, SIGN_OUT_QUESTION } from "./SignOutLink";
import type { DrawnVault } from "./vaultscreen.testkit";

/**
 * A start of the app (App's first effect) over a kept session whose server, put back from a backup, forbids copies on
 * devices ("the stop comes first: no copy goes without its person. A device looks for the
 * jump before it reads the server's rules, and the operator's rule waits for the sign-out"). App is drawn whole, over the
 * real transport, its gate, the pin store and the real IndexedDB copy, with a server double that records every request
 * and answers the rules with a body the decoder takes. The browser's storage refuses the stop's localStorage mark. These
 * cases are about an honest server: one that lies about its number, or serves another page, is out of reach of them.
 */
const cards = vector("instancecard.json");
const BASE: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
const ORIGIN = "https://vault.example.org";
const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 } as const;
const CURSOR = 10;
const JUMP = 1_000_000_010;
const LINES = [RESTORED_STOPPED, RESTORED_KEEP_SAVES, RESTORED_ASK_OPERATOR];
const POLICY_READ = "GET /api/v1/client-policy";
const INSTANCE_READ = "GET /api/v1/instance";
const PUSH = "POST /api/v1/sync/push";

/** The rules' answer, with every field the decoder requires; [lastJumpRev] is served where it is given. */
function rules(lastJumpRev?: unknown, offlineCacheAllowed = false): Record<string, unknown> {
  return {
    minVersion: {}, kdfParams: KDF, autoLockSeconds: 300, clipboardClearSeconds: 30, offlineCacheAllowed, sessionAccessTtlSeconds: 3600, sessionRefreshTtlDays: 30,
    attachmentMaxBytes: 1_000_000, itemAttachmentsMaxBytes: 4_000_000, serverTime: Date.now(), signup: { mode: "open", full: false, powBits: 0, ageConfirmRequired: false }, totpRequired: false,
    ...(lastJumpRev === undefined ? {} : { lastJumpRev }),
  };
}

let traffic: string[] = [];
let served: Record<string, unknown> = rules();
/** The sync's answer waits for this (a first pull not yet answered). */
let syncHeld: Promise<void> = Promise.resolve();
function install(): void {
  vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
    const route = `${init?.method ?? "GET"} ${new URL(url, ORIGIN).pathname}`;
    traffic.push(route);
    const json = (body: unknown) => new Response(JSON.stringify(body), { status: 200, headers: { "Content-Type": "application/json" } });
    if (route === INSTANCE_READ) return json({ cards: BASE.slice(0, 2), rotations: [] });
    if (route === POLICY_READ) return json(served);
    if (route === "GET /api/v1/sync") await syncHeld;
    if (route === "GET /api/v1/sync") return json({ rev: JUMP, full: false, vaults: [], grants: [], items: [], removedGrants: [], removedGrantsInfo: [], lastJumpRev: JUMP });
    if (route === PUSH) return json({ rev: JUMP + 1, results: [] });
    return json({});
  });
  vi.stubGlobal(
    "WebSocket",
    class {
      constructor(url: string) {
        traffic.push(`WS ${new URL(url, ORIGIN).pathname}`);
      }
      send(): void {}
      close(): void {}
    },
  );
}

let drawn: Drawn[] = [];

/** Alice's kept session and her copy: its keys, the cursor [CURSOR], one change that waits, and its own stop if [stopped]. */
async function browserAtStart(stopped: boolean): Promise<string> {
  vi.stubGlobal("localStorage", webStorage((k) => k.startsWith(RESTORE_STOP_PREFIX)));
  vi.stubGlobal("sessionStorage", webStorage());
  localStorage.setItem("andvari.baseUrl", ORIGIN);
  const ctx = createWebContext(new ApiClient(ORIGIN), ORIGIN, browserStorage, null);
  const g = await ctx.pins.begin(ORIGIN);
  if (g.kind !== "needs_trust_gate") throw new Error(g.kind);
  ctx.pins.confirmTrustGate(g.ticket);
  const reg = await buildRegistration({
    email: "alice@example.org", displayName: "Alice", password: "correct horse battery", kdfParams: KDF, signupTicket: "t", pin: ctx.pins.pinFor(ORIGIN)!, ageConfirmed: true,
    device: { platform: "web", name: "x", deviceSecret: "A".repeat(43) }, nowMs: 1_763_164_800_000,
  });
  const r = reg.request;
  const keys: AccountKeysV2 = { kdfSalt: r.kdfSalt, kdfParams: r.kdfParams, wrappedUvk: r.wrappedUvk, encryptedIdentitySeed: r.encryptedIdentitySeed, identityPub: r.identityPub, recoveryConfirmed: true, personalWrap: r.personalWrap, genesis: r.genesis };
  localStorage.setItem(`andvari.cacheOptIn.${reg.userId}`, "1");
  localStorage.setItem(`andvari.cacheConsentMigrated.${reg.userId}`, "1");
  saveSession({ baseUrl: ORIGIN, userId: reg.userId, personalVaultId: reg.personalVaultId, email: "alice@example.org", tokens: { accessToken: "a", refreshToken: "r" } });
  const cache = await openVaultCache(reg.userId);
  expect(await cache.setAccountKeysV2(keys)).toBe(true);
  await cache.setCursor(CURSOR);
  expect(await cache.enqueue({ mutationId: crypto.randomUUID(), op: "delete", itemId: crypto.randomUUID(), vaultId: reg.personalVaultId, baseItemRev: 1 })).toBe(true);
  if (stopped) expect(await cache.setRestoreStop(markAt(CURSOR))).toBe(true);
  cache.close();
  expect(restoreStopped(reg.userId), "the browser refused the localStorage mark").toBe(false);
  return reg.userId;
}

/** App drawn as the page's start, until the card of the kept session is drawn; the time that took. */
async function start(): Promise<{ app: Drawn; ms: number }> {
  traffic = [];
  openPage().history.replaceState(null, "", "/");
  const t0 = Date.now();
  const app = await draw(createElement(App));
  drawn.push(app);
  await vi.waitFor(() => expect(app.page.querySelector("form, [role=alert]")).not.toBeNull(), { timeout: 30_000, interval: 10 });
  const ms = Date.now() - t0;
  await settle(20);
  return { app, ms };
}

/** What [userId]'s copy holds now: its stop, and how many changes wait in it (null: no copy). */
async function copyAsLeft(userId: string): Promise<{ stop: boolean; waiting: number } | null> {
  const w = await readWaiting(userId);
  if (w.kind === "none") return null;
  if (w.kind !== "read") throw new Error(w.kind);
  return { stop: w.stopped, waiting: w.pending.length };
}

/** The stop's block on [page]: its paragraphs' text in order ([] when none). */
function stopBlock(page: HTMLElement): string[] {
  const block = [...page.querySelectorAll(".msg.err[role=alert]")].find((e) => e.textContent?.includes(RESTORED_STOPPED));
  return block ? [...block.querySelectorAll("p")].map((p) => p.textContent ?? "") : [];
}

beforeAll(async () => {
  await initSodium();
  openPage();
});
beforeEach(() => {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  served = rules();
  syncHeld = Promise.resolve();
  install();
});
afterEach(async () => {
  for (const d of drawn) await d.unmount();
  drawn = [];
  vi.unstubAllGlobals();
  resetRestoreStopHoldsForTest();
});
afterAll(async () => {
  await closePage();
});

describe("a start over a kept session whose server, put back, forbids copies and serves the jump's number with its rules", () => {
  it("a copy that has not met the jump: the rule is applied, nothing of the copy leaves, the copy stays with its change and takes its stop; the card drawn before the stop turns into the stopped one at the person's first submit, which sends nothing more, and a reload draws the stopped one (the same rules with no number: the change is sent and the copy deleted)", async () => {
    const control = await browserAtStart(false);
    served = rules();
    await start();
    await vi.waitFor(async () => expect(await copyAsLeft(control)).toBeNull(), { timeout: 15_000, interval: 50 });
    expect(traffic, "with no number").toContain(PUSH);
    for (const d of drawn) await d.unmount();
    drawn = [];
    (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
    install();

    const userId = await browserAtStart(false);
    served = rules(JUMP);
    const { app } = await start();
    await vi.waitFor(() => expect(restoreStopped(userId)).toBe(true), { timeout: 15_000, interval: 20 });
    await settle(200);
    expect(localStorage.getItem(ORG_CACHE_OFF_KEY), "the rule was applied").not.toBeNull();
    expect(traffic).not.toContain(PUSH);
    expect(traffic).not.toContain("GET /api/v1/sync");
    expect(await copyAsLeft(userId)).toEqual({ stop: true, waiting: 1 });
    // The card was drawn before the run met the number: the ordinary unlock card, until it is drawn again.
    expect(stopBlock(app.page)).toEqual([]);
    const pw = app.page.querySelector('input[type="password"]') as HTMLInputElement;
    expect(pw).not.toBeNull();
    const before = traffic.length;
    await type(pw, "correct horse battery");
    await pressEnter(pw);
    await vi.waitFor(() => expect(stopBlock(app.page)).toEqual(LINES), { timeout: 15_000, interval: 20 });
    await settle(200);
    expect(traffic.slice(before).filter((r) => r !== "GET /api/v1/account/keys"), "nothing but the list").toEqual([]);
    for (const d of drawn) await d.unmount();
    drawn = [];

    // A reload: a new document holds nothing for the tab; the start reads the copy's own stop.
    resetRestoreStopHoldsForTest();
    const again = await start();
    await vi.waitFor(() => expect(stopBlock(again.app.page)).toEqual(LINES), { timeout: 15_000, interval: 20 });
    expect(traffic).toEqual([]);
  }, 120_000);

  it("its twin, the same copy carrying the stop its sync wrote: nothing leaves, and the copy is kept with its change", async () => {
    const userId = await browserAtStart(true);
    served = rules(JUMP);
    const { app } = await start();
    await settle(200);
    expect({ traffic, left: await copyAsLeft(userId) }).toEqual({ traffic: [], left: { stop: true, waiting: 1 } });
    expect(stopBlock(app.page)).toEqual(LINES);
  }, 120_000);
});

/**
 * A clock the case moves, for the timers of [ms] alone (the bound of the start's read of the copy, and the bound the
 * policy's held read shares with it): such a timer fires only when the case moves the clock past it, so a loaded machine
 * cannot fire it early or late; every other timer runs as it is.
 */
function movedClock(ms: number): { armed: () => number; move: () => void; restore: () => void } {
  const realSet = globalThis.setTimeout;
  const realClear = globalThis.clearTimeout;
  const held = new Map<object, () => void>();
  const set = vi.spyOn(globalThis, "setTimeout").mockImplementation(((fn: (...a: unknown[]) => void, delay?: number, ...args: unknown[]) => {
    if (delay !== ms) return realSet(fn, delay, ...args);
    const handle = {};
    held.set(handle, () => fn(...args));
    return handle;
  }) as unknown as typeof setTimeout);
  const clear = vi.spyOn(globalThis, "clearTimeout").mockImplementation(((handle?: unknown) => {
    if (typeof handle === "object" && handle !== null && held.has(handle)) {
      held.delete(handle);
      return;
    }
    realClear(handle as Parameters<typeof clearTimeout>[0]);
  }) as typeof clearTimeout);
  return {
    armed: () => held.size,
    move: () => {
      const due = [...held.values()];
      held.clear();
      for (const fire of due) fire();
    },
    restore: () => {
      set.mockRestore();
      clear.mockRestore();
    },
  };
}

/**
 * App drawn as the page's start over a read of the copy that waits behind another tab's deletion, on [clock]: the start
 * waits on that read within its bound (nothing drawn, nothing sent), and comes up once the case moves the clock past it.
 */
async function startPastTheReadsBound(clock: ReturnType<typeof movedClock>): Promise<Drawn> {
  traffic = [];
  openPage().history.replaceState(null, "", "/");
  const app = await draw(createElement(App));
  drawn.push(app);
  await vi.waitFor(() => expect(clock.armed(), "the start's read of the copy waits, within its bound").toBe(1), { timeout: 15_000, interval: 10 });
  await settle(200);
  expect(app.page.querySelector("form, [role=alert]"), "nothing is drawn while the read is within its bound").toBeNull();
  expect(traffic, "and nothing is sent").toEqual([]);
  clock.move(); // the bound of the start's read is over
  await vi.waitFor(() => expect(app.page.querySelector("form, [role=alert]")).not.toBeNull(), { timeout: 30_000, interval: 10 });
  await settle(20);
  return app;
}

describe("a start over a held removal whose deletion another live tab holds up, the policy still forbidding copies", () => {
  it("the start comes up once the bound of its own read is over, the rule is applied, and nothing of the copy is sent", async () => {
    const userId = await browserAtStart(false);
    keepPolicyWipeNotice(userId, { server: "srv", unsent: 0, unsure: 0 }, false);
    localStorage.setItem(COPY_BEING_REMOVED_PREFIX + userId, "blocked");
    const blocker = await new Promise<IDBDatabase>((resolve) => {
      const r = indexedDB.open(vaultDbName(userId));
      r.onsuccess = () => resolve(r.result);
    });
    indexedDB.deleteDatabase(vaultDbName(userId)); // the other tab's deletion, held up by the connection above
    const clock = movedClock(START_STOP_READ_MS);
    try {
      await startPastTheReadsBound(clock);
      await settle(200);
      expect(localStorage.getItem(ORG_CACHE_OFF_KEY), "the rule was applied").not.toBeNull();
      expect(traffic).toEqual(expect.arrayContaining([POLICY_READ, INSTANCE_READ]));
      expect(traffic).not.toContain(PUSH);
      expect(copyIsBeingRemoved(userId), "the removal stays owed").toBe(true);
    } finally {
      blocker.close();
      await settle(300); // the other tab's deletion completes, and any run still waiting behind it ends
      clock.restore();
    }
  }, 120_000);
});

const PASSWORD = "correct horse battery";
const BACKUP_PASSWORD = "violet-harbour-quartz-1987-ledger-sunrise";
/** The copy's items: two synced, one the server took last, one that waits in the copy (saved with the server out of reach). */
const SYNCED = ["alpha-login", "beta-login"];
const TAKEN = "taken-last-login";
const WAITING = "waiting-change-login";
const ALL = [...SYNCED, TAKEN, WAITING].sort();

type Course = { ctx: WebContext; userId: string; personalVaultId: string; keys: AccountKeysV2; cursor: number };

/**
 * Alice's kept session and her copy holding items, sealed under her own keys by a store that synced with a server double
 * ([SYNCED] and [TAKEN] taken by the server, [WAITING] left waiting in the copy), closed as at a start. The browser's
 * storage refuses the stop's localStorage mark.
 */
async function copyWithItems(): Promise<Course> {
  vi.stubGlobal("localStorage", webStorage((k) => k.startsWith(RESTORE_STOP_PREFIX)));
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
  const keys: AccountKeysV2 = { kdfSalt: r.kdfSalt, kdfParams: r.kdfParams, wrappedUvk: r.wrappedUvk, encryptedIdentitySeed: r.encryptedIdentitySeed, identityPub: r.identityPub, recoveryConfirmed: true, personalWrap: r.personalWrap, genesis: r.genesis };
  localStorage.setItem(`andvari.cacheOptIn.${reg.userId}`, "1");
  localStorage.setItem(`andvari.cacheConsentMigrated.${reg.userId}`, "1");
  saveSession({ baseUrl: ORIGIN, userId: reg.userId, personalVaultId: reg.personalVaultId, email: "alice@example.org", tokens: { accessToken: "a", refreshToken: "r" } });
  const unsealed = await openFromCopy({ keys, pins: ctx.pins, origin: ORIGIN, userId: reg.userId, password: PASSWORD, knownIdentityPub: null });
  if (unsealed.kind !== "opened") throw new Error(unsealed.kind);
  const a = unsealed.opened;
  const fake = new FakeSyncServer();
  // The own vault's row, served as a real server serves it (a backup lists the vaults the copy holds a row of).
  fake.tamper = (s, _since, uid) => {
    const own = [...fake.personals].filter(([, u]) => u === uid).map(([vaultId]) => ({ vaultId, type: "personal", rev: s.rev, metaBlob: "", createdAt: 0 }) as (typeof s.vaults)[number]);
    return { ...s, vaults: [...s.vaults.filter((v) => !own.some((o) => o.vaultId === v.vaultId)), ...own] };
  };
  fake.seedState(reg.userId, a.uvk, EMPTY_DOCUMENT);
  const cache = await openVaultCache(reg.userId);
  expect(await cache.setAccountKeysV2(keys)).toBe(true);
  const before = await browser(fake, { userId: reg.userId, uvk: a.uvk, identity: a.identity, signing: a.signing, seed: seedOfKeys(reg.userId, a.uvk, keys) }, [], { cache, again: { storage: memoryStorage(), personalVaultId: a.personalVaultId!, personalVk: a.personalVk! } });
  for (const name of [...SYNCED, TAKEN]) await before.store.save(null, login(name));
  await before.store.sync();
  const wire = (before.store as unknown as { wire: { pushMutations: (...a: never[]) => Promise<unknown> } }).wire;
  wire.pushMutations = () => Promise.reject(new TypeError("offline"));
  const nav = globalThis.navigator;
  vi.stubGlobal("navigator", { storage: { persisted: async () => true } }); // a change is kept offline only in a lasting store
  await before.store.save(null, login(WAITING));
  vi.stubGlobal("navigator", nav);
  expect(await before.store.queuedMutationCount()).toBe(1);
  before.store.close();
  const w = await readWaiting(reg.userId);
  if (w.kind !== "read" || w.cursor === null) throw new Error(w.kind);
  expect(w.cursor).toBeGreaterThan(0);
  expect(restoreStopped(reg.userId)).toBe(false);
  return { ctx, userId: reg.userId, personalVaultId: reg.personalVaultId, keys, cursor: w.cursor };
}

/** Takes every drawn App off the page. */
async function takeDown(): Promise<void> {
  for (const d of drawn) await d.unmount();
  drawn = [];
}

/**
 * The course every case below begins with: a start whose rules forbid copies and carry a number above the copy's cursor
 * (a server put back). The rule is applied, nothing of the copy leaves, and the copy is marked stopped and kept with its
 * change (as built). The App of that start is taken down.
 */
async function stoppedUnderTheRule(c: Course): Promise<void> {
  served = rules(c.cursor + RESTORE_JUMP);
  await start();
  await vi.waitFor(() => expect(restoreStopped(c.userId)).toBe(true), { timeout: 15_000, interval: 20 });
  await settle(200);
  expect(localStorage.getItem(ORG_CACHE_OFF_KEY), "the rule was applied").not.toBeNull();
  expect(traffic).not.toContain(PUSH);
  expect(await copyAsLeft(c.userId)).toEqual({ stop: true, waiting: 1 });
  await takeDown();
}

/**
 * A reload of the page: a new document, which holds nothing for the tab (its hold of the stop is let go), so only the
 * copy's own mark tells the stop. [newTab]: a new tab, whose sessionStorage is empty too.
 */
async function reload(userId: string, newTab: boolean): Promise<Drawn> {
  resetRestoreStopHoldsForTest();
  if (newTab) vi.stubGlobal("sessionStorage", webStorage());
  expect(restoreStopped(userId), "nothing outside the copy holds the stop").toBe(false);
  const { app } = await start();
  await vi.waitFor(() => expect(stopBlock(app.page)).toEqual(LINES), { timeout: 15_000, interval: 20 });
  return app;
}

/** The stopped card's open form, submitted with the master password; waits for the vault, or for the form's refusal. */
async function openTheCopy(app: Drawn): Promise<void> {
  const fields = [...app.page.querySelectorAll('input[type="password"]')] as HTMLInputElement[];
  expect(fields.length).toBe(1);
  await type(fields[0]!, PASSWORD);
  await click(buttonNamed(app.page, FORKED_COPY_OPEN));
  await vi.waitFor(() => expect((app.page.textContent ?? "").includes(TAKEN) || (app.page.textContent ?? "").includes(FORKED_NO_COPY)).toBe(true), { timeout: 60_000, interval: 20 });
  await settle(50);
}

/** The routes a stopped copy may send (nothing else may leave over it): the read of the reset requests and a Cancel of one among them. */
const ALLOWED = new Set(["GET /api/v1/account/keys", "POST /api/v1/auth/refresh", "POST /api/v1/auth/logout", "POST /api/v1/auth/end-session", "GET /api/v1/account/recovery-requests"]);
const notAllowed = (routes: string[]): string[] => routes.filter((r) => !ALLOWED.has(r) && !/^POST \/api\/v1\/recovery\/requests\/[A-Za-z0-9_-]{22}\/veto$/.test(r));

describe("a stopped copy under a rule that forbids copies opens from its card, whatever the rule says", () => {
  it("(i) after a reload, the stopped card is drawn; the person unlocks; the copy opens and its items are read, and nothing but the list leaves", async () => {
    const reads = watchCardReads();
    const c = await copyWithItems();
    await stoppedUnderTheRule(c);
    const app = await reload(c.userId, false);
    await openTheCopy(app);
    const text = app.page.textContent ?? "";
    expect(text).not.toContain(FORKED_NO_COPY);
    for (const name of ALL) expect(text, name).toContain(name);
    expect(stopBlock(app.page), "the open vault says the stop").toEqual(LINES);
    expect(notAllowed(traffic)).toEqual([INSTANCE_READ]);
    cardReadsCarriedNothing(reads);
  }, 180_000);

  it("(ii) the same in a new tab, where nothing is held in the tab's memory and its sessionStorage is empty: the copy opens and its items are read", async () => {
    const c = await copyWithItems();
    await stoppedUnderTheRule(c);
    const app = await reload(c.userId, true);
    await openTheCopy(app);
    const text = app.page.textContent ?? "";
    expect(text).not.toContain(FORKED_NO_COPY);
    for (const name of ALL) expect(text, name).toContain(name);
    expect(notAllowed(traffic)).toEqual([]);
  }, 180_000);

  it("(iii) on that open stopped copy, the save the server took last is listed and held in the copy, and the change that waits is kept in it, unsent", async () => {
    const reads = watchCardReads();
    const c = await copyWithItems();
    await stoppedUnderTheRule(c);
    const app = await reload(c.userId, false);
    await openTheCopy(app);
    expect(app.page.textContent).toContain(TAKEN);
    expect(app.page.textContent).toContain(WAITING);
    await settle(200);
    expect(await copyAsLeft(c.userId)).toEqual({ stop: true, waiting: 1 });
    expect(traffic).not.toContain(PUSH);
    expect(notAllowed(traffic)).toEqual([INSTANCE_READ]);
    cardReadsCarriedNothing(reads);
  }, 180_000);

  it("(iv) from that open copy a backup file is written with the copy's items; then, locked, the card's sign-out asks about the backup file first, and its second click signs out and takes the copy and the stop away", async () => {
    const reads = watchCardReads();
    const c = await copyWithItems();
    await stoppedUnderTheRule(c);
    const app = await reload(c.userId, false);
    await openTheCopy(app);
    expect(app.page.textContent).not.toContain(FORKED_NO_COPY);
    const screen = { page: app.page } as DrawnVault;
    await click([...app.page.querySelectorAll("button")].find((b) => b.getAttribute("aria-label") === "Export")!);
    await click(buttonNamed(app.page, "Back up vault…"));
    await settle(20);
    const inputs = [...app.page.querySelectorAll('input[type="password"]')] as HTMLInputElement[];
    await type(inputs[0]!, BACKUP_PASSWORD);
    await type(inputs[1]!, BACKUP_PASSWORD);
    const written = await filesWritten(screen, async () => {
      await click(buttonNamed(app.page, "Create encrypted backup"));
      await answerExportAsk(app.page);
      for (let i = 0; i < 200 && !(app.page.textContent ?? "").includes("Done"); i++) await settle(20);
    });
    expect(written.length, (app.page.textContent ?? "").slice(0, 400)).toBe(1);
    const file = await openBackup(BACKUP_PASSWORD, new Uint8Array(await written[0]!.arrayBuffer()));
    expect(file.payload.items.map((i: { doc: ItemDoc }) => i.doc.name).sort()).toEqual(ALL);

    await click(buttonNamed(app.page, "Lock"));
    await vi.waitFor(() => expect(stopBlock(app.page)).toEqual(LINES), { timeout: 15_000, interval: 20 });
    await click(buttonsNamed(app.page, SIGN_OUT_LABEL)[0]!);
    const ask = () => [...app.page.querySelectorAll(".msg")].find((e) => (e.textContent ?? "").includes(SIGN_OUT_QUESTION))?.textContent ?? "";
    await vi.waitFor(() => expect(ask()).not.toBe(""), { timeout: 10_000, interval: 10 });
    expect(ask().startsWith(RESTORED_KEEP_SAVES)).toBe(true);
    expect(await copyAsLeft(c.userId), "asked, not yet signed out").toEqual({ stop: true, waiting: 1 });
    expect(notAllowed(traffic), "the opening, the backup, the lock and the ask sent nothing but the list").toEqual([INSTANCE_READ]);
    cardReadsCarriedNothing(reads);
    await click(buttonsNamed(app.page, SIGN_OUT_ARMED_LABEL)[0]!);
    await vi.waitFor(async () => expect(await copyAsLeft(c.userId)).toBeNull(), { timeout: 15_000, interval: 50 });
    expect(restoreStopped(c.userId)).toBe(false);
  }, 240_000);
});

describe("where the stopped copy is found under that rule, and where not", () => {
  it("the stopped copy is found whatever the rule says (its keys read), and where this device opted out of copies too: a stopped copy that exists is passed over by neither", async () => {
    const c = await copyWithItems();
    await stoppedUnderTheRule(c);
    expect(await cachedAccountKeys(c.userId), "found under the rule").toEqual(c.keys);
    localStorage.setItem("andvari.cacheOptOut", "1");
    expect(await cachedAccountKeys(c.userId), "found under the device's opt-out").toEqual(c.keys);
    expect(await copyAsLeft(c.userId), "and left as it is").toEqual({ stop: true, waiting: 1 });
  }, 180_000);

  it("a browser without IndexedDB has no copy chosen, whatever its markers say (with it, the same markers choose the copy)", () => {
    vi.stubGlobal("localStorage", webStorage());
    const userId = crypto.randomUUID();
    localStorage.setItem(`andvari.cacheOptIn.${userId}`, "1");
    expect(copyChosenHere(userId)).toBe(true);
    (globalThis as { indexedDB?: IDBFactory }).indexedDB = undefined;
    expect({ chosen: copyChosenHere(userId), on: webCacheEnabled(userId) }).toEqual({ chosen: false, on: false });
  });

  it("a wipe of the stopped copy still owed (the person's sign-out, its tab closed before the wipe): the wipe is made, and no copy is made in its place under the rule", async () => {
    const c = await copyWithItems();
    await stoppedUnderTheRule(c);
    expect(await databases()).toContain(vaultDbName(c.userId));
    localStorage.setItem(WIPE_OWED_PREFIX + c.userId, "1");
    expect(await cachedAccountKeys(c.userId)).toBeNull();
    expect(await databases()).not.toContain(vaultDbName(c.userId));
  }, 180_000);
});

/** The rules' answer read through the decoder (a body it accepts, the copies forbidden), as App.loadPolicy reads it. */
async function forbiddingRulesRead(): Promise<{ allowed: boolean; jump: number | null }> {
  served = rules(JUMP);
  const p = await createWebContext(new ApiClient(ORIGIN), ORIGIN, browserStorage, null).wire.clientPolicy();
  return { allowed: p.offlineCacheAllowed !== false, jump: p.lastJumpRev };
}

describe("the policy's road that is handed no answer about what was sent (no sender), over an account", () => {
  it("a copy that is not stopped is wiped there, as before", async () => {
    const c = await copyWithItems();
    const r = await forbiddingRulesRead();
    expect(r.allowed).toBe(false);
    expect(await applyOrgOfflineCachePolicy(r.allowed, c.userId, null, {}, r.jump)).toBeNull();
    expect(localStorage.getItem(ORG_CACHE_OFF_KEY), "the rule was applied").not.toBeNull();
    expect(await copyAsLeft(c.userId)).toBeNull();
  }, 180_000);

  it("a copy marked stopped, known from its own mark only (a new tab whose storage refused the mark outside it): the copy stays with its change and its stop", async () => {
    const c = await copyWithItems();
    await stoppedUnderTheRule(c);
    resetRestoreStopHoldsForTest();
    expect(restoreStopped(c.userId)).toBe(false);
    const r = await forbiddingRulesRead();
    expect(await applyOrgOfflineCachePolicy(r.allowed, c.userId, null, {}, r.jump)).toBeNull();
    expect(localStorage.getItem(ORG_CACHE_OFF_KEY), "the rule was applied").not.toBeNull();
    expect(await copyAsLeft(c.userId)).toEqual({ stop: true, waiting: 1 });
    expect(copyIsBeingRemoved(c.userId), "no removal left owed").toBe(false);
  }, 180_000);

  it("a copy whose stop this browser holds outside it only (its own mark not written): the copy stays with its change", async () => {
    const c = await copyWithItems();
    markRestoreStop(c.userId, markAt(c.cursor)); // the storage refuses it: held for the tab
    expect(restoreStopped(c.userId)).toBe(true);
    const r = await forbiddingRulesRead();
    expect(await applyOrgOfflineCachePolicy(r.allowed, c.userId, null, {}, r.jump)).toBeNull();
    expect(localStorage.getItem(ORG_CACHE_OFF_KEY), "the rule was applied").not.toBeNull();
    expect(await copyAsLeft(c.userId)).toEqual({ stop: false, waiting: 1 });
  }, 180_000);
});

describe("a start over a copy marked stopped whose removal is marked under way", () => {
  it("another live tab holds the removal's deletion up: what the start draws and sends, and what is left of the copy", async () => {
    const userId = await browserAtStart(true);
    served = rules(JUMP);
    keepPolicyWipeNotice(userId, { server: "srv", unsent: 0, unsure: 0 }, false);
    localStorage.setItem(COPY_BEING_REMOVED_PREFIX + userId, "blocked");
    const blocker = await new Promise<IDBDatabase>((resolve) => {
      const r = indexedDB.open(vaultDbName(userId));
      r.onsuccess = () => resolve(r.result);
    });
    indexedDB.deleteDatabase(vaultDbName(userId)); // the other tab's deletion, held up by the connection above
    const clock = movedClock(START_STOP_READ_MS);
    try {
      // The copy cannot be read behind the deletion: the start goes on as before once its read's bound is over.
      const app = await startPastTheReadsBound(clock);
      await settle(200);
      expect({ stopBlock: stopBlock(app.page), stopped: restoreStopped(userId) }).toEqual({ stopBlock: [], stopped: false });
      expect(traffic).toEqual(expect.arrayContaining([POLICY_READ, INSTANCE_READ]));
      expect(traffic).not.toContain(PUSH);
    } finally {
      blocker.close();
      await settle(300);
      clock.restore();
    }
    expect(await copyAsLeft(userId), "the other tab's deletion, asked before this start, completes").toBeNull();
  }, 120_000);

  it("the mark left by a tab that closed, no deletion pending: the start reads the copy's own stop, so nothing leaves and the stopped card is drawn; the copy stays (the same start over the copy without the removal's mark: the same)", async () => {
    const control = await browserAtStart(true);
    served = rules(JUMP);
    const c = await start();
    await settle(200);
    expect({ stopBlock: stopBlock(c.app.page), sent: traffic }).toEqual({ stopBlock: LINES, sent: [] });
    expect(await copyAsLeft(control)).toEqual({ stop: true, waiting: 1 });
    await takeDown();
    (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
    resetRestoreStopHoldsForTest();

    const userId = await browserAtStart(true);
    keepPolicyWipeNotice(userId, { server: "srv", unsent: 0, unsure: 0 }, false);
    localStorage.setItem(COPY_BEING_REMOVED_PREFIX + userId, "blocked");
    const { app } = await start();
    await settle(200);
    expect({ stopBlock: stopBlock(app.page), sent: traffic }).toEqual({ stopBlock: LINES, sent: [] });
    expect(await copyAsLeft(userId)).toEqual({ stop: true, waiting: 1 });
  }, 120_000);
});

describe("rules whose number is not served (a value that is no whole number from 0 to 2^53 - 1)", () => {
  it("are followed as rules without the number: the rule is applied, the change is sent once and the copy deleted (the same rules with the number: the copy stops and stays)", async () => {
    const stopped = await browserAtStart(false);
    served = rules(JUMP);
    await start();
    await vi.waitFor(() => expect(restoreStopped(stopped)).toBe(true), { timeout: 15_000, interval: 20 });
    await settle(200);
    expect(await copyAsLeft(stopped)).toEqual({ stop: true, waiting: 1 });
    await takeDown();

    for (const bad of ["1000000010", 1.5, -1, null]) {
      (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
      resetRestoreStopHoldsForTest();
      const userId = await browserAtStart(false);
      served = rules(bad);
      await start();
      await vi.waitFor(async () => expect(await copyAsLeft(userId), JSON.stringify(bad)).toBeNull(), { timeout: 15_000, interval: 50 });
      expect(localStorage.getItem(ORG_CACHE_OFF_KEY), "the rule was applied").not.toBeNull();
      expect(traffic).toContain(PUSH);
      expect(restoreStopped(userId)).toBe(false);
      await takeDown();
    }
  }, 180_000);
});

/** Another account's copy on this browser (cursor [CURSOR]), whose removal an earlier run of the rule could not make. */
async function heldRemovalOfAnother(): Promise<string> {
  const other = crypto.randomUUID();
  const cache = await openVaultCache(other);
  await cache.setCursor(CURSOR);
  cache.close();
  keepPolicyWipeNotice(other, { server: "srv", unsent: 0, unsure: 0 }, false);
  return other;
}

describe("the retry of held removals at a start, handed the rules' number", () => {
  it("another account's copy, its removal held from an earlier run, its cursor below the number: the retry marks it stopped and keeps it (the same start with no number in the rules deletes it)", async () => {
    await browserAtStart(false);
    const before = await heldRemovalOfAnother();
    served = rules();
    await start();
    await vi.waitFor(async () => expect(await copyAsLeft(before), "deleted with no number").toBeNull(), { timeout: 15_000, interval: 50 });
    await takeDown();
    (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
    resetRestoreStopHoldsForTest();

    await browserAtStart(false);
    const other = await heldRemovalOfAnother();
    served = rules(JUMP);
    await start();
    await vi.waitFor(() => expect(restoreStopped(other)).toBe(true), { timeout: 15_000, interval: 20 });
    await settle(200);
    expect(localStorage.getItem(ORG_CACHE_OFF_KEY), "the rule was applied").not.toBeNull();
    expect(await copyAsLeft(other)).toEqual({ stop: true, waiting: 0 });
  }, 120_000);
});

/** Writes [row] into the kv store of [userId]'s copy as it is. */
async function putIntoCopy(userId: string, row: { key: string; value: unknown }): Promise<void> {
  const db = await new Promise<IDBDatabase>((resolve, reject) => {
    const r = indexedDB.open(vaultDbName(userId));
    r.onsuccess = () => resolve(r.result);
    r.onerror = () => reject(r.error);
  });
  await new Promise<void>((resolve) => {
    const tx = db.transaction("kv", "readwrite");
    tx.objectStore("kv").put(row);
    tx.oncomplete = () => resolve();
  });
  db.close();
}

describe("a copy whose cursor row holds something that is not a whole number, under rules that forbid copies", () => {
  it("with the number above 0: it cannot be told, so the copy stays as it is, not stopped and not deleted (the same copy under rules with no number is deleted)", async () => {
    const control = await copyWithItems();
    await putIntoCopy(control.userId, { key: "cursor", value: 10.5 });
    expect(await readWaiting(control.userId)).toMatchObject({ kind: "read", cursor: null });
    const none = await forbiddingRulesRead();
    expect(await applyOrgOfflineCachePolicy(none.allowed, control.userId, { send: null, server: "srv", mayWrite: () => true }, { deleteWaitMs: 50 }, null)).not.toBeNull();
    expect(await copyAsLeft(control.userId), "deleted with no number").toBeNull();

    const c = await copyWithItems();
    await putIntoCopy(c.userId, { key: "cursor", value: 10.5 });
    const r = await forbiddingRulesRead();
    expect(r.jump).toBe(JUMP);
    expect(await applyOrgOfflineCachePolicy(r.allowed, c.userId, { send: null, server: "srv", mayWrite: () => true }, { deleteWaitMs: 50 }, r.jump)).toBeNull();
    expect(localStorage.getItem(ORG_CACHE_OFF_KEY), "the rule was applied").not.toBeNull();
    expect(await copyAsLeft(c.userId)).toEqual({ stop: false, waiting: 1 });
    expect(restoreStopped(c.userId)).toBe(false);
  }, 180_000);
});

/** The databases this browser holds now (their names). */
async function databases(): Promise<string[]> {
  return ((await indexedDB.databases()) ?? []).map((d) => d.name ?? "");
}

/** A sign-in's opening of [c]'s account online (enterVault, as the sign-in form calls it once the server answered). */
async function signedIn(c: Course): Promise<VaultStore> {
  const copy = await openFromCopy({ keys: c.keys, pins: c.ctx.pins, origin: ORIGIN, userId: c.userId, password: PASSWORD, knownIdentityPub: null });
  if (copy.kind !== "opened") throw new Error(copy.kind);
  c.ctx.client.setTokens({ accessToken: "a2", refreshToken: "r2" }); // the pair the sign-in's login installed
  const r = await enterVault(c.ctx, { opened: copy.opened, keys: copy.keys, wrap: copy.wrap, email: "alice@example.org", pin: copy.pin, cardNotice: null, mode: "online" });
  return r.store;
}

describe("the other side, which stays as it is, under the same rule", () => {
  it("(v) a copy that is NOT stopped (the rules' number not above its cursor) is removed as today: its change is sent once and the copy deleted", async () => {
    const c = await copyWithItems();
    served = rules(c.cursor);
    await start();
    await vi.waitFor(async () => expect(await copyAsLeft(c.userId)).toBeNull(), { timeout: 15_000, interval: 50 });
    expect(localStorage.getItem(ORG_CACHE_OFF_KEY), "the rule was applied").not.toBeNull();
    expect(traffic).toContain(PUSH);
    expect(restoreStopped(c.userId)).toBe(false);
  }, 180_000);

  it("(v) after the sign-out of the stopped copy and a new sign-in under the rule, no copy is on the device, and none is made by the opening", async () => {
    const c = await copyWithItems();
    await stoppedUnderTheRule(c);
    const app = await reload(c.userId, false);
    await click(buttonsNamed(app.page, SIGN_OUT_LABEL)[0]!);
    await vi.waitFor(() => expect(buttonsNamed(app.page, SIGN_OUT_ARMED_LABEL).length).toBe(1), { timeout: 10_000, interval: 10 });
    await click(buttonsNamed(app.page, SIGN_OUT_ARMED_LABEL)[0]!);
    await vi.waitFor(async () => expect(await copyAsLeft(c.userId)).toBeNull(), { timeout: 15_000, interval: 50 });
    await takeDown();
    expect(localStorage.getItem(ORG_CACHE_OFF_KEY), "the rule still stands").not.toBeNull();
    traffic = [];
    const store = await signedIn(c);
    await vi.waitFor(() => expect(traffic).toContain("GET /api/v1/sync"), { timeout: 15_000, interval: 20 });
    await settle(100);
    expect(store.isReadOnlyCopy()).toBe(false);
    expect(restoreStopped(c.userId)).toBe(false);
    expect(await databases()).not.toContain(vaultDbName(c.userId));
    expect(await copyAsLeft(c.userId)).toBeNull();
    store.close();
  }, 240_000);
});

/**
 * A new account's first sign-in in this browser, its copy chosen here: nothing of it is held yet (no database, so no
 * cursor at all), and its first pull's answer, once given, moves the cursor from 0 to that answer's number.
 */
async function newAccount(): Promise<Course> {
  vi.stubGlobal("localStorage", webStorage((k) => k.startsWith(RESTORE_STOP_PREFIX)));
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
  const keys: AccountKeysV2 = { kdfSalt: r.kdfSalt, kdfParams: r.kdfParams, wrappedUvk: r.wrappedUvk, encryptedIdentitySeed: r.encryptedIdentitySeed, identityPub: r.identityPub, recoveryConfirmed: true, personalWrap: r.personalWrap, genesis: r.genesis };
  localStorage.setItem(`andvari.cacheOptIn.${reg.userId}`, "1");
  expect(await databases()).not.toContain(vaultDbName(reg.userId));
  return { ctx, userId: reg.userId, personalVaultId: reg.personalVaultId, keys, cursor: 0 };
}

/** The rules read and applied as App.loadPolicy reads and applies them; [store]: the account open in the tab, else none. */
async function rulesApplied(c: Course, store: VaultStore | null): Promise<void> {
  const p = await c.ctx.wire.clientPolicy();
  expect(p.lastJumpRev, "the rules carry the number").toBe(JUMP);
  const allowed = p.offlineCacheAllowed !== false;
  const uid = store === null ? null : c.userId; // at a start before the sign-in, App holds no session of the account
  const open = store === null ? null : { userId: c.userId, personalVaultId: c.personalVaultId, pulled: () => store.pulledInThisSession(), mayWrite: (v: string) => store.mayWrite(v) };
  const question = uid === null ? null : policyWipeQuestion(open, uid);
  const sent = allowed || uid === null || question === null ? null : { send: senderForCopy(c.ctx.client, c.ctx.wire, uid, question), server: "srv", mayWrite: question };
  await applyOrgOfflineCachePolicy(allowed, uid, sent, { deleteWaitMs: 2_000 }, p.lastJumpRev);
  expect(localStorage.getItem(ORG_CACHE_OFF_KEY) !== null, "the rule was applied").toBe(!allowed);
}

/** What [userId]'s copy holds now: its stop and its cursor (null: no copy). */
async function copyCursor(userId: string): Promise<{ stop: boolean; cursor: number | null } | null> {
  const w = await readWaiting(userId);
  if (w.kind === "none") return null;
  if (w.kind !== "read") throw new Error(w.kind);
  return { stop: w.stopped, cursor: w.cursor };
}

describe("(vi) a new copy is not stopped by a number above 0 in the rules' answer", () => {
  it("rules that allow copies, answered before the first pull: the first sign-in makes its copy, its first pull is taken, and nothing is stopped", async () => {
    const c = await newAccount();
    served = rules(JUMP, true);
    await rulesApplied(c, null);
    const store = await signedIn(c);
    await vi.waitFor(async () => expect(await copyCursor(c.userId)).toEqual({ stop: false, cursor: JUMP }), { timeout: 15_000, interval: 20 });
    expect({ stopped: restoreStopped(c.userId), readOnly: store.isReadOnlyCopy() }).toEqual({ stopped: false, readOnly: false });
    store.close();
  }, 120_000);

  it("rules that allow copies, answered while the first pull is not yet answered (the copy's cursor 0), then the pull: the same", async () => {
    const c = await newAccount();
    let release!: () => void;
    syncHeld = new Promise<void>((r) => (release = r));
    const store = await signedIn(c);
    await vi.waitFor(() => expect(traffic).toContain("GET /api/v1/sync"), { timeout: 15_000, interval: 20 });
    expect(await copyCursor(c.userId), "a new copy, its cursor 0").toEqual({ stop: false, cursor: 0 });
    served = rules(JUMP, true);
    await rulesApplied(c, store);
    release();
    await vi.waitFor(async () => expect(await copyCursor(c.userId)).toEqual({ stop: false, cursor: JUMP }), { timeout: 15_000, interval: 20 });
    expect({ stopped: restoreStopped(c.userId), readOnly: store.isReadOnlyCopy() }).toEqual({ stopped: false, readOnly: false });
    store.close();
  }, 120_000);

  it("rules that allow copies, answered after the first pull was taken: the same", async () => {
    const c = await newAccount();
    const store = await signedIn(c);
    await vi.waitFor(async () => expect(await copyCursor(c.userId)).toEqual({ stop: false, cursor: JUMP }), { timeout: 15_000, interval: 20 });
    served = rules(JUMP, true);
    await rulesApplied(c, store);
    await settle(100);
    expect(await copyCursor(c.userId)).toEqual({ stop: false, cursor: JUMP });
    expect({ stopped: restoreStopped(c.userId), readOnly: store.isReadOnlyCopy() }).toEqual({ stopped: false, readOnly: false });
    store.close();
  }, 120_000);

  it("rules that forbid copies, answered before the sign-in (App's start): the first sign-in makes no copy, and nothing is stopped or shown as stopped", async () => {
    const c = await newAccount();
    served = rules(JUMP);
    await rulesApplied(c, null);
    const store = await signedIn(c);
    await vi.waitFor(() => expect(traffic).toContain("GET /api/v1/sync"), { timeout: 15_000, interval: 20 });
    await settle(100);
    expect(await databases()).not.toContain(vaultDbName(c.userId));
    expect({ stopped: restoreStopped(c.userId), readOnly: store.isReadOnlyCopy() }).toEqual({ stopped: false, readOnly: false });
    store.close();
  }, 120_000);

  it("rules that forbid copies, answered while the first pull of a copy made just before is not yet answered (its cursor 0): the copy is removed as today, not stopped", async () => {
    const c = await newAccount();
    let release!: () => void;
    syncHeld = new Promise<void>((r) => (release = r));
    const store = await signedIn(c);
    await vi.waitFor(() => expect(traffic).toContain("GET /api/v1/sync"), { timeout: 15_000, interval: 20 });
    expect(await copyCursor(c.userId), "a new copy, its cursor 0").toEqual({ stop: false, cursor: 0 });
    served = rules(JUMP);
    await rulesApplied(c, store);
    expect(await copyCursor(c.userId)).toBeNull();
    release();
    await settle(100);
    expect({ stopped: restoreStopped(c.userId), readOnly: store.isReadOnlyCopy() }).toEqual({ stopped: false, readOnly: false });
    store.close();
  }, 120_000);

  it("rules that forbid copies, answered after the first pull of a copy made just before was taken: the copy is removed as today, not stopped", async () => {
    const c = await newAccount();
    const store = await signedIn(c);
    await vi.waitFor(async () => expect(await copyCursor(c.userId)).toEqual({ stop: false, cursor: JUMP }), { timeout: 15_000, interval: 20 });
    served = rules(JUMP);
    await rulesApplied(c, store);
    expect(await copyCursor(c.userId)).toBeNull();
    expect({ stopped: restoreStopped(c.userId), readOnly: store.isReadOnlyCopy() }).toEqual({ stopped: false, readOnly: false });
    store.close();
  }, 120_000);
});
