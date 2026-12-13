import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { Mutation } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { vector } from "../crypto/trust/vectors";
import { resetRestoreStopHoldsForTest } from "../vault/restorestop";
import {
  OFFLINE_COPY_OFF_ARMED_LABEL,
  OFFLINE_COPY_OFF_KEEP,
  OFFLINE_COPY_OFF_PENDING_LEAD,
  OFFLINE_COPY_OFF_SENT_ONE,
  OFFLINE_COPY_OFF_WAITS,
  UNSENT_LOST_ONE,
  UNSENT_SEND_FIRST_FAILED,
} from "./copy";
import { buttonNamed, buttonsNamed, click, closePage, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { copyAsLeft, copyWithItems, type Course, INSTANCE_READ, ORIGIN, PASSWORD, POLICY_READ, PUSH, rules, start, WAITING } from "./restorestop-course.testkit";
import { copyChosenHere, turnOffWaits } from "./session";

/**
 * The vault's bar after a turn-off of the account's own offline copy that waited: asked in Settings while the server
 * couldn't be reached, so the copy stayed with a change waiting in it. App is drawn whole over the real transport, its
 * gate, the pin store and the real IndexedDB copy of a kept session; the person unlocks with the server reachable. The
 * opening sends what waits; the copy goes only when nothing is left unsent, said once at the top of the vault. Otherwise
 * the bar asks again: the lead-in, then the same lines and buttons as Settings. "Keep the offline copy" there withdraws
 * the turn-off: the copy stays on, and no bar comes at the next opening.
 */
const cards = vector("instancecard.json");
const BASE: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);

/** Whether a push reaches the server and is applied, or fails before it as with no connection. */
let pushes: "applied" | "unreachable" = "applied";
/** The mutations each push the server took carried. */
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
      if (pushes === "unreachable") throw new TypeError("Failed to fetch");
      const body = JSON.parse(String(init?.body)) as { mutations: Mutation[] };
      pushed.push(body.mutations.map((m) => m.mutationId));
      return json({ rev: course!.cursor + 1, results: body.mutations.map((m) => ({ mutationId: m.mutationId, status: "applied" })) });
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

/** Alice's kept session, her copy holding one change that waits, and her turn-off of it waiting (asked offline). */
async function turnOffWaited(): Promise<Course> {
  const c = await copyWithItems(false);
  course = c;
  localStorage.setItem(`andvari.cacheOffWaits.${c.userId}`, String(Date.now()));
  expect(turnOffWaits(c.userId), "rig: the turn-off waits").toBe(true);
  return c;
}

/** The page's start and Alice's unlock with her master password; then the vault's opening settles. */
async function openTheVault(): Promise<Drawn> {
  const app = await start(drawn);
  const pw = app.page.querySelector('input[type="password"]') as HTMLInputElement;
  await type(pw, PASSWORD);
  await pressEnter(pw);
  await vi.waitFor(() => expect(app.page.textContent ?? "").toContain(WAITING), { timeout: 60_000, interval: 50 });
  return app;
}

const text = (d: Drawn): string => d.page.textContent ?? "";
/** The polite regions App speaks through (BL-1): what a screen reader hears. */
const spoken = (d: Drawn): string => [...d.page.querySelectorAll("[aria-live]")].map((e) => e.textContent ?? "").join(" ");
const ASK = `${OFFLINE_COPY_OFF_PENDING_LEAD} ${UNSENT_SEND_FIRST_FAILED} ${UNSENT_LOST_ONE}`;

