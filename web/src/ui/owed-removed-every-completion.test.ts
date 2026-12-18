// Whoever makes an owed wipe of the offline copy, the count of owed conflict copies it removes is said once:
// - every made wipe moves the count it removes (read from the rows, or kept from an earlier try) to the counts to be
//   said, less what the end that made it says itself, so an end that is not a start never drops it unsaid, and an end
//   that already says those copies never says them twice;
// - the account's id leaves the browser's record in the same write, whoever made the wipe;
// - each count to be said is kept under an id of its own, and a page clears only the counts it drew.
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { randomBytes } from "../crypto/provider";
import type { Account } from "../vault/account";
import { ALICE, BOB, browser, contact, freshDb, listed, person } from "../vault/fakesyncserver.testkit";
import { heldDbName, openVaultCache, readWaiting, vaultDbName } from "../vault/idbcache";
import { CheckRig, CheckServer } from "../vault/itemcountercheck.testkit";
import { webStorage } from "../vault/policywipe-held.testkit";
import { boundAccountAt, forgettingMarks, recordSelfIdentityPub } from "../vault/selfidentity";
import { copiesOwedAtRest } from "../vault/store";
import { OWED_COPIES_REMOVED_AT_START_ONE, owedCopiesLine } from "./copy";
import { webLocks } from "./offline-copy-per-account.testkit";
import { copiesOwedAtEnd } from "./opensession";
import {
  earlierCopyOf,
  finishOwedWipes,
  forgetEarlierAccount,
  owedRemovedAtStartSaid,
  owedRemovedAtStartToSay,
  owedRemovedNotesToDraw,
  settleForgettings,
  takeOwedRemovedAtStart,
  wipeIsOwed,
  wipeLocalAccountState,
  wipeVaultCache,
} from "./session";

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  freshDb();
  vi.stubGlobal("localStorage", webStorage());
  vi.stubGlobal("sessionStorage", webStorage());
  // One browser's Web Locks, and a storage that is persistent, so a change may wait in the offline copy.
  vi.stubGlobal("navigator", { locks: webLocks(), storage: { persist: async () => true, persisted: async () => true } });
  vi.spyOn(console, "warn").mockImplementation(() => undefined);
});
afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

const EMAIL = "bob@example.com";
/** A put of a conflict copy: a new row, sent with no base. */
const copyPut = (m: { op: string; baseItemRev?: number }): boolean => m.op === "put" && m.baseItemRev === 0;
/** The count kept with the owed wipe of Bob's copy, under his account's key. */
const KEPT_KEY = `andvari.wipeOwedCopies.${BOB}`;
/** The browser's one key for the counts to be said and the counts a forgetting carried. */
const SAID_KEY = "andvari.owedRemovedAtStart";

/**
 * Alice owns "Family" (with one login of her own) and Bob is a writer of it who accepted, on a check server that grades
 * puts as the server does and keeps old versions. Bob keeps an offline copy, and his page opens over it.
 */
async function rig(): Promise<CheckRig> {
  const server = new CheckServer();
  server.keepsTrash = true;
  server.grades = true;
  const a = person(ALICE);
  const b = person(BOB);
  const cache = await openVaultCache(BOB);
  const alice = await browser(server, a, [contact(b, "Bob")]);
  const bob = await browser(server, b, [contact(a, "Alice")], { cache });
  const shared = await alice.store.createSharedVault("Family");
  await alice.store.addVaultMember(shared, BOB, "writer");
  await alice.store.save(null, { type: "login", name: "bank", login: { username: "a", password: "pw1" } }, [], undefined, shared);
  await bob.store.sync();
  expect((await bob.shared.answer(bob.shared.pendingAsks()[0]!, true)).kind, "rig: Bob accepts the vault").toBe("adopted");
  await bob.store.sync();
  expect(listed(bob.store, shared), "rig: Bob lists the vault").toBe(true);
  return new CheckRig(server, alice, bob, shared, true, cache);
}

/**
 * Bob's open page holds the newer version of a new item; the server serves an older one with the conflict flag, so the
 * page owes a copy of it. The copy's put gets no answer, and the page then closes (a lock): the copy keeps it at rest.
 */
