import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { Mutation } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { vector } from "../crypto/trust/vectors";
import { resetRestoreStopHoldsForTest } from "../vault/restorestop";
import { ASK_CONFIRM, EXPORT_ASK_LOCKED } from "./copy";
import { buttonNamed, click, closePage, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { copyWithItems, type Course, INSTANCE_READ, ORIGIN, PASSWORD, POLICY_READ, PUSH, rules, start, WAITING } from "./restorestop-course.testkit";

/**
 * The lock after five wrong answers to the ask before an export, drawn on App whole over the real transport and the
 * real account: the master password is checked by the account's own check, at the client's lowest cost (64 MiB, 3
 * passes). The lock screen says why it locked; a lock the person asks for says only "Locked.". After the unlock with the
 * master password the session's own check proves again, and the export builds its file.
 */
const cards = vector("instancecard.json");
const BASE: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
const WRONG = "pw-x9";

let course: Course | null = null;
let drawn: Drawn[] = [];
/** Every request the page sent, as "METHOD /path". */
let traffic: string[] = [];
let written: Blob[] = [];

function install(): void {
  vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
    const route = `${init?.method ?? "GET"} ${new URL(url, ORIGIN).pathname}`;
    traffic.push(route);
    const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
    if (route === INSTANCE_READ) return json({ cards: BASE.slice(0, 2), rotations: [] });
    if (route === POLICY_READ) return json(rules(undefined, true));
    if (route === "GET /api/v1/account/keys") return json(course!.keys);
    if (route === "GET /api/v1/sync") return json({ rev: course!.cursor, full: false, vaults: [], grants: [], items: [], removedGrants: [], removedGrantsInfo: [], lastJumpRev: 0 });
    if (route === PUSH) {
      const body = JSON.parse(String(init?.body)) as { mutations: Mutation[] };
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

const text = (d: Drawn): string => d.page.textContent ?? "";

/** The unlock with the master password on the card drawn now; then the vault's opening settles. */
async function unlock(app: Drawn): Promise<void> {
  const pw = app.page.querySelector('input[type="password"]') as HTMLInputElement;
  await type(pw, PASSWORD);
  await pressEnter(pw);
  await vi.waitFor(() => expect(text(app)).toContain(WAITING), { timeout: 60_000, interval: 50 });
}

/** The page's start and Alice's unlock of her kept session. */
async function openTheVault(): Promise<Drawn> {
  course = await copyWithItems(false);
  const app = await start(drawn);
  await unlock(app);
  return app;
}

/** Opens the CSV export from the vault's Export menu and presses Download: the ask is drawn. */
async function pressCsv(app: Drawn): Promise<void> {
  await click([...app.page.querySelectorAll("button")].find((b) => b.getAttribute("aria-label") === "Export")!);
  await click(buttonNamed(app.page, "Export for another password manager…"));
  await settle(20);
  const tick = [...app.page.querySelectorAll('input[type="checkbox"]')].at(-1) as HTMLInputElement;
  if (!tick.checked) await click(tick);
  await click([...app.page.querySelectorAll("button")].find((b) => /^Download \d+ logins? as CSV$/.test(b.textContent ?? ""))!);
  expect(app.page.querySelector('[role="dialog"]'), "the ask is drawn").not.toBeNull();
}

let page: ReturnType<typeof openPage> | null = null;
beforeAll(async () => {
  await initSodium();
  page = openPage();
});
beforeEach(() => {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  course = null;
  traffic = [];
  written = [];
  install();
  // The panel tells the auto-lock it is busy with an event it makes itself: the page's own kind of event, as in a browser.
  vi.stubGlobal("Event", (page as unknown as { Event: typeof Event }).Event);
  vi.spyOn(URL, "createObjectURL").mockImplementation((b) => {
    written.push(b as Blob);
    return "blob:export";
  });
  vi.spyOn(URL, "revokeObjectURL").mockImplementation(() => {});
});
afterEach(async () => {
  for (const d of drawn) await d.unmount();
  drawn = [];
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
  resetRestoreStopHoldsForTest();
});
afterAll(async () => {
  await closePage();
});

describe("the lock after five wrong answers to the ask before an export", () => {
  it("on the real check: the fifth wrong answer locks with its own line; the master password unlocks, and the session's check proves and the file is built", async () => {
    expect(EXPORT_ASK_LOCKED, "the lock screen's line after the export ask's lock").toBeTypeOf("string");
    const app = await openTheVault();
    await pressCsv(app);
    const before = traffic.length;
    for (let i = 0; i < 5; i++) {
      const ask = app.page.querySelector('[role="dialog"]');
      if (!ask) break;
      await type(ask.querySelector("input") as HTMLInputElement, WRONG);
      await click(buttonNamed(ask, ASK_CONFIRM));
    }
    // The page's own reads on their timers, and the lock's end of the session, may go meanwhile; the check sends nothing.
    const background = new Set([INSTANCE_READ, POLICY_READ, "GET /api/v1/sync", "POST /api/v1/auth/end-session", "POST /api/v1/auth/logout"]);
    expect(traffic.slice(before).filter((r) => !background.has(r)), "the check sent nothing").toEqual([]);
    await vi.waitFor(() => expect(text(app)).toContain(EXPORT_ASK_LOCKED), { timeout: 30_000, interval: 50 });
    expect(text(app)).not.toContain("Locked.");
    expect(app.page.querySelector('input[type="password"]'), "the unlock asks for the master password").not.toBeNull();
    expect(written).toEqual([]);

    await unlock(app);
    await pressCsv(app);
    // The answer on the real check: typed and confirmed here, with no test check put in its place.
    const ask = app.page.querySelector('[role="dialog"]');
    expect(ask, "the ask before the export").not.toBeNull();
    await type(ask!.querySelector("input") as HTMLInputElement, PASSWORD);
    await click(buttonNamed(ask!, ASK_CONFIRM));
    await vi.waitFor(() => expect(written.length, `the file (the ask says: ${app.page.querySelector('[role="dialog"]')?.textContent ?? "none"}; the page says: ${[...app.page.querySelectorAll(".msg")].map((e) => e.textContent).join(" | ")})`).toBe(1), { timeout: 30_000, interval: 50 });
    expect(await written[0]!.text()).toContain(WAITING);
  }, 240_000);

  it("a lock the person asks for keeps the plain line", async () => {
    expect(EXPORT_ASK_LOCKED).toBeTypeOf("string");
    const app = await openTheVault();
    await click(buttonNamed(app.page, "Lock"));
    await vi.waitFor(() => expect(text(app)).toContain("Locked."), { timeout: 30_000, interval: 50 });
    expect(text(app)).not.toContain(EXPORT_ASK_LOCKED);
  }, 180_000);

  it("after a reload the card is the plain unlock: no line of the export ask's lock is kept", async () => {
    const app = await openTheVault();
    await pressCsv(app);
    for (let i = 0; i < 5; i++) {
      const ask = app.page.querySelector('[role="dialog"]');
      if (!ask) break;
      await type(ask.querySelector("input") as HTMLInputElement, WRONG);
      await click(buttonNamed(ask, ASK_CONFIRM));
    }
    await vi.waitFor(() => expect(text(app)).toContain(EXPORT_ASK_LOCKED), { timeout: 30_000, interval: 50 });
    for (const d of drawn) await d.unmount();
    drawn = [];
    const again = await start(drawn);
    expect(again.page.querySelector('input[type="password"]'), "the card asks for the master password").not.toBeNull();
    expect(text(again)).not.toContain(EXPORT_ASK_LOCKED);
  }, 240_000);
});
