// The page that carries a conflict copy out of an offline copy it let go of leaves that copy out of the count at rest only
// while it is open. Where the move only read (the copy is sealed for a removal that was not made, so it stays until the
// next start), the copy's records stay at rest: once the page closes (a lock), the same tab counts them at rest again, so
// the sign-out's question, a later end and the first screen's Forget say the copy. A copy the page's sync took stays
// counted nowhere.
//
// A start that makes a wipe owed from an earlier visit (the copy marked to be wiped, not removed then) says on the first
// screen the owed copies at rest it removed with the copy, counted from the rows at rest just before that wipe: never a
// count of 0, never while the wipe is still owed, and only what is still owed then.
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { randomBytes } from "../crypto/provider";
import type { Account } from "../vault/account";
import { copySealed } from "../vault/copyseal";
import { ALICE, BOB, browser, contact, freshDb, listed, person } from "../vault/fakesyncserver.testkit";
import { heldDbName, openVaultCache, readWaiting } from "../vault/idbcache";
import { CheckRig, CheckServer } from "../vault/itemcountercheck.testkit";
import { webStorage } from "../vault/policywipe-held.testkit";
import { boundAccountAt, forgettingMarks, recordSelfIdentityPub } from "../vault/selfidentity";
import { copiesOwedAtRest, copyMarkId } from "../vault/store";
import { OWED_COPIES_AT_REST_REMOVED_ONE, OWED_COPIES_REMOVE_ONE, OWED_COPIES_REMOVED_AT_START_MANY, OWED_COPIES_REMOVED_AT_START_ONE, OWED_COPIES_SIGN_OUT_ONE, owedCopiesLine } from "./copy";
import { heldCopy, SHARED } from "./offline-copy-held.testkit";
import { webLocks } from "./offline-copy-per-account.testkit";
import { copiesOwedAtEnd } from "./opensession";
import {
  earlierCopyOf,
  finishOwedWipe,
  finishOwedWipes,
  forgetEarlierAccount,
  type OwnCopyTab,
  pendingLostKeepingHeld,
  removeStoppedCopy,
  settleForgettings,
  takeOwedRemovedAtStart,
  turnOwnOfflineCopyOff,
  wipeIsOwed,
} from "./session";
import { lostChangesLine, NO_OWED_COPIES, sessionEndLine } from "./sessionend";
import { signOutAsk } from "./SignOutLink";
import { forgetServerAsk } from "./Welcome";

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

const SERVER = "srv";
const EMAIL = "bob@example.com";
const CLIENT = { getTokens: (): unknown => ({}), boundUserId: BOB as string | null };
const everyVault = (): boolean => true;
/** A put of a conflict copy: a new row, sent with no base. */
const copyPut = (m: { op: string; baseItemRev?: number }): boolean => m.op === "put" && m.baseItemRev === 0;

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
 * page owes the copy of its newer version. The copy's put gets no answer, nothing of it is stored, and it is not taken.
 * [atRest]: how many owed copies the copy keeps at rest after it.
 */
async function owedCopy(g: CheckRig, atRest: number): Promise<string> {
  return (await owedCopies(g, 1, atRest))[0]!;
}

/** As {@link owedCopy}, for [n] new items at once (one sync with no answer for any copy's put). */
async function owedCopies(g: CheckRig, n: number, atRest = n): Promise<string[]> {
  const items: string[] = [];
  for (let i = 0; i < n; i++) items.push(await g.itemSeenAt([2, 3, 5]));
  for (const x of items) g.replay(x, 3, true);
  g.server.noAnswerFor = copyPut;
  await g.bob.store.sync().catch(() => undefined);
  g.server.noAnswerFor = null;
  for (const x of items) {
    expect(g.bob.store.copySourceOf(x), "rig: Bob's page holds the copy's source").not.toBeNull();
    expect(g.copiesOf(x).filter((r) => !items.includes(r.itemId)).length, "rig: the server took nothing of the copy").toBe(0);
  }
  expect(await copiesOwedAtRest(BOB), "rig: the copy keeps them at rest").toBe(atRest);
  return items;
}

