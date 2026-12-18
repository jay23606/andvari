// A file of an item is handed out only while the item's vault is still one this browser may read: the store asks again
// after the download's answer came, before it opens the file, so a removal carried out while the answer was on its way
// writes no file (whoever asked for it: the item view, or a backup's attachment fetch).
import { act } from "react";
import { afterAll, beforeAll, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { Account } from "../vault/account";
import { ASK_ANSWER_PW, askAnswerCheck, openAskGrace } from "../vault/askanswer.testkit";
import { listed } from "../vault/fakesyncserver.testkit";
import { answerShowAsk, showOrCopyAsk } from "./askanswer.testkit";
import { ASK_CONFIRM, ITEM_CLOSED } from "./copy";
import { buttonNamed, click, closePage, drawnWhen, settle, type } from "./dom.testkit";
import { closedLines, filesWritten, GATE, held, leftIn, opened, openItem, removeBob, wireOf } from "./removal.testkit";

beforeAll(async () => {
  await initSodium();
});
afterAll(async () => {
  await closePage();
});

describe("a download across a removal", () => {
  it("a download answered after the removal was carried out writes no file", async () => {
    const f = await opened({ attachment: true });
    const w = wireOf(f.bob);
    const realDownload = w.downloadAttachment!;
    const g = held();
    w.downloadAttachment = (async (id: string) => {
      const bytes = await (realDownload as unknown as (i: string) => Promise<Uint8Array>)(id);
      await g.wait; // the timing only: the server's answer arrives after it served the removal
      return bytes;
    }) as never;
    await openItem(f.screen, GATE.name);
    expect(f.screen.text()).toContain("gate-plan.pdf");
    const written = await filesWritten(f.screen, async () => {
      await click(buttonNamed(f.screen.page, "Download"));
      await answerShowAsk(f.screen.page);
      await removeBob(f.alice, f.old);
      await f.screen.bell();
      expect({ listed: listed(f.bob.store, f.old), handedOut: f.bob.store.get(f.gate.itemId) !== undefined, fieldsLeft: leftIn(f.screen), lines: closedLines(f.screen) }).toEqual({
        listed: false,
        handedOut: false,
        fieldsLeft: [],
        lines: [ITEM_CLOSED],
      });
      g.open();
      await settle(20);
    });
    expect({ files: written.length, content: await Promise.all(written.map((b) => b.text())) }).toEqual({ files: 0, content: [] });
    await f.screen.unmount();
  });

  it("a removal carried out while the download's ask is open fetches nothing after the yes", async () => {
    const f = await opened({ attachment: true });
    const w = wireOf(f.bob);
    const realDownload = w.downloadAttachment!;
    let fetched = 0;
    w.downloadAttachment = (async (id: string) => {
      fetched++;
      return (realDownload as unknown as (i: string) => Promise<Uint8Array>)(id);
    }) as never;
    await openItem(f.screen, GATE.name);
    expect(f.screen.text()).toContain("gate-plan.pdf");
    const written = await filesWritten(f.screen, async () => {
      await click(buttonNamed(f.screen.page, "Download"));
      const dialog = showOrCopyAsk(f.screen.page);
      expect(dialog, "no ask drawn after the press").not.toBeNull();
      // The answer is typed and confirmed while the ask is open; its check is held until the removal has landed, so the
      // yes arrives after it.
      const g = held();
      const spy = vi.spyOn(Account.prototype, "checkPassword").mockImplementation(async (given: string) => {
        await g.wait; // the timing only
        return askAnswerCheck(given);
      });
      try {
        await type(dialog!.querySelector("input") as HTMLInputElement, ASK_ANSWER_PW);
        await act(async () => {
          buttonNamed(dialog!, ASK_CONFIRM).click();
        });
        await drawnWhen(() => spy.mock.calls.length > 0, "the check of the ask's answer");
        await removeBob(f.alice, f.old);
        await f.screen.bell();
        g.open();
        await drawnWhen(() => spy.mock.settledResults.some((r) => r.type !== "incomplete"), "the yes");
        expect(spy.mock.settledResults.map((r) => r.value), "the answer was not a yes").toEqual(["proven"]);
        await settle(20);
      } finally {
        spy.mockRestore();
      }
      expect({ listed: listed(f.bob.store, f.old), fetched, fieldsLeft: leftIn(f.screen), lines: closedLines(f.screen) }).toEqual({
        listed: false,
        fetched: 0,
        fieldsLeft: [],
        lines: [ITEM_CLOSED],
      });
    });
    expect(written.length).toBe(0);
    await f.screen.unmount();
  });

  it("the store refuses to open the file once the vault's key no longer works, whoever called it", async () => {
    const f = await opened({ attachment: true, draw: false });
    const w = wireOf(f.bob);
    const realDownload = w.downloadAttachment!;
    const g = held();
    w.downloadAttachment = (async (id: string) => {
      const bytes = await (realDownload as unknown as (i: string) => Promise<Uint8Array>)(id);
      await g.wait; // the timing only
      return bytes;
    }) as never;
    const ref = f.gate.doc.attachments![0]!;
    await openAskGrace(f.bob.store);
    const asked = f.bob.store.downloadAttachment(f.gate, ref).then(
      () => "opened",
      (e: unknown) => (e instanceof Error ? e.constructor.name : "refused"),
    );
    await removeBob(f.alice, f.old);
    await f.bob.store.sync();
    expect(listed(f.bob.store, f.old)).toBe(false);
    g.open();
    expect(await asked).toBe("VaultKeyNotVerifiedError");
  });
});
