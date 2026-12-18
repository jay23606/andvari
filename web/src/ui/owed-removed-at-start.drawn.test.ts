import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { vector } from "../crypto/trust/vectors";
import { readWaiting, vaultDbName } from "../vault/idbcache";
import { resetRestoreStopHoldsForTest } from "../vault/restorestop";
import { copyMarkId } from "../vault/store";
import { OWED_COPIES_REMOVED_AT_START_ONE } from "./copy";
import { closePage, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { copyWithItems, type Course, INSTANCE_READ, ORIGIN, PASSWORD, POLICY_READ, PUSH, rules, start } from "./restorestop-course.testkit";
import { WIPE_OWED_PREFIX, wipeIsOwed } from "./session";

/**
 * App drawn whole over the real transport and the real IndexedDB copy of a kept session: the copy's wipe is owed from an
 * earlier visit (a removal that could not be made then), and the copy keeps an owed conflict copy at rest. The start that
 * makes the wipe says on the first screen drawn after it, whatever screen that is, that the copy has now been removed
 * with the owed copy: on the unlock card where the start's own wipe made it, in the open vault where the opening made
 * it. It is said once: the next start says nothing.
 */
const cards = vector("instancecard.json");
const BASE: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
/** The browser's one key where a start's completed wipe keeps the counts to be said. */
const SAID_KEY = "andvari.owedRemovedAtStart";

let course: Course | null = null;
let drawn: Drawn[] = [];

function install(): void {
  vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
    const route = `${init?.method ?? "GET"} ${new URL(url, ORIGIN).pathname}`;
    const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
    if (route === INSTANCE_READ) return json({ cards: BASE.slice(0, 2), rotations: [] });
    if (route === POLICY_READ) return json(rules(undefined, true));
    if (route === "GET /api/v1/account/keys") return json(course!.keys);
    if (route === "GET /api/v1/sync") return json({ rev: course!.cursor, full: false, vaults: [], grants: [], items: [], removedGrants: [], removedGrantsInfo: [], lastJumpRev: 0 });
    if (route === PUSH) return json({ rev: course!.cursor + 1, results: [] });
    return json({});
  });
  vi.stubGlobal(
    "WebSocket",
    class {
      send(): void {}
      close(): void {}
    },
  );
}

function opened(userId: string): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const r = (globalThis as { indexedDB: IDBFactory }).indexedDB.open(vaultDbName(userId));
    r.onsuccess = () => resolve(r.result);
    r.onerror = () => reject(r.error);
  });
}

/**
 * [userId]'s copy at rest owes a conflict copy: one of its items' rows, as it is held, kept as the source of the copy owed
 * from that version (the row the store writes for it, under the id of the copy's mark), with no mark of the copy's put.
 * Written with a connection of its own, as another page of this browser would have left it.
 */
async function copyOwedAtRest(userId: string): Promise<void> {
  const db = await opened(userId);
  try {
    const rows = await new Promise<unknown[]>((resolve, reject) => {
      const r = db.transaction("items", "readonly").objectStore("items").getAll();
      r.onsuccess = () => resolve(r.result as unknown[]);
      r.onerror = () => reject(r.error);
    });
    const row = rows.find((w) => {
      const x = w as { itemId?: unknown; blob?: unknown; deleted?: unknown };
      return typeof x.itemId === "string" && typeof x.blob === "string" && x.deleted !== true;
    }) as { itemId: string; blob: string } | undefined;
    if (row === undefined) throw new Error("rig: the copy holds no item");
    const markId = await copyMarkId(row.itemId, row.blob);
    await new Promise<void>((resolve, reject) => {
      const tx = db.transaction("kv", "readwrite");
      tx.objectStore("kv").put({ key: `item.copysource.${markId}`, value: row });
      tx.oncomplete = () => resolve();
      tx.onabort = () => reject(tx.error);
      tx.onerror = () => reject(tx.error);
    });
  } finally {
    db.close();
  }
}

/** The copy's wipe owed from an earlier visit, as a removal that could not be made leaves it (the mark names the copy). */
function wipeOwedFromEarlier(userId: string): void {
  localStorage.setItem(WIPE_OWED_PREFIX + userId, String(Date.now()));
  expect(wipeIsOwed(userId), "rig: the wipe is owed").toBe(true);
}

/** The line the start's wipe says, as drawn ("" where none is drawn). */
const saidOn = (d: Drawn): string => d.page.querySelector('[data-testid="owed-removed-at-start"]')?.textContent ?? "";
const inVault = (d: Drawn): boolean => [...d.page.querySelectorAll("button")].some((b) => b.getAttribute("aria-label") === "Export");

beforeAll(async () => {
  await initSodium();
  openPage();
});
beforeEach(() => {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  course = null;
  install();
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

describe("a start that makes a wipe owed from an earlier visit says the owed copy it removed, once", () => {
  it("the start's own wipe: said on the first screen, the count cleared as it is said, and the next start says nothing", async () => {
    const c = await copyWithItems(false);
    course = c;
    await copyOwedAtRest(c.userId);
    wipeOwedFromEarlier(c.userId);
    const app = await start(drawn);
    await vi.waitFor(() => expect(saidOn(app)).not.toBe(""), { timeout: 30_000, interval: 20 });
    expect(saidOn(app)).toContain(OWED_COPIES_REMOVED_AT_START_ONE);
    expect((await readWaiting(c.userId)).kind, "the copy is gone").toBe("none");
    expect(wipeIsOwed(c.userId)).toBe(false);
    expect(localStorage.getItem(SAID_KEY), "cleared once said").toBeNull();

    // The next start of the page (a reload): nothing more is said.
    for (const d of drawn) await d.unmount();
    drawn = [];
    const again = await start(drawn);
    await settle(100);
    expect(saidOn(again)).toBe("");
    expect(again.page.textContent ?? "").not.toContain(OWED_COPIES_REMOVED_AT_START_ONE);
  }, 240_000);

  it("the opening's wipe, the start going straight into the open vault: said there", async () => {
    const c = await copyWithItems(false);
    course = c;
    await copyOwedAtRest(c.userId);
    const app = await start(drawn);
    await settle(50);
    expect(saidOn(app), "control: nothing owed at this start, nothing said").toBe("");
    // The wipe becomes owed while the card is drawn (another tab's removal that could not be made), so the start's own
    // wipe has passed it by: the opening makes it, before the copy is used again (opensession.ts copyHere).
    wipeOwedFromEarlier(c.userId);
    const pw = app.page.querySelector('input[type="password"]') as HTMLInputElement;
    await type(pw, PASSWORD);
    await pressEnter(pw);
    await vi.waitFor(() => expect(inVault(app)).toBe(true), { timeout: 60_000, interval: 50 });
    await settle(50);
    expect(wipeIsOwed(c.userId), "the opening made the wipe").toBe(false);
    expect(saidOn(app), "said in the open vault").toContain(OWED_COPIES_REMOVED_AT_START_ONE);
    expect(localStorage.getItem(SAID_KEY), "cleared once said").toBeNull();
  }, 240_000);
});
