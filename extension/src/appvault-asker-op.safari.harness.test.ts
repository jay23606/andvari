// node --test. The Safari build: every request the worker sends the andvari app for a secret names who asked and for
// what. `asker` is "popup" only for this extension's own page, judged from the browser-set sender (never from the
// message body, never from a missing tab); `op` is "show" for a reveal, a copied code or a card field, and "fill" for
// a fill a tab redeems. Only a fill carries the vault's ticket: a show is answered by the app's own ask.
// The real background.ts built for Safari, driven through testing/bgharness.ts.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { World } from "./testing/bgharness.ts";

(globalThis as { __ANDVARI_TARGET__?: string }).__ANDVARI_TARGET__ = "safari"; // read by buildtarget.ts at the first start()

const BANK = "https://bank.example";
const TICKET = "b".repeat(64);
const OWN_PAGE = "chrome-extension://harness/popup.html";

type Sent = { type: string; want?: string; asker?: unknown; op?: unknown; ticket?: unknown };
type Sender = { url?: string; origin?: string; id?: string; tab?: { id: number; url: string }; frameId?: number };
// eslint-disable-next-line @typescript-eslint/no-explicit-any
type Answer = any;
type Worker = {
  popup: (msg: object) => Promise<Answer>;
  page: (msg: object, tabId: number, origin: string, frameId?: number) => Promise<Answer>;
  send: (msg: object, sender: Sender) => Promise<Answer>;
};

async function safariWorld(): Promise<{ wd: World; w: Worker }> {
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
    if (msg.type === "vaultSecret" && msg.want === "login") return { ok: true, type: "vaultSecret", state: "secret", username: "ana", password: "pw-bank" };
    if (msg.type === "vaultSecret" && msg.want === "code") return { ok: true, type: "vaultSecret", state: "secret", totpCode: "123456" };
    if (msg.type === "vaultSecret" && msg.want === "card") return { ok: true, type: "vaultSecret", state: "secret", card: { expMonth: "07", expYear: "2031", name: "Ana Example" } };
    return { ok: true, type: msg.type };
  };
  const w = (await wd.start()) as Worker;
  const opened = await w.popup({ type: "appUnlock" });
  assert.equal(opened.ok, true, `the app's vault opens: ${JSON.stringify(opened)}`);
  wd.tabs.set(3, { id: 3, url: `${BANK}/login`, active: true });
  return { wd, w };
}

function secretsSent(wd: World): Sent[] {
  return (wd.nativeLog as Sent[]).filter((m) => m.type === "vaultSecret");
}

/** The shape of a request, as the app reads it: who asked, for what, and whether the ticket came along. */
function shapes(wd: World): string[] {
  return secretsSent(wd).map((m) => `${m.want} ${String(m.asker)} ${String(m.op)} ${m.ticket === undefined ? "no-ticket" : m.ticket === TICKET ? "ticket" : "other-ticket"}`);
}

test("the popup's reveal, its copied code and its card field each go as asked by the popup to show, without the ticket", async () => {
  const { wd, w } = await safariWorld();
  assert.equal((await w.popup({ type: "reveal", itemId: "item-bank", host: "bank.example", explicit: true })).ok, true, "the reveal is answered");
  assert.equal((await w.popup({ type: "totp", itemId: "item-bank", forCopy: true })).ok, true, "the code is answered");
  assert.equal((await w.popup({ type: "revealCardField", itemId: "card-visa", field: "expiry" })).ok, true, "the card field is answered");
  assert.deepEqual(shapes(wd), ["login popup show no-ticket", "code popup show no-ticket", "card popup show no-ticket"]);
});

test("the popup's fill press is redeemed by the tab: it goes as asked by the tab to fill, with the ticket", async () => {
  const { wd, w } = await safariWorld();
  const answers: Answer[] = [];
  wd.tabAnswer = async (tabId: number, msg: { type: string; itemId: string }) => {
    if (msg.type !== "fillItem") return undefined;
    const r = await w.page({ type: "reveal", itemId: msg.itemId, host: "bank.example", forCopy: true }, tabId, BANK);
    answers.push(r);
    return r?.ok ? { filled: "both" } : { filled: "nothing", code: "no_fields" };
  };
  const filled = await w.popup({ type: "fillFromPopup", itemId: "item-bank", page: BANK });
  assert.equal(filled.ok, true, `the fill is answered: ${JSON.stringify(filled)}`);
  assert.equal(answers.length, 1, "the tab redeemed the fill once");
  assert.deepEqual(shapes(wd), ["login tab fill ticket"]);
});

test("this extension's own page opened in a tab is the popup: its reveal goes as asked by the popup to show", async () => {
  const { wd, w } = await safariWorld();
  const r = await w.send({ type: "reveal", itemId: "item-bank", host: "bank.example", explicit: true }, { url: OWN_PAGE, id: "harness", tab: { id: 9, url: OWN_PAGE } });
  assert.equal(r?.ok, true, `the reveal is answered: ${JSON.stringify(r)}`);
  assert.deepEqual(shapes(wd), ["login popup show no-ticket"]);
});

test("a sender that names no tab and is not this extension's page is refused, and nothing is asked of the app", async () => {
  const { wd, w } = await safariWorld();
  const r = await w.send({ type: "reveal", itemId: "item-bank", host: "bank.example", explicit: true }, { url: `${BANK}/login`, origin: BANK, id: "harness" });
  assert.notEqual(r?.ok, true, "the reveal is refused");
  assert.deepEqual(shapes(wd), []);
});
