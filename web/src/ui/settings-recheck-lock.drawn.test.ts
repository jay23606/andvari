import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { Mutation } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { vector } from "../crypto/trust/vectors";
import { ASK_LOCK_AFTER } from "../vault/askgate";
import { resetRestoreStopHoldsForTest } from "../vault/restorestop";
import { SessionWrap } from "../vault/sessionwrap";
import { EXPORT_ASK_LOCKED } from "./copy";
import { buttonNamed, click, closePage, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { copyWithItems, type Course, INSTANCE_READ, ORIGIN, PASSWORD, POLICY_READ, PUSH, rules, start, WAITING } from "./restorestop-course.testkit";

/**
 * The Settings re-check of the master password (here the password change's "Current master password"), drawn on App
 * whole: its fifth wrong answer locks the vault with the same line as the ask's lock. The proof on this device answers
 * "wrong" for these answers only (the lock road is what is drawn here, not the proof).
 */
const cards = vector("instancecard.json");
const BASE: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
const WRONG = "pw-x8";
const NEXT_WORDS = "a-fairly-long-diceware-style-phrase";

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

async function openTheVault(): Promise<Drawn> {
  course = await copyWithItems(false);
  const app = await start(drawn);
  const pw = app.page.querySelector('input[type="password"]') as HTMLInputElement;
  await type(pw, PASSWORD);
  await pressEnter(pw);
  await vi.waitFor(() => expect(text(app)).toContain(WAITING), { timeout: 60_000, interval: 50 });
  return app;
}

let page: ReturnType<typeof openPage> | null = null;
beforeAll(async () => {
  await initSodium();
  page = openPage();
});
beforeEach(() => {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  course = null;
  install();
  vi.stubGlobal("Event", (page as unknown as { Event: typeof Event }).Event);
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

describe("the lock after five wrong Settings re-checks of the master password", () => {
  it("the fifth wrong current password of a password change locks the vault with the ask lock's line", async () => {
    const app = await openTheVault();
    const settings = app.page.querySelector('button[aria-label="Settings"]');
    expect(settings, "the Settings press").toBeTruthy();
    await click(settings as HTMLElement);
    await settle(20);
    const wrong = vi.spyOn(SessionWrap.prototype, "prove").mockResolvedValue({ kind: "wrong_password" });
    const form = (): HTMLFormElement | null =>
      ([...app.page.querySelectorAll("form h2")].find((h) => h.textContent === "Change master password")?.closest("form") as HTMLFormElement | null) ?? null;
    expect(form(), "the password change's form").not.toBeNull();
    const fresh = form()!.querySelectorAll('input[autocomplete="new-password"]');
    expect(fresh.length, "the new password and its confirmation").toBe(2);
    await type(fresh[0] as HTMLInputElement, NEXT_WORDS);
    await type(fresh[1] as HTMLInputElement, NEXT_WORDS);
    for (let i = 0; i < ASK_LOCK_AFTER; i++) {
      const f = form();
      if (f === null) break;
      await type(f.querySelector('input[type="password"]:not([autocomplete="new-password"])') as HTMLInputElement, WRONG);
      const change = buttonNamed(f, "Change password");
      expect(change.disabled, "the change press takes the typed passwords").toBe(false);
      await click(change);
      await settle(5);
    }
    expect(wrong).toHaveBeenCalledTimes(ASK_LOCK_AFTER);
    await vi.waitFor(() => expect(text(app)).toContain(EXPORT_ASK_LOCKED), { timeout: 30_000, interval: 50 });
    expect(app.page.querySelector('input[type="password"]'), "the unlock asks for the master password").not.toBeNull();
  }, 240_000);
});
