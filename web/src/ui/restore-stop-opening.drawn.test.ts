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
import { ORG_CACHE_OFF_KEY } from "../vault/policywipe";
import { buildRegistration } from "../vault/registration";
import { markRestoreStop, RESTORE_STOP_PREFIX, resetRestoreStopHoldsForTest, restoreStopped } from "../vault/restorestop";
import { App } from "./App";
import { FORKED_COPY_OPEN, FORKED_NO_COPY, RESTORED_ASK_OPERATOR, RESTORED_KEEP_SAVES, RESTORED_STOPPED } from "./copy";
import { buttonNamed, buttonsNamed, click, closePage, draw, type Drawn, openPage, settle, type } from "./dom.testkit";
import { answerExportAsk } from "./exportask.testkit";
import { cachedAccountKeys, copyAsItIs, createWebContext, enterVault, type WebContext } from "./opensession";
import { filesWritten } from "./removal.testkit";
import { cardReadsCarriedNothing, login, markAt, RESTORE_JUMP, watchCardReads, webStorage } from "./restorestop.testkit";
import { applyOrgOfflineCachePolicy, saveSession, setOfflineCopyEnabled, WIPE_OWED_PREFIX } from "./session";
import { SIGN_OUT_ARMED_LABEL, SIGN_OUT_LABEL, SIGN_OUT_QUESTION } from "./SignOutLink";
import type { DrawnVault } from "./vaultscreen.testkit";

/**
 * A copy stopped after a jump of the server's counter, which exists here, opens for its person whatever the server's
 * rule that forbids copies or this device's own switches say ("No, the stop comes first: no
 * copy goes without its person ... the operator's rule waits for the sign-out"; "It asks about the backup file first"),
 * by whichever of its three marks the stop is known: the mark outside the copy (localStorage), the tab's hold in memory
 * where the storage refused that mark, or the copy's own mark. App is drawn whole, over the real transport, its gate, the
 * pin store and the real IndexedDB copy, with a server double that records every request and answers the rules with a
 * body the decoder takes. These cases are about an honest server.
 */
