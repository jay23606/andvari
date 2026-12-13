import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy and the held store live
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import { ApiError } from "../api/client";
import type { Mutation, PushResponse, WireItem, WireVault } from "../api/types";
import { initSodium } from "../crypto/sodium";
import type { Account } from "./account";
import * as copy from "../ui/copy";
import { COPY_NOT_REMOVED_HELD_MOVE, FORGET_HELD_ASK, offlineCopyRemovedNowText, policyWipeText, stoppedCopyRemoveAsk, unsentLine } from "../ui/copy";
import { heldAtServer, household, lock, login, offline, online, openAccount, type Session as HouseholdSession, tabOf as householdTab, waitingIn, webLocks, webStorage } from "../ui/offline-copy-per-account.testkit";
import { saveErrorText } from "../ui/saveerror";
import { ALICE } from "./fakesyncserver.testkit";
import { cachedAccountKeys, expireHeldCopies, gatedCache } from "../ui/opensession";
import { queueLossQuestion } from "../ui/Settings";
import { lostChangesLine } from "../ui/sessionend";
import {
  applyOrgOfflineCachePolicy,
  earlierCopyOf,
  finishWaitingTurnOff,
  forgetEarlierAccount,
  heldCopiesKeptApart,
  lostKeepingHeld,
  type OwnCopyTab,
  pendingLostKeepingHeld,
  removeStoppedCopy,
  setOfflineCopyEnabled,
  turnOffWaits,
  turnOwnOfflineCopyOff,
  wipeLocalAccountState,
  wipeVaultCache,
} from "../ui/session";
import { signOutAsk } from "../ui/SignOutLink";
import { forgetHeldSession, forgetServerAsk } from "../ui/Welcome";
import { HeldOnlyCache, type HeldVaultRecord, heldDbName, markCopyStopped, openVaultCache, vaultDbName } from "./idbcache";
import { COPY_BEING_REMOVED_PREFIX, copyRemovalWaits, ORG_CACHE_OFF_KEY, OWN_TURN_OFF_PREFIX, ownTurnOffRuns, type PolicyWipeNotice, senderForCopy, TURN_OFF_WAITS_PREFIX, WIPE_OWED_PREFIX } from "./policywipe";
import { markRestoreStop } from "./restorestop";
import { recordSelfIdentityPub } from "./selfidentity";
import { VaultStore } from "./store";

/**
 * The closing matrix for the web's offline copy (C) and held store (H) of one account, one row per end of the table,
 * starting state and carry, each with a stop of the browser tab after every step of the end and a fresh start.
 *
 * The ends (the table, there are no others):
 * - the account's own ends, which take C and H: the person's own Sign out (SignOutLink's question, then App.signOut's
 *   wipe), Forget this server (Welcome forgetServerAsk, then forgetHeldSession), Forget the earlier account (the second
 *   confirmation's earlierCopyOf, then forgetEarlierAccount), and this tab's own confirmed account deletion
 *   (wipeLocalAccountState, after the deletion's own question);
 * - the ends that take C and keep H, carrying the copy's own holding area into H first: the own turn-off (now, and a
 *   waiting one finishing at the next opening), Settings' "Remove the offline copy now" (queueLossQuestion, then the
 *   wipe), the first screen's "Remove this browser's copy" of a stopped copy (lostKeepingHeld, then removeStoppedCopy),
 *   a server end (App.signOut for an end that is not the person's own: the revoked frame, invalid_refresh,
 *   session_revoked, the kit time-out and the operator-account end all take this one road), and the policy removal
 *   (applyOrgOfflineCachePolicy as App runs it, which learns, sends once, carries and removes);
 * - the expiry of a held copy on its day (opensession expireHeldCopies, at every start).
 *
 * The starting state of the account U (fixed names, so a row reads the same at every run):
 * - Q empty / holding: holding is one change waiting in C's queue (q1, for U's own vault) and one change parked in a
 *   held copy in C's own holding area (q3, in the held copy "vault-cq"): the copy's unsent changes. The queue's change is
 *   what an end that keeps H really loses; the parked one is carried into H.
 * - P empty / holding: holding is one change parked with a held copy in H (p4, in "vault-hp").
 * - held copies none / some: some adds held copies that hold no change, one in C's holding area ("vault-ch") and one in
 *   H ("vault-hh"). A parked change always lives in a held copy, so Q and P holding bring their own held copy with them.
 * - the carry works / fails by a read failure (the one read inside the copy that keeps its held copies apart fails) /
 *   fails by quota (H refuses a write with QuotaExceededError). Quota can only fail a carry that has something to write
 *   to H (C's holding area holds a held copy); with nothing to write the carry has nothing to fail at, and the row is
 *   the carry-works row.
 * The server answers every change it is sent with its own refusal ("denied"), so no change is taken as sent, and a
 * second account B on the same browser keeps its own C, H and marks throughout.
 *
 * A stop is the tab dying at a step: every IndexedDB open or deletion, every Web Lock asked for and every push the end
 * makes is a step, and from the stop on none of them is answered. The fresh start is a new page on the same browser
 * profile (its IndexedDB and localStorage as the stop left them, the dead tab's locks let go, fresh modules): App's start
 * (the owed wipes finished, the held copies' days ended, the forgettings settled), the rule's next read where the server's
 * rule stands, and the next opening's finish of a turn-off that waits.
 *
 * Asserted for each row, by the rules the offline copy closes on:
 * - R1: the unsent changes and the held copies at rest after the end are those before, minus exactly what the table says
 *   the end takes (and, where the carry failed, all of them, until the next start retries).
 * - R2: the count the question or notice shows equals exactly what is lost; an end that asks asks wherever something is
 *   lost.
 * - R3: where the carry failed, C is still there, with its removal owed (the copy closed), and sealed: a store's own gate
 *   (the one its save and its removal ask first) refuses a change, with the line for a sealed copy, and a store whose
 *   connection on C was opened before the end (another tab) cannot queue a change into it, so C at rest stays as it was.
 *   That connection stays open through the next start, which makes the end all the same.
 * - R4: after each stop and a fresh start, the end state (what is at rest, whether C and H exist, U's marks) is the end
 *   state of the same row without a stop, after the same start. A stop that comes before the end's first durable write
 *   (C, H and U's keys at the stop are byte for byte what they were when the end began) leaves the end not made at all:
 *   there, and only there, the state after the start may instead be the one the same start leaves where the person never
 *   asked for the end (nothing lost, nothing half made). Any third state is red.
 * - R5: B's C, H and marks are byte-identical before and after.
 * - R12: the line the end shows is the line made from the truth of the row, in the approved words already wired.
 */

// ---------------------------------------------------------------------------------------------------------------------
// The rows

type End =
  | "sign_out"
  | "forget_server"
  | "forget_earlier"
  | "account_deletion"
  | "turn_off_now"
  | "turn_off_waiting"
  | "remove_now"
  | "remove_stopped_copy"
  | "server_end"
  | "policy_removal"
  | "expiry";

const TAKE_H: readonly End[] = ["sign_out", "forget_server", "forget_earlier", "account_deletion"];
const KEEP_H: readonly End[] = ["turn_off_now", "turn_off_waiting", "remove_now", "remove_stopped_copy", "server_end", "policy_removal"];
const ENDS: readonly End[] = [...TAKE_H, ...KEEP_H, "expiry"];

type Carry = "works" | "read_fails" | "quota";

interface State {
  readonly q: boolean;
  readonly p: boolean;
  readonly held: boolean;
}

/**
 * The rows that cannot occur, with the reason (the generator leaves them out):
 * - an end that takes H (the four own ends) and the expiry never carry anything, so their carry cannot fail: only their
 *   carry-works rows exist;
 * - a turn-off waits only where a change in the queue was not sent: the waiting turn-off's rows with Q empty cannot occur
 *   (with nothing queued the turn-off removes the copy at once and never waits).
 */
function rowOccurs(end: End, s: State, carry: Carry): boolean {
  if ((TAKE_H.includes(end) || end === "expiry") && carry !== "works") return false;
  if (end === "turn_off_waiting" && !s.q) return false;
  return true;
}

const STATES: readonly State[] = [false, true].flatMap((q) => [false, true].flatMap((p) => [false, true].map((held) => ({ q, p, held }))));
const CARRIES: readonly Carry[] = ["works", "read_fails", "quota"];

// ---------------------------------------------------------------------------------------------------------------------
// The browser, the tab and its stop

const DAY = 86_400_000;
const SERVER = "Family server";
const PERSONAL = "vault-personal";
/** Limits so long that no timer of a dead tab runs again while a row runs. */
const NO_TIMER = { requestMs: 3_600_000, attemptMs: 3_600_000, deleteWaitMs: 3_600_000, heldReadMs: 3_600_000 } as const;

let seq = 0;
/** A fresh pair of account ids for each run: a dead tab's run in this page's modules is never met by another run. */
function ids(): { u: string; b: string } {
  seq++;
  const n = seq.toString(16).padStart(12, "0");
  return { u: `dddddddd-dddd-4ddd-8ddd-${n}`, b: `bbbbbbbb-bbbb-4bbb-8bbb-${n}` };
}

