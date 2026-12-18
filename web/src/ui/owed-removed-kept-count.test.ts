// A count of owed conflict copies kept with an owed wipe of the offline copy is said once, at the start whose wipe of the
// copy is made, and is never lost before that:
// - a forgetting of the earlier account finished at a start carries the count kept with the copy's owed wipe out of the
//   account's keys before its walk removes them, so a start that cannot read the rows still says it;
// - a later read that does not see the copy (it is gone already, or its rows cannot be read) never writes over the count
//   kept; only a read of rows that are there sets it, and may lower it where another page's sync took some meanwhile;
// - the counts to be said stay where the wipe kept them until the page has drawn them.
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { randomBytes } from "../crypto/provider";
import type { Account } from "../vault/account";
import { ALICE, BOB, browser, contact, freshDb, listed, person } from "../vault/fakesyncserver.testkit";
import { heldDbName, openVaultCache, readWaiting, vaultDbName } from "../vault/idbcache";
import { CheckRig, CheckServer } from "../vault/itemcountercheck.testkit";
import { webStorage } from "../vault/policywipe-held.testkit";
import { boundAccountAt, forgettingMarks, recordSelfIdentityPub } from "../vault/selfidentity";
import { copiesOwedAtRest, copyMarkId } from "../vault/store";
import { OWED_COPIES_REMOVED_AT_START_ONE, owedCopiesLine } from "./copy";
import { webLocks } from "./offline-copy-per-account.testkit";
import {
  earlierCopyOf,
  finishOwedWipes,
  forgetEarlierAccount,
  owedRemovedAtStartSaid,
  owedRemovedAtStartToSay,
  settleForgettings,
  takeOwedRemovedAtStart,
  wipeIsOwed,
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
 * Bob's open page holds the newer versions of [n] new items; the server serves older ones with the conflict flag, so the
 * page owes a copy of each. No copy's put gets an answer, nothing of them is stored, and none is taken. The page then
 * closes (a lock), and the copy keeps the [n] owed copies at rest.
 */
async function owedCopiesThenLock(g: CheckRig, n: number): Promise<string[]> {
  const items: string[] = [];
  for (let i = 0; i < n; i++) items.push(await g.itemSeenAt([2, 3, 5]));
  for (const x of items) g.replay(x, 3, true);
  g.server.noAnswerFor = copyPut;
  await g.bob.store.sync().catch(() => undefined);
  g.server.noAnswerFor = null;
  for (const x of items) expect(g.bob.store.copySourceOf(x), "rig: Bob's page holds the copy's source").not.toBeNull();
  g.bob.store.close();
  expect(await copiesOwedAtRest(BOB), "rig: the copy keeps them at rest").toBe(n);
  return items;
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

/** The browser refuses the next deletion of the database [name], once (the deletion's error event). */
function refuseDeletionOnce(name: string): void {
  const f = indexedDB as IDBFactory & { deleteDatabase: (n: string) => IDBOpenDBRequest };
  const real = f.deleteDatabase.bind(f);
  let armed = true;
  f.deleteDatabase = (n: string): IDBOpenDBRequest => {
    if (armed && n === name) {
      armed = false;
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
 * Bob's address is bound to his account here, and the person's click on Forget the earlier account reaches the copy's
 * wipe: it counts [n] owed copies from the rows and keeps that count with the owed wipe, then the browser refuses to
 * delete the copy, so the forgetting stops there with its mark standing.
 */
async function forgettingStoppedAtTheWipe(n: number): Promise<void> {
  recordSelfIdentityPub(BOB, { identityPub: randomBytes(32) } as unknown as Account, EMAIL);
  const shown = await earlierCopyOf(BOB);
  expect(shown.owed, "rig: the second confirmation counted them").toBe(n);
  refuseDeletionOnce(vaultDbName(BOB));
  await expect(forgetEarlierAccount(EMAIL, BOB, shown, ALICE)).rejects.toThrow();
  expect(forgettingMarks(), "rig: the forgetting's mark stands").toEqual([{ email: EMAIL, userId: BOB }]);
  expect((await readWaiting(BOB)).kind, "rig: the copy is still there").toBe("read");
  expect(wipeIsOwed(BOB), "rig: its wipe is owed").toBe(true);
  expect(localStorage.getItem(KEPT_KEY), "rig: the count is kept with the owed wipe").toBe(String(n));
}

/** One start of the app in this browser, as App runs it: the owed wipes finished beside the forgettings settled. */
async function aStart(): Promise<void> {
  await Promise.all([finishOwedWipes(), settleForgettings().catch(() => undefined)]);
}

/** The lines said for the counts the starts noted, taken once. */
const saidOnce = (): string[] => takeOwedRemovedAtStart().map((n) => owedCopiesLine(n, "removedAtStart") ?? "");

describe("the forgetting's walk at a start never removes a kept count before it is said", () => {
  it("the click's wipe kept the count and was refused; at the next start the rows cannot be read: the settling says the kept count", async () => {
    const g = await rig();
    await owedCopiesThenLock(g, 1);
    await forgettingStoppedAtTheWipe(1);
    failOpenOnce(vaultDbName(BOB));
    await settleForgettings(); // the next start of the app in this browser
    expect((await readWaiting(BOB)).kind, "rig: the copy is gone").toBe("none");
    expect(forgettingMarks(), "rig: the forgetting is finished").toEqual([]);
    expect(saidOnce()).toEqual([OWED_COPIES_REMOVED_AT_START_ONE]);
    expect(saidOnce(), "said once").toEqual([]);
  }, 180_000);

  it("the same at a whole start, the owed wipes finished beside the settling: the kept count is said once", async () => {
    const g = await rig();
    await owedCopiesThenLock(g, 1);
    await forgettingStoppedAtTheWipe(1);
    failOpenOnce(vaultDbName(BOB));
    await aStart();
    expect((await readWaiting(BOB)).kind, "rig: the copy is gone").toBe("none");
    expect(wipeIsOwed(BOB), "rig: no wipe owed").toBe(false);
    expect(saidOnce()).toEqual([OWED_COPIES_REMOVED_AT_START_ONE]);
    expect(localStorage.getItem("andvari.owedRemovedAtStart"), "nothing left of it").toBeNull();
  }, 180_000);
});

describe("a kept count is never written over by a read that does not see the copy", () => {
  it("a start's wipe removed the copy but the held store's deletion was refused: the next start completes it and says the kept count, once", async () => {
    const g = await rig();
    await owedCopiesThenLock(g, 1);
    await bobsHeldStore();
    await forgettingStoppedInItsWalk();
    refuseDeletionOnce(heldDbName(BOB));
    await aStart(); // start 1: the copy goes, the held store stays, so the wipe stays owed
    expect((await readWaiting(BOB)).kind, "rig: the copy is gone").toBe("none");
    expect(wipeIsOwed(BOB), "rig: the wipe stays owed").toBe(true);
    expect(saidOnce(), "nothing while the wipe is owed").toEqual([]);
    await aStart(); // start 2: the copy is already gone, the held store goes now
    expect(wipeIsOwed(BOB), "rig: the wipe is made").toBe(false);
    expect(localStorage.getItem(KEPT_KEY), "rig: the kept count went with the owed wipe").toBeNull();
    expect(saidOnce(), "said at the start whose wipe was made").toEqual([OWED_COPIES_REMOVED_AT_START_ONE]);
    await aStart(); // start 3
    expect(saidOnce(), "said once").toEqual([]);
  }, 180_000);

  it("control: with no refusal, the first start makes the wipe and says it", async () => {
    const g = await rig();
    await owedCopiesThenLock(g, 1);
    await bobsHeldStore();
    await forgettingStoppedInItsWalk();
    await aStart();
    expect(wipeIsOwed(BOB), "rig: the wipe is made").toBe(false);
    expect(saidOnce()).toEqual([OWED_COPIES_REMOVED_AT_START_ONE]);
  }, 180_000);

  it("control: a read of rows that are there lowers a kept count: two kept, another page's sync took one, the start says one", async () => {
    const g = await rig();
    const y = (await owedCopiesThenLock(g, 2))[1]!;
    const ySource = g.bob.store.copySourceOf(y)!;
    await forgettingStoppedAtTheWipe(2);
    // Another page of Bob's over the same copy saw the server keep Y's copy: its sync takes the mark at rest.
    const other = await openVaultCache(BOB);
    try {
      expect(await other.takeCopyPut(await copyMarkId(y, ySource.blob)), "rig: the other page took Y's mark").toBe(true);
    } finally {
      other.close();
    }
    await aStart();
    expect((await readWaiting(BOB)).kind, "rig: the copy is gone").toBe("none");
    expect(saidOnce()).toEqual([OWED_COPIES_REMOVED_AT_START_ONE]);
  }, 180_000);
});

describe("the counts to be said stay until the page has drawn them", () => {
  it("counts read for the line and not cleared (the tab closed before its line was drawn) are read again at the next start, and go once cleared", async () => {
    const g = await rig();
    await owedCopiesThenLock(g, 1);
    await bobsHeldStore();
    await forgettingStoppedInItsWalk();
    await aStart();
    const read = owedRemovedAtStartToSay();
    expect(read.map((t) => t.n), "read for the line").toEqual([1]);
    // The tab closes before the line is drawn: nothing was cleared, so the next start reads them again.
    expect(owedRemovedAtStartToSay(), "the next start reads them again").toEqual(read);
    owedRemovedAtStartSaid(read.map((t) => t.id));
    expect(owedRemovedAtStartToSay(), "cleared once drawn").toEqual([]);
    expect(localStorage.getItem("andvari.owedRemovedAtStart")).toBeNull();
  }, 180_000);
});
