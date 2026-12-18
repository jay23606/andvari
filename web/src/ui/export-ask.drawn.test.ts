// The ask before an export, drawn on the export panel: both files (encrypted backup and CSV) are built only after the
// master password is confirmed on this device, a cancel or a wrong answer builds nothing, every export asks again, the
// check sends nothing, and five wrong answers in one unlocked session lock the vault.
import { readdirSync, readFileSync, statSync } from "node:fs";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { createElement } from "react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { ClientPolicyV2 } from "../api/wire";
import { initSodium } from "../crypto/sodium";
import * as Exported from "../export/export";
import { csvWarnings } from "../export/export";
import { EXPORT_ASK_LOCK_REASON, exportAskWrongAnswers } from "../export/exportask";
import type { Account } from "../vault/account";
import type { VaultItem, VaultStore } from "../vault/store";
import * as C from "./copy";
import { buttonNamed, click, closePage, draw, type Drawn, drawnWhen, openPage, settle, type } from "./dom.testkit";
import { ExportPanel } from "./ExportPanel";

vi.mock(import("../export/export"), async (original) => {
  const m = await original();
  return { ...m, buildBackup: vi.fn(m.buildBackup), writeCsv: vi.fn(m.writeCsv) };
});

const MASTER = "pw-a1";
const WRONG = "pw-x9";
const PHRASE = "violet harbor quantum tundra 58 lantern";
const FAST = { v: 1, alg: "argon2id13", ops: 2, memBytes: 16_384 } as const;
const policy = { kdfParams: FAST } as unknown as ClientPolicyV2;

const vault = { vaultId: "v1", type: "personal", name: "Personal", role: "owner" };
const item: VaultItem = { itemId: "i1", vaultId: "v1", rev: 1, updatedAt: 0, formatVersion: 1, doc: { type: "login", name: "bank", login: { username: "a", password: "pw-c3" } } };

/** What the store and the account were asked, in order. */
let calls: string[] = [];

function fakeStore(): VaultStore {
  return {
    readOnlyCopyReason: () => null,
    sync: async () => {
      calls.push("sync");
    },
    vaults: () => [vault],
    list: () => [item],
    get: (id: string) => (id === "i1" ? item : undefined),
    openItem: (id: string) => (id === "i1" ? item : undefined),
    undecryptable: () => [],
    isClosed: () => false,
    lastSyncAt: null,
    memberRoster: () => null,
    downloadAttachment: async () => {
      calls.push("downloadAttachment");
      throw new Error("no file");
    },
    csvFormulaCheck: () => csvWarnings([item.doc]),
  } as unknown as VaultStore;
}

/** An account whose check proves [MASTER] only; [cannotCheck]: a session that keeps nothing to check against. */
function fakeAccount(cannotCheck = false): Account {
  return {
    userId: "u1",
    accountId: async () => "fp",
    checkPassword: async (given: string) => {
      calls.push("checkPassword");
      if (cannotCheck) return "unchecked";
      return given === MASTER ? "proven" : "wrong_password";
    },
  } as unknown as Account;
}

const built = () => vi.mocked(Exported.buildBackup).mock.calls.length + vi.mocked(Exported.writeCsv).mock.calls.length;
const downloads = () => vi.mocked(URL.createObjectURL).mock.calls.length;
const dialog = (page: HTMLElement): HTMLElement | null => page.querySelector('[role="dialog"]');
/** The ask on show; the test fails here, on its assertion, where none is drawn. */
function theAsk(page: HTMLElement): HTMLElement {
  const d = dialog(page);
  expect(d, "the ask is drawn").not.toBeNull();
  return d!;
}
const askField = (page: HTMLElement): HTMLInputElement => theAsk(page).querySelector("input") as HTMLInputElement;

let screen: Drawn | null = null;
let locks = 0;
/** The reason each lock was asked with. */
let lockReasons: unknown[] = [];
let urlSpies: { mockRestore(): void }[] = [];
const fetchSpy = vi.fn(async () => {
  throw new Error("no request may leave during the ask");
});