/** Counts the steps of the end and, at [stopAt], kills the tab: no step from then on is answered. */
class Stop {
  armed = false;
  count = 0;
  dead = false;
  readonly died: Promise<void>;
  private fire: () => void = () => {};
  constructor(readonly stopAt: number | null) {
    this.died = new Promise<void>((r) => (this.fire = r));
  }
  /** Whether the step goes on. */
  step(): boolean {
    if (this.dead) return false;
    if (!this.armed) return true;
    if (this.stopAt !== null && this.count === this.stopAt) {
      this.dead = true;
      this.fire();
      return false;
    }
    this.count++;
    return true;
  }
}

/** An IndexedDB request no answer ever comes to (the tab is gone). */
function deadRequest(): IDBOpenDBRequest {
  return {
    result: undefined,
    error: null,
    readyState: "pending",
    source: null,
    transaction: null,
    onsuccess: null,
    onerror: null,
    onupgradeneeded: null,
    onblocked: null,
    addEventListener: () => {},
    removeEventListener: () => {},
    dispatchEvent: () => false,
  } as unknown as IDBOpenDBRequest;
}

/** The tab's IndexedDB: the browser's own, each open and deletion a step. */
function tabIndexedDB(base: IDBFactory, stop: Stop): IDBFactory {
  return {
    open: (name: string, version?: number) => (stop.step() ? (version === undefined ? base.open(name) : base.open(name, version)) : deadRequest()),
    deleteDatabase: (name: string) => (stop.step() ? base.deleteDatabase(name) : deadRequest()),
    databases: () => base.databases(),
    cmp: (a: unknown, b: unknown) => base.cmp(a, b),
  } as IDBFactory;
}

/** The tab's Web Locks: each lock asked for a step. */
function tabLocks(stop: Stop) {
  const inner = webLocks();
  return {
    request(name: string, a: unknown, b?: unknown): Promise<unknown> {
      if (!stop.step()) return new Promise(() => {});
      return inner.request(name, a, b);
    },
  };
}

const persistent = { persist: async () => true, persisted: async () => true };

/** One browser profile: its IndexedDB and its localStorage outlive a tab. */
interface Browser {
  readonly base: IDBFactory;
  readonly local: Storage;
}

function freshProfile(): Browser {
  const b: Browser = { base: new FakeIDBFactory() as unknown as IDBFactory, local: webStorage() };
  vi.stubGlobal("localStorage", b.local);
  return b;
}

/** A page of the browser: its own sessionStorage and Web Locks, the profile's IndexedDB through [stop]'s steps. */
function page(b: Browser, stop: Stop | null): void {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = stop === null ? b.base : tabIndexedDB(b.base, stop);
  vi.stubGlobal("sessionStorage", webStorage());
  vi.stubGlobal("navigator", { locks: stop === null ? webLocks() : tabLocks(stop), storage: persistent });
}

/** Waits until nothing more of a dead tab runs (what it had under way reaches its next step and stops there). */
async function quiet(): Promise<void> {
  for (let i = 0; i < 25; i++) await new Promise((r) => setTimeout(r, 0));
}

/**
 * The timers a tab sets, from now until [end]: [end] clears every one that has not run, as the tab's page closing does.
 * The code under test reads the page's globals (IndexedDB, localStorage, the locks) when it runs, so a timer of an ended
 * tab left to run would wake that tab's work in a later row's browser and write there. (IndexedDB's own tasks run by
 * setImmediate, which this leaves alone.)
 */
function tabTimers(): { end(): void } {
  const realSet = globalThis.setTimeout;
  const realClear = globalThis.clearTimeout;
  const realSetEvery = globalThis.setInterval;
  const realClearEvery = globalThis.clearInterval;
  const once = new Set<ReturnType<typeof setTimeout>>();
  const every = new Set<ReturnType<typeof setInterval>>();
  globalThis.setTimeout = ((fn: (...a: unknown[]) => void, ms?: number, ...args: unknown[]) => {
    const id = realSet(() => {
      once.delete(id);
      fn(...args);
    }, ms);
    once.add(id);
    return id;
  }) as typeof setTimeout;
  globalThis.setInterval = ((fn: (...a: unknown[]) => void, ms?: number, ...args: unknown[]) => {
    const id = realSetEvery(fn, ms, ...args);
    every.add(id);
    return id;
  }) as typeof setInterval;
  return {
    end() {
      globalThis.setTimeout = realSet;
      globalThis.setInterval = realSetEvery;
      for (const id of once) realClear(id);
      for (const id of every) realClearEvery(id);
      once.clear();
      every.clear();
    },
  };
}

