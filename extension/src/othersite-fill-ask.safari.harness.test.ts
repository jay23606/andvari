// node --test. The Safari build: the andvari app asks before a confirmed fill into a page outside the login's sites,
// and under the person's master-password-only setting it cannot, so it refuses that fill as master-password-only.
// The worker then answers the popup's fill with the code "master_password_only", as it answers a show; the tab's own
// redemption never gets it, and a fill into one of the login's own sites never answers with it. No words in the
// worker. The real background.ts built for Safari, driven through testing/bgharness.ts.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { World } from "./testing/bgharness.ts";

(globalThis as { __ANDVARI_TARGET__?: string }).__ANDVARI_TARGET__ = "safari"; // read by buildtarget.ts at the first start()

const BANK = "https://bank.example";
const SHOP = "https://shop.example";
const TICKET = "d".repeat(64);

type Sent = { type: string; want?: string };
// eslint-disable-next-line @typescript-eslint/no-explicit-any
type Answer = any;
type Worker = {
  popup: (msg: object) => Promise<Answer>;
  page: (msg: object, tabId: number, origin: string, frameId?: number) => Promise<Answer>;
};

/** A Safari world whose app holds the bank login and refuses every fill as master-password-only; the tab on [url]. */
async function refusingWorld(url: string): Promise<{ wd: World; w: Worker; tabAnswers: Answer[] }> {
  const wd = new World();
  wd.native = async (msg: Sent) => {
    if (msg.type === "vaultOpen") {
      return {
        ok: true,
        type: "vaultOpen",
        state: "open",
        ticket: TICKET,
        email: "ana@example.com",
        items: [{ itemId: "item-bank", name: "Bank", username: "ana", uris: [BANK], hasTotp: false }],
        cards: [],
      };
    }
    if (msg.type === "vaultSecret") return { ok: true, type: "vaultSecret", state: "masterPasswordOnly" };
    return { ok: true, type: msg.type };
  };
  const w = (await wd.start()) as Worker;
  const opened = await w.popup({ type: "appUnlock" });
  assert.equal(opened.ok, true, `the app's vault opens: ${JSON.stringify(opened)}`);
  wd.tabs.set(3, { id: 3, url, active: true });
  const tabAnswers: Answer[] = [];
  wd.tabAnswer = async (tabId: number, msg: { type: string; itemId: string }) => {
    if (msg.type !== "fillItem") return undefined;
    const origin = new URL(wd.tabs.get(tabId).url).origin;
    const r = await w.page({ type: "reveal", itemId: msg.itemId, host: new URL(origin).hostname }, tabId, origin);
    tabAnswers.push(r);
    return r?.ok ? { filled: "both" } : { filled: "nothing", code: "no_fields" };
  };
  return { wd, w, tabAnswers };
}

test("Safari: a confirmed fill into another site that the app refuses as master-password-only answers the popup with that code, and the tab gets none", async () => {
  const { w, tabAnswers } = await refusingWorld(`${SHOP}/checkout`);
  const q = await w.popup({ type: "fillFromPopup", itemId: "item-bank", page: SHOP });
  assert.ok(typeof q.needsConfirm?.confirm === "string", `the other site's question comes first: ${JSON.stringify(q)}`);
  const r = await w.popup({ type: "fillFromPopup", itemId: "item-bank", confirmedOtherSite: q.needsConfirm.confirm, page: SHOP });
  assert.equal(r.ok, false, `the refused fill filled: ${JSON.stringify(r)}`);
  assert.equal(r.code, "master_password_only", `the popup's fill answer: ${JSON.stringify(r)}`);
  assert.equal(tabAnswers.length, 1, "the tab redeemed the fill once");
  assert.equal(tabAnswers[0].ok, false);
  assert.equal(tabAnswers[0].secret, undefined);
  assert.ok(tabAnswers[0].code !== "master_password_only" && tabAnswers[0].code !== "not_confirmed", `the tab got a popup's code: ${tabAnswers[0].code}`);
});

test("Safari: a fill into one of the login's own sites never answers the popup with the master-password-only code", async () => {
  const { w, tabAnswers } = await refusingWorld(`${BANK}/login`);
  const r = await w.popup({ type: "fillFromPopup", itemId: "item-bank", page: BANK });
  assert.equal(r.ok, false, `the refused fill filled: ${JSON.stringify(r)}`);
  assert.notEqual(r.code, "master_password_only", `the popup's fill answer: ${JSON.stringify(r)}`);
  assert.equal(tabAnswers.length, 1, "the tab redeemed the fill once");
});
