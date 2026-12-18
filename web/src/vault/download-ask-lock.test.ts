import { beforeAll, describe, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import { openAskGrace } from "./askanswer.testkit";
import { askPlaceOf } from "./askgate";
import { ASK_CANARY, makeVault, openTab, type AskRigData, type AskTab } from "./askgate.testkit";

/**
 * A file download that is already on its way when the account's ask locks (the fifth wrong answer, here or in another
 * tab) hands nothing out: the store asks the gate again once the file's bytes are here, before it gives them up.
 */

beforeAll(async () => {
  await initSodium();
});

const text = (b: Uint8Array): string => new TextDecoder().decode(b);

/** The login's file, fetched through the store's gated road; [whileOnItsWay] runs once the server's answer is here. */
async function download(tab: AskTab, v: AskRigData, whileOnItsWay: () => void): Promise<Uint8Array> {
  const wire = tab.wire as unknown as { downloadAttachment(id: string): Promise<Uint8Array> };
  const real = wire.downloadAttachment.bind(wire);
  wire.downloadAttachment = async (id: string) => {
    const bytes = await real(id);
    whileOnItsWay();
    return bytes;
  };
  const item = tab.store.get(v.loginId);
  const ref = item?.doc.attachments?.find((a) => a.id === v.fileRef.id);
  if (item === undefined || ref === undefined) throw new Error("the rig: the login and its file are listed");
  return tab.store.downloadAttachment(item, ref);
}

describe("a download across the ask's lock", () => {
  it("with no lock, the file answered inside the grace is handed out", async () => {
    const v = await makeVault();
    const tab = await openTab(v);
    await openAskGrace(tab.store);
    expect(text(await download(tab, v, () => {}))).toContain(ASK_CANARY.FILE);
  });

  it("a lock heard while the file is on its way hands nothing out", async () => {
    const v = await makeVault();
    const tab = await openTab(v);
    await openAskGrace(tab.store);
    let got: Uint8Array | null = null;
    let refused = false;
    try {
      got = await download(tab, v, () => askPlaceOf(tab.browser.storage).tell(v.account.userId));
    } catch {
      refused = true;
    }
    expect({ refused, handedOut: got === null ? null : text(got).includes(ASK_CANARY.FILE) }).toEqual({ refused: true, handedOut: null });
  });
});
