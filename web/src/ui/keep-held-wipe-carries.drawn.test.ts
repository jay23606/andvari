import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy and the held store live
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { readFileSync } from "node:fs";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { heldCopiesAtRest, heldDbName, HeldOnlyCache, heldStoreExists, openVaultCache, readWaiting } from "../vault/idbcache";
import { ORG_CACHE_OFF_KEY } from "../vault/policywipe";
import { resetRestoreStopHoldsForTest } from "../vault/restorestop";
import * as copy from "./copy";
import { closePage, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { change, copyAtRest, freshBrowser, heldCopy, heldStoreWith, parkedAtRest, PERSONAL, SHARED, U, vaultRow } from "./offline-copy-held.testkit";
import { copyWithItems, install, net, PASSWORD, POLICY_READ, REFRESH, start } from "./restorestop-course.testkit";
import * as session from "./session";

/**
 * Every wipe that leaves the held store (an end of the session the person did not ask for, the account's own turn-off,
 * "Remove the offline copy now", an owed copy-only wipe, and the first screen's removal of a stopped copy) first carries
 * the copy's own holding area (its held copies and the changes parked in them) into the held store, by the carry a
 * server's rule's removal makes, and only then deletes the copy: nothing parked in the copy is lost. Where that carry
 * fails, the copy is not deleted: the wipe stays owed (the copy stays closed) and is made at a later start. A change kept
 * this way is not counted as lost; the copy's queued changes that are not parked anywhere are.
 */
let drawn: Drawn[] = [];

beforeAll(async () => {
  await initSodium();
  openPage();
});
afterEach(async () => {
  for (const d of drawn) await d.unmount();
  drawn = [];
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
  resetRestoreStopHoldsForTest();
});
afterAll(async () => {
  await closePage();
});

const OTHER = "vault-shared-other";
const EMAIL = "alice@example.org";

const refused = (): Response => new Response(JSON.stringify({ error: "unauthorized", message: "expired" }), { status: 401, headers: { "Content-Type": "application/json" } });
const unavailable = (): Response => new Response(JSON.stringify({ error: "unavailable", message: "down" }), { status: 503, headers: { "Content-Type": "application/json" } });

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

describe("the server ends the session while the copy, holding a held copy of its own, is still at rest under a rule that forbids it", () => {
  beforeEach(() => {
    (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
    install();
  });

  it("the change parked in the copy's own holding area is in the held store afterwards, and the line does not count it", async () => {
    const c = await copyWithItems(false);
    const disk = await openVaultCache(c.userId);
    try {
      expect(await disk.enqueue(change("p1", SHARED)), "rig: the change waits in the copy").toBe(true);
      // The copy's own holding area: a held copy of another vault with change p3 parked in it.
      await disk.putHeld(heldCopy(OTHER, [change("p3", OTHER)]));
    } finally {
      disk.close();
    }
    await new HeldOnlyCache(c.userId).putHeld(heldCopy(SHARED, [change("p1", SHARED), change("p2", SHARED)]));
    const waiting = await readWaiting(c.userId);
    expect(waiting.kind === "read" ? [waiting.pending.length, waiting.parked] : waiting.kind, "rig: two changes wait in the copy, one is parked in it").toEqual([2, 1]);

    localStorage.setItem(ORG_CACHE_OFF_KEY, String(Date.now()));
    net.answer = (route) => (route === POLICY_READ ? unavailable() : undefined);
    expect(session.tokensKeptAcrossLock(c.userId), "rig: no copy is kept for the session under the rule").toBe(false);

    const app = await start(drawn);
    net.answer = (route) => (route === "GET /api/v1/account/keys" || route === REFRESH ? refused() : route === POLICY_READ ? unavailable() : undefined);
    const field = app.page.querySelector('input[type="password"]') as HTMLInputElement | null;
    expect(field, "the unlock card of the kept session").not.toBeNull();
    await type(field!, PASSWORD);
    await pressEnter(field!);
    await vi.waitFor(() => expect(session.loadSession(), "the session ended and its record went").toBeNull(), { timeout: 120_000, interval: 20 });
    await vi.waitFor(() => expect(localStorage.getItem(session.WIPE_OWED_PREFIX + c.userId), "the sign-out's wipe was made").toBeNull(), { timeout: 30_000, interval: 20 });
    await settle(200);

    expect((await readWaiting(c.userId)).kind, "the copy went with the sign-out").toBe("none");
    const kept = await heldCopiesAtRest(c.userId);
    expect.soft(kept.map((h) => h.vault.vaultId).sort(), "both held copies are in the held store").toEqual([OTHER, SHARED].sort());
    expect.soft(kept.flatMap((h) => h.parked.map((m) => m.mutationId)).sort(), "p1, p2 and p3 stay").toEqual(["p1", "p2", "p3"]);
    const text = app.page.textContent ?? "";
    expect.soft(text, "one change is counted as lost").toContain(copy.UNSENT_LOST_SESSION_ENDED_ONE);
    expect.soft(text, "p3 is not counted").not.toContain(copy.fill(copy.UNSENT_LOST_SESSION_ENDED_MANY, "2"));
  }, 240_000);
});

describe("a wipe that leaves the held store, made without a session", () => {
  beforeEach(() => {
    freshBrowser();
  });

  it("carries a held copy the copy and the held store both hold as one: every change parked in either stays", async () => {
    await copyAtRest({ vaults: [vaultRow(PERSONAL, "personal")], held: [heldCopy(SHARED, [change("p3", SHARED)])], queued: [change("q1", PERSONAL)] });
    await heldStoreWith([heldCopy(SHARED, [change("p1", SHARED), change("p2", SHARED)])]);
    await session.wipeVaultCache(U, { keepHeld: true });
    expect((await readWaiting(U)).kind, "the copy is gone").toBe("none");
    expect(await parkedAtRest(), "p1, p2 and p3 are in the held store").toEqual(["p1", "p2", "p3"]);
  });

  it("where the carry fails, the copy is not deleted: the wipe stays owed, and is made at a later start once the held store can be written", async () => {
    await copyAtRest({ vaults: [vaultRow(PERSONAL, "personal")], held: [heldCopy(SHARED, [change("p3", SHARED)])], queued: [change("q1", PERSONAL)] });
    await heldStoreOfAnotherAccount(U);
    await session.wipeVaultCache(U, { keepHeld: true });
    const left = await readWaiting(U);
    expect(left.kind === "read" ? [left.pending.length, left.parked] : left.kind, "the copy stays, with its queued and parked changes").toEqual([1, 1]);
    expect(session.wipeIsOwed(U), "the wipe stays owed").toBe(true);
    expect(localStorage.getItem(session.WIPE_OWED_PREFIX + U)?.startsWith("copy-only:"), "as a copy-only one").toBe(true);

    await session.finishOwedWipes(); // a start while the held store still cannot be written
    expect((await readWaiting(U)).kind, "still not deleted").toBe("read");
    expect(session.wipeIsOwed(U)).toBe(true);

    await deleteDatabase(heldDbName(U)); // the held store can be written again
    await session.finishOwedWipes();
    expect((await readWaiting(U)).kind, "the owed wipe is made").toBe("none");
    expect(session.wipeIsOwed(U)).toBe(false);
    expect(await parkedAtRest(), "p3 was carried first").toEqual(["p3"]);
  });
});

describe("the first screen's \"Remove this browser's copy\" of a stopped copy", () => {
  beforeEach(() => {
    freshBrowser();
  });
  const read = (p: string): string => readFileSync(new URL(p, import.meta.url), "utf8");
  const lostKeepingHeld = (): ((u: string) => Promise<{ readonly unsent: number | null; readonly held: boolean }>) | undefined =>
    (session as unknown as { lostKeepingHeld?: (u: string) => Promise<{ readonly unsent: number | null; readonly held: boolean }> }).lostKeepingHeld;
  const heldSentence = (): unknown => (copy as Record<string, unknown>).STOPPED_COPY_REMOVE_ASK_HELD;

  it("keeps the held store, and carries the copy's own holding area into it first", async () => {
    await copyAtRest({ vaults: [vaultRow(PERSONAL, "personal")], held: [heldCopy(SHARED, [change("p3", SHARED)])], queued: [change("q1", PERSONAL)] });
    await heldStoreWith([heldCopy(OTHER, [change("p4", OTHER)])]);
    expect(await session.removeStoppedCopy(U)).toBe("removed");
    expect((await readWaiting(U)).kind, "the copy is gone").toBe("none");
    expect(await heldStoreExists(U), "the held store stays").toBe(true);
    expect(await parkedAtRest(), "p3 was carried, p4 stays").toEqual(["p3", "p4"]);
  });

  it("its question counts only what goes: the copy's queued changes parked nowhere; held copies are said where there are some", async () => {
    await copyAtRest({ vaults: [vaultRow(PERSONAL, "personal"), vaultRow(SHARED, "shared")], held: [heldCopy(SHARED, [change("q2", SHARED), change("p3", SHARED)])], queued: [change("q1", PERSONAL), change("q2", SHARED), change("q3", PERSONAL)] });
    await heldStoreWith([heldCopy(OTHER, [change("q3", PERSONAL), change("p4", OTHER)])]);
    const count = lostKeepingHeld();
    expect(typeof count, "session.ts has the count").toBe("function");
    expect(await count!(U), "q2 and q3 are kept: only q1 goes").toEqual({ unsent: 1, held: true });
    const sentence = heldSentence();
    expect(typeof sentence, "copy.ts has the sentence").toBe("string");
    const ask = copy.stoppedCopyRemoveAsk as (email: string, unsent: number | null, held?: boolean) => string[];
    expect(ask(EMAIL, 1, true), "the question's first paragraph ends with the sentence on held copies").toEqual([
      `${copy.fill(copy.STOPPED_COPY_REMOVE_ASK, EMAIL)} ${sentence as string}`,
      copy.UNSENT_LOST_ONE,
      copy.STOPPED_COPY_REMOVE_KEEP_HINT,
    ]);
  });

  it("with nothing held for the account the sentence is left out", async () => {
    await copyAtRest({ vaults: [vaultRow(PERSONAL, "personal")], queued: [change("q1", PERSONAL)] });
    const count = lostKeepingHeld();
    expect(typeof count, "session.ts has the count").toBe("function");
    expect(await count!(U)).toEqual({ unsent: 1, held: false });
    const ask = copy.stoppedCopyRemoveAsk as (email: string, unsent: number | null, held?: boolean) => string[];
    expect(ask(EMAIL, 1, false)).toEqual([copy.fill(copy.STOPPED_COPY_REMOVE_ASK, EMAIL), copy.UNSENT_LOST_ONE, copy.STOPPED_COPY_REMOVE_KEEP_HINT]);
    expect(ask(EMAIL, 1)).toEqual(ask(EMAIL, 1, false));
  });

  it("the first screen asks with that count, and says the held copies where there are some", () => {
    const welcome = read("./Welcome.tsx");
    expect(welcome).toContain("setAsk(await lostKeepingHeld(stopped.userId).catch(() => ({ unsent: null, held: false })));");
    expect(welcome).toContain("stoppedCopyRemoveAsk(stopped.email, ask.unsent, ask.held, operator)");
    const s = read("./session.ts");
    const remove = s.slice(s.indexOf("export async function removeStoppedCopy("), s.indexOf("export async function settleForgettings("));
    expect(remove).toContain("await wipeVaultCache(userId, { keepHeld: held === undefined }).catch(() => {});");
  });
});