/** What Bob's open page holds to turn his own copy off from it, as App gives it to Settings. */
function ownTab(g: CheckRig): OwnCopyTab {
  const store = g.bob.store;
  return { client: CLIENT, wire: g.server.wireFor(BOB), mayWrite: everyVault, account: g.bob.account, owed: () => store.owedCopiesAtRemoval(), server: SERVER };
}

/**
 * A held copy in Bob's offline copy's holding area (a vault removed from him, nothing parked with it): a removal of the
 * copy that leaves the held store first moves it there.
 */
async function aHeldCopyInBobsCopy(): Promise<void> {
  const disk = await openVaultCache(BOB);
  try {
    await disk.putHeld(heldCopy(SHARED, []));
  } finally {
    disk.close();
  }
}

/** A database under [userId]'s held store's name that is another account's: the held store cannot be written. */
async function heldStoreOfAnotherAccount(userId: string): Promise<void> {
  await new Promise<void>((resolve, reject) => {
    const r = indexedDB.open(heldDbName(userId), 1);
    r.onupgradeneeded = () => {
      r.result.createObjectStore("kv", { keyPath: "key" });
      r.result.createObjectStore("held", { keyPath: "vaultId" });
      r.transaction?.objectStore("kv").put({ key: "userId", value: "someone-else" });
    };
    r.onsuccess = () => {
      r.result.close();
      resolve();
    };
    r.onerror = () => reject(r.error);
  });
}

/** That database goes (another account's data cleared from the browser): the held store can be written again. */
async function heldStoreWritableAgain(userId: string): Promise<void> {
  await new Promise<void>((resolve, reject) => {
    const r = indexedDB.deleteDatabase(heldDbName(userId));
    r.onsuccess = () => resolve();
    r.onerror = () => reject(r.error);
  });
}

/**
 * Bob turns his copy off from Settings (the switch's OFF), after the one send of the copies his page owes (no answer for
 * its put), where the copy's held copies cannot be moved into the held store: the copy is not removed and stays sealed
 * until the next start, and Settings lets go of it (Settings.tsx, held_not_moved). The page carries the owed copy.
 */
async function turnOffNotMade(g: CheckRig): Promise<void> {
  const store = g.bob.store;
  g.server.noAnswerFor = copyPut;
  await store.sendOwedCopiesOnce();
  g.server.noAnswerFor = null;
  const first = await turnOwnOfflineCopyOff(BOB, ownTab(g));
  expect({ gone: first.gone, owed: first.owed?.carried }, "rig: the first press asks, over the one copy the page carries").toEqual({ gone: false, owed: 1 });
  await aHeldCopyInBobsCopy();
  await heldStoreOfAnotherAccount(BOB);
  const second = await turnOwnOfflineCopyOff(BOB, ownTab(g), { notSent: first.notSent, owed: first.owed ?? null });
  expect(second.heldNotMoved, "rig: the held copies were not moved, so the copy was not removed").toBe(true);
  store.demoteCache();
  // The move of the copy's records into the page ends before anything below is read (as the ends wait for it).
  expect(await store.copiesOwedOnlyInPage(), "rig: the page carries the copy").toBe(1);
  expect(copySealed(BOB), "rig: the copy stays, sealed").toBe(true);
  expect(wipeIsOwed(BOB), "rig: its wipe is owed").toBe(true);
}

/** The lock: Vault unmounts and App closes the page's store (App.tsx, the open store's close); the tab lives on. */
function lock(g: CheckRig): void {
  g.bob.store.close();
}