const cards = vector("instancecard.json");
const BASE: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
const ORIGIN = "https://vault.example.org";
const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 } as const;
const JUMP = 1_000_000_010;
const LINES = [RESTORED_STOPPED, RESTORED_KEEP_SAVES, RESTORED_ASK_OPERATOR];
const POLICY_READ = "GET /api/v1/client-policy";
const INSTANCE_READ = "GET /api/v1/instance";
const PUSH = "POST /api/v1/sync/push";
const OPT_OUT_KEY = "andvari.cacheOptOut";
const PASSWORD = "correct horse battery";
const BACKUP_PASSWORD = "violet-harbour-quartz-1987-ledger-sunrise";
/** The copy's items: two synced, one the server took last, one that waits in the copy (saved with the server out of reach). */
const SYNCED = ["alpha-login", "beta-login"];
const TAKEN = "taken-last-login";
const WAITING = "waiting-change-login";
const ALL = [...SYNCED, TAKEN, WAITING].sort();
/** The routes a stopped copy may send (nothing else may leave over it): the read of the reset requests and a Cancel of one among them. */
const ALLOWED = new Set(["GET /api/v1/account/keys", "POST /api/v1/auth/refresh", "POST /api/v1/auth/logout", "POST /api/v1/auth/end-session", "GET /api/v1/account/recovery-requests"]);
const notAllowed = (routes: string[]): string[] => routes.filter((r) => !ALLOWED.has(r) && !/^POST \/api\/v1\/recovery\/requests\/[A-Za-z0-9_-]{22}\/veto$/.test(r));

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
function install(): void {
  vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
    const route = `${init?.method ?? "GET"} ${new URL(url, ORIGIN).pathname}`;
    traffic.push(route);
    const json = (body: unknown) => new Response(JSON.stringify(body), { status: 200, headers: { "Content-Type": "application/json" } });
    if (route === INSTANCE_READ) return json({ cards: BASE.slice(0, 2), rotations: [] });
    if (route === POLICY_READ) return json(served);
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

type Course = { ctx: WebContext; userId: string; personalVaultId: string; keys: AccountKeysV2; cursor: number };

/**
 * Alice's kept session and her copy holding items, sealed under her own keys by a store that synced with a server double
 * ([SYNCED] and [TAKEN] taken by the server, [WAITING] left waiting in the copy), closed as at a start. [refuseMark]: the
 * browser's storage refuses the stop's localStorage mark.
 */
async function copyWithItems(refuseMark: boolean): Promise<Course> {
  vi.stubGlobal("localStorage", webStorage(refuseMark ? (k) => k.startsWith(RESTORE_STOP_PREFIX) : () => false));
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

/** What [userId]'s copy holds now: its own stop, and how many changes wait in it (null: no copy). */
async function copyAsLeft(userId: string): Promise<{ stop: boolean; waiting: number } | null> {
  const w = await readWaiting(userId);
  if (w.kind === "none") return null;
  if (w.kind !== "read") throw new Error(w.kind);
  return { stop: w.stopped, waiting: w.pending.length };
}

/** The databases this browser holds now (their names). */
async function databases(): Promise<string[]> {
  return ((await indexedDB.databases()) ?? []).map((d) => d.name ?? "");
}

/**
 * The server's rule that forbids copies, read from a `GET /client-policy` answer the decoder takes (its number above the
 * copy's cursor) and applied as App.loadPolicy applies it where no live session sends ([applyOrgOfflineCachePolicy]
 * with no sender). The case checks here that the rule was applied, and that the stopped copy was left with its change.
 */
async function ruleApplied(c: Course): Promise<void> {
  served = rules(c.cursor + RESTORE_JUMP);
  const before = traffic.length;
  const p = await createWebContext(new ApiClient(ORIGIN), ORIGIN, browserStorage, null).wire.clientPolicy();
  expect(traffic.slice(before), "the rules were read from the server").toEqual([POLICY_READ]);
  expect(p.offlineCacheAllowed).toBe(false);
  expect(await applyOrgOfflineCachePolicy(p.offlineCacheAllowed !== false, c.userId, null, {}, p.lastJumpRev)).toBeNull();
  expect(localStorage.getItem(ORG_CACHE_OFF_KEY), "the rule was applied").not.toBeNull();
  expect((await copyAsLeft(c.userId))?.waiting, "the stopped copy is left with its change").toBe(1);
}

/** The stop known by the mark outside the copy only: the storage takes the mark, the copy's own mark is never written. */
function markOutside(c: Course): void {
  expect(markRestoreStop(c.userId, markAt(c.cursor)), "the storage took the mark").toBe(true);
  expect(localStorage.getItem(RESTORE_STOP_PREFIX + c.userId)).not.toBeNull();
}

/** The stop known by the tab's hold only: the storage refuses the mark, and the copy's own mark is never written. */
function holdOnly(c: Course): void {
  expect(markRestoreStop(c.userId, markAt(c.cursor)), "the storage refused the mark").toBe(false);
  expect(restoreStopped(c.userId), "held for the tab").toBe(true);
}

/** The stop known by the copy's own mark only: the storage refuses the mark outside, and nothing is held in the tab. */
async function ownMark(c: Course): Promise<void> {
  const cache = await openVaultCache(c.userId);
  expect(await cache.setRestoreStop(markAt(c.cursor))).toBe(true);
  cache.close();
  expect(restoreStopped(c.userId), "nothing outside the copy holds the stop").toBe(false);
}

/** Another account of this browser turned its copy off: the device-wide opt-out. */
function optOut(): void {
  localStorage.setItem(OPT_OUT_KEY, String(Date.now()));
}

/** This account's copy not chosen here: its opt-in is gone (no opt-out, no rule). */
function noOptIn(c: Course): void {
  localStorage.removeItem(`andvari.cacheOptIn.${c.userId}`);
}

/** App drawn as the page's start, until the card of the kept session is drawn. */
async function start(): Promise<Drawn> {
  openPage().history.replaceState(null, "", "/");
  const app = await draw(createElement(App));
  drawn.push(app);
  await vi.waitFor(() => expect(app.page.querySelector("form, [role=alert]")).not.toBeNull(), { timeout: 30_000, interval: 10 });
  await settle(20);
  return app;
}

/** Takes every drawn App off the page. */
async function takeDown(): Promise<void> {
  for (const d of drawn) await d.unmount();
  drawn = [];
}

/** The stop's block on [page]: its paragraphs' text in order ([] when none). */
function stopBlock(page: HTMLElement): string[] {
  const block = [...page.querySelectorAll(".msg.err[role=alert]")].find((e) => e.textContent?.includes(RESTORED_STOPPED));
  return block ? [...block.querySelectorAll("p")].map((p) => p.textContent ?? "") : [];
}

/** A start that draws the stopped card. */
async function stoppedCard(): Promise<Drawn> {
  const app = await start();
  await vi.waitFor(() => expect(stopBlock(app.page)).toEqual(LINES), { timeout: 15_000, interval: 20 });
  return app;
}

/**
 * A reload of the page: App taken down, and a new document, which holds nothing for the tab (its hold of the stop is let
 * go: `resetRestoreStopHoldsForTest`); [newTab]: a new tab, whose sessionStorage is empty too. The localStorage and the
 * IndexedDB copy are the browser's and stay.
 */
async function reload(newTab: boolean): Promise<Drawn> {
  await takeDown();
  resetRestoreStopHoldsForTest();
  if (newTab) vi.stubGlobal("sessionStorage", webStorage());
  return stoppedCard();
}

/**
 * From the stopped card [app], to its end: its open form opens the copy and its items are read; a backup file is written
 * with the copy's items; locked, the card's sign-out asks about the backup file first; up to that ask nothing outside the
 * list has left; and its second click signs out and takes the copy away. [cardRead]: the tab holds the session's pair, so
 * one read of the card chain, with no credential, goes in front of the list's read.
 */
async function toItsEnd(app: Drawn, c: Course, cardRead = true): Promise<void> {
  const reads = watchCardReads();
  const fields = [...app.page.querySelectorAll('input[type="password"]')] as HTMLInputElement[];
  expect(fields.length).toBe(1);
  await type(fields[0]!, PASSWORD);
  await click(buttonNamed(app.page, FORKED_COPY_OPEN));
  await vi.waitFor(() => expect((app.page.textContent ?? "").includes(TAKEN) || (app.page.textContent ?? "").includes(FORKED_NO_COPY)).toBe(true), { timeout: 60_000, interval: 20 });
  await settle(50);
  const text = app.page.textContent ?? "";
  expect(text, "the copy opens").not.toContain(FORKED_NO_COPY);
  for (const name of ALL) expect(text, name).toContain(name);
  expect(stopBlock(app.page), "the open vault says the stop").toEqual(LINES);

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
  expect(file.payload.items.map((i: { doc: ItemDoc }) => i.doc.name).sort(), "the backup file holds the copy's items").toEqual(ALL);

  await click(buttonNamed(app.page, "Lock"));
  await vi.waitFor(() => expect(stopBlock(app.page)).toEqual(LINES), { timeout: 15_000, interval: 20 });
  await click(buttonsNamed(app.page, SIGN_OUT_LABEL)[0]!);
  const ask = () => [...app.page.querySelectorAll(".msg")].find((e) => (e.textContent ?? "").includes(SIGN_OUT_QUESTION))?.textContent ?? "";
  await vi.waitFor(() => expect(ask()).not.toBe(""), { timeout: 10_000, interval: 10 });
  expect(ask().startsWith(RESTORED_KEEP_SAVES), "the sign-out asks about the backup file first").toBe(true);
  expect((await copyAsLeft(c.userId))?.waiting, "asked, not yet signed out: the copy is kept with its change").toBe(1);
  expect(notAllowed(traffic), "the opening, the backup, the lock and the ask sent nothing but the list").toEqual(cardRead ? [INSTANCE_READ] : []);
  if (cardRead) cardReadsCarriedNothing(reads);
  expect(traffic).not.toContain(PUSH);
  await click(buttonsNamed(app.page, SIGN_OUT_ARMED_LABEL)[0]!);
  await vi.waitFor(async () => expect(await copyAsLeft(c.userId)).toBeNull(), { timeout: 15_000, interval: 50 });
  expect(restoreStopped(c.userId)).toBe(false);
}

beforeAll(async () => {
  await initSodium();
  openPage();
});
beforeEach(() => {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  served = rules(undefined, true); // no rule until a case applies one
  traffic = [];
  install();
});
afterEach(async () => {
  await takeDown();
  vi.unstubAllGlobals();
  resetRestoreStopHoldsForTest();
});
afterAll(async () => {
  await closePage();
});

describe("a stopped copy that exists opens for its person, by whichever mark its stop is known, whatever the rule or the switches say", () => {
  it("the mark outside the copy only (its own mark never written), the rule applied: the copy opens, is read and backed up, and the sign-out asks about the backup file first (the same copy with no rule: the same)", async () => {
    const control = await copyWithItems(false);
    markOutside(control);
    traffic = []; // the pin's first chain, read while the course was made
    await toItsEnd(await stoppedCard(), control);
    await takeDown();
    (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
    traffic = [];

    const c = await copyWithItems(false);
    markOutside(c);
    await ruleApplied(c);
    expect(await copyAsLeft(c.userId), "no own mark in the copy").toEqual({ stop: false, waiting: 1 });
    traffic = [];
    await toItsEnd(await stoppedCard(), c);
  }, 300_000);

  it("the tab's hold alone (the storage refused the mark, the copy has no own mark), the rule applied: the same", async () => {
    const c = await copyWithItems(true);
    holdOnly(c);
    await ruleApplied(c);
    expect(localStorage.getItem(RESTORE_STOP_PREFIX + c.userId), "nothing in the storage").toBeNull();
    expect(await copyAsLeft(c.userId), "no own mark in the copy").toEqual({ stop: false, waiting: 1 });
    traffic = [];
    // The same document: the tab's memory is what tells the stop here.
    await toItsEnd(await stoppedCard(), c);
  }, 300_000);

  it("the copy's own mark, the storage refusing the mark outside, another account's device-wide opt-out, no rule: the same", async () => {
    const c = await copyWithItems(true);
    await ownMark(c);
    optOut();
    expect(localStorage.getItem(ORG_CACHE_OFF_KEY), "no rule").toBeNull();
    traffic = [];
    await toItsEnd(await stoppedCard(), c);
  }, 300_000);

  it("the copy's own mark, the storage refusing the mark outside, the opt-out, and the rule applied: the same", async () => {
    const c = await copyWithItems(true);
    await ownMark(c);
    await ruleApplied(c);
    optOut();
    traffic = [];
    await toItsEnd(await stoppedCard(), c);
  }, 300_000);

  it("the mark outside the copy only, another account's device-wide opt-out, no rule: the same", async () => {
    const c = await copyWithItems(false);
    markOutside(c);
    optOut();
    expect(localStorage.getItem(ORG_CACHE_OFF_KEY), "no rule").toBeNull();
    traffic = [];
    await toItsEnd(await stoppedCard(), c);
  }, 300_000);

  it("the tab's hold alone (the storage refused the mark, the copy has no own mark), the device-wide opt-out, no rule: the same", async () => {
    const c = await copyWithItems(true);
    holdOnly(c);
    optOut();
    expect(localStorage.getItem(ORG_CACHE_OFF_KEY), "no rule").toBeNull();
    traffic = [];
    // The same document: the tab's memory is what tells the stop here.
    await toItsEnd(await stoppedCard(), c);
  }, 300_000);

  it("the mark outside the copy only, this account not opted in here, no rule: the same", async () => {
    const c = await copyWithItems(false);
    markOutside(c);
    noOptIn(c);
    expect(localStorage.getItem(ORG_CACHE_OFF_KEY), "no rule").toBeNull();
    traffic = [];
    await toItsEnd(await stoppedCard(), c);
  }, 300_000);

  it("the copy's own mark only (the storage refusing the mark outside), this account not opted in here, and the rule applied: the same", async () => {
    const c = await copyWithItems(true);
    await ownMark(c);
    await ruleApplied(c);
    noOptIn(c);
    expect(restoreStopped(c.userId), "only the copy's own mark tells the stop").toBe(false);
    traffic = [];
    await toItsEnd(await stoppedCard(), c);
  }, 300_000);

  it("the tab's hold alone, the device-wide opt-out, and the rule applied: the same", async () => {
    const c = await copyWithItems(true);
    holdOnly(c);
    await ruleApplied(c);
    optOut();
    expect(localStorage.getItem(RESTORE_STOP_PREFIX + c.userId), "nothing in the storage").toBeNull();
    traffic = [];
    await toItsEnd(await stoppedCard(), c);
  }, 300_000);

  for (const newTab of [false, true]) {
    const where = newTab ? "in a new tab (nothing held in the tab's memory, its sessionStorage empty)" : "after a reload (nothing held in the tab's memory)";
    it(`the mark outside only, the rule applied, ${where}: the same`, async () => {
      const c = await copyWithItems(false);
      markOutside(c);
      await ruleApplied(c);
      await stoppedCard();
      traffic = [];
      const app = await reload(newTab);
      expect(localStorage.getItem(RESTORE_STOP_PREFIX + c.userId), "the mark outside is what tells the stop").not.toBeNull();
      await toItsEnd(app, c, !newTab);
    }, 300_000);

    it(`the copy's own mark, the storage refusing the mark outside, the opt-out and the rule, ${where}: the same`, async () => {
      const c = await copyWithItems(true);
      await ownMark(c);
      await ruleApplied(c);
      optOut();
      await stoppedCard();
      await takeDown();
      resetRestoreStopHoldsForTest();
      expect(restoreStopped(c.userId), "only the copy's own mark tells the stop").toBe(false);
      traffic = [];
      if (newTab) vi.stubGlobal("sessionStorage", webStorage());
      await toItsEnd(await stoppedCard(), c, !newTab);
    }, 300_000);
  }
});

/**
 * The browser's IndexedDB, where a deletion by another tab lands just before the [nth] open of [name] (counted from 1):
 * the deletion is asked first and the open waits behind it, as the browser orders them.
 */
function deletedBeforeOpen(real: IDBFactory, name: string, nth: number): { factory: IDBFactory; opens: () => number } {
  let opens = 0;
  const open = (n: string, version?: number): IDBOpenDBRequest => {
    if (n === name && ++opens === nth) real.deleteDatabase(n);
    return version === undefined ? real.open(n) : real.open(n, version);
  };
  const factory = { open, deleteDatabase: real.deleteDatabase.bind(real), cmp: real.cmp.bind(real), databases: real.databases?.bind(real) } as unknown as IDBFactory;
  return { factory, opens: () => opens };
}

describe("the opening of a stopped copy under the rule or the switches makes nothing", () => {
  for (const by of ["the copy's own mark", "the mark outside"] as const) {
    it(`known by ${by}: a deletion by another tab between the check that the copy exists and its opening leaves no copy behind (without the deletion the copy's keys are read)`, async () => {
      const c = await copyWithItems(by === "the copy's own mark");
      if (by === "the copy's own mark") await ownMark(c);
      else markOutside(c);
      await ruleApplied(c);
      expect(await cachedAccountKeys(c.userId), "without the deletion the copy is opened").toEqual(c.keys);

      const real = indexedDB;
      const raced = deletedBeforeOpen(real, vaultDbName(c.userId), 2);
      (globalThis as { indexedDB?: IDBFactory }).indexedDB = raced.factory;
      expect(await cachedAccountKeys(c.userId), "the copy was gone by its opening").toBeNull();
      expect(raced.opens(), "the check, then the opening").toBe(2);
      (globalThis as { indexedDB?: IDBFactory }).indexedDB = real;
      expect(await databases(), "no database is left behind").not.toContain(vaultDbName(c.userId));
    }, 180_000);
  }

  it("a stopped copy whose database is not this account's copy (another owner's stamp, or a store missing) is not opened under the rule, and is left as it is (the same database stamped as this account's: its keys are read)", async () => {
    const c = await copyWithItems(false);
    markOutside(c);
    await ruleApplied(c);
    expect(await cachedAccountKeys(c.userId)).toEqual(c.keys);
    const raw = async (fn: (db: IDBDatabase) => Promise<unknown>): Promise<unknown> => {
      const db = await new Promise<IDBDatabase>((resolve, reject) => {
        const r = indexedDB.open(vaultDbName(c.userId));
        r.onsuccess = () => resolve(r.result);
        r.onerror = () => reject(r.error);
      });
      try {
        return await fn(db);
      } finally {
        db.close();
      }
    };
    const kv = (db: IDBDatabase, mode: IDBTransactionMode) => db.transaction("kv", mode).objectStore("kv");
    const owner = () => raw((db) => new Promise((resolve) => {
      const r = kv(db, "readonly").get("userId");
      r.onsuccess = () => resolve((r.result as { value?: unknown } | undefined)?.value);
    }));
    await raw((db) => new Promise<void>((resolve) => {
      const tx = db.transaction("kv", "readwrite");
      tx.objectStore("kv").put({ key: "userId", value: "another-account" });
      tx.oncomplete = () => resolve();
    }));
    expect(await cachedAccountKeys(c.userId), "another owner's stamp: not opened").toBeNull();
    expect(await owner(), "left as it is").toBe("another-account");

    // A database of this account's name holding only its kv store, stamped as this account's.
    (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
    await new Promise<void>((resolve) => {
      const r = indexedDB.open(vaultDbName(c.userId), 1);
      r.onupgradeneeded = () => {
        const s = r.result.createObjectStore("kv", { keyPath: "key" });
        s.put({ key: "userId", value: c.userId });
        s.put({ key: "accountKeys.v2", value: c.keys });
      };
      r.onsuccess = () => {
        r.result.close();
        resolve();
      };
    });
    expect(await cachedAccountKeys(c.userId), "a store missing: not opened").toBeNull();
    expect(await owner(), "left as it is").toBe(c.userId);
  }, 180_000);

  it("a stop held outside a copy that does not exist: nothing is opened and no database is made (the same stop over the copy: its keys are read)", async () => {
    const c = await copyWithItems(false);
    markOutside(c);
    await ruleApplied(c);
    expect(await cachedAccountKeys(c.userId)).toEqual(c.keys);
    const other = crypto.randomUUID();
    markRestoreStop(other, markAt(10));
    localStorage.setItem(`andvari.cacheOptIn.${other}`, "1");
    expect(restoreStopped(other)).toBe(true);
    expect(await cachedAccountKeys(other)).toBeNull();
    expect(await copyAsItIs(other)).toEqual({ kind: "none" });
    expect(await databases()).not.toContain(vaultDbName(other));
  }, 180_000);
});

/** A sign-in's opening of [c]'s account online (enterVault, as the sign-in form calls it once the server answered). */
async function signedIn(c: Course): Promise<{ readOnly: boolean; close: () => void }> {
  const copy = await openFromCopy({ keys: c.keys, pins: c.ctx.pins, origin: ORIGIN, userId: c.userId, password: PASSWORD, knownIdentityPub: null });
  if (copy.kind !== "opened") throw new Error(copy.kind);
  c.ctx.client.setTokens({ accessToken: "a2", refreshToken: "r2" }); // the pair the sign-in's login installed
  const r = await enterVault(c.ctx, { opened: copy.opened, keys: copy.keys, wrap: copy.wrap, email: "alice@example.org", pin: copy.pin, cardNotice: null, mode: "online" });
  return { readOnly: r.store.isReadOnlyCopy(), close: () => r.store.close() };
}

describe("what stays as it was: a copy that is not stopped, a new sign-in, and a wipe that is owed", () => {
  it("a copy that is not stopped is hidden by the rule (another account's, not opened, nothing made) and removed by its application (before the rule its keys are read)", async () => {
    const c = await copyWithItems(false);
    const bob = crypto.randomUUID();
    const cache = await openVaultCache(bob);
    expect(await cache.setAccountKeysV2(c.keys)).toBe(true);
    cache.close();
    localStorage.setItem(`andvari.cacheOptIn.${bob}`, "1");
    expect(await cachedAccountKeys(bob), "before the rule").toEqual(c.keys);
    served = rules(c.cursor);
    const p = await createWebContext(new ApiClient(ORIGIN), ORIGIN, browserStorage, null).wire.clientPolicy();
    expect(await applyOrgOfflineCachePolicy(p.offlineCacheAllowed !== false, c.userId, null, {}, p.lastJumpRev)).toBeNull();
    expect(localStorage.getItem(ORG_CACHE_OFF_KEY), "the rule was applied").not.toBeNull();
    expect(await copyAsLeft(c.userId), "removed by the rule").toBeNull();
    expect(await cachedAccountKeys(bob), "hidden by the rule").toBeNull();
    expect(await copyAsItIs(bob)).toEqual({ kind: "none" });
    expect(await databases(), "left as it is").toContain(vaultDbName(bob));
    expect(await databases(), "nothing made").not.toContain(vaultDbName(c.userId));
  }, 180_000);

  it("a copy that is not stopped is hidden by the device-wide opt-out, and removed by its person's switch (before the opt-out its keys are read)", async () => {
    const c = await copyWithItems(false);
    expect(await cachedAccountKeys(c.userId), "before the opt-out").toEqual(c.keys);
    optOut();
    expect(await cachedAccountKeys(c.userId), "released").toEqual(c.keys);
    expect((await copyAsItIs(c.userId)).kind).toBe("read");
    expect((await copyAsLeft(c.userId))?.waiting, "left as it is").toBe(1);
    await setOfflineCopyEnabled(c.userId, false);
    expect(await copyAsLeft(c.userId), "removed by the switch").toBeNull();
  }, 180_000);

  it("a new sign-in under the device-wide opt-out makes no copy (the same sign-in with the copy chosen makes one)", async () => {
    const control = await copyWithItems(false);
    await setOfflineCopyEnabled(control.userId, false);
    localStorage.removeItem(`andvari.cacheChoice.${control.userId}`); // the account's own no lifted, then its opt-in written
    localStorage.setItem(`andvari.cacheOptIn.${control.userId}`, "1");
    const made = await signedIn(control);
    expect(made.readOnly).toBe(false);
    expect(await databases(), "chosen: a copy is made").toContain(vaultDbName(control.userId));
    made.close();

    (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
    const c = await copyWithItems(false);
    await setOfflineCopyEnabled(c.userId, false); // the switch off: the account's own no, and the copy removed
    expect(localStorage.getItem(`andvari.cacheChoice.${c.userId}`)).toBe("no");
    expect(await databases()).not.toContain(vaultDbName(c.userId));
    const s = await signedIn(c);
    await settle(100);
    expect(s.readOnly).toBe(false);
    expect(await databases(), "no copy is made").not.toContain(vaultDbName(c.userId));
    s.close();
  }, 240_000);

  for (const state of ["the mark outside only, under the rule", "the copy's own mark, under the opt-out"] as const) {
    it(`a wipe of the stopped copy still owed (its person's sign-out, its tab closed before the wipe), ${state}: the wipe is made, and nothing is made in its place (without the owed wipe the copy is opened)`, async () => {
      const own = state === "the copy's own mark, under the opt-out";
      const c = await copyWithItems(own);
      if (own) {
        await ownMark(c);
        optOut();
      } else {
        markOutside(c);
        await ruleApplied(c);
      }
      expect(await cachedAccountKeys(c.userId), "without the owed wipe").toEqual(c.keys);
      localStorage.setItem(WIPE_OWED_PREFIX + c.userId, "1");
      expect(await cachedAccountKeys(c.userId)).toBeNull();
      expect(await databases(), "the wipe is made").not.toContain(vaultDbName(c.userId));
      localStorage.removeItem(WIPE_OWED_PREFIX + c.userId);
      expect(await cachedAccountKeys(c.userId)).toBeNull();
      expect(await databases(), "and nothing is made in its place").not.toContain(vaultDbName(c.userId));
    }, 180_000);

    it(`a wipe of the stopped copy still owed that the browser's storage refuses to make (its deletion refused), ${state}: the reader that made the wipe is not given the copy, and the copy is left as it is`, async () => {
      const own = state === "the copy's own mark, under the opt-out";
      const c = await copyWithItems(own);
      if (own) {
        await ownMark(c);
        optOut();
      } else {
        markOutside(c);
        await ruleApplied(c);
      }
      expect(await cachedAccountKeys(c.userId), "without the owed wipe").toEqual(c.keys);
      const g = globalThis as { indexedDB?: IDBFactory };
      const real = g.indexedDB!;
      // The same storage, whose deletions are refused: an open answers, a deletion throws.
      g.indexedDB = new Proxy(real, {
        get(t, k) {
          if (k === "deleteDatabase") {
            return () => {
              throw new Error("storage refused the deletion");
            };
          }
          const v = Reflect.get(t, k) as unknown;
          return typeof v === "function" ? (v as (...a: unknown[]) => unknown).bind(t) : v;
        },
      });
      try {
        localStorage.setItem(WIPE_OWED_PREFIX + c.userId, "1");
        expect(await cachedAccountKeys(c.userId), "the copy whose wipe was asked for is not given to the reader").toBeNull();
      } finally {
        g.indexedDB = real;
      }
      expect(await databases(), "the copy is left as it is").toContain(vaultDbName(c.userId));
    }, 180_000);
  }
});