async function owedCopyThenLock(g: CheckRig): Promise<void> {
  const x = await g.itemSeenAt([2, 3, 5]);
  g.replay(x, 3, true);
  g.server.noAnswerFor = copyPut;
  await g.bob.store.sync().catch(() => undefined);
  g.server.noAnswerFor = null;
  expect(g.bob.store.copySourceOf(x), "rig: Bob's page holds the copy's source").not.toBeNull();
  g.bob.store.close();
  expect(await copiesOwedAtRest(BOB), "rig: the copy keeps it at rest").toBe(1);
}

/** Bob's held store, as one a server's rule kept apart earlier leaves it: an account's own end takes it with the copy. */
async function bobsHeldStore(): Promise<void> {
  await new Promise<void>((resolve, reject) => {
    const r = indexedDB.open(heldDbName(BOB), 1);
    r.onupgradeneeded = () => {
      r.result.createObjectStore("kv", { keyPath: "key" });
      r.result.createObjectStore("held", { keyPath: "vaultId" });
      r.transaction?.objectStore("kv").put({ key: "userId", value: BOB });
    };
    r.onsuccess = () => {
      r.result.close();
      resolve();
    };
    r.onerror = () => reject(r.error);
  });
}

/** The browser refuses the next [times] deletions of the database [name] (the deletion's error event). */
function refuseDeletion(name: string, times: number): void {
  const f = indexedDB as IDBFactory & { deleteDatabase: (n: string) => IDBOpenDBRequest };
  const real = f.deleteDatabase.bind(f);
  let left = times;
  f.deleteDatabase = (n: string): IDBOpenDBRequest => {
    if (left > 0 && n === name) {
      left--;
      const r = {} as { onerror?: () => void; onsuccess?: () => void; error: null };
      r.error = null;
      setTimeout(() => r.onerror?.(), 0);
      return r as unknown as IDBOpenDBRequest;
    }
    return real(n);
  };
}

/** The next open of the database [name] fails, once: the rows at rest cannot be read then. */
function failOpenOnce(name: string): void {
  const f = indexedDB as IDBFactory & { open: (n: string, v?: number) => IDBOpenDBRequest };
  const real = f.open.bind(f);
  let armed = true;
  f.open = (n: string, v?: number): IDBOpenDBRequest => {
    if (armed && n === name) {
      armed = false;
      throw new Error("open failed");
    }
    return v === undefined ? real(n) : real(n, v);
  };
}

/** Bob's address is bound to his account here, and the forgetting of it stops part-way, in its walk, before the wipe. */
async function forgettingStoppedInItsWalk(): Promise<void> {
  recordSelfIdentityPub(BOB, { identityPub: randomBytes(32) } as unknown as Account, EMAIL);
  expect(boundAccountAt(EMAIL), "rig: the address names Bob's account").toBe(BOB);
  const shown = await earlierCopyOf(BOB);
  localStorage.setItem(`andvari.current.${BOB}`, "x");
  const real = localStorage.removeItem.bind(localStorage);
  localStorage.removeItem = (k: string) => {
    if (k === `andvari.current.${BOB}`) throw new Error("store failed");
    real(k);
  };
  await expect(forgetEarlierAccount(EMAIL, BOB, shown, ALICE)).rejects.toThrow("store failed");
  localStorage.removeItem = real;
  expect(forgettingMarks(), "rig: the forgetting's mark stands").toEqual([{ email: EMAIL, userId: BOB }]);
  expect((await readWaiting(BOB)).kind, "rig: the copy is still there").toBe("read");
}

/**
 * Two tabs over Bob's forgetting. In tab B, the person's click on Forget the earlier account counts 1 owed copy and keeps
 * it with the owed wipe, then the browser refuses to delete the copy. Tab A opens (a start): its settling carries the
 * kept count out of the account's keys, and the browser refuses the copy's deletion again. Answers what tab B's
 * confirmation showed, for its second click.
 */
async function forgettingRefusedTwice(): Promise<Awaited<ReturnType<typeof earlierCopyOf>>> {
  recordSelfIdentityPub(BOB, { identityPub: randomBytes(32) } as unknown as Account, EMAIL);
  const shown = await earlierCopyOf(BOB);
  expect(shown.owed, "rig: the second confirmation counted it").toBe(1);
  refuseDeletion(vaultDbName(BOB), 1);
  await expect(forgetEarlierAccount(EMAIL, BOB, shown, ALICE), "rig: tab B's first click stops at the wipe").rejects.toThrow();
  expect(localStorage.getItem(KEPT_KEY), "rig: the count is kept with the owed wipe").toBe("1");
  refuseDeletion(vaultDbName(BOB), 2); // through tab A's start, both of its finishers
  await aStart(); // tab A opens
  expect((await readWaiting(BOB)).kind, "rig: the copy is still there").toBe("read");
  expect(wipeIsOwed(BOB), "rig: its wipe is owed").toBe(true);
  expect(forgettingMarks(), "rig: the forgetting's mark stands").toEqual([{ email: EMAIL, userId: BOB }]);
  expect(saidOnce(), "rig: nothing said while the wipe is owed").toEqual([]);
  return shown;
}

