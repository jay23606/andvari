// node --test. The Safari build: when the andvari app refuses a popup's show because its ask takes the master password
// only, or because the person did not confirm, the worker hands the popup a code for it ("master_password_only",
// "not_confirmed") on the reveal, the copied code and the card field. A fill a tab redeems never gets either code.
// The real background.ts built for Safari, driven through testing/bgharness.ts.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { World } from "./testing/bgharness.ts";

(globalThis as { __ANDVARI_TARGET__?: string }).__ANDVARI_TARGET__ = "safari"; // read by buildtarget.ts at the first start()

const BANK = "https://bank.example";
const TICKET = "c".repeat(64);
const STATES = [
  ["masterPasswordOnly", "master_password_only"],
  ["notConfirmed", "not_confirmed"],
] as const;

type Sent = { type: string; want?: string };
// eslint-disable-next-line @typescript-eslint/no-explicit-any
type Answer = any;
type Worker = {
  popup: (msg: object) => Promise<Answer>;
  page: (msg: object, tabId: number, origin: string, frameId?: number) => Promise<Answer>;
};

/** A Safari world whose app opens its vault and answers every request for a secret with [state]. */
async function refusingWorld(state: string): Promise<{ wd: World; w: Worker }> {
  const wd = new World();
  wd.native = async (msg: Sent) => {
    if (msg.type === "vaultOpen") {
      return {
        ok: true,
        type: "vaultOpen",
        state: "open",
        ticket: TICKET,
        email: "ana@example.com",
        items: [{ itemId: "item-bank", name: "Bank", username: "ana", uris: [BANK], hasTotp: true }],
        cards: [{ itemId: "card-visa", name: "Visa", subtitle: "Visa 1111", hasNumber: true, hasExpiry: true, hasCvv: true, hasName: true }],
      };
    }
    if (msg.type === "vaultSecret") return { ok: true, type: "vaultSecret", state };
    return { ok: true, type: msg.type };
  };
  const w = (await wd.start()) as Worker;
  const opened = await w.popup({ type: "appUnlock" });
  assert.equal(opened.ok, true, `the app's vault opens: ${JSON.stringify(opened)}`);
  wd.tabs.set(3, { id: 3, url: `${BANK}/login`, active: true });
  return { wd, w };
}

test("the app's master-password-only and not-confirmed answers reach the popup as their codes on a reveal, a copied code and a card field", async () => {
  for (const [state, code] of STATES) {
    const { w } = await refusingWorld(state);
    const reveal = await w.popup({ type: "reveal", itemId: "item-bank", host: "bank.example", explicit: true });
    assert.equal(reveal.ok, false, `${state}: the reveal hands nothing`);
    assert.equal(reveal.secret, undefined, `${state}: the reveal hands nothing`);
    assert.equal(reveal.code, code, `${state}: the reveal's code`);
    const totp = await w.popup({ type: "totp", itemId: "item-bank", forCopy: true });
    assert.equal(totp.ok, false, `${state}: the copied code hands nothing`);
    assert.equal(totp.code, code, `${state}: the copied code's code`);
    const field = await w.popup({ type: "revealCardField", itemId: "card-visa", field: "expiry" });
    assert.equal(field.ok, false, `${state}: the card field hands nothing`);
    assert.equal(field.value, undefined, `${state}: the card field hands nothing`);
    assert.equal(field.code, code, `${state}: the card field's code`);
  }
});

test("a fill a tab redeems never gets the master-password-only or the not-confirmed code", async () => {
  for (const [state, code] of STATES) {
    const { wd, w } = await refusingWorld(state);
    const answers: Answer[] = [];
    wd.tabAnswer = async (tabId: number, msg: { type: string; itemId: string }) => {
      if (msg.type !== "fillItem") return undefined;
      const r = await w.page({ type: "reveal", itemId: msg.itemId, host: "bank.example" }, tabId, BANK);
      answers.push(r);
      return r?.ok ? { filled: "both" } : { filled: "nothing", code: "no_fields" };
    };
    await w.popup({ type: "fillFromPopup", itemId: "item-bank", page: BANK });
    assert.equal(answers.length, 1, `${state}: the tab redeemed the fill once`);
    assert.equal(answers[0].ok, false, `${state}: the fill hands nothing`);
    assert.notEqual(answers[0].code, code, `${state}: the fill got the popup's code`);
    assert.ok(answers[0].code !== "master_password_only" && answers[0].code !== "not_confirmed", `${state}: the fill got a popup's code: ${answers[0].code}`);
  }
});