describe("a copy the page carries is left out at rest only while that page is open", () => {
  it("control: while the carrying page is open, the copy is counted once, as kept only in the page", async () => {
    const g = await rig();
    await owedCopy(g, 1);
    await turnOffNotMade(g);
    expect(await copiesOwedAtRest(BOB), "not at rest: the open page carries it").toBe(0);
    expect(await copiesOwedAtEnd(BOB, g.bob.store)).toEqual({ atRest: 0, inPage: 1 });
  }, 180_000);

  it("after the lock, the unlock card's sign-out question says the copy with the sign-out's line", async () => {
    const g = await rig();
    await owedCopy(g, 1);
    await turnOffNotMade(g);
    lock(g);
    expect(await copiesOwedAtRest(BOB), "no page carries it now: counted at rest").toBe(1);
    const ask = await signOutAsk(BOB);
    expect(ask?.text ?? "").toContain(OWED_COPIES_SIGN_OUT_ONE);
  }, 180_000);

  it("after the lock and the next sign-in (the owed wipe still not made), the revoked sign-out says the copy at rest", async () => {
    const g = await rig();
    await owedCopy(g, 1);
    await turnOffNotMade(g);
    lock(g);
    // The next sign-in's opening tries the owed wipe; the held store still cannot be written, so it stays owed.
    await finishOwedWipe(BOB);
    expect(wipeIsOwed(BOB), "rig: still owed").toBe(true);
    // The new page loads without the copy, so it carries nothing: App's signOut counts and says for a revoked session.
    const owed = await copiesOwedAtEnd(BOB, null);
    expect(owed).toEqual({ atRest: 1, inPage: 0 });
    const notice = sessionEndLine("revoked");
    expect(lostChangesLine("revoked", notice, await pendingLostKeepingHeld(BOB), owed)).toBe(`${notice} ${OWED_COPIES_AT_REST_REMOVED_ONE}`);
  }, 180_000);

  it("after the lock, the first screen's Forget this server counts the copy and asks with the removal's line", async () => {
    const g = await rig();
    await owedCopy(g, 1);
    await turnOffNotMade(g);
    lock(g);
    const ask = await forgetServerAsk(BOB);
    expect(ask?.owed, "counted at rest").toBe(1);
    expect(ask?.text ?? "").toContain(OWED_COPIES_REMOVE_ONE);
  }, 180_000);

  it("control: a copy the page's sync took stays counted nowhere after the page closes", async () => {
    const g = await rig();
    const x = await owedCopy(g, 1);
    await turnOffNotMade(g);
    await g.bob.store.sync();
    expect(g.copiesOf(x).length, "rig: the page's sync sent it, and the server took it").toBe(1);
    lock(g);
    expect(await copiesOwedAtRest(BOB)).toBe(0);
    expect(await copiesOwedAtEnd(BOB, null)).toEqual(NO_OWED_COPIES);
  }, 180_000);
});

