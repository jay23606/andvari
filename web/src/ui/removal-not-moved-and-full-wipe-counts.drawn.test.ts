import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy and the held store live
import { readFileSync } from "node:fs";
import { createElement } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { ALICE } from "../vault/fakesyncserver.testkit";
import { heldCopiesAtRest, heldDbName, heldStoreExists, HeldOnlyCache, openVaultCache, readWaiting } from "../vault/idbcache";
import { markRestoreStop, resetRestoreStopHoldsForTest, restoreStopped } from "../vault/restorestop";
import * as copy from "./copy";
import { buttonNamed, click, closePage, draw, type Drawn, openPage, settle } from "./dom.testkit";
import { change, copyAtRest, heldCopy, heldStoreWith, parkedAtRest, PERSONAL, SHARED, tabOfU, takesAll, U, vaultRow, freshBrowser } from "./offline-copy-held.testkit";
import { household, type Household, openAccount, type Session, tabOf } from "./offline-copy-per-account.testkit";
import { turnOwnCopyOn } from "./offlineCopyPerAccountSeam";
import * as session from "./session";
import { OfflineCopyCard } from "./Settings";

/**
 * A removal of the copy that leaves the held store first moves the copy's own held copies into it. Where that move
 * fails, the copy is not removed: the first screen's "Remove this browser's copy" and Settings' "Remove the offline copy
 * now" say so (the approved line, one constant), never "removed", and the first screen's stop stays.
 *
 * Where an account's end is already owed for the copy (a full wipe), whichever removal runs takes the held store too:
 * then every count on that road counts what really goes, the copy's queued and parked changes and the held store's
 * parked ones (the own turn-off, Settings' "Remove the offline copy now", App's count at a server's end, and the first
 * screen's question).
 */

const OTHER = "vault-shared-other";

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
  resetRestoreStopHoldsForTest();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});
afterAll(async () => {
  await closePage();
});

const read = (p: string): string => readFileSync(new URL(p, import.meta.url), "utf8");

/** The approved line, where copy.ts has it. */
const notMovedLine = (): unknown => (copy as Record<string, unknown>).COPY_NOT_REMOVED_HELD_MOVE;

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

/** An account's end owed for [userId]'s copy and not made yet (a sign-out whose wipe could not be made): a full wipe. */
function fullWipeOwed(userId: string): void {
  localStorage.setItem(session.WIPE_OWED_PREFIX + userId, String(Date.now()));
}

describe("the first screen's removal of a stopped copy, where the held copies can't be moved out first", () => {
  beforeEach(() => {
    freshBrowser();
  });

  it("does not say removed: the copy stays, its wipe stays owed, and the stop stays", async () => {
    await copyAtRest({ vaults: [vaultRow(PERSONAL, "personal")], held: [heldCopy(SHARED, [change("p3", SHARED)])] });
    markRestoreStop(U, { at: Date.now(), cursor: 1, served: 5 });
    await heldStoreOfAnotherAccount(U);
    const r = await session.removeStoppedCopy(U);
    expect(r, "not removed: the held copies could not be moved").toBe("held_not_moved");
    expect((await readWaiting(U)).kind, "the copy stays").toBe("read");
    expect(session.wipeIsOwed(U), "the wipe stays owed").toBe(true);
    expect(restoreStopped(U), "the stop stays").toBe(true);
  });

  it("says the approved line, the one constant Settings says too", () => {
    const line = notMovedLine();
    expect(typeof line, "copy.ts has the line").toBe("string");
    expect(line).toMatch(/^This browser's copy wasn't removed, because /);
    const welcome = read("./Welcome.tsx");
    const wayOut = welcome.slice(welcome.indexOf("function StoppedCopyWayOut("), welcome.indexOf("function StoppedCopyWayOut(") + 2500);
    expect(wayOut).toContain('r === "held_not_moved" ? COPY_NOT_REMOVED_HELD_MOVE');
    expect(read("./Settings.tsx")).toContain('end === "held_not_moved" ? COPY_NOT_REMOVED_HELD_MOVE');
    for (const f of ["./Welcome.tsx", "./Settings.tsx", "./session.ts", "./App.tsx"]) expect(read(f), `${f} does not repeat the words`).not.toContain(line as string);
  });
});

/** Alice's copy on, a held copy of a shared vault in it (with p3 parked where [parked]), and her vault open. */
async function aliceOpen(h: Household, parked: boolean): Promise<Session> {
  await turnOwnCopyOn(ALICE);
  const disk = await openVaultCache(ALICE);
  try {
    await disk.putHeld(heldCopy(SHARED, parked ? [change("p3", SHARED)] : []));
  } finally {
    disk.close();
  }
  const alice = await openAccount(h.server, h.alice);
  expect(alice.cache.durable, "rig: Alice's copy is on").toBe(true);
  return alice;
}