/** The keys and values of [b]'s localStorage that name an account other than [u] and [other]: another run's. */
function foreignKeys(b: Browser, u: string, other: string): string[] {
  const out: string[] = [];
  for (let i = 0; i < b.local.length; i++) {
    const k = b.local.key(i)!;
    const kv = `${k}=${b.local.getItem(k) ?? ""}`;
    const ids = kv.match(/[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-8[0-9a-f]{3}-[0-9a-f]{12}/g) ?? [];
    if (ids.some((id) => id !== u && id !== other)) out.push(k);
  }
  return out;
}

// ---------------------------------------------------------------------------------------------------------------------
// The faults of the carry (test-only)

/** The one read inside the copy that keeps its held copies apart fails (it alone reads grants, items and the queue together). */
function failTheCarryRead(): void {
  const transaction = IDBDatabase.prototype.transaction;
  vi.spyOn(IDBDatabase.prototype, "transaction").mockImplementation(function (this: IDBDatabase, names: string | string[], mode?: IDBTransactionMode) {
    const list = Array.isArray(names) ? names : [names];
    if (list.includes("grants") && list.includes("items") && list.includes("queue") && list.includes("held")) throw new DOMException("the read failed", "UnknownError");
    return transaction.call(this, names, mode);
  });
}

/** The browser refuses every write to a held store: its quota is used up. */
function heldStoreQuotaFull(): void {
  const put = IDBObjectStore.prototype.put;
  vi.spyOn(IDBObjectStore.prototype, "put").mockImplementation(function (this: IDBObjectStore, value: unknown, key?: IDBValidKey) {
    if (this.transaction.db.name.startsWith(heldDbName(""))) throw new DOMException("the quota is used up", "QuotaExceededError");
    return key === undefined ? put.call(this, value) : put.call(this, value, key);
  });
}

function armFault(carry: Carry): void {
  if (carry === "read_fails") failTheCarryRead();
  if (carry === "quota") heldStoreQuotaFull();
}

// ---------------------------------------------------------------------------------------------------------------------
// The state at rest, read raw (never through the code under test)

type Dump = Record<string, [unknown, unknown][]>;

async function dumpDb(base: IDBFactory, name: string): Promise<Dump | null> {
  if (!(await base.databases()).some((d) => d.name === name)) return null;
  const db = await new Promise<IDBDatabase>((resolve, reject) => {
    const r = base.open(name);
    r.onsuccess = () => resolve(r.result);
    r.onerror = () => reject(r.error);
  });
  try {
    const out: Dump = {};
    for (const s of [...db.objectStoreNames].sort()) {
      const st = db.transaction([s], "readonly").objectStore(s);
      const [keys, values] = await Promise.all([
        new Promise<IDBValidKey[]>((resolve, reject) => {
          const r = st.getAllKeys();
          r.onsuccess = () => resolve(r.result);
          r.onerror = () => reject(r.error);
        }),
        new Promise<unknown[]>((resolve, reject) => {
          const r = st.getAll();
          r.onsuccess = () => resolve(r.result);
          r.onerror = () => reject(r.error);
        }),
      ]);
      out[s] = keys.map((k, i) => [k, values[i]]);
    }
    return out;
  } finally {
    db.close();
  }
}

/** What is at rest of one account: its copy, its held store, its unsent changes and held copies, its keys. */
interface AtRest {
  readonly c: boolean;
  readonly h: boolean;
  /** Every unsent change at rest, wherever (C's queue, C's holding area, H), by id. */
  readonly changes: string[];
  /** Every held copy at rest, wherever (C's holding area, H), by its key, with its parked changes and items as kept. */
  readonly held: string[];
  /** The account's keys in localStorage (and the device-wide ones beside them), the account's id written as "U". */
  readonly marks: string[];
}

function heldRowsOf(d: Dump | null): { key: string; parked: string[]; items: unknown }[] {
  return (d?.held ?? []).map(([k, v]) => {
    const row = v as { parked?: { mutationId: string }[]; items?: unknown };
    return { key: String(k), parked: (row.parked ?? []).map((m) => m.mutationId).sort(), items: row.items ?? [] };
  });
}

async function atRest(b: Browser, userId: string, other: string): Promise<AtRest> {
  const [c, h] = await Promise.all([dumpDb(b.base, vaultDbName(userId)), dumpDb(b.base, heldDbName(userId))]);
  const queued = (c?.queue ?? []).map(([, v]) => (v as { mutation: Mutation }).mutation.mutationId);
  const rows = [...heldRowsOf(c), ...heldRowsOf(h)];
  const changes = [...new Set([...queued, ...rows.flatMap((r) => r.parked)])].sort();
  const held = [...new Set(rows.map((r) => `${r.key} parked=${r.parked.join(",")} items=${JSON.stringify(r.items)}`))].sort();
  const marks: string[] = [];
  for (let i = 0; i < b.local.length; i++) {
    const k = b.local.key(i)!;
    if (k.includes(other)) continue;
    const v = b.local.getItem(k) ?? "";
    marks.push(`${k.split(userId).join("U")}=${v.split(userId).join("U").split(other).join("B").replace(/[0-9]+/g, "#")}`);
  }
  return { c: c !== null, h: h !== null, changes, held, marks: marks.sort() };
}

/** B's copy, held store and keys, byte for byte. */
async function rawOf(b: Browser, userId: string): Promise<string> {
  const keys: string[] = [];
  for (let i = 0; i < b.local.length; i++) {
    const k = b.local.key(i)!;
    if (k.includes(userId)) keys.push(`${k}=${b.local.getItem(k)}`);
  }
  return JSON.stringify({ c: await dumpDb(b.base, vaultDbName(userId)), h: await dumpDb(b.base, heldDbName(userId)), keys: keys.sort() });
}

/**
 * What the end wrote between two of {@link rawOf}'s readings: C's stores, H's stores and the keys that changed; null:
 * nothing. The mark of the account's own turn-off while it runs is not counted as a write of the end: it stands for the
 * copy's lock across tabs (no store queues into the copy while the run holds it), holds nothing of the end (not the
 * choice, not a count, not a removal), and every start clears it.
 */
function changedAtRest(was: string, now: string): string | null {
  const runMark = (kv: string): boolean => kv.startsWith(OWN_TURN_OFF_PREFIX);
  const a = JSON.parse(was) as { c: Dump | null; h: Dump | null; keys: string[] };
  const z = JSON.parse(now) as { c: Dump | null; h: Dump | null; keys: string[] };
  a.keys = a.keys.filter((k) => !runMark(k));
  z.keys = z.keys.filter((k) => !runMark(k));
  if (show(a) === show(z)) return null;
  const out: string[] = [];
  for (const db of ["c", "h"] as const) {
    if ((a[db] === null) !== (z[db] === null)) out.push(`${db.toUpperCase()} ${a[db] === null ? "made" : "deleted"}`);
    else if (a[db] !== null && z[db] !== null) {
      for (const s of new Set([...Object.keys(a[db]!), ...Object.keys(z[db]!)])) if (show(a[db]![s]) !== show(z[db]![s])) out.push(`${db.toUpperCase()}.${s}`);
    }
  }
  const name = (kv: string): string => kv.slice(0, kv.indexOf("=")).replace(/[0-9a-f]{8}-[0-9a-f-]{27}/g, "U");
  for (const k of new Set([...a.keys.filter((x) => !z.keys.includes(x)), ...z.keys.filter((x) => !a.keys.includes(x))].map(name))) out.push(`key ${k}`);
  return out.join(", ");
}

// ---------------------------------------------------------------------------------------------------------------------
// The account's state, built at rest

const change = (id: string, vaultId: string): Mutation => ({ mutationId: id, op: "delete", itemId: `item-${id}`, vaultId, baseItemRev: 1 });
const vaultRow = (vaultId: string, type: string): WireVault => ({ vaultId, type, rev: 1, metaBlob: "meta", createdAt: 1 });
function heldCopy(vaultId: string, parked: Mutation[], expungeAt: number): HeldVaultRecord {
  return { vault: vaultRow(vaultId, "shared"), grant: null, items: [], reason: "removed", verified: false, parked, expungeAt };
}

const IDENTITY = { identityPub: new Uint8Array(32).fill(7) } as unknown as Account;
/** One address per account role, the same at every run (the address's record is then the same key at every run). */
const emailOf = (userId: string): string => (userId.startsWith("bbbbbbbb") ? "other@example.org" : "earlier@example.org");

/** [userId]'s copy, on here, with what [s] holds; held copies until [day]. */
async function buildAccount(userId: string, s: State, day: number): Promise<void> {
  await setOfflineCopyEnabled(userId, true);
  const cache = await openVaultCache(userId);
  try {
    if (!cache.durable) throw new Error("rig: the copy is not on");
    await cache.upsertVault(vaultRow(PERSONAL, "personal"));
    if (s.q) {
      expect(await cache.enqueue(change("q1", PERSONAL)), "rig: q1 waits in the copy").toBe(true);
      await cache.putHeld(heldCopy("vault-cq", [change("q3", "vault-cq")], day));
    }
    if (s.held) await cache.putHeld(heldCopy("vault-ch", [], day));
  } finally {
    cache.close();
  }
  const h = new HeldOnlyCache(userId);
  if (s.held) await h.putHeld(heldCopy("vault-hh", [], day));
  if (s.p) await h.putHeld(heldCopy("vault-hp", [change("p4", "vault-hp")], day));
  recordSelfIdentityPub(userId, IDENTITY, emailOf(userId));
}

/** The second account: a copy with a queued change and a parked one, a held store with a parked change, a waiting turn-off. */
async function buildOther(b: string): Promise<void> {
  await buildAccount(b, { q: true, p: true, held: true }, Date.now() + 30 * DAY);
  localStorage.setItem(TURN_OFF_WAITS_PREFIX + b, "1");
}

const MARK = { at: 1, cursor: 3, served: 9 };

// ---------------------------------------------------------------------------------------------------------------------
// The tab of U, the server's answers

const denied = async (m: Mutation[]): Promise<PushResponse> => ({ rev: 1, results: m.map((x) => ({ mutationId: x.mutationId, status: "denied" as const })) });
const unreachable = async (): Promise<PushResponse> => {
  throw new TypeError("Failed to fetch");
};

/** A tab holding U's session whose pushes are steps of [stop] and are answered by [push]. */
function tabOf(userId: string, push: (m: Mutation[]) => Promise<PushResponse>, stop: Stop | null): OwnCopyTab {
  const wire = {
    pushMutations: (m: Mutation[]) => (stop === null || stop.step() ? push(m) : new Promise<PushResponse>(() => {})),
  };
  return { client: { getTokens: () => ({}), boundUserId: userId }, wire: wire as unknown as OwnCopyTab["wire"], mayWrite: () => true };
}

// ---------------------------------------------------------------------------------------------------------------------
// What each end shows and does

interface Asked {
  /** Whether a question was shown before the removal. */
  readonly asked: boolean;
  /** The count the question or the notice showed (null: none shown, or "can't tell"). */
  readonly count: number | null;
  /** Whether a count was shown at all. */
  readonly counted: boolean;
  /** The line shown, and the line made from the truth of the row. */
  readonly line: unknown;
  readonly truth: unknown;
  /** The end removed in its question's step (a turn-off with nothing left unsent). */
  readonly removedInAsk: boolean;
}

interface Truth {
  readonly lost: number;
  readonly heldKept: number;
  readonly parkedKept: number;
  readonly carryFails: boolean;
  /** Held copies an end that takes H removes. */
  readonly heldLost: number;
}

interface EndRun {
  ask(t: Truth): Promise<Asked>;
  /** The removal, after the question; what it then says (compared with [truthLine]). */
  remove(a: Asked): Promise<{ line: unknown; truthLine: unknown }>;
}

const nothingAsked = (count: number | null, counted: boolean, line: unknown, truth: unknown): Asked => ({ asked: false, count, counted, line, truth, removedInAsk: false });

function endRun(end: End, userId: string, stop: Stop): EndRun {
  const email = emailOf(userId);
  const refusing = tabOf(userId, denied, stop);
  const none = async () => ({ line: null, truthLine: null });
  switch (end) {
    case "sign_out":
      return {
        ask: async (t) => {
          const a = await signOutAsk(userId);
          const truth = await signOutAsk(userId, { unsent: async () => t.lost });
          return { asked: a !== null, count: a?.unsent ?? 0, counted: a !== null, line: a?.text ?? null, truth: truth?.text ?? null, removedInAsk: false };
        },
        remove: async () => {
          await wipeVaultCache(userId);
          return { line: null, truthLine: null };
        },
      };
    case "forget_server":
      return {
        ask: async (t) => {
          const a = await forgetServerAsk(userId);
          // With changes not sent, today's count line; with none but held copies kept here, the question that names them.
          const truth = t.lost > 0 ? ((await forgetServerAsk(userId, async () => t.lost))?.text ?? null) : t.heldLost > 0 ? FORGET_HELD_ASK : null;
          return { asked: a !== null, count: a?.unsent ?? 0, counted: a !== null, line: a?.text ?? null, truth, removedInAsk: false };
        },
        remove: async () => {
          const client = { getTokens: () => null, setTokens: () => {} };
          await forgetHeldSession({ client } as never, { session: { userId, baseUrl: "", personalVaultId: PERSONAL, email, tokens: null } });
          return { line: null, truthLine: null };
        },
      };
    case "forget_earlier": {
      let shown: Awaited<ReturnType<typeof earlierCopyOf>> | null = null;
      return {
        ask: async (t) => {
          shown = await earlierCopyOf(userId);
          return { asked: true, count: shown.unsent, counted: true, line: shown, truth: { kept: true, unsent: t.lost, held: 0 }, removedInAsk: false };
        },
        remove: async () => {
          const r = await forgetEarlierAccount(email, userId, shown!, "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee");
          return { line: r.kind, truthLine: "forgotten" };
        },
      };
    }
    case "account_deletion":
      return {
        // The deletion's own question (Settings' card) shows no count: after it no change of the account can be sent.
        ask: async () => ({ asked: true, count: null, counted: false, line: null, truth: null, removedInAsk: false }),
        remove: async () => {
          await wipeLocalAccountState(userId, email);
          return { line: null, truthLine: null };
        },
      };
    case "turn_off_now":
    case "turn_off_waiting": {
      return {
        ask: async (t) => {
          const r = end === "turn_off_now" ? await turnOwnOfflineCopyOff(userId, refusing) : await finishWaitingTurnOff(userId, refusing);
          if (r === null) throw new Error("rig: no turn-off waits");
          const notSent = r.notSent;
          return { asked: !r.gone, count: notSent, counted: !r.gone, line: r.gone ? null : (unsentLine(notSent) ?? null), truth: unsentLine(t.lost) ?? null, removedInAsk: r.gone };
        },
        remove: async (a) => {
          if (a.removedInAsk) return { line: null, truthLine: null };
          await turnOwnOfflineCopyOff(userId, refusing, { notSent: a.count });
          return { line: null, truthLine: null };
        },
      };
    }
    case "remove_now": {
      const store = Object.assign(Object.create(VaultStore.prototype) as VaultStore, { account: { userId } });
      return {
        ask: async (t) => {
          const q = await queueLossQuestion(store);
          const truth = unsentLine(t.lost) ?? null;
          return { asked: q !== null, count: q?.unsent ?? 0, counted: q !== null, line: q?.question ?? null, truth, removedInAsk: false };
        },
        remove: async () => {
          const end2 = await wipeVaultCache(userId, { keepHeld: true, ownTurnOff: true });
          const line = end2 === "held_not_moved" ? COPY_NOT_REMOVED_HELD_MOVE : offlineCopyRemovedNowText(await heldCopiesKeptApart(userId));
          return { line, truthLine: null };
        },
      };
    }
    case "remove_stopped_copy":
      return {
        ask: async (t) => {
          const a = await lostKeepingHeld(userId);
          return { asked: true, count: a.unsent, counted: true, line: stoppedCopyRemoveAsk(email, a.unsent, a.held), truth: stoppedCopyRemoveAsk(email, t.lost, t.heldKept > 0), removedInAsk: false };
        },
        remove: async () => {
          const r = await removeStoppedCopy(userId);
          return { line: r === "held_not_moved" ? COPY_NOT_REMOVED_HELD_MOVE : r, truthLine: null };
        },
      };
    case "server_end":
      return {
        ask: async (t) => {
          // App.signOut for an end that is not the person's own: the count it says is read before the wipe.
          const n = await pendingLostKeepingHeld(userId);
          return nothingAsked(n, true, lostChangesLine("revoked", undefined, n) ?? null, lostChangesLine("revoked", undefined, t.lost) ?? null);
        },
        remove: async () => {
          await wipeVaultCache(userId, { keepHeld: true });
          return { line: null, truthLine: null };
        },
      };
    case "policy_removal":
      return {
        ask: async () => nothingAsked(null, false, null, null),
        remove: async () => {
          const send = senderForCopy(refusing.client, refusing.wire, userId, refusing.mayWrite);
          const notice = await applyOrgOfflineCachePolicy(false, userId, { send, server: SERVER, mayWrite: refusing.mayWrite }, NO_TIMER);
          return { line: notice, truthLine: null };
        },
      };
    case "expiry":
      return { ask: async () => nothingAsked(null, false, null, null), remove: async () => (await expireHeldCopies(), await none()) };
  }
}

// ---------------------------------------------------------------------------------------------------------------------
// The fresh start, in a page with fresh modules

type Fresh = {
  session: typeof import("../ui/session");
  opensession: typeof import("../ui/opensession");
  policywipe: typeof import("./policywipe");
};
let fresh: Fresh;

/** A new page on the same profile: App's start, the rule's next read where it stands, the next opening's turn-off. */
async function freshStart(b: Browser, userId: string): Promise<void> {
  vi.restoreAllMocks(); // the browser's store answers again (the quota freed, the read works)
  page(b, null);
  await fresh.session.finishOwedWipes();
  await fresh.opensession.expireHeldCopies();
  await fresh.session.settleForgettings();
  const tab = tabOf(userId, denied, null);
  if (localStorage.getItem(ORG_CACHE_OFF_KEY) !== null) {
    const send = fresh.policywipe.senderForCopy(tab.client, tab.wire, userId, tab.mayWrite);
    await fresh.session.applyOrgOfflineCachePolicy(false, userId, { send, server: SERVER, mayWrite: tab.mayWrite }, NO_TIMER);
    await fresh.policywipe.retryHeldPolicyWipes(NO_TIMER);
  }
  if (fresh.session.turnOffWaits(userId)) await fresh.session.finishWaitingTurnOff(userId, tab);
}

// ---------------------------------------------------------------------------------------------------------------------
// One run of a row

interface Run {
  readonly before: AtRest;
  readonly asked: Asked;
  readonly said: { line: unknown; truthLine: unknown } | null;
  /** Right after the end (the dry run only). */
  readonly afterEnd: AtRest | null;
  readonly owedAfterEnd: boolean;
  /** After the fresh start. */
  readonly afterStart: AtRest;
  readonly otherSame: boolean;
  readonly steps: number;
  readonly died: boolean;
  /** After a failed carry (the run without a stop of such a row only): what a store of U meets. */
  readonly sealed: Sealed | null;
  /** A run with a stop: whether C, H or U's keys at the stop differ from what they were when the end began. */
  readonly wroteBeforeStop: string | null;
  /** The keys of the row's localStorage, right after the end and after the next start, that name another run's account. */
  readonly foreign: string[];
}

/** What a store of U meets once an end's carry failed. */
interface Sealed {
  /** The line of the refusal of the store's own gate (save and remove ask it first); null where it let the change through. */
  readonly gateLine: string | null;
  /** Whether a store's connection on C, opened before the end, could not queue a change into it. */
  readonly queueRefused: boolean;
  /** Whether C at rest is byte for byte what it was before that try. */
  readonly copySame: boolean;
}

/** The line a change refused while the copy is sealed says (copy.ts). */
const sealedLine = (): unknown => (copy as Record<string, unknown>).SAVE_COPY_SEALED_REMOVING;

/** What a store of U meets after the end: its gate asked for a change, then its connection [live] asked to queue one. */
async function meetSeal(b: Browser, userId: string, live: Awaited<ReturnType<typeof openVaultCache>>): Promise<Sealed> {
  const before = show(await dumpDb(b.base, vaultDbName(userId)));
  // The store's own gate, the first thing its save and its removal ask (vault/store.ts refuseWhileCopyIsRemoved).
  const gate = Object.assign(Object.create(VaultStore.prototype) as VaultStore, { account: { userId }, cache: live }) as unknown as { refuseWhileCopyIsRemoved(): void };
  let gateLine: string | null = null;
  try {
    gate.refuseWhileCopyIsRemoved();
  } catch (e) {
    gateLine = saveErrorText(e, true);
  }
  const queued = await live.enqueue(change("w1", PERSONAL)).catch(() => false);
  return { gateLine, queueRefused: !queued, copySame: show(await dumpDb(b.base, vaultDbName(userId))) === before };
}

/** [stopAt]: the step the tab dies at; null: no stop; "no_end": the person never asks for the end (the start state, then the same start). */
async function runRow(end: End, s: State, carry: Carry, stopAt: number | null | "no_end", armInAsk: boolean): Promise<Run> {
  // Every timer the run's tabs set ends with the run: nothing of it wakes in a later run's browser.
  const timers = tabTimers();
  try {
    return await runRowTabs(end, s, carry, stopAt, armInAsk);
  } finally {
    timers.end();
  }
}

/** {@link runRow}'s tabs. */
async function runRowTabs(end: End, s: State, carry: Carry, stopAt: number | null | "no_end", armInAsk: boolean): Promise<Run> {
  const { u, b } = ids();
  const profile = freshProfile();
  page(profile, null);
  const day = end === "expiry" ? Date.now() - DAY : Date.now() + 30 * DAY;
  await buildOther(b);
  await buildAccount(u, s, day);
  if (end === "remove_stopped_copy") {
    markRestoreStop(u, MARK);
    expect(await markCopyStopped(u, MARK), "rig: the copy carries its stop").toBe(true);
  }
  if (end === "turn_off_waiting") {
    const r = await turnOwnOfflineCopyOff(u, tabOf(u, unreachable, null));
    expect(turnOffWaits(u) && !r.gone, "rig: the turn-off waits").toBe(true);
  }
  const otherBefore = await rawOf(profile, b);
  const before = await atRest(profile, u, b);
  const truth = truthOf(end, s, carry);
  if (stopAt === "no_end") {
    await freshStart(profile, u);
    const afterStart = await atRest(profile, u, b);
    return { before, asked: nothingAsked(null, false, null, null), said: null, afterEnd: null, owedAfterEnd: false, afterStart, otherSame: (await rawOf(profile, b)) === otherBefore, steps: 0, died: false, sealed: null, wroteBeforeStop: null, foreign: foreignKeys(profile, u, b) };
  }

  // A store of U in another tab: its connection on C is opened before the end, and kept open through the next start (the
  // run without a stop of a row whose carry fails).
  const live = stopAt === null && truth.carryFails ? await openVaultCache(u) : null;
  if (live !== null && !live.durable) throw new Error("rig: the other tab's store holds no copy");
  // The tab's own timers end when the tab does (it died, or its end is done), before the next start's page.
  const tab = tabTimers();
  const stop = new Stop(stopAt);
  page(profile, stop);
  const run = endRun(end, u, stop);
  // C, H and U's keys when the end begins (the stop is armed), to tell whether the end wrote anything before its stop.
  let atArm = "";
  if (armInAsk) {
    atArm = await rawOf(profile, u);
    armFault(carry);
    stop.armed = true;
  }
  const box: { asked: Asked | null; said: { line: unknown; truthLine: unknown } | null } = { asked: null, said: null };
  const work = (async () => {
    const asked = await run.ask(truth);
    box.asked = asked;
    if (!armInAsk) {
      atArm = await rawOf(profile, u);
      armFault(carry);
      stop.armed = true;
    }
    box.said = await run.remove(asked);
  })();
  const outcome = await Promise.race([work.then(() => "done" as const), stop.died.then(() => "died" as const)]);
  if (outcome === "died") await quiet();
  tab.end();
  stop.armed = false;
  vi.restoreAllMocks();
  const wroteBeforeStop = outcome === "died" ? changedAtRest(atArm, await rawOf(profile, u)) : null;
  const afterEnd = outcome === "done" ? await atRest(profile, u, b) : null;
  const foreignAtEnd = foreignKeys(profile, u, b);
  // The removal stays owed: the owed wipe's mark, or, for a removal by the server's rule, the mark of the removal under
  // way, which keeps the copy closed (the rule's own pin says nothing of that copy).
  const owedAfterEnd = profile.local.getItem(WIPE_OWED_PREFIX + u) !== null || (end === "policy_removal" && profile.local.getItem(COPY_BEING_REMOVED_PREFIX + u) !== null);
  const sealed = live !== null && outcome === "done" ? await meetSeal(profile, u, live) : null;
  await freshStart(profile, u);
  live?.close();
  const afterStart = await atRest(profile, u, b);
  const otherSame = (await rawOf(profile, b)) === otherBefore;
  const foreign = [...new Set([...foreignAtEnd, ...foreignKeys(profile, u, b)])];
  return { before, asked: box.asked ?? nothingAsked(null, false, null, null), said: box.said, afterEnd, owedAfterEnd, afterStart, otherSame, steps: stop.count, died: outcome === "died", sealed, wroteBeforeStop, foreign };
}

// ---------------------------------------------------------------------------------------------------------------------
// The truth of a row (the table)

function truthOf(end: End, s: State, carry: Carry): Truth {
  const queued = s.q ? 1 : 0;
  const parkedC = s.q ? 1 : 0;
  const parkedH = s.p ? 1 : 0;
  const heldC = (s.q ? 1 : 0) + (s.held ? 1 : 0);
  const heldH = (s.held ? 1 : 0) + (s.p ? 1 : 0);
  const carryFails = KEEP_H.includes(end) && (carry === "read_fails" || (carry === "quota" && heldC > 0));
  if (TAKE_H.includes(end)) return { lost: queued + parkedC + parkedH, heldKept: 0, parkedKept: 0, carryFails: false, heldLost: heldC + heldH };
  if (end === "expiry") return { lost: 0, heldKept: heldC + heldH - (s.held ? 1 : 0), parkedKept: parkedC + parkedH, carryFails: false, heldLost: 0 };
  return { lost: queued, heldKept: heldC + heldH, parkedKept: parkedC + parkedH, carryFails, heldLost: 0 };
}

/** What is at rest once the end is made, by the table: [before] minus what it takes. */
function expectedAfter(end: End, before: AtRest): Pick<AtRest, "changes" | "held"> {
  if (TAKE_H.includes(end)) return { changes: [], held: [] };
  if (end === "expiry") return { changes: before.changes, held: before.held.filter((h) => !h.startsWith("vault-hh ")) };
  return { changes: before.changes.filter((c) => c !== "q1"), held: before.held };
}

// ---------------------------------------------------------------------------------------------------------------------
// The checks of a row

const show = (x: unknown): string => JSON.stringify(x);

async function checkRow(end: End, s: State, carry: Carry): Promise<string[]> {
  const red: string[] = [];
  const truth = truthOf(end, s, carry);
  // A turn-off with nothing left unsent removes in its first step: its stops are counted from there.
  const armInAsk = (end === "turn_off_now" || end === "turn_off_waiting") && truth.lost === 0;
  const dry = await runRow(end, s, carry, null, armInAsk);
  if (dry.died) red.push("rig: the run without a stop died");
  if (dry.foreign.length > 0) red.push(`R5 a key of another run's account in this row's browser: ${dry.foreign.join(", ")}`);
  const want = expectedAfter(end, dry.before);
  const a = dry.asked;
  const lostSomething = truth.lost > 0 || (TAKE_H.includes(end) && dry.before.held.length > 0);
  const asks = !["server_end", "policy_removal", "expiry"].includes(end);

  // R1: what is at rest right after the end.
  if (dry.afterEnd !== null) {
    if (truth.carryFails) {
      if (show(dry.afterEnd.changes) !== show(dry.before.changes) || show(dry.afterEnd.held) !== show(dry.before.held))
        red.push(`R1 (carry failed: nothing may go) before ${show({ changes: dry.before.changes, held: dry.before.held.length })} after ${show({ changes: dry.afterEnd.changes, held: dry.afterEnd.held.length })}`);
    } else if (show(dry.afterEnd.changes) !== show(want.changes) || show(dry.afterEnd.held) !== show(want.held)) {
      red.push(`R1 want ${show({ changes: want.changes, held: want.held.map((h) => h.split(" ")[0]) })} got ${show({ changes: dry.afterEnd.changes, held: dry.afterEnd.held.map((h) => h.split(" ")[0]) })}`);
    }
    if (!truth.carryFails && end !== "expiry" && dry.afterEnd.c) red.push("R1 the copy is still there after the end");
    if (TAKE_H.includes(end) && dry.afterEnd.h) red.push("R1 the held store is still there after an end that takes it");
  }
  // R1 after the next start: the end made (a failed carry retried there).
  if (show(dry.afterStart.changes) !== show(want.changes) || show(dry.afterStart.held) !== show(want.held))
    red.push(`R1 after the next start want ${show({ changes: want.changes, held: want.held.map((h) => h.split(" ")[0]) })} got ${show({ changes: dry.afterStart.changes, held: dry.afterStart.held.map((h) => h.split(" ")[0]) })}`);

  // R2: the question asked wherever something is lost, at the count that is lost.
  if (asks && lostSomething && !a.asked) red.push(`R2 nothing was asked, yet ${truth.lost} change(s) and ${TAKE_H.includes(end) ? dry.before.held.length : 0} held copy(ies) go`);
  if (a.counted && a.count !== truth.lost) red.push(`R2 the count shown is ${show(a.count)}, what goes is ${truth.lost}`);
  if (end === "policy_removal" && !truth.carryFails) {
    const n = dry.said?.line as PolicyWipeNotice | null | undefined;
    if (n === null || n === undefined) red.push("R2 the policy removal said nothing");
    else if ((n.unsent ?? -1) + n.unsure !== truth.lost) red.push(`R2 the notice counts ${show({ unsent: n.unsent, unsure: n.unsure })} lost, what was lost is ${truth.lost}`);
  }

  // R3: a failed carry deletes nothing, leaves the wipe owed and the copy closed; the next start makes the end.
  if (truth.carryFails) {
    if (dry.afterEnd !== null && !dry.afterEnd.c) red.push("R3 the carry failed and the copy is gone");
    if (!dry.owedAfterEnd) red.push("R3 the carry failed and no wipe is owed (the copy is not kept closed)");
    if (dry.afterStart.c) red.push("R3 the next start did not make the end the failed carry left owed");
    // Sealed: no store of U writes into C until the owed removal is made, and a change refused so says so.
    const sealed = dry.sealed;
    if (sealed === null) red.push("R3 rig: the seal was not met (the end did not finish)");
    else {
      if (sealed.gateLine === null) red.push("R3 the carry failed and a store's gate lets a change into the copy (not sealed)");
      else if (sealed.gateLine !== sealedLine()) red.push(`R3 a change refused while sealed says ${show(sealed.gateLine)}, the line for a sealed copy is ${show(sealedLine())}`);
      if (!sealed.queueRefused) red.push("R3 the carry failed and another tab's store queued a change into the copy (not sealed)");
      if (!sealed.copySame) red.push("R3 the carry failed and the copy at rest changed after the end (a write landed in it)");
    }
  }

  // R5: the other account is untouched.
  if (!dry.otherSame) red.push("R5 the other account's copy, held store or keys changed");

  // R12: the line shown is the line of the truth.
  if (show(a.line) !== show(a.truth)) red.push(`R12 the question/notice says ${show(a.line)}, the truth is ${show(a.truth)}`);
  if (dry.said !== null) {
    if (end === "remove_now") {
      const truthLine = truth.carryFails ? COPY_NOT_REMOVED_HELD_MOVE : offlineCopyRemovedNowText(truth.heldKept > 0);
      if (dry.said.line !== truthLine) red.push(`R12 the line after the removal says ${show(dry.said.line)}, the truth is ${show(truthLine)}`);
    } else if (end === "remove_stopped_copy") {
      const truthLine = truth.carryFails ? COPY_NOT_REMOVED_HELD_MOVE : "removed";
      if (dry.said.line !== truthLine) red.push(`R12 the removal ends ${show(dry.said.line)}, the truth is ${show(truthLine)}`);
    } else if (end === "policy_removal") {
      const n = dry.said.line as PolicyWipeNotice | null;
      const truthNotice = truth.carryFails ? null : { server: SERVER, unsent: truth.lost, unsure: 0, held: truth.heldKept, parked: truth.parkedKept };
      const got = n === null ? null : policyWipeText(n);
      const want2 = truthNotice === null ? null : policyWipeText(truthNotice);
      if (got !== want2) red.push(`R12 the notice says ${show(got)}, the truth is ${show(want2)}`);
    } else if (show(dry.said.line) !== show(dry.said.truthLine)) {
      red.push(`R12 the end says ${show(dry.said.line)}, the truth is ${show(dry.said.truthLine)}`);
    }
  }

  // R4: a stop after each step, then a fresh start: the same end state as without a stop. A stop before the end's first
  // durable write leaves the end not made at all: then, and only then, the state after the start may be the one the same
  // start leaves where the person never asked for the end (nothing lost, nothing half made). Any other state is red.
  const notAsked = await runRow(end, s, carry, "no_end", armInAsk);
  if (notAsked.foreign.length > 0) red.push(`R5 a key of another run's account in the never-asked run's browser: ${notAsked.foreign.join(", ")}`);
  const KEYS = ["c", "h", "changes", "held", "marks"] as const;
  const same = (x: AtRest, y: AtRest): boolean => KEYS.every((k) => show(x[k]) === show(y[k]));
  const stopsRed = new Map<string, number[]>();
  for (let n = 0; n < dry.steps; n++) {
    const r = await runRow(end, s, carry, n, armInAsk);
    const notes: string[] = [];
    if (!r.died) notes.push("rig: the stop never came");
    if (!same(r.afterStart, dry.afterStart) && !same(r.afterStart, notAsked.afterStart)) {
      for (const k of KEYS) {
        if (show(r.afterStart[k]) !== show(dry.afterStart[k])) notes.push(`${k}: ${show(r.afterStart[k])} (without a stop: ${show(dry.afterStart[k])}; end never asked: ${show(notAsked.afterStart[k])})`);
      }
    } else if (!same(r.afterStart, dry.afterStart) && r.wroteBeforeStop !== null) {
      // The never-asked state holds only for a stop before the end's first durable write.
      notes.push(`the end wrote before its stop (${r.wroteBeforeStop}), and the next start left it as if never asked`);
    }
    if (!r.otherSame) notes.push("R5: the other account changed");
    if (r.foreign.length > 0) notes.push(`R5: a key of another run's account in this run's browser: ${r.foreign.join(", ")}`);
    for (const note of notes) stopsRed.set(note, [...(stopsRed.get(note) ?? []), n]);
  }
  for (const [note, at] of stopsRed) red.push(`R4 stop after step ${at.join(",")} of ${dry.steps}: ${note}`);
  return red;
}

// ---------------------------------------------------------------------------------------------------------------------

beforeAll(async () => {
  await initSodium();
  vi.resetModules();
  await (await import("../crypto/sodium")).initSodium();
  fresh = {
    session: await import("../ui/session"),
    opensession: await import("../ui/opensession"),
    policywipe: await import("./policywipe"),
  };
});
afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

const name = (end: End, s: State, carry: Carry): string => `${end} | Q ${s.q ? "holding" : "empty"} | P ${s.p ? "holding" : "empty"} | held ${s.held ? "some" : "none"} | carry ${carry}`;

describe("the closing matrix: every end x every starting state x the carry x a stop after each step", () => {
  for (const end of ENDS)
    for (const s of STATES)
      for (const carry of CARRIES) {
        if (!rowOccurs(end, s, carry)) continue;
        const row = name(end, s, carry);
        it(row, async () => {
          const red = await checkRow(end, s, carry);
          // Every red of the row in the one message (end, state, rule, what happened).
          if (red.length > 0) throw new Error(`RED ROW ${row}\n${red.map((r) => `  - ${r}`).join("\n")}`);
        }, 120_000);
      }
});

// ---------------------------------------------------------------------------------------------------------------------
// The single tests

/** One browser for the single tests, U and its copy built at rest. */
async function oneAccount(s: State, day = Date.now() + 30 * DAY): Promise<{ profile: Browser; u: string; b: string }> {
  const { u, b } = ids();
  const profile = freshProfile();
  page(profile, null);
  await buildOther(b);
  await buildAccount(u, s, day);
  return { profile, u, b };
}

const item = (itemId: string, vaultId: string, rev: number): WireItem => ({ itemId, vaultId, rev, blob: `sealed-${itemId}-${rev}`, deleted: false }) as unknown as WireItem;

describe("R12: Forget this server's question where held copies go", () => {
  it("nothing unsent, held copies here: FORGET_HELD_ASK, armed as held; with changes unsent: today's count line", async () => {
    const { u } = await oneAccount({ q: false, p: false, held: true });
    expect(await forgetServerAsk(u)).toEqual({ text: FORGET_HELD_ASK, unsent: 0, held: true });
    const { u: v } = await oneAccount({ q: false, p: true, held: true });
    expect(await forgetServerAsk(v)).toEqual({ text: unsentLine(1), unsent: 1 });
    const { u: w } = await oneAccount({ q: false, p: false, held: false });
    expect(await forgetServerAsk(w), "nothing unsent and nothing held: no question").toBeNull();
  });
});

describe("R6: the held store opens only after an online sign-in of the same account", () => {
  it("no unlock without the server reads any key from the held store, under the rule or after it is lifted", async () => {
    const { profile, u } = await oneAccount({ q: true, p: true, held: true });
    const tab = tabOf(u, denied, null);
    await applyOrgOfflineCachePolicy(false, u, { send: senderForCopy(tab.client, tab.wire, u, tab.mayWrite), server: SERVER, mayWrite: tab.mayWrite }, NO_TIMER);
    expect((await atRest(profile, u, "none")).h, "rig: the held store is there").toBe(true);
    expect(await cachedAccountKeys(u), "under the rule").toBeNull();
    await applyOrgOfflineCachePolicy(true, u);
    expect(await cachedAccountKeys(u), "the rule lifted, no copy with keys here").toBeNull();
  });

  it("an end that keeps the held store leaves the held copies in it as sealed as they were (never opened or written anew)", async () => {
    const { profile, u } = await oneAccount({ q: false, p: true, held: true });
    const before = (await dumpDb(profile.base, heldDbName(u)))!.held!;
    await wipeVaultCache(u, { keepHeld: true });
    const after = (await dumpDb(profile.base, heldDbName(u)))!.held!;
    for (const [k, v] of before) expect(show(after.find(([k2]) => k2 === k)?.[1]), `held copy ${String(k)}`).toBe(show(v));
  });
});

describe("R7: a policy removal learns before it deletes; no verified answer holds the wipe", () => {
  const never = (): Promise<never> => new Promise(() => {});
  const roads: [string, (since: number) => Promise<{ removedGrants: readonly string[]; full?: boolean }>][] = [
    ["the read throws", async () => Promise.reject(new TypeError("Failed to fetch"))],
    ["the server answers 410", async () => Promise.reject(new ApiError(410, "cursor_gone", "resync"))],
    ["no answer comes in time", never],
    ["the answer is full:true", async () => ({ full: true, removedGrants: [] })],
  ];
  for (const [what, sync] of roads) {
    it(`${what}: nothing is sent or removed, the copy stays sealed and the removal owed`, async () => {
      const { profile, u } = await oneAccount({ q: true, p: false, held: false });
      const cache = await openVaultCache(u);
      await cache.upsertVault(vaultRow("vault-shared", "shared"));
      await cache.setCursor(7);
      cache.close();
      const pushed: Mutation[][] = [];
      const wire = { pushMutations: async (m: Mutation[]) => (pushed.push(m), denied(m)), sync };
      const client = { getTokens: () => ({}), boundUserId: u };
      const mayWrite = () => true;
      const notice = await applyOrgOfflineCachePolicy(false, u, { send: senderForCopy(client, wire as never, u, mayWrite), server: SERVER, mayWrite }, { ...NO_TIMER, requestMs: 30 });
      const at = await atRest(profile, u, "none");
      expect({ notice, pushed: pushed.length, c: at.c, changes: at.changes, waits: copyRemovalWaits(u), pin: localStorage.getItem(ORG_CACHE_OFF_KEY) !== null }).toEqual({
        notice: null,
        pushed: 0,
        c: true,
        changes: ["q1", "q3"],
        waits: true,
        pin: true,
      });
    });
  }
});

describe("R8: the marks", () => {
  it("a policy removal clears a waiting turn-off of the account (cacheOffWaits)", async () => {
    const { u } = await oneAccount({ q: true, p: false, held: false });
    await turnOwnOfflineCopyOff(u, tabOf(u, unreachable, null));
    expect(turnOffWaits(u), "rig: the turn-off waits").toBe(true);
    const tab = tabOf(u, denied, null);
    await applyOrgOfflineCachePolicy(false, u, { send: senderForCopy(tab.client, tab.wire, u, tab.mayWrite), server: SERVER, mayWrite: tab.mayWrite }, NO_TIMER);
    expect(turnOffWaits(u)).toBe(false);
  });

  it("a waiting turn-off, finishing, never takes the held store", async () => {
    const { profile, u } = await oneAccount({ q: true, p: true, held: true });
    await turnOwnOfflineCopyOff(u, tabOf(u, unreachable, null));
    const tab = tabOf(u, denied, null);
    const r = await finishWaitingTurnOff(u, tab);
    await turnOwnOfflineCopyOff(u, tab, { notSent: r!.notSent });
    const at = await atRest(profile, u, "none");
    expect({ c: at.c, changes: at.changes }).toEqual({ c: false, changes: ["p4", "q3"] });
  });

  const takers: [string, (u: string) => Promise<unknown>][] = [
    ["the person's own Sign out", (u) => wipeVaultCache(u)],
    ["Forget this server", (u) => forgetHeldSession({ client: { getTokens: () => null, setTokens: () => {} } } as never, { session: { userId: u, baseUrl: "", personalVaultId: PERSONAL, email: emailOf(u), tokens: null } })],
    ["Forget the earlier account", async (u) => forgetEarlierAccount(emailOf(u), u, await earlierCopyOf(u), "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee")],
    ["this tab's own confirmed account deletion", (u) => wipeLocalAccountState(u, emailOf(u))],
  ];
  for (const [what, take] of takers) {
    it(`${what} clears every mark of the account's copy, and only that account's`, async () => {
      const { profile, u, b } = await oneAccount({ q: true, p: true, held: true });
      for (const who of [u, b]) {
        localStorage.setItem(TURN_OFF_WAITS_PREFIX + who, "1");
        localStorage.setItem(COPY_BEING_REMOVED_PREFIX + who, "waits");
        localStorage.setItem(OWN_TURN_OFF_PREFIX + who, "1");
      }
      const other = await rawOf(profile, b);
      await take(u);
      const left = [TURN_OFF_WAITS_PREFIX, COPY_BEING_REMOVED_PREFIX, OWN_TURN_OFF_PREFIX, WIPE_OWED_PREFIX].filter((p) => localStorage.getItem(p + u) !== null);
      expect(left, "the account's marks left after its end").toEqual([]);
      expect((await rawOf(profile, b)) === other, "the other account's copy, held store and marks are as they were").toBe(true);
    });
  }
});

describe("R9: bringing the held copies back", () => {
  it("never drops a newer change or a newer item, and a record leaves the held store only when everything in it came back", async () => {
    const { profile, u } = await oneAccount({ q: false, p: false, held: false });
    const h = new HeldOnlyCache(u);
    await h.putHeld({ ...heldCopy("vault-x", [change("p4", "vault-x")], Date.now() + 30 * DAY), items: [item("i1", "vault-x", 2), item("i2", "vault-x", 1)] });
    await h.putHeld({ ...heldCopy("vault-y", [change("p6", "vault-y")], Date.now() + 30 * DAY), items: [] });
    const cache = await openVaultCache(u);
    await cache.putHeld({ ...heldCopy("vault-x", [change("p5", "vault-x")], Date.now() + 30 * DAY), items: [item("i1", "vault-x", 3)] });
    cache.close();
    // The browser refuses to put vault-y back into the copy: it must stay in the held store.
    const put = IDBObjectStore.prototype.put;
    vi.spyOn(IDBObjectStore.prototype, "put").mockImplementation(function (this: IDBObjectStore, value: unknown, key?: IDBValidKey) {
      if (this.transaction.db.name === vaultDbName(u) && (value as { vaultId?: string } | null)?.vaultId === "vault-y") throw new DOMException("refused", "UnknownError");
      return key === undefined ? put.call(this, value) : put.call(this, value, key);
    });
    (await gatedCache(u)).close();
    vi.restoreAllMocks();
    const c = heldRowsOf(await dumpDb(profile.base, vaultDbName(u)));
    const hh = heldRowsOf(await dumpDb(profile.base, heldDbName(u)));
    const x = c.find((r) => r.key === "vault-x");
    expect({
      xParked: x?.parked,
      xItems: (x?.items as WireItem[] | undefined)?.map((i) => `${i.itemId}@${i.rev}`).sort(),
      held: hh.map((r) => `${r.key} ${r.parked.join(",")}`),
    }).toEqual({ xParked: ["p4", "p5"], xItems: ["i1@3", "i2@1"], held: ["vault-y p6"] });
  });
});

describe("R10: no held store is left with no way to it and no end", () => {
  it("after the account's own turn-off carried a parked change into the held store, the account's opening shows it, or it ends on its day", async () => {
    const day = Date.now() - DAY;
    const { profile, u } = await oneAccount({ q: true, p: false, held: false }, day);
    const tab = tabOf(u, denied, null);
    const r = await turnOwnOfflineCopyOff(u, tab);
    await turnOwnOfflineCopyOff(u, tab, { notSent: r.notSent });
    expect((await atRest(profile, u, "none")).changes, "rig: q3 is kept in the held store").toEqual(["q3"]);
    await expireHeldCopies();
    const opened = await gatedCache(u);
    const shown = (await opened.heldVaults()).map((h) => h.vault.vaultId);
    opened.close();
    const there = (await atRest(profile, u, "none")).h;
    expect({ shownAtOpening: shown.includes("vault-cq"), orGone: !there }).not.toEqual({ shownAtOpening: false, orGone: false });
  });

  it("while a wipe is owed, the held copies in the held store still end on their day", async () => {
    const { profile, u } = await oneAccount({ q: false, p: false, held: true }, Date.now() - DAY);
    localStorage.setItem(WIPE_OWED_PREFIX + u, "copy-only:1");
    await expireHeldCopies();
    expect(heldRowsOf(await dumpDb(profile.base, heldDbName(u))).map((r) => r.key)).toEqual([]);
  });
});

describe("R3: a change made in another tab after a failed carry, then a reload of one tab: nothing is lost", () => {
  /** The ends whose carry can fail, each run from Alice's first tab; true where it says the held copies were not moved. */
  const roads: readonly (readonly [string, (tab: OwnCopyTab) => Promise<boolean>])[] = [
    ["the account's own turn-off", async (tab) => (await turnOwnOfflineCopyOff(ALICE, tab)).heldNotMoved === true],
    ["Settings' Remove the offline copy now", async () => (await wipeVaultCache(ALICE, { keepHeld: true, ownTurnOff: true })) === "held_not_moved"],
    ["a server's end of the session", async () => (await wipeVaultCache(ALICE, { keepHeld: true })) === "held_not_moved"],
    [
      "the removal by the server's rule",
      async (tab) => (await applyOrgOfflineCachePolicy(false, ALICE, { send: senderForCopy(tab.client, tab.wire, ALICE, tab.mayWrite), server: SERVER, mayWrite: tab.mayWrite }, NO_TIMER)) === null,
    ],
  ];

  /** Every change at rest in Alice's copy (its queue and its holding area) and her held store, by id. */
  async function changesAtRest(): Promise<string[]> {
    const base = (globalThis as { indexedDB: IDBFactory }).indexedDB;
    const c = await dumpDb(base, vaultDbName(ALICE));
    const queued = (c?.queue ?? []).map(([, v]) => (v as { mutation: Mutation }).mutation.mutationId);
    return [...new Set([...queued, ...[...heldRowsOf(c), ...heldRowsOf(await dumpDb(base, heldDbName(ALICE)))].flatMap((r) => r.parked)])].sort();
  }

  for (const [what, end] of roads) {
    it(`${what}: the change is refused and says so, and the reload removes the copy with nothing unasked, the other tab still open`, async () => {
      const h = household();
      await setOfflineCopyEnabled(ALICE, true);
      const one = await openAccount(h.server, h.alice);
      const two: HouseholdSession = await openAccount(h.server, h.alice, one.who.profile);
      expect(one.cache.durable && two.cache.durable, "rig: both tabs keep the copy").toBe(true);
      const disk = await openVaultCache(ALICE);
      try {
        await disk.putHeld(heldCopy("vault-cq", [change("q3", "vault-cq")], Date.now() + 30 * DAY));
      } finally {
        disk.close();
      }
      failTheCarryRead();
      const notMoved = await end(householdTab(h.server, one));
      vi.restoreAllMocks();
      expect(notMoved, "rig: the end could not move the held copies out first").toBe(true);
      const waiting = await waitingIn(ALICE);

      // The other tab, with the server out of reach, makes a change.
      offline(h.server);
      const refused = await two.who.store.save(null, login("Made after")).then(
        () => null,
        (e: unknown) => e,
      );
      online(h.server);
      expect(refused === null ? null : saveErrorText(refused, true), "the change is refused, and the line says so").toBe(sealedLine());
      expect(await waitingIn(ALICE), "nothing landed in the copy").toEqual(waiting);
      const atRestBefore = await changesAtRest();

      // The first tab is reloaded (App's start, and the rule's next read where it stands); the other tab stays open.
      lock(one);
      await fresh.session.finishOwedWipes();
      await fresh.opensession.expireHeldCopies();
      if (localStorage.getItem(ORG_CACHE_OFF_KEY) !== null) {
        const tab = householdTab(h.server, one);
        await fresh.session.applyOrgOfflineCachePolicy(false, ALICE, { send: fresh.policywipe.senderForCopy(tab.client, tab.wire, ALICE, tab.mayWrite), server: SERVER, mayWrite: tab.mayWrite }, NO_TIMER);
        await fresh.policywipe.retryHeldPolicyWipes(NO_TIMER);
      }
      const base = (globalThis as { indexedDB: IDBFactory }).indexedDB;
      expect(await dumpDb(base, vaultDbName(ALICE)), "the reload made the removal, the other tab open").toBeNull();
      const after = await changesAtRest();
      const lost = atRestBefore.filter((id) => !after.includes(id) && heldAtServer(h.server, [id]).length === 0);
      expect(lost, "no change at rest went unasked with the copy").toEqual([]);
      expect(after, "the parked change is kept in the held store").toContain("q3");
      expect({ turnOff: ownTurnOffRuns(ALICE), owed: localStorage.getItem(WIPE_OWED_PREFIX + ALICE), removing: localStorage.getItem(COPY_BEING_REMOVED_PREFIX + ALICE) }, "the marks end with the removal").toEqual({
        turnOff: false,
        owed: null,
        removing: null,
      });
      lock(two);
    }, 60_000);
  }
});

/** The browser's IndexedDB, where the tab dies at the deletion of [name]: no answer comes to it, and [died] is called. */
function diesAtDeletion(base: IDBFactory, name: string, died: () => void): IDBFactory {
  return {
    open: (n: string, version?: number) => (version === undefined ? base.open(n) : base.open(n, version)),
    deleteDatabase: (n: string) => {
      if (n !== name) return base.deleteDatabase(n);
      died();
      return deadRequest();
    },
    databases: () => base.databases(),
    cmp: (a: unknown, b: unknown) => base.cmp(a, b),
  } as IDBFactory;
}

/** The browser's IndexedDB, where the deletion of [name] is refused (nothing is deleted). */
function refusesDeletion(base: IDBFactory, name: string): IDBFactory {
  return {
    open: (n: string, version?: number) => (version === undefined ? base.open(n) : base.open(n, version)),
    deleteDatabase: (n: string) => {
      if (n !== name) return base.deleteDatabase(n);
      const r = deadRequest();
      setTimeout(() => (r.onerror as (() => void) | null)?.(), 0);
      return r;
    },
    databases: () => base.databases(),
    cmp: (a: unknown, b: unknown) => base.cmp(a, b),
  } as IDBFactory;
}

/** What a store of U meets once the end stopped, then what the next start leaves: the checks of R1 and R3 for one row. */
async function sealedThenNothingLost(profile: Browser, u: string, b: string, live: Awaited<ReturnType<typeof openVaultCache>>, otherBefore: string): Promise<void> {
  expect(await dumpDb(profile.base, vaultDbName(u)), "the copy is still there").not.toBeNull();
  expect(profile.local.getItem(WIPE_OWED_PREFIX + u) !== null || profile.local.getItem(COPY_BEING_REMOVED_PREFIX + u) !== null, "its removal is owed").toBe(true);
  const sealed = await meetSeal(profile, u, live);
  expect(sealed.gateLine, "a change in the other tab is refused, with the line for a sealed copy").toBe(sealedLine());
  expect(sealed.queueRefused, "the other tab's connection queues nothing into the copy").toBe(true);
  expect(sealed.copySame, "the copy at rest is as it was").toBe(true);
  const atStop = await atRest(profile, u, b);
  await freshStart(profile, u);
  live.close();
  const after = await atRest(profile, u, b);
  expect(after.c, "the next start made the removal").toBe(false);
  expect(atStop.changes.filter((id) => !after.changes.includes(id)), "no change at rest went with the copy unasked").toEqual([]);
  expect(after.held, "every held copy is kept").toEqual(atStop.held);
  expect(await rawOf(profile, b), "the other account is untouched").toBe(otherBefore);
}

describe("R1 at R4's stop after the carry, before the deletion: the copy is sealed, another tab's change is refused, the next start loses nothing", () => {
  const roads: readonly (readonly [string, (u: string) => Promise<unknown>])[] = [
    ["the account's own turn-off", (u) => turnOwnOfflineCopyOff(u, tabOf(u, denied, null))],
    ["Settings' Remove the offline copy now", (u) => wipeVaultCache(u, { keepHeld: true, ownTurnOff: true })],
    ["a server's end of the session", (u) => wipeVaultCache(u, { keepHeld: true })],
  ];
  for (const [what, end] of roads) {
    it(`${what}: the tab stops after the carry; another tab's live store can't write into the copy; the next start removes it with nothing lost`, async () => {
      const { profile, u, b } = await oneAccount({ q: false, p: false, held: true });
      const otherBefore = await rawOf(profile, b);
      // A store of U in another tab, its connection on C open before the end and through the next start.
      const live = await openVaultCache(u);
      expect(live.durable, "rig: the other tab's store holds the copy").toBe(true);
      // The tab dies when it asks the browser to delete the copy (its carry is made by then); its locks go with it.
      let died: () => void = () => {};
      const dead = new Promise<void>((r) => (died = r));
      (globalThis as { indexedDB?: IDBFactory }).indexedDB = diesAtDeletion(profile.base, vaultDbName(u), () => died());
      vi.stubGlobal("navigator", { locks: webLocks(), storage: persistent });
      const tab = tabTimers();
      try {
        void end(u);
        await dead;
        await quiet();
      } finally {
        tab.end();
      }
      page(profile, null);
      expect(heldRowsOf(await dumpDb(profile.base, heldDbName(u))).map((r) => r.key), "rig: the carry was made before the stop").toContain("vault-ch");
      await sealedThenNothingLost(profile, u, b, live, otherBefore);
    }, 60_000);
  }
});

describe("R3 on the held notice's road: a later run whose carry fails seals the copy too", () => {
  it("the rule's removal could not delete the copy; the next run's carry fails: sealed, another tab's change is refused, the next start loses nothing", async () => {
    const { profile, u, b } = await oneAccount({ q: false, p: false, held: true });
    const otherBefore = await rawOf(profile, b);
    const live = await openVaultCache(u);
    expect(live.durable, "rig: the other tab's store holds the copy").toBe(true);
    const tab = tabOf(u, denied, null);
    const send = senderForCopy(tab.client, tab.wire, u, tab.mayWrite);
    // The first run counts and carries, then the browser refuses the deletion: its notice is kept, the removal owed.
    (globalThis as { indexedDB?: IDBFactory }).indexedDB = refusesDeletion(profile.base, vaultDbName(u));
    await applyOrgOfflineCachePolicy(false, u, { send, server: SERVER, mayWrite: tab.mayWrite }, NO_TIMER);
    page(profile, null);
    expect(await dumpDb(profile.base, vaultDbName(u)), "rig: the first run left the copy").not.toBeNull();
    // The rule's next read tries the deletion again, and the carry made before it fails.
    failTheCarryRead();
    await applyOrgOfflineCachePolicy(false, u, { send, server: SERVER, mayWrite: tab.mayWrite }, NO_TIMER);
    vi.restoreAllMocks();
    await sealedThenNothingLost(profile, u, b, live, otherBefore);
  }, 60_000);
});

/** The tab's Web Locks, where the tab dies while it waits for the lock [name]: no answer comes to it, and [died] is called. */
function diesAtLock(name: string, died: () => void) {
  const inner = webLocks();
  return {
    request(n: string, a: unknown, b?: unknown): Promise<unknown> {
      if (n !== name) return inner.request(n, a, b);
      died();
      return new Promise(() => {});
    },
  };
}

describe("R1 and R3 at R4's stop while a server's end waits for the copy's lock: the copy is sealed, another tab's change is refused, the next start removes only what was counted", () => {
  it("a server's end stopped while it waits for the copy's lock: another tab's live store can't write into the copy; the next start removes the copy with nothing lost uncounted", async () => {
    const { profile, u, b } = await oneAccount({ q: true, p: false, held: true });
    const otherBefore = await rawOf(profile, b);
    // A store of U in another tab, its connection on C open before the end and through the next start.
    const live = await openVaultCache(u);
    expect(live.durable, "rig: the other tab's store holds the copy").toBe(true);
    // App.signOut for an end that is not the person's own: the count it says is read before the wipe.
    const counted = await pendingLostKeepingHeld(u);
    expect(counted, "rig: the server's end counts the change waiting in the copy").toBe(1);
    // The tab dies while its wipe waits for the copy's lock (another run holds it); nothing of the wipe ran under it.
    let died: () => void = () => {};
    const dead = new Promise<void>((r) => (died = r));
    vi.stubGlobal("navigator", { locks: diesAtLock(`andvari-policy-wipe-${u}`, () => died()), storage: persistent });
    const tab = tabTimers();
    try {
      void wipeVaultCache(u, { keepHeld: true });
      await dead;
      await quiet();
    } finally {
      tab.end();
    }
    page(profile, null);
    expect(await dumpDb(profile.base, vaultDbName(u)), "the copy is still there").not.toBeNull();
    expect(profile.local.getItem(WIPE_OWED_PREFIX + u), "its removal is owed").not.toBeNull();
    const sealed = await meetSeal(profile, u, live);
    expect(sealed.gateLine, "a change in the other tab is refused, with the line for a sealed copy").toBe(sealedLine());
    expect(sealed.queueRefused, "the other tab's connection queues nothing into the copy").toBe(true);
    expect(sealed.copySame, "the copy at rest is as it was").toBe(true);
    const atStop = await atRest(profile, u, b);
    await freshStart(profile, u);
    live.close();
    const after = await atRest(profile, u, b);
    expect(after.c, "the next start made the removal").toBe(false);
    const removed = atStop.changes.filter((id) => !after.changes.includes(id));
    expect(removed, "the next start removed only the change the server's end counted").toEqual(["q1"]);
    expect(removed.length, "as many as were counted").toBe(counted);
    expect(after.held, "every held copy is kept").toEqual(atStop.held);
    expect(await rawOf(profile, b), "the other account is untouched").toBe(otherBefore);
  }, 60_000);
});