describe("a start that makes a wipe owed from an earlier visit says the owed copies at rest it removed", () => {
  it("the line's words, one and many", () => {
    expect(OWED_COPIES_REMOVED_AT_START_ONE).toBe("This browser's copy has now been removed, with 1 newer version of an item that was waiting to be saved as a copy.");
    expect(OWED_COPIES_REMOVED_AT_START_MANY).toBe("This browser's copy has now been removed, with {0} newer versions of items that were waiting to be saved as copies.");
    expect(owedCopiesLine(1, "removedAtStart")).toBe(OWED_COPIES_REMOVED_AT_START_ONE);
    expect(owedCopiesLine(2, "removedAtStart")).toBe("This browser's copy has now been removed, with 2 newer versions of items that were waiting to be saved as copies.");
    expect(owedCopiesLine(0, "removedAtStart")).toBeUndefined();
  });

  it("Settings' turn-off not made, then the lock: the next start's wipe removes the copy and says the one owed copy", async () => {
    const g = await rig();
    await owedCopy(g, 1);
    await turnOffNotMade(g);
    lock(g);
    await heldStoreWritableAgain(BOB);
    await finishOwedWipes(); // the next start of the app in this browser
    expect((await readWaiting(BOB)).kind, "rig: the copy is gone").toBe("none");
    expect(wipeIsOwed(BOB)).toBe(false);
    expect(takeOwedRemovedAtStart().map((n) => owedCopiesLine(n, "removedAtStart"))).toEqual([OWED_COPIES_REMOVED_AT_START_ONE]);
    expect(takeOwedRemovedAtStart(), "said once").toEqual([]);
  }, 180_000);

  it("the first screen's removal of a stopped copy not made: the next start's wipe says the two owed copies", async () => {
    const g = await rig();
    await owedCopies(g, 2);
    lock(g);
    await aHeldCopyInBobsCopy();
    await heldStoreOfAnotherAccount(BOB);
    expect(await removeStoppedCopy(BOB), "rig: the held copies were not moved, so the copy was not removed").toBe("held_not_moved");
    expect(wipeIsOwed(BOB), "rig: its wipe is owed").toBe(true);
    await heldStoreWritableAgain(BOB);
    await finishOwedWipes();
    expect((await readWaiting(BOB)).kind, "rig: the copy is gone").toBe("none");
    expect(takeOwedRemovedAtStart().map((n) => owedCopiesLine(n, "removedAtStart"))).toEqual([
      "This browser's copy has now been removed, with 2 newer versions of items that were waiting to be saved as copies.",
    ]);
  }, 180_000);

  /** Bob's address is bound to his account here, and the forgetting of it stops part-way, before the copy's wipe. */
  async function forgettingStoppedPartWay(): Promise<void> {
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

  it("Forget the earlier account stopped part-way: the next start's settling of it says the one owed copy", async () => {
    const g = await rig();
    await owedCopy(g, 1);
    lock(g);
    await forgettingStoppedPartWay();
    await settleForgettings(); // the next start of the app in this browser
    expect((await readWaiting(BOB)).kind, "rig: the copy is gone").toBe("none");
    expect(forgettingMarks()).toEqual([]);
    expect(takeOwedRemovedAtStart().map((n) => owedCopiesLine(n, "removedAtStart"))).toEqual([OWED_COPIES_REMOVED_AT_START_ONE]);
  }, 180_000);

  it("a copy another page's sync took meanwhile is not said: the start says only what is left", async () => {
    const g = await rig();
    const y = (await owedCopies(g, 2))[1]!;
    const ySource = g.bob.store.copySourceOf(y)!;
    lock(g);
    await forgettingStoppedPartWay();
    expect((await earlierCopyOf(BOB)).owed, "rig: two were counted when it was asked").toBe(2);
    // Another page of Bob's over the same copy saw the server keep Y's copy: its sync takes the mark at rest.
    const other = await openVaultCache(BOB);
    try {
      expect(await other.takeCopyPut(await copyMarkId(y, ySource.blob)), "rig: the other page took Y's mark").toBe(true);
    } finally {
      other.close();
    }
    await settleForgettings();
    expect((await readWaiting(BOB)).kind, "rig: the copy is gone").toBe("none");
    expect(takeOwedRemovedAtStart().map((n) => owedCopiesLine(n, "removedAtStart"))).toEqual([OWED_COPIES_REMOVED_AT_START_ONE]);
  }, 180_000);

  it("never with a count of 0: a start's wipe of a copy that kept no owed copy says nothing", async () => {
    const g = await rig();
    lock(g);
    await aHeldCopyInBobsCopy();
    await heldStoreOfAnotherAccount(BOB);
    expect(await removeStoppedCopy(BOB), "rig: not removed").toBe("held_not_moved");
    expect(await copiesOwedAtRest(BOB), "rig: no owed copy at rest").toBe(0);
    await heldStoreWritableAgain(BOB);
    await finishOwedWipes();
    expect((await readWaiting(BOB)).kind, "rig: the copy is gone").toBe("none");
    expect(takeOwedRemovedAtStart()).toEqual([]);
  }, 180_000);

  it("never while the wipe is still owed: a start whose wipe is not made again says nothing, and the one that makes it does", async () => {
    const g = await rig();
    await owedCopy(g, 1);
    await turnOffNotMade(g);
    lock(g);
    await finishOwedWipes(); // the held store still cannot be written: the wipe stays owed
    expect(wipeIsOwed(BOB), "rig: still owed").toBe(true);
    expect((await readWaiting(BOB)).kind, "rig: the copy is still there").toBe("read");
    expect(takeOwedRemovedAtStart()).toEqual([]);
    await heldStoreWritableAgain(BOB);
    await finishOwedWipes();
    expect(takeOwedRemovedAtStart().map((n) => owedCopiesLine(n, "removedAtStart"))).toEqual([OWED_COPIES_REMOVED_AT_START_ONE]);
  }, 180_000);
});