beforeEach(async () => {
  await initSodium();
  const page = openPage();
  // The panel tells the auto-lock it is busy with an event it makes itself: the page's own kind of event, as in a browser.
  vi.stubGlobal("Event", (page as unknown as { Event: typeof Event }).Event);
  calls = [];
  locks = 0;
  lockReasons = [];
  vi.mocked(Exported.buildBackup).mockClear();
  vi.mocked(Exported.writeCsv).mockClear();
  urlSpies = [vi.spyOn(URL, "createObjectURL").mockReturnValue("blob:export"), vi.spyOn(URL, "revokeObjectURL").mockImplementation(() => {})];
  fetchSpy.mockClear();
  vi.stubGlobal("fetch", fetchSpy);
});
afterEach(async () => {
  await screen?.unmount();
  screen = null;
  vi.unstubAllGlobals();
  // Only the page's own names are put back: the build functions keep their recording wrappers for the next test.
  for (const s of urlSpies) s.mockRestore();
  await closePage();
});

async function drawPanel(mode: "backup" | "csv", store: VaultStore = fakeStore(), account: Account = fakeAccount()): Promise<Drawn> {
  const d = await draw(createElement(ExportPanel, { mode, account, store, policy, onClose: () => {}, onLock: (reason: unknown) => {
    locks++;
    lockReasons.push(reason);
  } } as never));
  await settle();
  return d;
}

/** Fills the backup passphrase pair and presses Create. */
async function pressBackup(page: HTMLElement): Promise<void> {
  const [pw, again] = [...page.querySelectorAll('input[type="password"]')] as HTMLInputElement[];
  await type(pw!, PHRASE);
  await type(again!, PHRASE);
  await click(buttonNamed(page, "Create encrypted backup"));
}

/** Ticks the plaintext acknowledgement and presses Download. */
async function pressCsv(page: HTMLElement): Promise<void> {
  const tick = [...page.querySelectorAll('input[type="checkbox"]')].at(-1) as HTMLInputElement;
  if (!tick.checked) await click(tick);
  await click(buttonNamed(page, "Download 1 login as CSV"));
}

/** Waits until the file is handed to the browser, or the panel says it failed; then the file must be there. */
async function fileBuilt(page: HTMLElement): Promise<void> {
  const failed = (): string => [...page.querySelectorAll(".msg.err")].map((e) => e.textContent).join(" ");
  await drawnWhen(() => downloads() === 1 || failed() !== "", "the file, or a line that it failed");
  expect(downloads(), `the file was handed out (page said: ${failed()}; dialog: ${dialog(page)?.textContent ?? "none"})`).toBe(1);
}

async function answer(page: HTMLElement, given: string): Promise<void> {
  await type(askField(page), given);
  await click(buttonNamed(theAsk(page), C.ASK_CONFIRM));
}

