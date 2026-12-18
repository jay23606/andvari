import { afterEach, beforeAll, beforeEach, describe, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import { AskClocks, type AskRigData, type AskTab, canariesIn, LOCK_AFTER, MASTER, makeVault, openTab, wrong } from "../vault/askgate.testkit";
import { answerExportAsk, type ExportYes } from "./exportask";

/**
 * The export's own yes lets the store open items and files for its one build and for nothing else: not before the
 * build spends it, not after the build ends it, not once the tab locks or the account's ask locks, and never as a yes
 * of the show-and-copy ask (no grace, no count).
 */

let clocks: AskClocks;
let v: AskRigData;

beforeAll(async () => {
  await initSodium();
});
beforeEach(async () => {
  clocks = new AskClocks();
  clocks.install();
  v = await makeVault();
});
afterEach(() => {
  clocks.restore();
});

async function exportYes(tab: AskTab): Promise<ExportYes> {
  const out = await answerExportAsk(v.account, tab.store, MASTER, () => {});
  expect(out.kind, "the export ask said yes").toBe("yes");
  if (out.kind !== "yes") throw new Error("no yes");
  return out.yes;
}

/** What [yes] lets the store hand out now: the login opened whole, and its file. */
async function handedOut(tab: AskTab, yes: ExportYes): Promise<{ item: string[]; file: "fetched" | "refused" }> {
  const item = canariesIn(tab.store.openItem(v.loginId, yes));
  const closed = tab.store.get(v.loginId) ?? tab.store.list().find((it) => it.itemId === v.loginId);
  const ref = { ...v.fileRef };
  let file: "fetched" | "refused" = "refused";
  if (closed !== undefined) {
    try {
      const bytes = await tab.store.downloadAttachment(closed, ref, yes);
      file = bytes.length > 0 ? "fetched" : "refused";
    } catch {
      file = "refused";
    }
  }
  return { item, file };
}

describe("the export's yes, on its terms", () => {
  it("a yes not yet spent opens neither an item nor a file", async () => {
    const tab = await openTab(v);
    const yes = await exportYes(tab);
    expect(await handedOut(tab, yes)).toEqual({ item: [], file: "refused" });
  });

  it("a yes whose build ended opens neither an item nor a file", async () => {
    const tab = await openTab(v);
    const yes = await exportYes(tab);
    expect(yes.spend()).toBe(true);
    yes.end();
    expect(await handedOut(tab, yes)).toEqual({ item: [], file: "refused" });
    expect(yes.spend(), "a spent yes is never spent again").toBe(false);
    expect(await handedOut(tab, yes)).toEqual({ item: [], file: "refused" });
  });

  it("a running build opens no grace and counts nothing: without the yes nothing opens and no ask is drawn", async () => {
    const tab = await openTab(v);
    const yes = await exportYes(tab);
    expect(yes.spend()).toBe(true);
    expect(canariesIn(tab.store.openItem(v.loginId)), "an item opened without the yes").toEqual([]);
    expect(tab.gate.ask, "the build drew an ask").toBeNull();
    yes.end();
  });

  it("a lock of the tab during the build stops it", async () => {
    const tab = await openTab(v);
    const yes = await exportYes(tab);
    expect(yes.spend()).toBe(true);
    tab.store.close();
    expect(await handedOut(tab, yes)).toEqual({ item: [], file: "refused" });
    yes.end();
  });

  it("the ask's lock after five wrong answers during the build stops it", async () => {
    const tab = await openTab(v);
    const yes = await exportYes(tab);
    expect(yes.spend()).toBe(true);
    const shown = tab.gate.requestSecret(v.loginId, "password", "show");
    for (let i = 0; i < LOCK_AFTER && tab.gate.ask !== null; i++) await wrong(tab.gate, clocks);
    expect(await shown, "the show handed out a value").toBeNull();
    expect(await handedOut(tab, yes)).toEqual({ item: [], file: "refused" });
    yes.end();
  });
});
