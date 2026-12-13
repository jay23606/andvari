import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy and the held store live
import { createElement } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { ALICE } from "../vault/fakesyncserver.testkit";
import { heldCopiesAtRest, heldDbName, heldStoreExists, openVaultCache, readWaiting, vaultDbName } from "../vault/idbcache";
import { ownTurnOffRuns } from "../vault/policywipe";
import { COPY_NOT_REMOVED_HELD_MOVE, UNSENT_LOST_ONE } from "./copy";
import { buttonNamed, click, closePage, draw, type Drawn, openPage, settle } from "./dom.testkit";
import { change, copyAtRest, DAY, freshBrowser, heldCopy, heldStoreWith, parkedAtRest, PERSONAL, SHARED, tabOfU, takesAll, U, unreachable, vaultRow } from "./offline-copy-held.testkit";
import { household, type Household, openAccount, type Session, tabOf } from "./offline-copy-per-account.testkit";
import { turnOwnCopyOn } from "./offlineCopyPerAccountSeam";
import { gatedCache } from "./opensession";
import * as session from "./session";
import { OfflineCopyCard } from "./Settings";
import { signOutAsk } from "./SignOutLink";

/**
 * The account's own turn-off of its copy and Settings' "Remove the offline copy now" count as lost only what the removal
 * really loses: a change parked in the copy's own holding area is carried into the held store before the copy goes, so
 * it is kept, and is not counted. "Remove the offline copy now" holds the own turn-off's mark from the carry to the
 * deletion, so no change is queued into the copy in between, and the mark is cleared at every end. While a copy-only
 * wipe is owed (its carry failed), the held copies a server's rule kept still end on their day.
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
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});
afterAll(async () => {
  await closePage();
});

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

async function deleteDatabase(name: string): Promise<void> {
  await new Promise<void>((resolve, reject) => {
    const r = indexedDB.deleteDatabase(name);
    r.onsuccess = () => resolve();
    r.onerror = () => reject(r.error);
  });
}

describe("the account's own turn-off of its copy", () => {
  beforeEach(() => {
    freshBrowser();
  });

  it("a change parked only in the copy's holding area is not counted: the copy goes without a question, and the change is in the held store", async () => {
    await copyAtRest({ vaults: [vaultRow(PERSONAL, "personal")], held: [heldCopy(SHARED, [change("p3", SHARED)])] });
    const r = await session.turnOwnOfflineCopyOff(U, tabOfU(takesAll));
    expect(r.notSent, "p3 is kept with its held copy: nothing is lost").toBe(0);
    expect(r.gone, "nothing to ask about: the copy goes").toBe(true);
    expect((await readWaiting(U)).kind).toBe("none");
    expect(await parkedAtRest(), "p3 was carried into the held store").toEqual(["p3"]);
  });

  it("with a queued change the server can't take, only that one is counted, not the parked one", async () => {
    await copyAtRest({ vaults: [vaultRow(PERSONAL, "personal")], held: [heldCopy(SHARED, [change("p3", SHARED)])], queued: [change("q1", PERSONAL)] });
    const r = await session.turnOwnOfflineCopyOff(U, tabOfU(unreachable));
    expect(r.notSent, "q1 goes with the copy; p3 is kept").toBe(1);
    expect(r.gone).toBe(false);
  });
});

/** Alice's copy on, holding a held copy of a shared vault (with the change p3 parked in it where [parked]), and her vault open. */
async function aliceOpenWithParked(h: Household, parked = true): Promise<Session> {
  await turnOwnCopyOn(ALICE);
  const disk = await openVaultCache(ALICE);
  try {
    await disk.putHeld(heldCopy(SHARED, parked ? [change("p3", SHARED)] : []));
  } finally {
    disk.close();
  }
  const alice = await openAccount(h.server, h.alice);
  expect(alice.cache.durable, "rig: Alice's copy is on").toBe(true);
  const w = await readWaiting(ALICE);
  expect(w.kind === "read" ? w.parked : w.kind, "rig: what is parked in her copy").toBe(parked ? 1 : 0);
  return alice;
}

/** Alice clicks "Remove the offline copy now" on her Settings card; the card settles on its line or its question. */
async function removeNow(h: Household, alice: Session): Promise<string> {
  drawn = await draw(createElement(OfflineCopyCard, { store: alice.who.store, userId: ALICE, ownCopyTab: () => tabOf(h.server, alice) }));
  await vi.waitFor(() => expect(drawn!.page.querySelector("input[type=checkbox]")).not.toBeNull(), { timeout: 10_000, interval: 10 });
  await vi.waitFor(() => buttonNamed(drawn!.page, "Remove the offline copy now"), { timeout: 10_000, interval: 10 });
  await click(buttonNamed(drawn.page, "Remove the offline copy now"));
  await vi.waitFor(
    () => {
      const t = drawn!.page.textContent ?? "";
      expect(t.includes("Offline copy removed.") || t.includes(UNSENT_LOST_ONE) || t.includes(COPY_NOT_REMOVED_HELD_MOVE)).toBe(true);
    },
    { timeout: 30_000, interval: 20 },
  );
  await settle();
  return drawn.page.textContent ?? "";
}

