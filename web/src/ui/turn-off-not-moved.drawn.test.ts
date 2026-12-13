import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy and the held store live
import { createElement } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { ALICE } from "../vault/fakesyncserver.testkit";
import { heldDbName, openVaultCache, readWaiting } from "../vault/idbcache";
import * as copy from "./copy";
import { closePage, draw, type Drawn, openPage, settle, click } from "./dom.testkit";
import { change, heldCopy, SHARED } from "./offline-copy-held.testkit";
import { household, type Household, lock, login, offline, online, openAccount, type Session, tabOf, waitingIn } from "./offline-copy-per-account.testkit";
import { turnOwnCopyOn } from "./offlineCopyPerAccountSeam";
import { saveErrorText } from "./saveerror";
import * as session from "./session";
import { OfflineCopyCard } from "./Settings";

/**
 * Settings' switch turned off for this account's own offline copy, where what is under Recently removed and Items set
 * aside can't be moved out of the copy first: the copy is not removed. The card says so with the line the removal now
 * says there too, never "removed"; this tab's store lets go of the copy; and another tab's store, open on the same copy,
 * can't write into it until the next start makes the removal (its change is refused, and says so).
 */

let drawn: Drawn | null = null;

beforeAll(async () => {
  await initSodium();
  openPage();
  // React's page code reads the page's navigator when it is loaded: loaded now, before the rig stands in its own.
  await import("react-dom/client");
});
afterEach(async () => {
  if (drawn) await drawn.unmount();
  drawn = null;
  vi.unstubAllGlobals();
});
afterAll(async () => {
  await closePage();
});

/** The line where the removal can't move the held copies out first, where copy.ts has it. */
const notMovedLine = (): unknown => (copy as Record<string, unknown>).COPY_NOT_REMOVED_HELD_MOVE;
/** The line of a change refused while the copy is sealed, where copy.ts has it. */
const sealedLine = (): unknown => (copy as Record<string, unknown>).SAVE_COPY_SEALED_REMOVING;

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

describe("Settings: turning the copy off, where the held copies can't be moved out first", () => {
  let h: Household;
  beforeEach(() => {
    h = household();
  });

  it("says the copy wasn't removed, lets go of it in this tab, and another tab's change is refused, not kept in it", async () => {
    await turnOwnCopyOn(ALICE);
    const disk = await openVaultCache(ALICE);
    try {
      await disk.putHeld(heldCopy(SHARED, [change("p3", SHARED)]));
    } finally {
      disk.close();
    }
    const alice: Session = await openAccount(h.server, h.alice);
    const other: Session = await openAccount(h.server, h.alice, alice.who.profile);
    expect(alice.cache.durable && other.cache.durable, "rig: both tabs keep the copy").toBe(true);
    await heldStoreOfAnotherAccount(ALICE);

    drawn = await draw(createElement(OfflineCopyCard, { store: alice.who.store, userId: ALICE, ownCopyTab: () => tabOf(h.server, alice) }));
    await vi.waitFor(() => expect(drawn!.page.querySelector("input[type=checkbox]")).not.toBeNull(), { timeout: 10_000, interval: 10 });
    await click(drawn.page.querySelector("input[type=checkbox]")!);
    const said = (t: string): boolean => t.includes("Offline copy removed") || t.includes("copy wasn't removed");
    await vi.waitFor(() => expect(said(drawn!.page.textContent ?? "")).toBe(true), { timeout: 15_000, interval: 20 });
    await settle();
    const text = drawn.page.textContent ?? "";

    expect(typeof notMovedLine(), "copy.ts has the line").toBe("string");
    expect(text, "the card says the copy wasn't removed").toContain(notMovedLine() as string);
    expect(text).not.toContain("Offline copy removed");
    expect((await readWaiting(ALICE)).kind, "the copy stays").toBe("read");
    expect(session.wipeIsOwed(ALICE), "its removal stays owed").toBe(true);
    expect(alice.who.store.cacheDurable, "this tab's store let go of the copy").toBe(false);

    const waiting = await waitingIn(ALICE);
    offline(h.server);
    const refused = await other.who.store.save(null, login("Made in the other tab")).then(
      () => null,
      (e: unknown) => e,
    );
    online(h.server);
    expect(typeof sealedLine(), "copy.ts has the line").toBe("string");
    expect(refused === null ? null : saveErrorText(refused, true), "the other tab's change is refused, and says so").toBe(sealedLine());
    expect(await waitingIn(ALICE), "nothing landed in the copy").toEqual(waiting);
    lock(alice);
    lock(other);
  }, 60_000);
});
