// node --test. The Safari build: the popup's reveal that names no field hands over the password alone, as in the other
// builds; an item with no password, and a card item, hand over nothing. The request to the app asks only for what the
// answer may carry: a field this road never hands over (the one-time code has its own road) asks the app nothing. A
// tab's fill is unchanged. The real background.ts built for Safari, driven through testing/bgharness.ts; the andvari
// app's handler is the harness's native answer, which logs every message the worker sends it.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { World } from "./testing/bgharness.ts";

(globalThis as { __ANDVARI_TARGET__?: string }).__ANDVARI_TARGET__ = "safari"; // read by buildtarget.ts at the first start()

const BANK = "https://bank.example";
const TICKET = "b".repeat(64);
const PW = "pw-s7";
const NUMBER = "4000056655665556";

const EMPTY = { username: null, password: null, totpCode: null };

type Sent = { type: string; itemId?: string; want?: string; asker?: unknown };
// eslint-disable-next-line @typescript-eslint/no-explicit-any
type Answer = any;
type Worker = {
  popup: (msg: object) => Promise<Answer>;
  page: (msg: object, tabId: number, origin: string, frameId?: number) => Promise<Answer>;
};

/**
 * A Safari world whose app vault lists a login with a one-time code, a login with no password and a card, opened by the
 * popup, with tab 3 on the bank's page. The handler's login answer also carries a code and a card part, which the
 * worker must never pass on.
 */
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
        items: [
          { itemId: "item-bank", name: "Bank", username: "ana", uris: [BANK], hasTotp: true },
          { itemId: "item-nopw", name: "No pw", username: "bob", uris: [BANK], hasTotp: true },
        ],
        cards: [{ itemId: "card-visa", name: "Visa", subtitle: "Visa 1111", hasNumber: true, hasExpiry: true, hasCvv: true, hasName: true }],
      };
    }
    if (msg.type === "vaultSecret" && msg.want === "login" && msg.itemId === "item-bank") {
      return { ok: true, type: "vaultSecret", state: "secret", username: "ana", password: PW, totpCode: "123456", card: { number: NUMBER } };
    }
    if (msg.type === "vaultSecret" && msg.want === "login" && msg.itemId === "item-nopw") {
      return { ok: true, type: "vaultSecret", state: "secret", username: "bob", password: "", totpCode: "123456" };
    }
    if (msg.type === "vaultSecret" && msg.want === "code") return { ok: true, type: "vaultSecret", state: "secret", totpCode: "123456" };
    if (msg.type === "vaultSecret" && msg.want === "card") return { ok: true, type: "vaultSecret", state: "secret", card: { number: NUMBER } };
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

const holdsNothingOf = (r: unknown, what: string) => {
  const said = JSON.stringify(r ?? null);
  for (const v of ["ana", "bob", "123456", NUMBER]) assert.ok(!said.includes(v), `${what} handed out ${v}: ${said}`);
};

test("Safari: the popup's reveal that names no field hands over the password alone", async () => {
  const { w } = await safariWorld();
  const r = await w.popup({ type: "reveal", itemId: "item-bank", host: "bank.example", explicit: true });
  assert.equal(r?.ok, true, JSON.stringify(r));
  assert.deepEqual(r.secret, { username: null, password: PW, totpCode: null });
  holdsNothingOf(r, "the no-field reveal");
});

test("Safari: the popup's reveal that names no field hands over nothing of an item with no password, or of a card item", async () => {
  const { wd, w } = await safariWorld();
  const nopw = await w.popup({ type: "reveal", itemId: "item-nopw", host: "bank.example", explicit: true });
  if (nopw?.ok === true) assert.deepEqual(nopw.secret, EMPTY, "an item with no password hands over nothing");
  holdsNothingOf(nopw, "the no-field reveal of a login with no password");
  const before = secretsSent(wd).length;
  const card = await w.popup({ type: "reveal", itemId: "card-visa", host: "bank.example", explicit: true });
  if (card?.ok === true) assert.deepEqual(card.secret, EMPTY, "a card item hands over nothing");
  holdsNothingOf(card, "the no-field reveal of a card item");
  assert.equal(secretsSent(wd).length, before, "a card item's reveal asks the app nothing");
});

test("Safari: the popup's reveal of the username hands over the username alone; of the code, nothing and no request", async () => {
  const { wd, w } = await safariWorld();
  const username = await w.popup({ type: "reveal", itemId: "item-bank", host: "bank.example", explicit: true, field: "username" });
  assert.equal(username?.ok, true, JSON.stringify(username));
  assert.deepEqual(username.secret, { username: "ana", password: null, totpCode: null });
  const before = secretsSent(wd).length;
  const code = await w.popup({ type: "reveal", itemId: "item-bank", host: "bank.example", explicit: true, field: "code" });
  if (code?.ok === true) assert.deepEqual(code.secret, EMPTY, "the code's reveal hands over nothing on this road");
  assert.equal(secretsSent(wd).length, before, "the code's reveal asks the app nothing on this road");
});

test("Safari: a tab's fill still gets the username and the password", async () => {
  const { wd, w } = await safariWorld();
  const answers: Answer[] = [];
  wd.tabAnswer = async (tabId: number, msg: { type: string; itemId: string }) => {
    if (msg.type !== "fillItem") return undefined;
    const r = await w.page({ type: "reveal", itemId: msg.itemId, host: "bank.example" }, tabId, BANK);
    answers.push(r);
    return r?.ok ? { filled: "both" } : { filled: "nothing", code: "no_fields" };
  };
  const filled = await w.popup({ type: "fillFromPopup", itemId: "item-bank", page: BANK });
  assert.equal(filled.ok, true, `the popup's fill is answered: ${JSON.stringify(filled)}`);
  assert.equal(answers.length, 1, "the tab redeemed the fill once");
  assert.equal(answers[0]?.secret?.username, "ana");
  assert.equal(answers[0]?.secret?.password, PW);
});