/** One start of the app in this browser, as App runs it: the owed wipes finished beside the forgettings settled. */
async function aStart(): Promise<void> {
  await Promise.all([finishOwedWipes(), settleForgettings().catch(() => undefined)]);
}

/** The lines said for the counts noted, taken once. */
const saidOnce = (): string[] => takeOwedRemovedAtStart().map((n) => owedCopiesLine(n, "removedAtStart") ?? "");

/** Whether the browser's record names Bob's account (null or a record without his id: it does not). */
const recordNamesBob = (): boolean => (localStorage.getItem(SAID_KEY) ?? "").includes(BOB);

describe("an end that is not a start makes the owed wipe: the count is said once, never dropped and never twice", () => {
  it("two tabs: tab B's second click, whose own count cannot read the rows, makes the wipe: the kept 1 is said once, and the record keeps no account's id", async () => {
    const g = await rig();
    await owedCopyThenLock(g);
    const shown = await forgettingRefusedTwice();
    failOpenOnce(vaultDbName(BOB)); // the click's own count cannot read the rows
    const click = await forgetEarlierAccount(EMAIL, BOB, shown, ALICE);
    expect(click, "rig: the click's own line says no owed copy").toEqual({ kind: "forgotten" });
    expect((await readWaiting(BOB)).kind, "rig: the copy is gone").toBe("none");
    expect(wipeIsOwed(BOB), "rig: the wipe is made").toBe(false);
    expect(recordNamesBob(), "the account's id left the record with the made wipe").toBe(false);
    expect(saidOnce(), "said on the next screen").toEqual([OWED_COPIES_REMOVED_AT_START_ONE]);
    await aStart();
    expect(saidOnce(), "said once").toEqual([]);
  }, 180_000);

  it("control: the same with the rows readable at the second click: the click says the 1 itself, and nothing more is said", async () => {
    const g = await rig();
    await owedCopyThenLock(g);
    const shown = await forgettingRefusedTwice();
    const click = await forgetEarlierAccount(EMAIL, BOB, shown, ALICE);
    expect(click, "the click's own line says it").toEqual({ kind: "forgotten", owed: 1 });
    expect(wipeIsOwed(BOB), "rig: the wipe is made").toBe(false);
    expect(recordNamesBob(), "the account's id left the record with the made wipe").toBe(false);
    expect(saidOnce(), "never a second line for it").toEqual([]);
    await aStart();
    expect(saidOnce(), "nor later").toEqual([]);
  }, 180_000);

  it("a start removed the copy but the held store's deletion was refused, so the wipe stays owed with its count; the person's own sign-out then makes it: the 1 is said once", async () => {
    const g = await rig();
    await owedCopyThenLock(g);
    await bobsHeldStore();
    await forgettingStoppedInItsWalk();
    refuseDeletion(heldDbName(BOB), 1);
    await aStart(); // the copy goes, the held store stays, so the wipe stays owed
    expect((await readWaiting(BOB)).kind, "rig: the copy is gone").toBe("none");
    expect(wipeIsOwed(BOB), "rig: the wipe stays owed").toBe(true);
    expect(localStorage.getItem(KEPT_KEY), "rig: the count stays kept").toBe("1");
    expect(saidOnce(), "rig: nothing said while the wipe is owed").toEqual([]);
    // The sign-out's own count: the copy is gone, so its own line says no owed copy.
    expect(await copiesOwedAtEnd(BOB, null), "rig: the sign-out's own line says none").toEqual({ atRest: 0, inPage: 0 });
    expect(await wipeVaultCache(BOB), "rig: the sign-out's wipe (App signOut) is made").toBe("gone");
    expect(wipeIsOwed(BOB), "rig: no wipe owed").toBe(false);
    expect(localStorage.getItem(KEPT_KEY), "rig: the kept count went with the owed wipe").toBeNull();
    expect(recordNamesBob(), "no account's id in the record").toBe(false);
    expect(saidOnce(), "said on the next screen").toEqual([OWED_COPIES_REMOVED_AT_START_ONE]);
    await aStart();
    expect(saidOnce(), "said once").toEqual([]);
  }, 180_000);

  it("a start's wipe finds the copy gone and the held store still there: nothing is said while the wipe stays owed, and the next start that makes it says the carried 1 once, the account's id leaving the record", async () => {
    const g = await rig();
    await owedCopyThenLock(g);
    await bobsHeldStore();
    recordSelfIdentityPub(BOB, { identityPub: randomBytes(32) } as unknown as Account, EMAIL);
    const asked = await earlierCopyOf(BOB);
    refuseDeletion(vaultDbName(BOB), 1);
    refuseDeletion(heldDbName(BOB), 3); // the click's wipe, then the start's two finishers
    await expect(forgetEarlierAccount(EMAIL, BOB, asked, ALICE), "rig: the click stops at the wipe").rejects.toThrow();
    expect(localStorage.getItem(KEPT_KEY), "rig: the count is kept with the owed wipe").toBe("1");
    await aStart();
    expect((await readWaiting(BOB)).kind, "rig: the copy is gone").toBe("none");
    expect(wipeIsOwed(BOB), "rig: the wipe stays owed (the held store is still there)").toBe(true);
    expect(saidOnce(), "nothing said while the wipe is owed").toEqual([]);
    await aStart();
    expect(wipeIsOwed(BOB), "rig: the wipe is made").toBe(false);
    expect(recordNamesBob(), "the account's id left the record with the made wipe").toBe(false);
    expect(saidOnce(), "said at the start whose wipe was made").toEqual([OWED_COPIES_REMOVED_AT_START_ONE]);
    await aStart();
    expect(saidOnce(), "said once").toEqual([]);
  }, 180_000);

  it("control: an account's deletion makes the owed wipe: its own words say everything goes, so no count is said apart, and the carried count leaves the record", async () => {
    const g = await rig();
    await owedCopyThenLock(g);
    await forgettingRefusedTwice();
    expect(recordNamesBob(), "rig: the forgetting carried the count under the account").toBe(true);
    await wipeLocalAccountState(BOB, EMAIL, "confirmed");
    expect((await readWaiting(BOB)).kind, "rig: the copy is gone").toBe("none");
    expect(wipeIsOwed(BOB), "rig: no wipe owed").toBe(false);
    expect(localStorage.getItem(SAID_KEY), "nothing left in the record").toBeNull();
    expect(saidOnce(), "no line apart from the deletion's own").toEqual([]);
  }, 180_000);
});