describe("the web vault asks for the master password before every export", () => {
  for (const mode of ["backup", "csv"] as const) {
    const press = mode === "backup" ? pressBackup : pressCsv;

    it(`${mode}: the press asks first and builds nothing until the answer`, async () => {
      screen = await drawPanel(mode);
      await press(screen.page);
      expect(dialog(screen.page), "the ask is drawn").not.toBeNull();
      expect(built()).toBe(0);
      expect(downloads()).toBe(0);
    });

    it(`${mode}: a wrong password builds nothing and says the wrong-password line`, async () => {
      screen = await drawPanel(mode);
      await press(screen.page);
      await answer(screen.page, WRONG);
      expect(dialog(screen.page)).not.toBeNull();
      expect(theAsk(screen.page).textContent).toContain(C.ASK_WRONG_PASSWORD);
      expect(askField(screen.page).value).toBe("");
      expect(built()).toBe(0);
      expect(downloads()).toBe(0);
    });

    it(`${mode}: a cancel builds nothing`, async () => {
      screen = await drawPanel(mode);
      await press(screen.page);
      await click(buttonNamed(theAsk(screen.page), C.ASK_CANCEL));
      expect(dialog(screen.page)).toBeNull();
      expect(built()).toBe(0);
      expect(downloads()).toBe(0);
    });

    it(`${mode}: the right password builds the file once, and a second export right after asks again`, async () => {
      screen = await drawPanel(mode);
      await press(screen.page);
      await answer(screen.page, MASTER);
      await fileBuilt(screen.page);
      expect(dialog(screen.page)).toBeNull();
      // The typed password is in no field of the page after the answer.
      for (const input of screen.page.querySelectorAll("input")) expect((input as HTMLInputElement).value).not.toBe(MASTER);
      await screen.unmount();
      screen = await drawPanel(mode);
      await press(screen.page);
      expect(dialog(screen.page), "no grace: the next export asks").not.toBeNull();
      expect(downloads()).toBe(1);
    });

    it(`${mode}: a session that cannot check the password says so, builds nothing, and five such answers neither count nor lock`, async () => {
      expect(C.EXPORT_ASK_UNCHECKED, "the line for a check that cannot run").toBeTypeOf("string");
      const store = fakeStore();
      screen = await drawPanel(mode, store, fakeAccount(true));
      await press(screen.page);
      for (let i = 0; i < 5; i++) await answer(screen.page, MASTER);
      const ask = theAsk(screen.page);
      expect(ask.querySelector(".ask-err")?.textContent).toBe(C.EXPORT_ASK_UNCHECKED);
      expect(ask.textContent).not.toContain(C.ASK_WRONG_PASSWORD);
      expect(askField(screen.page).value).toBe("");
      expect(calls.filter((c) => c === "checkPassword").length).toBe(5);
      expect(exportAskWrongAnswers(store)).toBe(0);
      expect(locks).toBe(0);
      expect(built()).toBe(0);
      expect(downloads()).toBe(0);
    });

    it(`${mode}: the check sends no request and asks the store for nothing`, async () => {
      screen = await drawPanel(mode);
      await press(screen.page);
      calls = [];
      await answer(screen.page, WRONG);
      await answer(screen.page, MASTER);
      await fileBuilt(screen.page);
      expect(calls.filter((c) => c !== "checkPassword")).toEqual([]);
      expect(calls).toEqual(["checkPassword", "checkPassword"]);
      expect(fetchSpy).not.toHaveBeenCalled();
    });
  }

  it("five wrong answers in one unlocked session lock the vault, counted across the panel's openings", async () => {
    const store = fakeStore();
    screen = await drawPanel("csv", store);
    await pressCsv(screen.page);
    for (let i = 0; i < 4; i++) await answer(screen.page, WRONG);
    expect(locks).toBe(0);
    await click(buttonNamed(theAsk(screen.page), C.ASK_CANCEL));
    await screen.unmount();
    screen = await drawPanel("backup", store);
    await pressBackup(screen.page);
    await answer(screen.page, WRONG);
    expect(locks).toBe(1);
    expect(EXPORT_ASK_LOCK_REASON).toBeTypeOf("string");
    expect(lockReasons, "the lock carries its reason, for the lock screen's line").toEqual([EXPORT_ASK_LOCK_REASON]);
    expect(built()).toBe(0);
    // Once locked for wrong answers, a later answer is not even checked.
    calls = [];
    await answer(screen.page, MASTER);
    expect(calls).toEqual([]);
    expect(built()).toBe(0);
    expect(downloads()).toBe(0);
  });

  it("another unlocked session starts its own count", async () => {
    screen = await drawPanel("csv", fakeStore());
    await pressCsv(screen.page);
    for (let i = 0; i < 4; i++) await answer(screen.page, WRONG);
    await screen.unmount();
    screen = await drawPanel("csv", fakeStore());
    await pressCsv(screen.page);
    await answer(screen.page, WRONG);
    expect(locks).toBe(0);
  });

  it("the dialog's title is the export title, with no 30-second line under it", async () => {
    expect(C.ASK_TITLE_EXPORT).toBe("Confirm it's you to export this");
    screen = await drawPanel("csv");
    await pressCsv(screen.page);
    const d = theAsk(screen.page);
    expect(d.getAttribute("aria-modal")).toBe("true");
    expect(d.querySelector("h2")!.textContent).toBe(C.ASK_TITLE_EXPORT);
    expect(d.textContent).not.toContain(C.ASK_LINE);
    expect(d.textContent).not.toMatch(/30 seconds/);
    expect(d.querySelector("label")!.textContent).toBe(C.ASK_PASSWORD_FIELD);
    const names = [...d.querySelectorAll("button")].map((b) => b.textContent);
    expect(names).toContain(C.ASK_CONFIRM);
    expect(names).toContain(C.ASK_CANCEL);
  });
});

