import { afterEach, beforeAll, beforeEach, describe, expect, it } from "vitest";
import type { ItemDoc } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { csvWarnings } from "../export/export";
import { ASK_CANARY, AskClocks, type AskRigData, asText, canariesIn, makeVault, openTab } from "./askgate.testkit";

/**
 * The CSV export's warnings are worked out inside the store, so the panel can draw them before the export's ask:
 * names, columns and counts come back, never a cell's text or its length, and nothing is asked or opened outside.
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

describe("the store's own check of the CSV export's cells", () => {
  it("names the item and the column of a cell a spreadsheet reads as a formula, with no ask and no grace", async () => {
    const tab = await openTab(v);
    const sheet: ItemDoc = { type: "login", name: "Sheet", login: { username: "robin", password: ASK_CANARY.FORMULA, uris: ["https://sheet.test"] } };
    await tab.store.save(null, sheet, [], undefined, v.vaultId);
    const ids = tab.store.list().map((it) => it.itemId);
    const answer = tab.store.csvFormulaCheck(ids);
    expect(answer.formulaCells).toEqual([{ item: "Sheet", column: "password" }]);
    expect(answer.formulaRisk).toEqual(["Sheet"]);
    expect(answer.cardItems).toEqual(["Visa"]);
    expect(answer.withAttachments).toEqual(["Bank"]);
    expect(canariesIn(answer), "a stored value left by the answer").toEqual([]);
    expect(asText(answer)).not.toContain(ASK_CANARY.FORMULA.slice(1));
    expect(tab.gate.ask, "the check drew an ask").toBeNull();
    expect(canariesIn(tab.store.openItem(v.loginId)), "the check opened a grace").toEqual([]);
  });

  it("answers what the build's own check finds over the same items, in the order given", async () => {
    const tab = await openTab(v);
    const second: ItemDoc = { type: "login", name: "Second", login: { username: "@robin", password: "+pw-a3", uris: ["https://two.test"] } };
    const first: ItemDoc = { type: "login", name: "-First", login: { username: "robin", password: "pw-a4", uris: ["https://one.test", "https://one.example"] } };
    await tab.store.save(null, second, [], undefined, v.vaultId);
    await tab.store.save(null, first, [], undefined, v.vaultId);
    const idOf = (name: string): string => tab.store.list().find((it) => it.doc.name === name)!.itemId;
    const answer = tab.store.csvFormulaCheck([idOf("-First"), v.cardId, idOf("Second")]);
    expect(answer).toEqual(csvWarnings([first, { type: "card", name: "Visa" }, second]));
    expect(answer.formulaCells).toEqual([
      { item: "-First", column: "name" },
      { item: "Second", column: "username" },
      { item: "Second", column: "password" },
    ]);
    expect(answer.extraUris).toEqual(["-First"]);
  });

  it("leaves out an item the store does not hand out, and answers nothing once the tab is locked", async () => {
    const tab = await openTab(v);
    expect(tab.store.csvFormulaCheck(["not-an-item"]).formulaCells).toEqual([]);
    tab.store.close();
    expect(tab.store.csvFormulaCheck([v.loginId, v.cardId])).toEqual(csvWarnings([]));
  });
});
