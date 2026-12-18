import { createElement } from "react";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { ItemDoc } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { Account } from "../vault/account";
import { ASK_ANSWER_PW, askAnswerCheck, openAskGrace } from "../vault/askanswer.testkit";
import { ASK_CANARY, AskClocks, type AskRigData, makeVault, openTab } from "../vault/askgate.testkit";
import { answerShowAsk, showOrCopyAsk } from "./askanswer.testkit";
import { buttonsNamed, click, closePage, draw, type Drawn, openPage } from "./dom.testkit";
import { Editor } from "./Vault";

// The two shared answers to the ask before showing or copying: each proves only its fixed password, opens the grace
// through the store's real gate, and leaves the account's own check in place afterwards.

let clocks: AskClocks;
let v: AskRigData;
let screen: Drawn | null = null;

beforeAll(async () => {
  await initSodium();
});
beforeEach(async () => {
  openPage();
  clocks = new AskClocks();
  clocks.install();
  v = await makeVault();
});
afterEach(async () => {
  await screen?.unmount();
  screen = null;
  clocks.restore();
  await closePage();
});

describe("the shared answers to the ask", () => {
  it("the test check proves its fixed password only", async () => {
    expect(await askAnswerCheck(ASK_ANSWER_PW)).toBe("proven");
    for (const other of ["", "pw-ask", "pw-ask12", ASK_ANSWER_PW.toUpperCase(), ` ${ASK_ANSWER_PW}`]) {
      expect(await askAnswerCheck(other), other).toBe("wrong_password");
    }
  });

  it("the store-level answer opens the grace, so the next gated read hands out, and restores the account's check", async () => {
    const tab = await openTab(v);
    expect(tab.store.openItem(v.loginId), "the gated read handed out before the answer").toBeUndefined();
    await openAskGrace(tab.store);
    expect(tab.store.openItem(v.loginId)?.doc.login?.password).toBe(ASK_CANARY.PASSWORD);
    expect(vi.isMockFunction(Account.prototype.checkPassword), "the account's own check is back").toBe(false);
    clocks.mono += 30_001;
    expect(tab.store.openItem(v.loginId), "the grace outlived 30 seconds").toBeUndefined();
  });

  it("the drawn answer answers a Show's ask, and the value is shown after it", async () => {
    const tab = await openTab(v);
    const e = tab.store.editItem(v.loginId)!;
    const onSave = async (d: ItemDoc) => tab.store.save(v.loginId, d, [], undefined, e.vaultId);
    screen = await draw(createElement(Editor, { initial: e.doc, policy: null, ownsTarget: () => true, onSave, onCancel: () => {}, store: tab.store, itemId: v.loginId }));
    await click(buttonsNamed(screen.page, "Show")[0]!);
    expect(showOrCopyAsk(screen.page), "no ask drawn after the press").not.toBeNull();
    await answerShowAsk(screen.page);
    expect(showOrCopyAsk(screen.page), "the ask stayed after the yes").toBeNull();
    const field = screen.page.querySelector('input[aria-label="Password"]') as HTMLInputElement;
    expect(field.value).toBe(ASK_CANARY.PASSWORD);
    expect(vi.isMockFunction(Account.prototype.checkPassword), "the account's own check is back").toBe(false);
  });
});