/** Alice's Settings card, drawn, and her click on "Remove the offline copy now"; the card settles on [until]. */
async function removeNow(h: Household, alice: Session, until: (text: string) => boolean): Promise<string> {
  drawn = await draw(createElement(OfflineCopyCard, { store: alice.who.store, userId: ALICE, ownCopyTab: () => tabOf(h.server, alice) }));
  await vi.waitFor(() => buttonNamed(drawn!.page, "Remove the offline copy now"), { timeout: 10_000, interval: 10 });
  await click(buttonNamed(drawn.page, "Remove the offline copy now"));
  await vi.waitFor(() => expect(until(drawn!.page.textContent ?? "")).toBe(true), { timeout: 30_000, interval: 20 });
  await settle();
  return drawn.page.textContent ?? "";
}

describe("Settings: Remove the offline copy now", () => {
  let h: Household;
  beforeEach(() => {
    h = household();
  });

  it("where the held copies can't be moved out first, it says the approved line, never removed; the copy stays and its wipe stays owed", async () => {
    const alice = await aliceOpen(h, false);
    await heldStoreOfAnotherAccount(ALICE);
    const text = await removeNow(h, alice, (t) => t.includes("Offline copy removed.") || t.includes("copy wasn't removed"));
    expect(text).not.toContain("Offline copy removed.");
    expect(typeof notMovedLine(), "copy.ts has the line").toBe("string");
    expect(text).toContain(notMovedLine() as string);
    expect((await readWaiting(ALICE)).kind, "the copy stays").toBe("read");
    expect(session.wipeIsOwed(ALICE), "the wipe stays owed").toBe(true);
  });

  it("with an account's end owed, the question counts the copy's parked change and the held store's: both go, with the copy", async () => {
    const alice = await aliceOpen(h, true);
    await new HeldOnlyCache(ALICE).putHeld(heldCopy(OTHER, [change("p4", OTHER)]));
    fullWipeOwed(ALICE);
    const many = copy.fill(copy.UNSENT_LOST_MANY, "2");
    const text = await removeNow(h, alice, (t) => t.includes("Offline copy removed.") || t.includes(many) || t.includes(copy.UNSENT_LOST_ONE));
    expect(text, "p3 in the copy and p4 in the held store go: two").toContain(many);
    await click(buttonNamed(drawn!.page, "Remove it and lose them"));
    await vi.waitFor(() => expect(drawn!.page.textContent ?? "").toContain("Offline copy removed."), { timeout: 30_000, interval: 20 });
    expect((await readWaiting(ALICE)).kind, "the copy is gone").toBe("none");
    expect(await heldStoreExists(ALICE), "the held store went with it").toBe(false);
    expect((await heldCopiesAtRest(ALICE)).flatMap((x) => x.parked.map((m) => m.mutationId)), "p3 and p4 went, as the question said").toEqual([]);
  });
});

describe("with an account's end owed for the copy (a full wipe): q1 sent, p3 in the copy, p4 in the held store", () => {
  beforeEach(() => {
    freshBrowser();
  });

  async function rig(): Promise<void> {
    await copyAtRest({ vaults: [vaultRow(PERSONAL, "personal")], held: [heldCopy(SHARED, [change("p3", SHARED)])], queued: [change("q1", PERSONAL)] });
    await heldStoreWith([heldCopy(OTHER, [change("p4", OTHER)])]);
    fullWipeOwed(U);
    expect(await parkedAtRest(), "rig: p3 in the copy, p4 in the held store").toEqual(["p3", "p4"]);
  }

  it("the own turn-off counts p3 and p4, which go with the copy, and removes nothing before it is confirmed", async () => {
    await rig();
    const r = await session.turnOwnOfflineCopyOff(U, tabOfU(takesAll));
    expect(r.sent, "q1 was sent").toBe(1);
    expect(r.notSent, "p3 and p4 go: two").toBe(2);
    expect(r.gone, "not without the question").toBe(false);
    expect(await parkedAtRest(), "nothing removed yet").toEqual(["p3", "p4"]);
    const again = await session.turnOwnOfflineCopyOff(U, tabOfU(takesAll), { notSent: 2 });
    expect(again.gone, "confirmed at that count").toBe(true);
    expect(await heldStoreExists(U), "the held store went with it").toBe(false);
  });

  it("App's count at a server's end, and the first screen's question, count q1, p3 and p4, and say nothing held stays", async () => {
    await rig();
    expect(await session.pendingLostKeepingHeld(U), "q1, p3 and p4 go").toBe(3);
    expect(await session.lostKeepingHeld(U), "nothing held stays").toEqual({ unsent: 3, held: false });
  });

  it("without the owed end the counts stay those of a removal that keeps the held store (a control)", async () => {
    await rig();
    localStorage.removeItem(session.WIPE_OWED_PREFIX + U);
    expect(await session.lostKeepingHeld(U)).toEqual({ unsent: 1, held: true });
    const r = await session.turnOwnOfflineCopyOff(U, tabOfU(takesAll));
    expect([r.sent, r.notSent, r.gone]).toEqual([1, 0, true]);
    expect(await parkedAtRest(), "p3 carried, p4 kept").toEqual(["p3", "p4"]);
  });
});
