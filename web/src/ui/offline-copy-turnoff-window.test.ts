import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import type { Account } from "../vault/account";
import { ALICE, BOB } from "../vault/fakesyncserver.testkit";
import { markOwnTurnOff, OWN_TURN_OFF_PREFIX } from "../vault/policywipe";
import { recordSelfIdentityPub } from "../vault/selfidentity";
import { household, type Household, lock, login, names, offline, openAccount, tabOf } from "./offline-copy-per-account.testkit";
import { turnOwnCopyOff, turnOwnCopyOn } from "./offlineCopyPerAccountSeam";
import { saveErrorText } from "./saveerror";
import { earlierCopyOf, forgetEarlierAccount, offlineCopyExists, wipeLocalAccountState, wipeVaultCache } from "./session";

/**
 * Alice turns her own offline copy off in one tab while a second tab of hers is open over the same copy. Between the
 * turn-off's final count and the copy's deletion, the second tab saves a change, with the server out of reach by then.
 * That change is never kept in a copy that is about to go and said to be saved: it ends sent, or refused with a line
 * that tells the person what happened.
 */

const GENERIC = "Save failed — nothing was changed.";
/** Alice's own answer, written by her turn-off after its final count and before the copy is deleted. */
const OWN_NO = `andvari.cacheChoice.${ALICE}`;
/** The name of Alice's copy in the browser's IndexedDB. */
const COPY_DB = `andvari-vault-${ALICE}`;

let h: Household;

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  h = household();
});
afterEach(() => {
  vi.unstubAllGlobals();
});

describe("a save in a second tab while the turn-off of the same copy runs", () => {
  it("is sent, or refused with its reason said; never said saved and then deleted with the copy", async () => {
    await turnOwnCopyOn(ALICE);
    const alice = await openAccount(h.server, h.alice);
    expect(alice.cache.durable, "rig: Alice's copy is on").toBe(true);
    const second = await openAccount(h.server, h.alice, alice.who.profile);
    expect(second.cache.durable, "rig: her second tab opens the same copy").toBe(true);

    // The second tab's save starts in the window: once the turn-off has written her no (after its final count).
    let saving: Promise<void> | null = null;
    const storage = localStorage;
    const setItem = storage.setItem.bind(storage);
    storage.setItem = (k: string, v: string) => {
      setItem(k, v);
      if (k === OWN_NO && v === "no" && saving === null) {
        offline(h.server);
        saving = second.who.store.save(null, login("Locker code"));
      }
    };
    // The browser's deletion of the copy is asked for only once that save has ended, or after a while.
    const idb = indexedDB as IDBFactory;
    const deleteDatabase = idb.deleteDatabase.bind(idb);
    idb.deleteDatabase = (name: string) => {
      if (name !== COPY_DB || saving === null) return deleteDatabase(name);
      const later = {} as { onsuccess?: ((e: Event) => void) | null; onerror?: ((e: Event) => void) | null };
      const pause = new Promise((resolve) => setTimeout(resolve, 1500));
      void Promise.race([saving.then(() => null, () => null), pause]).then(() => {
        const r = deleteDatabase(name);
        r.onsuccess = (e) => later.onsuccess?.(e);
        r.onerror = (e) => later.onerror?.(e);
      });
      return later as unknown as IDBOpenDBRequest;
    };

    const off = await turnOwnCopyOff(ALICE, tabOf(h.server, alice));
    expect(saving, "rig: the second tab saved in the window").not.toBeNull();
    const outcome = await saving!.then(
      () => "saved" as const,
      (e: unknown) => e,
    );

    expect(off.gone, "the copy is gone").toBe(true);
    expect(await offlineCopyExists(ALICE)).toBe(false);
    if (outcome === "saved") {
      const item = second.who.store.list().find((i) => (i.doc as { name?: string }).name === "Locker code");
      expect(item !== undefined && h.server.items.has(item.itemId), "said saved: the server holds it").toBe(true);
    } else {
      expect(saveErrorText(outcome, true), "refused: the person is told why").not.toBe(GENERIC);
      expect(names(second.who), "nothing is shown as saved").not.toContain("Locker code");
    }
    lock(second);
    lock(alice);
  }, 60_000);
});

/**
 * The mark of a turn-off that a run left behind (its tab closed in the middle) is one of the account's marks of its copy:
 * forgetting the earlier account, signing out (App's sign-out wipes the copy through wipeVaultCache) and the account's
 * deletion here each remove it, as they remove the account's other marks.
 */
describe("the mark of the account's own turn-off goes with the account's other marks", () => {
  const MARK = OWN_TURN_OFF_PREFIX + ALICE;
  const EMAIL = "alice@example.org";

  it("forgetting the earlier account removes it", async () => {
    recordSelfIdentityPub(ALICE, { identityPub: randomBytes(32) } as unknown as Account, EMAIL);
    markOwnTurnOff(ALICE);
    expect(localStorage.getItem(MARK), "rig: the mark a run left behind").not.toBeNull();
    expect(await forgetEarlierAccount(EMAIL, ALICE, await earlierCopyOf(ALICE), BOB)).toEqual({ kind: "forgotten" });
    expect(localStorage.getItem(MARK)).toBeNull();
  });

  it("the sign-out's wipe of the copy removes it", async () => {
    await turnOwnCopyOn(ALICE);
    const alice = await openAccount(h.server, h.alice);
    expect(alice.cache.durable, "rig: Alice's copy is on").toBe(true);
    lock(alice);
    markOwnTurnOff(ALICE);
    await wipeVaultCache(ALICE);
    expect(await offlineCopyExists(ALICE), "the copy is gone").toBe(false);
    expect(localStorage.getItem(MARK)).toBeNull();
  });

  it("the account's deletion here removes it", async () => {
    markOwnTurnOff(ALICE);
    await wipeLocalAccountState(ALICE, EMAIL);
    expect(localStorage.getItem(MARK)).toBeNull();
  });
});
