import { createElement } from "react";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { ClientPolicyV2 } from "../api/wire";
import { initSodium } from "../crypto/sodium";
import { ExportYes } from "../export/exportask";
import { askPlaceOf } from "../vault/askgate";
import { type AskRigData, MASTER, makeVault, openTab } from "../vault/askgate.testkit";
import type { VaultStore } from "../vault/store";
import * as C from "./copy";
import { buttonNamed, click, closePage, draw, type Drawn, drawnWhen, openPage, settle, type } from "./dom.testkit";
import { ExportPanel } from "./ExportPanel";

/**
 * A backup or a CSV whose build is running when the account's ask locks (the fifth wrong answer, heard from another
 * tab here) writes no file: the store then opens none of the items the build planned, and a file without them is
 * never written or said to be saved.
 */

const FAST = { v: 1, alg: "argon2id13", ops: 2, memBytes: 16_384 } as const;
const policy = { kdfParams: FAST } as unknown as ClientPolicyV2;
/** The backup's own passphrase, long enough for the panel's floor. */
const PHRASE = "Tq7-vR2-mZ9-wL4-kP8-hN3";

let v: AskRigData;
let screen: Drawn | null = null;
let written = 0;

beforeAll(async () => {
  await initSodium();
});
beforeEach(async () => {
  v = await makeVault();
  const page = openPage();
  vi.stubGlobal("Event", (page as unknown as { Event: typeof Event }).Event);
  written = 0;
  vi.spyOn(URL, "createObjectURL").mockImplementation(() => {
    written++;
    return "blob:written";
  });
  vi.spyOn(URL, "revokeObjectURL").mockImplementation(() => {});
});
afterEach(async () => {
  await screen?.unmount();
  screen = null;
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
  await closePage();
});

/** The tab's own store with its vault listed (the rig's server serves no vault list); every other member is its own. */
function listingItsVault(store: VaultStore): VaultStore {
  const personal = { vaultId: v.vaultId, type: "personal", name: "Personal", role: "owner" };
  return new Proxy(store, {
    get(target, key) {
      if (key === "vaults") return () => [personal];
      const value: unknown = Reflect.get(target, key, target);
      return typeof value === "function" ? (value as (...a: unknown[]) => unknown).bind(target) : value;
    },
  });
}

/** [lockAtBuild]: the account's ask locks right as the build starts, after the export's yes was spent. */
async function drawPanel(mode: "csv" | "backup", lockAtBuild: boolean): Promise<Drawn> {
  const tab = await openTab(v);
  if (lockAtBuild) {
    const spend = ExportYes.prototype.spend;
    vi.spyOn(ExportYes.prototype, "spend").mockImplementation(function (this: ExportYes) {
      const spent = spend.call(this);
      askPlaceOf(tab.browser.storage).tell(v.account.userId);
      return spent;
    });
  }
  const d = await draw(createElement(ExportPanel, { mode, account: v.account, store: listingItsVault(tab.store), policy, onClose: () => {}, onLock: () => {} } as never));
  await settle();
  return d;
}

async function answerTheExportAsk(page: HTMLElement): Promise<void> {
  const ask = page.querySelector('[role="dialog"]') as HTMLElement;
  expect(ask, "the export asks first").not.toBeNull();
  await type(ask.querySelector("input") as HTMLInputElement, MASTER);
  await click(buttonNamed(ask, C.ASK_CONFIRM));
}

async function pressCsv(page: HTMLElement): Promise<void> {
  const download = (): HTMLButtonElement | undefined => [...page.querySelectorAll("button")].find((b) => /^Download \d+ logins? as CSV$/.test(b.textContent ?? ""));
  await drawnWhen(() => download() !== undefined, "the CSV form");
  const tick = [...page.querySelectorAll('input[type="checkbox"]')].at(-1) as HTMLInputElement;
  if (!tick.checked) await click(tick);
  await click(download()!);
  await answerTheExportAsk(page);
}

async function pressBackup(page: HTMLElement): Promise<void> {
  const fields = [...page.querySelectorAll('input[type="password"]')] as HTMLInputElement[];
  expect(fields.length, "the passphrase and its confirmation").toBe(2);
  await type(fields[0]!, PHRASE);
  await type(fields[1]!, PHRASE);
  const create = [...page.querySelectorAll("button")].find((b) => b.textContent === "Create encrypted backup") as HTMLButtonElement;
  await drawnWhen(() => !create.disabled, "the backup's press");
  await click(create);
  await answerTheExportAsk(page);
}

const ended = (page: HTMLElement): boolean => written > 0 || [...page.querySelectorAll(".msg.err")].some((e) => (e.textContent ?? "") !== "");

describe("an export build across the ask's lock", () => {
  it("CSV with no lock: one file", async () => {
    screen = await drawPanel("csv", false);
    await pressCsv(screen.page);
    await drawnWhen(() => ended(screen!.page), "the build's end");
    expect(written, "files written").toBe(1);
  });

  it("CSV: a lock as the build starts writes no file", async () => {
    screen = await drawPanel("csv", true);
    await pressCsv(screen.page);
    await drawnWhen(() => ended(screen!.page), "the build's end");
    await settle(20);
    expect(written, "files written").toBe(0);
  });

  it("backup with no lock: one file", async () => {
    screen = await drawPanel("backup", false);
    await pressBackup(screen.page);
    await vi.waitFor(() => expect(ended(screen!.page), "the build's end").toBe(true), { timeout: 120_000, interval: 50 });
    expect(written, "files written").toBe(1);
  }, 240_000);

  it("backup: a lock as the build starts writes no file", async () => {
    screen = await drawPanel("backup", true);
    await pressBackup(screen.page);
    await vi.waitFor(() => expect(ended(screen!.page), "the build's end").toBe(true), { timeout: 120_000, interval: 50 });
    await settle(20);
    expect(written, "files written").toBe(0);
  }, 240_000);
});