describe("every road to an export file passes the ask", () => {
  const here = (p: string) => fileURLToPath(new URL(p, import.meta.url));
  const panel = readFileSync(here("./ExportPanel.tsx"), "utf8");
  const body = (start: string): string => {
    const at = panel.indexOf(start);
    expect(at, start).toBeGreaterThan(-1);
    const end = panel.indexOf("\n  };\n", at);
    return panel.slice(at, end);
  };

  it("the file is built and handed out only inside the two build roads, and each starts by spending the ask's yes", () => {
    const backup = body("const runBackup = async (yes: ExportYes) => {");
    const csv = body("const runCsv = (yes: ExportYes) => {");
    expect(backup.split("\n").slice(0, 3).join("\n")).toContain("if (!yes.spend()) return;");
    expect(csv.split("\n").slice(0, 3).join("\n")).toContain("if (!yes.spend()");
    const outside = panel.replace(backup, "").replace(csv, "");
    for (const build of ["buildBackup(", "writeCsv(", "downloadBlob(["]) expect(outside, build).not.toContain(build);
    expect(backup).toContain("buildBackup(");
    expect(csv).toContain("writeCsv(");
  });

  it("a yes is made only by the ask's check, and the panel is mounted once, with the lock", () => {
    const root = here("../");
    const files: string[] = [];
    const walk = (dir: string, depth: number): void => {
      if (depth > 8) return;
      for (const name of readdirSync(dir)) {
        const p = join(dir, name);
        if (statSync(p).isDirectory()) walk(p, depth + 1);
        else if (/\.tsx?$/.test(name) && !/\.test\.tsx?$|testkit/.test(name)) files.push(p);
      }
    };
    walk(root, 0);
    const minting = files.filter((f) => /new ExportYes\(/.test(readFileSync(f, "utf8")));
    expect(minting.map((f) => f.slice(root.length))).toEqual(["export/exportask.ts"]);
    const mounts = files.flatMap((f) => (readFileSync(f, "utf8").match(/<ExportPanel\b[\s\S]*?\/>/g) ?? []).map((m) => ({ f: f.slice(root.length), m })));
    expect(mounts.map((x) => x.f)).toEqual(["ui/Vault.tsx"]);
    expect(mounts[0]!.m).toContain("onLock={onLock}");
  });

  it("the panel's ask runs the account's own check: no other check of a password stands outside the test kits", () => {
    const root = here("../");
    const read = (p: string) => readFileSync(join(root, p), "utf8");
    expect(read("ui/ExportPanel.tsx")).toContain("await answerExportAsk(account, store, given, ");
    expect(read("export/exportask.ts")).toContain("const checked = await askCheckOf(account)(password);");
    expect(read("vault/account.ts")).toContain("const p = await this.sessionWrapValue.prove(password, this.userId, this.uvk);");
    const files: string[] = [];
    const walk = (dir: string, depth: number): void => {
      if (depth > 8) return;
      for (const name of readdirSync(dir)) {
        const p = join(dir, name);
        if (statSync(p).isDirectory()) walk(p, depth + 1);
        else if (/\.tsx?$/.test(name) && !/\.test\.tsx?$|testkit/.test(name)) files.push(p);
      }
    };
    walk(root, 0);
    const naming = files.filter((f) => /checkPassword/.test(readFileSync(f, "utf8"))).map((f) => f.slice(root.length)).sort();
    expect(naming).toEqual(["export/exportask.ts", "vault/account.ts"]);
  });

  it("the lock road carries the export ask's reason to the lock screen, and every other lock keeps the plain line", () => {
    const root = here("../");
    const app = readFileSync(join(root, "ui/App.tsx"), "utf8");
    expect(app).toContain('lock(reason === EXPORT_ASK_LOCK_REASON ? EXPORT_ASK_LOCKED : "Locked.")');
    expect(readFileSync(join(root, "ui/ExportPanel.tsx"), "utf8")).toContain("() => onLock(EXPORT_ASK_LOCK_REASON)");
  });
});
