import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { Mutation } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { vector } from "../crypto/trust/vectors";
import { resetRestoreStopHoldsForTest } from "../vault/restorestop";
import { OFFLINE_COPY_OFF_SENT_ONE } from "./copy";
import { closePage, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { copyAsLeft, copyWithItems, type Course, INSTANCE_READ, ORIGIN, PASSWORD, POLICY_READ, PUSH, rules, start } from "./restorestop-course.testkit";
import { turnOffWaits } from "./session";

/**
 * The vault's bar after a turn-off of the account's own offline copy that waited (asked while the server couldn't be
 * reached), where the server, reached at this opening, refuses the one change that waited. The store takes its own road
 * for a refused change, and the copy goes with nothing left to send. The bar's line counts only the changes that were
 * really sent: it never says that the refused change was sent to the server.
 */
const cards = vector("instancecard.json");
const BASE: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);

/** The mutations each push carried. */
let pushed: string[][] = [];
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
    if (route === PUSH) {
      const body = JSON.parse(String(init?.body)) as { mutations: Mutation[] };
      pushed.push(body.mutations.map((m) => m.mutationId));
      // The server refuses each change for good (the referenced file is gone): none of them is stored.
      return json({ rev: course!.cursor, results: body.mutations.map((m) => ({ mutationId: m.mutationId, status: "rejected", reason: "unknown_attachment" })) });
    }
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

const text = (d: Drawn): string => d.page.textContent ?? "";

beforeAll(async () => {
  await initSodium();
  openPage();
});
beforeEach(() => {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  pushed = [];
  course = null;
  install();
});
afterEach(async () => {
  for (const d of drawn) await d.unmount();
  drawn = [];
  vi.unstubAllGlobals();
  resetRestoreStopHoldsForTest();
});
afterAll(async () => {
  await closePage();
});

describe("the vault's bar after a turn-off that waited, the server refusing the change", () => {
  it("never says the refused change was sent", async () => {
    const c = await copyWithItems(false);
    course = c;
    localStorage.setItem(`andvari.cacheOffWaits.${c.userId}`, String(Date.now()));
    expect(turnOffWaits(c.userId), "rig: the turn-off waits").toBe(true);

    const app = await start(drawn);
    const pw = app.page.querySelector('input[type="password"]') as HTMLInputElement;
    await type(pw, PASSWORD);
    await pressEnter(pw);
    await vi.waitFor(async () => expect(await copyAsLeft(c.userId), "the copy goes, nothing left to send").toBeNull(), { timeout: 60_000, interval: 50 });
    await settle(20);

    expect(pushed.flat().length, "rig: the change that waited reached the server").toBeGreaterThan(0);
    expect(text(app)).not.toContain(OFFLINE_COPY_OFF_SENT_ONE);
  }, 180_000);
});
