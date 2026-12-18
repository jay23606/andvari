// A conflict copy this browser owes is counted once, wherever it lives. Where the open page lets go of its offline copy
// and the move of the owed copies' records out of it only reads (the copy is sealed for its removal: Settings' turn-off,
// or "Remove the offline copy now", whose move of the held copies failed, so the copy stays until the next start), the
// records stay at rest while the page carries the copies. Each such copy is then counted as kept only in the page, never
// at rest as well: the ends say it once, with the in-page line, and the next removal's question counts it once. Once the
// page's sync has taken it, it is counted nowhere and nothing is said for it.
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { copySealed } from "../vault/copyseal";
import { ALICE, BOB, browser, contact, freshDb, listed, person } from "../vault/fakesyncserver.testkit";
import { heldDbName, openVaultCache } from "../vault/idbcache";
import { CheckRig, CheckServer } from "../vault/itemcountercheck.testkit";
import { webStorage } from "../vault/policywipe-held.testkit";
import { copiesOwedAtRest } from "../vault/store";
import { OWED_COPIES_CARRIED_ONE, OWED_COPIES_IN_PAGE_ONE } from "./copy";
import { heldCopy, SHARED } from "./offline-copy-held.testkit";
import { webLocks } from "./offline-copy-per-account.testkit";
import { copiesOwedAtEnd } from "./opensession";
import { type OwnCopyTab, pendingLostKeepingHeld, pendingSyncCount, turnOwnOfflineCopyOff, wipeVaultCache } from "./session";
import { keptChangesLine, lostChangesLine, NO_OWED_COPIES, sessionEndLine } from "./sessionend";
import { queueLossQuestion } from "./Settings";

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
 * Bob's open page holds the newer version of an item; the server serves an older one with the conflict flag, so the page
 * owes the copy of its newer version. The copy's put gets no answer, nothing of it is stored, and it is not taken.
 */
async function owedCopy(g: CheckRig): Promise<string> {
  const x = await g.itemSeenAt([2, 3, 5]);
  g.replay(x, 3, true);
  g.server.noAnswerFor = copyPut;
  await g.bob.store.sync().catch(() => undefined);
  g.server.noAnswerFor = null;
  expect(g.bob.store.copySourceOf(x), "rig: Bob's page holds the copy's source").not.toBeNull();
  expect(g.copiesOf(x).length, "rig: the server took nothing of the copy").toBe(0);
  expect(await copiesOwedAtRest(BOB), "rig: the copy keeps it at rest").toBe(1);
  return x;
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

/** The two removals of Settings that leave the held store, and so first move the copy's own held copies into it. */
const ROADS = ["the switch's OFF", "Remove the offline copy now"] as const;
type Road = (typeof ROADS)[number];

/**
 * Bob removes his copy from Settings on [road], after the one send of the copies his page owes (no answer for its put),
 * where the copy's held copies cannot be moved into the held store: the copy is not removed and stays sealed until the
 * next start, and Settings lets go of it (as Settings.tsx does on that end). The page carries the owed copy.
 */
async function removalNotMade(g: CheckRig, road: Road): Promise<void> {
  const store = g.bob.store;
  g.server.noAnswerFor = copyPut;
  await store.sendOwedCopiesOnce();
  g.server.noAnswerFor = null;
  if (road === "the switch's OFF") {
    const first = await turnOwnOfflineCopyOff(BOB, ownTab(g));
    expect({ gone: first.gone, owed: first.owed?.carried }, "rig: the first press asks, over the one copy the page carries").toEqual({ gone: false, owed: 1 });
    await aHeldCopyInBobsCopy();
    await heldStoreOfAnotherAccount(BOB);
    const second = await turnOwnOfflineCopyOff(BOB, ownTab(g), { notSent: first.notSent, owed: first.owed ?? null });
    expect(second.heldNotMoved, "rig: the held copies were not moved, so the copy was not removed").toBe(true);
  } else {
    await aHeldCopyInBobsCopy();
    await heldStoreOfAnotherAccount(BOB);
    expect(await wipeVaultCache(BOB, { keepHeld: true, ownTurnOff: true }), "rig: the held copies were not moved, so the copy was not removed").toBe("held_not_moved");
  }
  store.demoteCache();
  expect(copySealed(BOB), "rig: the copy stays, sealed").toBe(true);
  expect(store.cacheDurable, "rig: the page let go of it").toBe(false);
}

describe("a copy the page carries out of a copy sealed for its removal is counted once, as kept only in the page", () => {
  for (const road of ROADS) {
    it(`${road}, not made: the revoked sign-out says it once, with the in-page line; after the page's sync takes it, nothing`, async () => {
      const g = await rig();
      const x = await owedCopy(g);
      await removalNotMade(g, road);
      // What App's signOut counts and says for a revoked session.
      const notice = sessionEndLine("revoked");
      const owed = await copiesOwedAtEnd(BOB, g.bob.store);
      expect(owed, "once, as only in the page").toEqual({ atRest: 0, inPage: 1 });
      expect(lostChangesLine("revoked", notice, await pendingLostKeepingHeld(BOB), owed)).toBe(`${notice} ${OWED_COPIES_IN_PAGE_ONE}`);

      await g.bob.store.sync();
      expect(g.copiesOf(x).length, "rig: the page's sync sent it, and the server took it").toBe(1);
      expect(await copiesOwedAtRest(BOB), "taken: not owed at rest").toBe(0);
      const after = await copiesOwedAtEnd(BOB, g.bob.store);
      expect(after, "taken: counted nowhere").toEqual(NO_OWED_COPIES);
      expect(lostChangesLine("revoked", notice, await pendingLostKeepingHeld(BOB), after), "nothing said for it").toBe(notice);
    }, 180_000);

    it(`${road}, not made: the server's end says it once, with the in-page line; after the page's sync takes it, nothing`, async () => {
      const g = await rig();
      const x = await owedCopy(g);
      await removalNotMade(g, road);
      // What App's endByServer counts and says, the copy kept.
      const owed = await copiesOwedAtEnd(BOB, g.bob.store);
      expect(owed, "once, as only in the page").toEqual({ atRest: 0, inPage: 1 });
      expect(keptChangesLine(await pendingSyncCount(BOB), owed)).toBe(OWED_COPIES_IN_PAGE_ONE);

      await g.bob.store.sync();
      expect(g.copiesOf(x).length, "rig: the page's sync sent it, and the server took it").toBe(1);
      const after = await copiesOwedAtEnd(BOB, g.bob.store);
      expect(after, "taken: counted nowhere").toEqual(NO_OWED_COPIES);
      expect(keptChangesLine(await pendingSyncCount(BOB), after), "nothing said for it").toBeUndefined();
    }, 180_000);
  }

  it("the question of a removal asked again after one not made counts the copy once, as one the page carries", async () => {
    const g = await rig();
    await owedCopy(g);
    await removalNotMade(g, "the switch's OFF");
    const owed = await g.bob.store.owedCopiesAtRemoval();
    expect({ atRest: owed.atRest.length, remove: owed.remove, carried: owed.carried }).toEqual({ atRest: 0, remove: 0, carried: 1 });
    expect((await queueLossQuestion(g.bob.store))?.question).toBe(OWED_COPIES_CARRIED_ONE);
  }, 180_000);
});