describe("each count to be said keeps its own id: a page clears only the counts it drew", () => {
  it("two tabs: tab B clears the count both drew; tab A's start then notes another count of the same number: tab A draws it, and its clearing of what it drew first leaves it", async () => {
    const g = await rig();
    await owedCopyThenLock(g);
    await bobsHeldStore();
    await forgettingStoppedInItsWalk();
    // X: an earlier wipe's count of 1, still to be said, as the browser's record keeps it (another account's, made earlier).
    localStorage.setItem(SAID_KEY, JSON.stringify({ toSay: [[7, 1]], waiting: [] }));
    const tabA = owedRemovedNotesToDraw([]); // tab A draws X
    expect(tabA.map((t) => t.n), "rig: tab A draws X").toEqual([1]);
    const tabB = owedRemovedNotesToDraw([]); // tab B draws X too (a second showing)
    owedRemovedAtStartSaid(tabB.map((t) => t.id)); // tab B's line is on its screen: it clears X
    expect(localStorage.getItem(SAID_KEY), "rig: X is cleared").toBeNull();
    await aStart(); // tab A's start makes Bob's wipe: Y, 1, noted
    const fresh = owedRemovedNotesToDraw(tabA.map((t) => t.id)); // tab A's listener: what it has not drawn yet
    expect(fresh.map((t) => t.n), "tab A draws Y").toEqual([1]);
    owedRemovedAtStartSaid(tabA.map((t) => t.id)); // tab A's effect clears X, what it drew first
    expect(owedRemovedAtStartToSay(), "Y stays until it is drawn").toEqual(fresh);
    owedRemovedAtStartSaid(fresh.map((t) => t.id)); // tab A's line with Y is on its screen
    expect(localStorage.getItem(SAID_KEY), "cleared once drawn").toBeNull();
  }, 180_000);
});
