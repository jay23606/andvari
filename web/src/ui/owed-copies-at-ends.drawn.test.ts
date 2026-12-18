import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { readWaiting, vaultDbName } from "../vault/idbcache";
import { ORG_CACHE_OFF_KEY } from "../vault/policywipe";
import { resetRestoreStopHoldsForTest } from "../vault/restorestop";
import { copyMarkId } from "../vault/store";
import { KEPT_CHANGES_ONE, OWED_COPIES_AT_REST_REMOVED_ONE, OWED_COPIES_AT_REST_STAY_ONE, OWED_COPIES_SIGN_OUT_ONE, UNSENT_LOST_ONE, UNSENT_LOST_SESSION_ENDED_ONE, UNSENT_SEND_FIRST_UNLOCK } from "./copy";
import { buttonsNamed, click, closePage, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { copyAsLeft, copyWithItems, install, net, PASSWORD, POLICY_READ, REFRESH, start } from "./restorestop-course.testkit";
import { loadSession, WIPE_OWED_PREFIX } from "./session";
import { SIGN_OUT_LABEL, SIGN_OUT_QUESTION } from "./SignOutLink";

/**
 * App drawn whole over the real transport and the real IndexedDB copy: a conflict copy this browser owes and has not seen
 * taken, kept in the account's copy at rest (the newer version held here, as the store keeps the source of the copy it
 * owes, with no mark of the copy's put taken). It is no change made in this browser, so every line says it apart from
 * the changes: the unlock card's sign-out asks about it; the server's end that keeps the copy says it stays and is sent
 * at the next sign-in; the server's end whose sign-out deletes the copy says it is removed with the copy.
 */
let drawn: Drawn[] = [];

beforeAll(async () => {
  await initSodium();
  openPage();
});
beforeEach(() => {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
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

const refused = (): Response => new Response(JSON.stringify({ error: "unauthorized", message: "expired" }), { status: 401, headers: { "Content-Type": "application/json" } });
const unavailable = (): Response => new Response(JSON.stringify({ error: "unavailable", message: "down" }), { status: 503, headers: { "Content-Type": "application/json" } });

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
 * Written with a connection of its own, as another page of this browser would have left it. Answers the item's id.
 */
async function copyOwedAtRest(userId: string): Promise<string> {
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
    return row.itemId;
  } finally {
    db.close();
  }
}

/** Whether [userId]'s copy at rest still keeps the source of a copy owed from a version of [itemId] (no copy: false). */
async function sourceAtRest(userId: string, itemId: string): Promise<boolean> {
  const db = await opened(userId);
  try {
    if (!db.objectStoreNames.contains("kv")) return false;
    return await new Promise<boolean>((resolve, reject) => {
      const r = db.transaction("kv", "readonly").objectStore("kv").getAll();
      r.onsuccess = () => resolve((r.result as { key: string; value?: { itemId?: unknown } }[]).some((w) => w.key.startsWith("item.copysource.") && w.value?.itemId === itemId));
      r.onerror = () => reject(r.error);
    });
  } finally {
    db.close();
  }
}

/** The unlock card's question before its sign-out, as drawn ("" when none is drawn). */
const askOn = (app: Drawn): string => [...app.page.querySelectorAll(".msg")].find((e) => (e.textContent ?? "").includes(SIGN_OUT_QUESTION))?.textContent ?? "";

/** The unlock card of [app] signed in with the password, while the server refuses the keys' read and the renewing. */
async function serverEndsAtTheCard(app: Drawn, alsoPolicyDown: boolean): Promise<void> {
  net.answer = (route) => (route === "GET /api/v1/account/keys" || route === REFRESH ? refused() : alsoPolicyDown && route === POLICY_READ ? unavailable() : undefined);
  const field = app.page.querySelector('input[type="password"]') as HTMLInputElement | null;
  expect(field, "the unlock card of the kept session").not.toBeNull();
  await type(field!, PASSWORD);
  await pressEnter(field!);
}

describe("an owed copy kept in this browser's copy, drawn whole", () => {
  it("the unlock card's sign-out asks about it after the changes' line, and signs out of nothing yet (control: none owed, none said)", async () => {
    const c = await copyWithItems(false);
    const app = await start(drawn);
    await click(buttonsNamed(app.page, SIGN_OUT_LABEL)[0]!);
    await vi.waitFor(() => expect(askOn(app)).not.toBe(""), { timeout: 10_000, interval: 10 });
    expect(askOn(app), "control: nothing owed, the ask as it was").toContain(`${SIGN_OUT_QUESTION} ${UNSENT_LOST_ONE} ${UNSENT_SEND_FIRST_UNLOCK}`);
    await click(buttonsNamed(app.page, "Stay signed in")[0]!);
    await vi.waitFor(() => expect(askOn(app)).toBe(""), { timeout: 10_000, interval: 10 });

    const itemId = await copyOwedAtRest(c.userId);
    await click(buttonsNamed(app.page, SIGN_OUT_LABEL)[0]!);
    await vi.waitFor(() => expect(askOn(app)).not.toBe(""), { timeout: 10_000, interval: 10 });
    expect(askOn(app), "the owed copy is asked about, apart from the change").toContain(`${SIGN_OUT_QUESTION} ${UNSENT_LOST_ONE} ${OWED_COPIES_SIGN_OUT_ONE} ${UNSENT_SEND_FIRST_UNLOCK}`);
    expect((await copyAsLeft(c.userId))?.waiting, "asked, not signed out: the copy stays with its change").toBe(1);
    expect(await sourceAtRest(c.userId, itemId), "and with the owed copy").toBe(true);
  }, 240_000);

  it("the server's end that keeps the copy says the owed copy stays and is sent at the next sign-in, after the kept change; the copy keeps it", async () => {
    const c = await copyWithItems(false);
    const itemId = await copyOwedAtRest(c.userId);
    const app = await start(drawn);
    await serverEndsAtTheCard(app, false);
    await vi.waitFor(() => expect(loadSession()?.tokens, "the session ended; its record stays without a pair").toBeNull(), { timeout: 120_000, interval: 20 });
    await vi.waitFor(() => expect(app.page.textContent ?? "").toContain(KEPT_CHANGES_ONE), { timeout: 30_000, interval: 20 });
    await settle(100);
    expect(app.page.textContent ?? "", "the owed copy is said after the kept change").toContain(`${KEPT_CHANGES_ONE} ${OWED_COPIES_AT_REST_STAY_ONE}`);
    expect((await copyAsLeft(c.userId))?.waiting, "the copy stays with its change").toBe(1);
    expect(await sourceAtRest(c.userId, itemId), "and with the owed copy").toBe(true);
  }, 240_000);

  it("the server's end whose sign-out deletes the copy (a rule forbids it) says the owed copy is removed with it, after the lost change", async () => {
    const c = await copyWithItems(false);
    await copyOwedAtRest(c.userId);
    // The rule was read as forbidding the copy and its bit kept; this start's read of the rules fails, so its removal does not run.
    localStorage.setItem(ORG_CACHE_OFF_KEY, String(Date.now()));
    net.answer = (route) => (route === POLICY_READ ? unavailable() : undefined);
    const app = await start(drawn);
    await serverEndsAtTheCard(app, true);
    await vi.waitFor(() => expect(loadSession(), "the session ended and its record went").toBeNull(), { timeout: 120_000, interval: 20 });
    await vi.waitFor(() => expect(localStorage.getItem(WIPE_OWED_PREFIX + c.userId), "the sign-out's wipe was made").toBeNull(), { timeout: 30_000, interval: 20 });
    await settle(200);
    expect((await readWaiting(c.userId)).kind, "the copy went with the sign-out").toBe("none");
    expect(app.page.textContent ?? "", "the owed copy is said after the lost change").toContain(`${UNSENT_LOST_SESSION_ENDED_ONE} ${OWED_COPIES_AT_REST_REMOVED_ONE}`);
  }, 240_000);
});
