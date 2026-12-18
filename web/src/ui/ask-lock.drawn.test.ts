import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { act } from "react";
import type { AttachmentRef, Mutation } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { vector } from "../crypto/trust/vectors";
import { Account } from "../vault/account";
import { ASK_LOCK_AFTER, WebAskGate } from "../vault/askgate";
import { VaultStore, type VaultItem } from "../vault/store";
import { resetRestoreStopHoldsForTest } from "../vault/restorestop";
import { ASK_ANSWER_PW, answerShowAsk, askAnswerCheck, showOrCopyAsk } from "./askanswer.testkit";
import { ASK_CONFIRM, ASK_TITLE_SETTING_OFF, EXPORT_ASK_LOCKED } from "./copy";
import { buttonNamed, click, closePage, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { copyWithItems, type Course, INSTANCE_READ, ORIGIN, PASSWORD, POLICY_READ, PUSH, rules, start, WAITING } from "./restorestop-course.testkit";

/**
 * The lock after five wrong answers to the ask before a show or a copy, drawn on App whole: the vault locks with the
 * same line as after the export's ask. The account's check answers "wrong" for these answers only (the lock road is
 * what is drawn here, not the check).
 */
const cards = vector("instancecard.json");
const BASE: string[] = cards.chains.find((c: { name: string }) => c.name === "base").cards.map((c: { frameB64: string }) => c.frameB64);
const WRONG = "pw-x9";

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

/** Opens the item [name] from the list. */
async function openItem(app: Drawn, name: string): Promise<void> {
  const row = [...app.page.querySelectorAll("button, [role='button'], li, a")].reverse().find((e) => (e.textContent ?? "").includes(name));
  expect(row, `the list's row of ${name}`).toBeTruthy();
  await click(row as HTMLElement);
  await settle(20);
}

/** The press that asks: the password's Show, or its Copy. */
function pressFor(app: Drawn, kind: "show" | "copy"): HTMLElement {
  const buttons = [...app.page.querySelectorAll("button")];
  // The password's row: its Show, then its Copy.
  const show = buttons.findIndex((x) => x.classList.contains("reveal") && x.textContent === "Show");
  const b = kind === "show" ? buttons[show] : buttons.slice(show + 1).find((x) => x.textContent === "Copy");
  expect(b, `the ${kind} press`).toBeTruthy();
  return b!;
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

describe("the lock after five wrong answers to the ask before a show or a copy", () => {
  for (const kind of ["show", "copy"] as const) {
    it(`${kind}: the fifth wrong answer locks the vault with the export lock's line`, async () => {
      const app = await openTheVault();
      await openItem(app, WAITING);
      await click(pressFor(app, kind));
      const wrong = vi.spyOn(Account.prototype, "checkPassword").mockResolvedValue("wrong_password");
      for (let i = 0; i < ASK_LOCK_AFTER; i++) {
        const ask = showOrCopyAsk(app.page);
        if (!ask) break;
        await type(ask.querySelector("input") as HTMLInputElement, WRONG);
        await click(buttonNamed(ask, ASK_CONFIRM));
        await settle(5);
      }
      expect(wrong).toHaveBeenCalledTimes(ASK_LOCK_AFTER);
      await vi.waitFor(() => expect(text(app)).toContain(EXPORT_ASK_LOCKED), { timeout: 30_000, interval: 50 });
      expect(app.page.querySelector('input[type="password"]'), "the unlock asks for the master password").not.toBeNull();
    }, 240_000);
  }

  it("download: the fifth wrong answer locks the vault with the export lock's line", async () => {
    withAFile();
    const app = await openTheVault();
    await openItem(app, WAITING);
    const download = [...app.page.querySelectorAll("button")].find((b) => b.textContent === "Download");
    expect(download, "the file's Download press").toBeTruthy();
    await click(download!);
    await answerWrongFiveTimes(app, () => showOrCopyAsk(app.page));
    await vi.waitFor(() => expect(text(app)).toContain(EXPORT_ASK_LOCKED), { timeout: 30_000, interval: 50 });
    expect(app.page.querySelector('input[type="password"]'), "the unlock asks for the master password").not.toBeNull();
  }, 240_000);

  it("the setting turned off: the fifth wrong answer locks the vault with the export lock's line", async () => {
    const app = await openTheVault();
    const settings = app.page.querySelector('button[aria-label="Settings"]');
    expect(settings, "the Settings press").toBeTruthy();
    await click(settings as HTMLElement);
    await settle(20);
    const toggle = app.page.querySelector('input[role="switch"]') as HTMLInputElement | null;
    expect(toggle, "the ask's switch in Settings").not.toBeNull();
    await click(toggle!);
    await answerWrongFiveTimes(app, () => askTitled(app.page, ASK_TITLE_SETTING_OFF));
    await vi.waitFor(() => expect(text(app)).toContain(EXPORT_ASK_LOCKED), { timeout: 30_000, interval: 50 });
    expect(app.page.querySelector('input[type="password"]'), "the unlock asks for the master password").not.toBeNull();
  }, 240_000);
});

describe("the press of Lock ends the ask's grace and any waiting ask at once", () => {
  it("a Show or a Copy pressed right after Lock, inside the grace, hands out nothing", async () => {
    const copied = watchClipboard();
    const handed = watchHandOuts();
    const app = await openTheVault();
    await openItem(app, WAITING);
    await click(pressFor(app, "copy"));
    await answerShowAsk(app.page);
    expect(copied.length, "the copy answered with the yes").toBe(1);
    const show = pressFor(app, "show");
    const copy = pressFor(app, "copy");
    // One act: the presses land before the screen draws the lock, as a quick second press would.
    await act(async () => {
      lockPress(app).click();
      show.click();
      copy.click();
      await new Promise((r) => setTimeout(r, 20));
    });
    await settle(20);
    expect(copied.length, "a copy after the press of Lock").toBe(1);
    expect(handed.slice(1), "what the gate handed out after the press of Lock").toEqual([null, null]);
  }, 240_000);

  it("an answer whose check ends after the press of Lock opens no grace and hands out nothing", async () => {
    const copied = watchClipboard();
    const handed = watchHandOuts();
    const app = await openTheVault();
    await openItem(app, WAITING);
    await click(pressFor(app, "copy"));
    const ask = showOrCopyAsk(app.page);
    expect(ask, "the ask before the copy").not.toBeNull();
    let release: () => void = () => {};
    const held = new Promise<void>((r) => (release = r));
    const check = vi.spyOn(Account.prototype, "checkPassword").mockImplementation(async (given: string) => {
      await held; // the timing only: the check ends after the press of Lock
      return askAnswerCheck(given);
    });
    await type(ask!.querySelector("input") as HTMLInputElement, ASK_ANSWER_PW);
    await act(async () => {
      buttonNamed(ask!, ASK_CONFIRM).click();
      await new Promise((r) => setTimeout(r, 5));
    });
    expect(check, "the answer is being checked").toHaveBeenCalledTimes(1);
    await act(async () => {
      lockPress(app).click();
      release();
      await new Promise((r) => setTimeout(r, 20));
    });
    await settle(20);
    expect(check.mock.settledResults.map((r) => r.value), "the check proved the answer").toEqual(["proven"]);
    expect(copied, "a copy after the press of Lock").toEqual([]);
    expect(handed, "what the gate handed out").toEqual([null]);
  }, 240_000);
});

/** A file listed on the item [WAITING] (its row only: nothing is fetched before the ask's yes). */
const FILE: AttachmentRef = { id: "lock-file-1", name: "plan.txt", size: 10, fileKey: "" };

function withAFile(): void {
  const add = (it: VaultItem | undefined): VaultItem | undefined =>
    it !== undefined && it.doc.name === WAITING ? ({ ...it, doc: { ...it.doc, attachments: [FILE] } } as VaultItem) : it;
  const list = VaultStore.prototype.list;
  const get = VaultStore.prototype.get;
  vi.spyOn(VaultStore.prototype, "list").mockImplementation(function (this: VaultStore, ...a: Parameters<VaultStore["list"]>) {
    return list.apply(this, a).map((it) => add(it)!);
  });
  vi.spyOn(VaultStore.prototype, "get").mockImplementation(function (this: VaultStore, ...a: Parameters<VaultStore["get"]>) {
    return add(get.apply(this, a));
  });
}

/** The ask drawn on [page] whose title is [title], or null. */
function askTitled(page: ParentNode, title: string): Element | null {
  return [...page.querySelectorAll('[role="dialog"]')].find((d) => d.querySelector("h2")?.textContent === title) ?? null;
}

/** Answers the drawn ask wrong until the lock, with the account's check answering "wrong" for these answers only. */
async function answerWrongFiveTimes(app: Drawn, askNow: () => Element | null): Promise<void> {
  const wrong = vi.spyOn(Account.prototype, "checkPassword").mockResolvedValue("wrong_password");
  for (let i = 0; i < ASK_LOCK_AFTER; i++) {
    const ask = askNow();
    if (!ask) break;
    await type(ask.querySelector("input") as HTMLInputElement, WRONG);
    await click(buttonNamed(ask, ASK_CONFIRM));
    await settle(5);
  }
  expect(wrong).toHaveBeenCalledTimes(ASK_LOCK_AFTER);
  expect(text(app).length).toBeGreaterThan(0);
}

/** The vault's Lock press. */
function lockPress(app: Drawn): HTMLElement {
  const b = [...app.page.querySelectorAll("button")].find((x) => x.textContent === "Lock");
  expect(b, "the Lock press").toBeTruthy();
  return b!;
}

/** What the clipboard is given. */
function watchClipboard(): string[] {
  const copied: string[] = [];
  Object.defineProperty(globalThis.navigator, "clipboard", { configurable: true, value: { writeText: async (t: string) => void copied.push(t) } });
  return copied;
}

/** What each of the gate's requests for a value resolved with, in order (null: nothing handed out). */
function watchHandOuts(): (string | null)[] {
  const handed: (string | null)[] = [];
  const real = WebAskGate.prototype.requestSecret;
  vi.spyOn(WebAskGate.prototype, "requestSecret").mockImplementation(function (this: WebAskGate, ...a: Parameters<WebAskGate["requestSecret"]>) {
    return real.apply(this, a).then((v) => {
      handed.push(v);
      return v;
    });
  });
  return handed;
}
