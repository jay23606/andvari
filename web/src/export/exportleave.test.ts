import { afterEach, beforeAll, beforeEach, describe, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import { ASK_CANARY, AskClocks, type AskRigData, canariesIn, MASTER, makeVault, openTab } from "../vault/askgate.testkit";
import { answerExportAsk } from "./exportask";

/**
 * The export builds its file from whole items while the show-and-copy ask has no grace open: a yes to the export's own
 * ask, once spent on the build, lets the store open items and files for that build only, and nothing before the spend
 * or after the build ends.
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

describe("the export's yes opens items for its one build", () => {
  it("opens nothing before it is spent, the whole item while its build runs, and nothing after the build ends", async () => {
    const tab = await openTab(v);
    const out = await answerExportAsk(v.account, tab.store, MASTER, () => {});
    expect(out.kind).toBe("yes");
    if (out.kind !== "yes") return;
    expect(canariesIn(tab.store.openItem(v.loginId, out.yes)), "a yes not yet spent opened an item").toEqual([]);
    expect(out.yes.spend()).toBe(true);
    expect(tab.store.openItem(v.loginId, out.yes)?.doc.login?.password, "the build opens the item whole").toBe(ASK_CANARY.PASSWORD);
    const item = tab.store.get(v.loginId)!;
    const ref = item.doc.attachments!.find((a) => a.id === v.fileRef.id)!;
    const file = await tab.store.downloadAttachment(item, ref, out.yes);
    expect(file.length, "the build fetches the item's file").toBeGreaterThan(0);
    out.yes.end();
    expect(canariesIn(tab.store.openItem(v.loginId, out.yes)), "a yes whose build ended opened an item").toEqual([]);
    await expect(tab.store.downloadAttachment(item, ref, out.yes), "a yes whose build ended fetched a file").rejects.toThrow();
    expect(canariesIn(tab.store.openItem(v.loginId)), "with no yes and no grace an item opened").toEqual([]);
  });
});
