import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { vector } from "../crypto/trust/vectors";
import { readWaiting, vaultDbName } from "../vault/idbcache";
import { resetRestoreStopHoldsForTest } from "../vault/restorestop";
import { copyMarkId } from "../vault/store";
import { OWED_COPIES_REMOVED_AT_START_ONE } from "./copy";
import { closePage, type Drawn, openPage } from "./dom.testkit";
import { copyWithItems, type Course, INSTANCE_READ, ORIGIN, POLICY_READ, PUSH, rules, start } from "./restorestop-course.testkit";
import { WIPE_OWED_PREFIX, wipeIsOwed } from "./session";

/**
 * App drawn whole over the real transport and the real IndexedDB copy of a kept session, whose wipe is owed from an
 * earlier visit with an owed conflict copy kept at rest. The start makes the wipe and says the line on the first screen.
 * The count stays where the wipe kept it until the line is on the screen, and is cleared only after that: a tab closed
 * before the line was drawn says it at the next start.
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

/** Whether the line the start's wipe says is on the screen now. */
const lineDrawn = (): boolean => (document.querySelector('[data-testid="owed-removed-at-start"]')?.textContent ?? "").includes(OWED_COPIES_REMOVED_AT_START_ONE);

/**
 * Whether a value written under {@link SAID_KEY} still holds the count 1 to be said (null: the key is gone): a note's
 * count, kept with its id ([id, n]), or a bare count.
 */
function holdsOne(v: string | null): boolean {
  if (v === null) return false;
  const kept: unknown = JSON.parse(v);
  const toSay = Array.isArray(kept) ? kept : (kept as { toSay?: unknown } | null)?.toSay;
  return Array.isArray(toSay) && toSay.some((t) => t === 1 || (Array.isArray(t) && t[1] === 1));
}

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

describe("the count a start's wipe says stays where the wipe kept it until its line is drawn", () => {
  it("kept while the line is not on the screen, and cleared only once it is", async () => {
    const c = await copyWithItems(false);
    course = c;
    await copyOwedAtRest(c.userId);
    wipeOwedFromEarlier(c.userId);
    // Every write of the browser's key, with whether the line was on the screen at that moment.
    const writes: { readonly holdsOne: boolean; readonly lineDrawn: boolean }[] = [];
    const realSet = localStorage.setItem.bind(localStorage);
    const realRemove = localStorage.removeItem.bind(localStorage);
    localStorage.setItem = (k: string, v: string) => {
      if (k === SAID_KEY) writes.push({ holdsOne: holdsOne(v), lineDrawn: lineDrawn() });
      realSet(k, v);
    };
    localStorage.removeItem = (k: string) => {
      if (k === SAID_KEY) writes.push({ holdsOne: false, lineDrawn: lineDrawn() });
      realRemove(k);
    };
    const app = await start(drawn);
    await vi.waitFor(() => expect(lineDrawn()).toBe(true), { timeout: 30_000, interval: 20 });
    await vi.waitFor(() => expect(localStorage.getItem(SAID_KEY), "cleared after the line was drawn").toBeNull(), { timeout: 10_000, interval: 20 });
    expect((await readWaiting(c.userId)).kind, "rig: the copy is gone").toBe("none");
    const noted = writes.findIndex((w) => w.holdsOne);
    expect(noted, "rig: the start's wipe noted the count").toBeGreaterThanOrEqual(0);
    const cleared = writes.findIndex((w, i) => i > noted && !w.holdsOne);
    expect(cleared, "the count was cleared").toBeGreaterThan(noted);
    expect(writes[cleared]!.lineDrawn, "the count was cleared only once its line was on the screen").toBe(true);
    expect(app.page.textContent ?? "").toContain(OWED_COPIES_REMOVED_AT_START_ONE);
  }, 240_000);
});
