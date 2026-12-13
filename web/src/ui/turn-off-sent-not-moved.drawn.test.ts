import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy and the held store live
import { createElement } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { ALICE } from "../vault/fakesyncserver.testkit";
import { heldDbName, openVaultCache, readWaiting } from "../vault/idbcache";
import * as copy from "./copy";
import { click, closePage, draw, type Drawn, openPage, settle } from "./dom.testkit";
import { change, heldCopy, SHARED } from "./offline-copy-held.testkit";
import { heldAtServer, household, type Household, lock, login, offline, online, openAccount, type Session, tabOf, waitingIn } from "./offline-copy-per-account.testkit";
import { turnOwnCopyOn } from "./offlineCopyPerAccountSeam";
import * as session from "./session";
import { OfflineCopyCard } from "./Settings";

/**
 * Settings' switch turned off for this account's own offline copy while online, where the changes that waited in the
 * copy are sent first, and then what is under Recently removed and Items set aside can't be moved out of the copy: the
 * copy is not removed. The card says how many changes were sent, never "Nothing was sent". Where nothing was sent, it
 * says the line for that case.
 */

let h: Household;
let drawn: Drawn | null = null;

beforeAll(async () => {
  await initSodium();
  openPage();
  // React's page code reads the page's navigator when it is loaded: loaded now, before the rig stands in its own.
  await import("react-dom/client");
});
beforeEach(() => {
  h = household();
});
afterEach(async () => {
  if (drawn) await drawn.unmount();
  drawn = null;
  vi.unstubAllGlobals();
});
afterAll(async () => {
  await closePage();
});

/** A line of copy.ts by its name (undefined where copy.ts has no such line). */
const line = (name: string): unknown => (copy as Record<string, unknown>)[name];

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

/**
 * Alice's copy on, a held copy of a shared vault in it, her vault open, and [edits] changes made while no push reaches
 * the server (each kept in her copy). Answers her session and the ids of the changes that wait in her copy.
 */
async function aliceWithHeldAndEdits(edits: number): Promise<{ alice: Session; waiting: string[] }> {
  await turnOwnCopyOn(ALICE);
  const disk = await openVaultCache(ALICE);
  try {
    await disk.putHeld(heldCopy(SHARED, [change("p3", SHARED)]));
  } finally {
    disk.close();
  }
  const alice = await openAccount(h.server, h.alice);
  expect(alice.cache.durable, "rig: Alice's copy is on").toBe(true);
  offline(h.server);
  for (let i = 0; i < edits; i++) await alice.who.store.save(null, login(`Made offline ${i + 1}`));
  online(h.server);
  const waiting = (await waitingIn(ALICE)) ?? [];
  expect(waiting, "rig: the offline changes wait in her copy").toHaveLength(edits);
  expect(heldAtServer(h.server, waiting), "rig: none of them reached the server").toEqual([]);
  return { alice, waiting };
}

/** Alice turns the switch off on her Settings card while online; the card settles on its line. */
async function turnTheSwitchOff(alice: Session): Promise<string> {
  drawn = await draw(createElement(OfflineCopyCard, { store: alice.who.store, userId: ALICE, ownCopyTab: () => tabOf(h.server, alice) }));
  await vi.waitFor(() => expect(drawn!.page.querySelector("input[type=checkbox]")).not.toBeNull(), { timeout: 10_000, interval: 10 });
  await click(drawn.page.querySelector("input[type=checkbox]")!);
  const said = (t: string): boolean => t.includes("Offline copy removed") || t.includes("copy wasn't removed");
  await vi.waitFor(() => expect(said(drawn!.page.textContent ?? "")).toBe(true), { timeout: 30_000, interval: 20 });
  await settle();
  return drawn.page.textContent ?? "";
}

describe("Settings: turning the copy off online, where the held copies can't be moved out after the changes were sent", () => {
  it("one change sent: the card says 1 change was sent and the copy wasn't removed, never that nothing was sent", async () => {
    const { alice, waiting } = await aliceWithHeldAndEdits(1);
    await heldStoreOfAnotherAccount(ALICE);

    const text = await turnTheSwitchOff(alice);

    expect(heldAtServer(h.server, waiting), "the turn-off sent the change").toEqual(waiting);
    expect(await waitingIn(ALICE), "nothing waits in the copy any more").toEqual([]);
    expect((await readWaiting(ALICE)).kind, "the copy stays").toBe("read");
    expect(session.wipeIsOwed(ALICE), "its removal stays owed").toBe(true);
    expect(text, "never that nothing was sent").not.toContain("Nothing was sent");
    expect(text).not.toContain("Offline copy removed");
    expect(typeof line("COPY_NOT_REMOVED_HELD_MOVE_SENT_ONE"), "copy.ts has the line for one change sent").toBe("string");
    expect(text, "the card says 1 change was sent and the copy wasn't removed").toContain(line("COPY_NOT_REMOVED_HELD_MOVE_SENT_ONE") as string);
    lock(alice);
  }, 60_000);

  it("two changes sent: the card says 2 changes were sent and the copy wasn't removed", async () => {
    const { alice, waiting } = await aliceWithHeldAndEdits(2);
    await heldStoreOfAnotherAccount(ALICE);

    const text = await turnTheSwitchOff(alice);

    expect(heldAtServer(h.server, waiting), "the turn-off sent both").toEqual(waiting);
    expect(text, "never that nothing was sent").not.toContain("Nothing was sent");
    expect(typeof line("COPY_NOT_REMOVED_HELD_MOVE_SENT"), "copy.ts has the line for changes sent").toBe("string");
    expect(text, "the card says 2 changes were sent").toContain(copy.fill(line("COPY_NOT_REMOVED_HELD_MOVE_SENT") as string, "2"));
    lock(alice);
  }, 60_000);

  it("nothing sent: the card says the copy wasn't removed and nothing was sent or lost", async () => {
    const { alice } = await aliceWithHeldAndEdits(0);
    await heldStoreOfAnotherAccount(ALICE);

    const text = await turnTheSwitchOff(alice);

    expect(text, "the line for nothing sent").toContain(copy.COPY_NOT_REMOVED_HELD_MOVE);
    expect(text, "no count of changes sent").not.toMatch(/changes? (was|were) sent to the server first/);
    expect((await readWaiting(ALICE)).kind, "the copy stays").toBe("read");
    lock(alice);
  }, 60_000);
});