/** Alice's parked changes at rest, wherever they are kept. */
async function aliceParked(): Promise<string[]> {
  return (await heldCopiesAtRest(ALICE)).flatMap((x) => x.parked.map((m) => m.mutationId)).sort();
}

describe("Settings: Remove the offline copy now", () => {
  let h: Household;
  beforeEach(() => {
    h = household();
  });

  it("a change parked only in the copy's holding area is not counted: no question, the copy goes, the change is in the held store", async () => {
    const alice = await aliceOpenWithParked(h);
    const text = await removeNow(h, alice);
    expect(text, "nothing is lost, so nothing is asked").not.toContain(UNSENT_LOST_ONE);
    expect(text).toContain("Offline copy removed.");
    expect((await readWaiting(ALICE)).kind, "the copy is gone").toBe("none");
    expect(await aliceParked(), "p3 was carried into the held store").toEqual(["p3"]);
  });

  it("holds the own turn-off's mark from the carry to the copy's deletion, and clears it after", async () => {
    const alice = await aliceOpenWithParked(h, false);
    const f = indexedDB;
    const seen: string[] = [];
    const open = f.open.bind(f);
    const del = f.deleteDatabase.bind(f);
    vi.spyOn(f, "open").mockImplementation((name: string, version?: number) => {
      if (name === heldDbName(ALICE)) seen.push(`held store opened, mark ${ownTurnOffRuns(ALICE) ? "on" : "off"}`);
      return version === undefined ? open(name) : open(name, version);
    });
    vi.spyOn(f, "deleteDatabase").mockImplementation((name: string) => {
      if (name === vaultDbName(ALICE)) seen.push(`copy deleted, mark ${ownTurnOffRuns(ALICE) ? "on" : "off"}`);
      return del(name);
    });
    await removeNow(h, alice);
    const at = seen.indexOf("copy deleted, mark on");
    expect(at, `the copy is deleted under the mark (${seen.join("; ")})`).toBeGreaterThan(0);
    expect(seen[at - 1], "the carry's write into the held store, just before, is made under the mark too").toBe("held store opened, mark on");
    expect(ownTurnOffRuns(ALICE), "the mark is cleared once the copy is gone").toBe(false);
    expect((await heldCopiesAtRest(ALICE)).map((x) => x.vault.vaultId), "the held copy was carried into the held store").toEqual([SHARED]);
  });

  it("where the carry fails, the copy stays, and the mark it held is cleared all the same", async () => {
    const alice = await aliceOpenWithParked(h, false);
    await heldStoreOfAnotherAccount(ALICE);
    const f = indexedDB;
    const marks: boolean[] = [];
    const open = f.open.bind(f);
    vi.spyOn(f, "open").mockImplementation((name: string, version?: number) => {
      if (name === heldDbName(ALICE)) marks.push(ownTurnOffRuns(ALICE));
      return version === undefined ? open(name) : open(name, version);
    });
    const text = await removeNow(h, alice);
    expect(text, "it says the copy was not removed").toContain(COPY_NOT_REMOVED_HELD_MOVE);
    expect(text, "never that it was removed").not.toContain("Offline copy removed.");
    expect(marks, "the carry ran under the mark").toContain(true);
    expect((await readWaiting(ALICE)).kind, "the copy stays").toBe("read");
    expect(ownTurnOffRuns(ALICE), "the mark stays until the owed removal is made").toBe(true);
  });
});

describe("while a copy-only wipe is owed (its carry failed)", () => {
  beforeEach(() => {
    freshBrowser();
  });

  /** [U]'s copy turned off by the account while the held store could not be written: the copy stays, owed copy-only. */
  async function owedCopyOnly(): Promise<void> {
    await copyAtRest({ vaults: [vaultRow(PERSONAL, "personal")], held: [heldCopy(SHARED, [change("p3", SHARED)])], queued: [change("q1", PERSONAL)] });
    await heldStoreOfAnotherAccount(U);
    await session.setOfflineCopyEnabled(U, false);
    expect((await readWaiting(U)).kind, "rig: the copy stays").toBe("read");
    expect(localStorage.getItem(session.WIPE_OWED_PREFIX + U)?.startsWith("copy-only:"), "rig: owed as a copy-only wipe").toBe(true);
    await deleteDatabase(heldDbName(U)); // the held store is the account's own again
  }

  it("the held copies a server's rule kept still end on their day at the copy's opening; one whose day has not come stays", async () => {
    await owedCopyOnly();
    await heldStoreWith([heldCopy(OTHER, [], Date.now() - DAY), heldCopy("vault-shared-later", [])]);
    const opened = await gatedCache(U);
    opened.close();
    expect(session.wipeIsOwed(U), "the wipe is still owed").toBe(true);
    const left = (await heldCopiesAtRest(U)).map((x) => x.vault.vaultId).sort();
    expect(left, "the ended one is gone; the copy's own and the later one stay").toEqual([SHARED, "vault-shared-later"]);
    expect(await heldStoreExists(U)).toBe(true);
  });

  it("the sign-out question still counts the held store's copies and every parked change (a confirmation)", async () => {
    await owedCopyOnly();
    await heldStoreWith([heldCopy(OTHER, [change("p4", OTHER)])]);
    const ask = await signOutAsk(U);
    expect(ask?.unsent, "q1, p3 in the copy and p4 in the held store").toBe(3);
  });
});
