import { createElement } from "react";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { ItemDoc } from "../api/types";
import type { ClientPolicyV2 } from "../api/wire";
import { initSodium } from "../crypto/sodium";
import { formulaCellLabel } from "../export/export";
import { ExportYes } from "../export/exportask";
import { ASK_CANARY, type AskRigData, canariesIn, MASTER, makeVault, openTab } from "../vault/askgate.testkit";
import type { VaultStore } from "../vault/store";
import * as C from "./copy";
import { buttonNamed, click, closePage, draw, type Drawn, drawnWhen, openPage, settle, type } from "./dom.testkit";
import { ExportPanel } from "./ExportPanel";

/**
 * The CSV panel draws its warnings before the export's ask, from the store's own check of the cells (no grace is
 * open, nothing is opened outside the store), and a build that fails still ends its yes.
 */

const FAST = { v: 1, alg: "argon2id13", ops: 2, memBytes: 16_384 } as const;
const policy = { kdfParams: FAST } as unknown as ClientPolicyV2;

let v: AskRigData;
let screen: Drawn | null = null;
let spies: { mockRestore(): void }[] = [];

beforeAll(async () => {
  await initSodium();
});
beforeEach(async () => {
  v = await makeVault();
  const page = openPage();
  vi.stubGlobal("Event", (page as unknown as { Event: typeof Event }).Event);
  spies = [vi.spyOn(URL, "revokeObjectURL").mockImplementation(() => {})];
});
afterEach(async () => {
  await screen?.unmount();
  screen = null;
  vi.unstubAllGlobals();
  for (const s of spies) s.mockRestore();
  await closePage();
});

/**
 * The tab's own store, with its vault listed: the rig's server serves the items but no vault list, and the panel
 * exports the vaults the store lists. Every other member is the store's own, called on the store itself.
 */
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

async function drawCsv(tab: Awaited<ReturnType<typeof openTab>>): Promise<Drawn> {
  const d = await draw(createElement(ExportPanel, { mode: "csv", account: v.account, store: listingItsVault(tab.store), policy, onClose: () => {}, onLock: () => {} } as never));
  await settle();
  return d;
}

describe("the CSV panel's warnings and its build", () => {
  it("names a formula cell before the ask, with no ask drawn and no stored value on the page", async () => {
    const tab = await openTab(v);
    const sheet: ItemDoc = { type: "login", name: "Sheet", login: { username: "robin", password: ASK_CANARY.FORMULA, uris: ["https://sheet.test"] } };
    await tab.store.save(null, sheet, [], undefined, v.vaultId);
    screen = await drawCsv(tab);
    const page = screen.page;
    await drawnWhen(() => (page.textContent ?? "").includes(formulaCellLabel({ item: "Sheet", column: "password" })), "the formula cell named before the ask");
    expect(page.querySelector('[role="dialog"]'), "an ask was drawn before any press").toBeNull();
    expect(tab.gate.ask, "the store's gate was asked").toBeNull();
    expect(canariesIn(page.innerHTML), "a stored value is on the page").toEqual([]);
  });

  it("a build that throws ends its yes: the store opens nothing more for it", async () => {
    const tab = await openTab(v);
    const spent: ExportYes[] = [];
    const spend = ExportYes.prototype.spend;
    spies.push(
      vi.spyOn(ExportYes.prototype, "spend").mockImplementation(function (this: ExportYes) {
        spent.push(this);
        return spend.call(this);
      }),
      vi.spyOn(URL, "createObjectURL").mockImplementation(() => {
        throw new Error("the browser refused the file");
      }),
    );
    screen = await drawCsv(tab);
    const page = screen.page;
    const download = (): HTMLButtonElement | undefined => [...page.querySelectorAll("button")].find((b) => /^Download \d+ logins? as CSV$/.test(b.textContent ?? ""));
    await drawnWhen(() => download() !== undefined, `the CSV form (buttons: ${[...page.querySelectorAll("button")].map((b) => b.textContent).join(" | ")})`);
    const tick = [...page.querySelectorAll('input[type="checkbox"]')].at(-1) as HTMLInputElement;
    if (!tick.checked) await click(tick);
    await click(download()!);
    const ask = page.querySelector('[role="dialog"]') as HTMLElement;
    expect(ask, "the export asks first").not.toBeNull();
    await type(ask.querySelector("input") as HTMLInputElement, MASTER);
    await click(buttonNamed(ask, C.ASK_CONFIRM));
    await drawnWhen(() => [...page.querySelectorAll(".msg.err")].some((e) => (e.textContent ?? "") !== ""), "the line that the export failed");
    expect(spent.length, "the build spent the yes").toBe(1);
    expect(spent[0]!.opensItems(), "the yes still opens items after its build threw").toBe(false);
    expect(canariesIn(tab.store.openItem(v.loginId, spent[0]!)), "the store opened the item for a build that threw").toEqual([]);
  });
});