beforeAll(async () => {
  await initSodium();
  openPage();
});
beforeEach(() => {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  pushes = "applied";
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

describe("the vault's bar after a turn-off that waited", () => {
  it("the opening sends the change that waited: the copy goes, and the bar says so once, with OK", async () => {
    const c = await turnOffWaited();
    const app = await openTheVault();

    await vi.waitFor(() => expect(text(app)).toContain(OFFLINE_COPY_OFF_SENT_ONE), { timeout: 60_000, interval: 50 });
    expect(spoken(app)).toContain(OFFLINE_COPY_OFF_SENT_ONE);
    expect(pushed.flat().length, "the change that waited was sent").toBeGreaterThan(0);
    expect(await copyAsLeft(c.userId), "the copy is gone").toBeNull();
    expect(turnOffWaits(c.userId), "nothing waits any more").toBe(false);
    expect(copyChosenHere(c.userId), "the account's own no").toBe(false);
    expect(text(app)).not.toContain(OFFLINE_COPY_OFF_PENDING_LEAD);

    const bar = [...app.page.querySelectorAll(".banner")].find((b) => b.textContent?.includes(OFFLINE_COPY_OFF_SENT_ONE))!;
    await click(buttonNamed(bar, "OK"));
    expect(text(app), "said once").not.toContain(OFFLINE_COPY_OFF_SENT_ONE);
  }, 180_000);

  it("the server can't be reached for the send: nothing is removed, and the bar asks with the lead-in, the lines and the two buttons", async () => {
    const c = await turnOffWaited();
    pushes = "unreachable";
    const app = await openTheVault();

    await vi.waitFor(() => expect(text(app)).toContain(ASK), { timeout: 60_000, interval: 50 });
    expect(spoken(app), "the screen reader hears the same lines").toContain(ASK);
    expect(text(app)).not.toContain(OFFLINE_COPY_OFF_WAITS);
    buttonNamed(app.page, OFFLINE_COPY_OFF_ARMED_LABEL);
    buttonNamed(app.page, OFFLINE_COPY_OFF_KEEP);
    expect(await copyAsLeft(c.userId), "nothing was removed").toEqual({ stop: false, waiting: 1 });
    expect(turnOffWaits(c.userId), "the turn-off still waits").toBe(true);
  }, 180_000);

  it("Keep the offline copy in the bar withdraws the turn-off: the copy stays on, and the next opening shows no bar", async () => {
    const c = await turnOffWaited();
    pushes = "unreachable";
    const app = await openTheVault();
    await vi.waitFor(() => expect(text(app)).toContain(ASK), { timeout: 60_000, interval: 50 });

    await click(buttonNamed(app.page, OFFLINE_COPY_OFF_KEEP));

    expect(text(app)).not.toContain(OFFLINE_COPY_OFF_PENDING_LEAD);
    expect(turnOffWaits(c.userId), "withdrawn").toBe(false);
    expect(copyChosenHere(c.userId), "the setting is on again").toBe(true);
    expect(await copyAsLeft(c.userId), "the copy stays, with its change").toEqual({ stop: false, waiting: 1 });

    // The next opening, the server still out of reach for the send: no bar.
    for (const d of drawn) await d.unmount();
    drawn = [];
    const again = await openTheVault();
    await settle(200);
    expect(text(again)).not.toContain(OFFLINE_COPY_OFF_PENDING_LEAD);
    expect(buttonsNamed(again.page, OFFLINE_COPY_OFF_KEEP)).toEqual([]);
    expect(await copyAsLeft(c.userId), "the copy stays").not.toBeNull();
  }, 240_000);

  it("the armed button in the bar removes the copy at the count shown, and the bar closes", async () => {
    const c = await turnOffWaited();
    pushes = "unreachable";
    const app = await openTheVault();
    await vi.waitFor(() => expect(text(app)).toContain(ASK), { timeout: 60_000, interval: 50 });

    await click(buttonNamed(app.page, OFFLINE_COPY_OFF_ARMED_LABEL));
    await vi.waitFor(async () => expect(await copyAsLeft(c.userId)).toBeNull(), { timeout: 60_000, interval: 50 });
    await settle(20);

    expect(text(app)).not.toContain(OFFLINE_COPY_OFF_PENDING_LEAD);
    expect(turnOffWaits(c.userId)).toBe(false);
    expect(copyChosenHere(c.userId), "the account's own no").toBe(false);
  }, 180_000);
});
