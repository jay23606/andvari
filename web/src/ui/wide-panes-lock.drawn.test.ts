import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { Mutation } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { vector } from "../crypto/trust/vectors";
import { resetRestoreStopHoldsForTest } from "../vault/restorestop";
import { answerShowAsk } from "./askanswer.testkit";
import { buttonNamed, buttonsNamed, click, closePage, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { ALL, copyAsLeft, copyWithItems, type Course, INSTANCE_READ, ORIGIN, PASSWORD, POLICY_READ, PUSH, rules, start, WAITING } from "./restorestop-course.testkit";
import { SIGN_OUT_ARMED_LABEL, SIGN_OUT_LABEL } from "./SignOutLink";

/**
 * The web vault's two panes (1024 px and wider), drawn on App whole: after the lock, and after the sign-out that follows
 * it, neither pane is drawn and nothing of any item is on the page, though an item stood open in the item pane with its
 * password shown.
 */
const cards = vector("instancecard.json");
const BASE: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
/** The open item's password (the course's logins hold "pw-" and their name). */
const SECRET = `pw-${WAITING}`;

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
/** The page's whole markup, with every field's value (a typed or shown value lives in its property). */
const html = (d: Drawn): string => d.page.outerHTML + [...d.page.querySelectorAll("input, textarea")].map((f) => (f as HTMLInputElement).value).join("\n");

async function openTheVault(): Promise<Drawn> {
  course = await copyWithItems(false);
  const app = await start(drawn);
  const pw = app.page.querySelector('input[type="password"]') as HTMLInputElement;
  await type(pw, PASSWORD);
  await pressEnter(pw);
  await vi.waitFor(() => expect(text(app)).toContain(WAITING), { timeout: 60_000, interval: 50 });
  return app;
}

/** Nothing of any item is on the page, and neither pane is drawn. */
function nothingOfAnItem(app: Drawn, when: string): void {
  expect(app.page.querySelector(".panes"), `${when}: no panes`).toBeNull();
  expect(app.page.querySelector(".pane-list"), `${when}: no list pane`).toBeNull();
  expect(app.page.querySelector(".pane-item"), `${when}: no item pane`).toBeNull();
  const page = html(app);
  for (const name of ALL) expect(page, `${when}: the name ${name}`).not.toContain(name);
  expect(page, `${when}: the password`).not.toContain(SECRET);
}

let page: ReturnType<typeof openPage> | null = null;
beforeAll(async () => {
  await initSodium();
  page = openPage();
  page.happyDOM.setViewport({ width: 1440, height: 900 });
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

describe("the two panes after a lock and a sign-out", () => {
  it("after the lock neither pane shows anything of an item, and after the sign-out neither does", async () => {
    const app = await openTheVault();
    expect(app.page.querySelector(".panes"), "two panes at 1440 px").not.toBeNull();
    const row = [...app.page.querySelectorAll(".pane-list .item")].find((r) => r.querySelector(".name")?.textContent === WAITING);
    expect(row, `the list pane's row of ${WAITING}`).toBeDefined();
    await click(row as HTMLElement);
    await settle(20);
    expect(app.page.querySelector(".pane-item h2")?.textContent).toBe(WAITING);
    const show = [...app.page.querySelectorAll(".pane-item button")].find((b) => b.classList.contains("reveal") && b.textContent === "Show");
    expect(show, "the password's Show").toBeDefined();
    await click(show as HTMLElement);
    await answerShowAsk(app.page);
    expect(html(app), "the password stands shown in the item pane").toContain(SECRET);

    await click(buttonNamed(app.page, "Lock"));
    await vi.waitFor(() => expect(app.page.querySelector('input[type="password"]')).not.toBeNull(), { timeout: 30_000, interval: 50 });
    nothingOfAnItem(app, "locked");

    await click(buttonsNamed(app.page, SIGN_OUT_LABEL)[0]!);
    const armed = buttonsNamed(app.page, SIGN_OUT_ARMED_LABEL)[0];
    if (armed) await click(armed);
    await vi.waitFor(async () => expect(await copyAsLeft(course!.userId)).toBeNull(), { timeout: 15_000, interval: 50 });
    await settle(20);
    nothingOfAnItem(app, "signed out");
  }, 240_000);
});
