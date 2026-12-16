// node --test. The Safari build's asker. Every request the worker sends the andvari app for a secret (`vaultSecret`)
// says who asked, "popup" or "tab", so the app's Safari handler can ask before the popup shows or copies a secret and
// leave fills unasked. The worker takes the asker from the browser's sender as the sender gate judges it
// (sendergate.ts: an extension page is the popup; any other sender is a tab), never from the message body, and never
// from whether the sender names a tab. The real background.ts built for Safari, driven through testing/bgharness.ts;
// the andvari app's handler is the harness's native answer, which logs every message the worker sends it.
//
// Change an assertion only with a written security review.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { World } from "./testing/bgharness.ts";

(globalThis as { __ANDVARI_TARGET__?: string }).__ANDVARI_TARGET__ = "safari"; // read by buildtarget.ts at the first start()

const BANK = "https://bank.example";
const TICKET = "a".repeat(64);

/** A message the worker sent the app's handler, as the harness logged it. */
type Sent = { type: string; itemId?: string; want?: string; asker?: unknown };
/** A browser's message sender, as the harness hands it to the worker. */
type Sender = { url?: string; origin?: string; id?: string; tab?: { id: number; url: string }; frameId?: number };
// eslint-disable-next-line @typescript-eslint/no-explicit-any
type Answer = any;
type Worker = {
  popup: (msg: object) => Promise<Answer>;
  page: (msg: object, tabId: number, origin: string, frameId?: number) => Promise<Answer>;
  send: (msg: object, sender: Sender) => Promise<Answer>;
};

/** A frame of a web page whose sender names no tab (the browser left `sender.tab` out): it is not an extension page. */
const TABLESS_PAGE: Sender = { url: `${BANK}/login`, origin: BANK, id: "harness" };

/** A Safari world whose app vault holds a login (with a one-time code) and a card, opened by the popup, with tab 3 on the bank's page. */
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
    if (msg.type === "vaultSecret" && msg.want === "login") return { ok: true, type: "vaultSecret", state: "secret", username: "ana", password: "bank-pw" };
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

/** Every request for a secret the worker has sent the app so far. */
function secretsSent(wd: World): Sent[] {
  return (wd.nativeLog as Sent[]).filter((m) => m.type === "vaultSecret");
}

/** The tab's content script: it takes the popup's fill and redeems it with a `reveal`, [body] added to that message. */
function tabRedeems(wd: World, w: Worker, body: Record<string, unknown> = {}): Answer[] {
  const answers: Answer[] = [];
  wd.tabAnswer = async (tabId: number, msg: { type: string; itemId: string }) => {
    if (msg.type !== "fillItem") return undefined;
    const origin = new URL(wd.tabs.get(tabId).url).origin;
    const r = await w.page({ type: "reveal", itemId: msg.itemId, host: new URL(origin).hostname, ...body }, tabId, origin);
    answers.push(r);
    return r?.ok ? { filled: "both" } : { filled: "nothing", code: "no_fields" };
  };
  return answers;
}

// PROVES: in the Safari build, the popup's copy of a password, of a one-time code and of a card's expiry each reach the
// app as one request that names the asker "popup".
// RED TODAY: the worker's request names no asker.
test("Safari: the popup's copy of a password, a one-time code and a card's expiry each go to the app as asked by the popup", async () => {
  const { wd, w } = await safariWorld();
  const password = await w.popup({ type: "reveal", itemId: "item-bank", host: "bank.example", explicit: true });
  assert.equal(password.ok, true, `the popup's copy of the password is answered: ${JSON.stringify(password)}`);
  const code = await w.popup({ type: "totp", itemId: "item-bank", forCopy: true });
  assert.equal(code.ok, true, `the popup's copy of the one-time code is answered: ${JSON.stringify(code)}`);
  const expiry = await w.popup({ type: "revealCardField", itemId: "card-visa", field: "expiry" });
  assert.equal(expiry.ok, true, `the popup's copy of the card's expiry is answered: ${JSON.stringify(expiry)}`);
  const sent = secretsSent(wd);
  assert.deepEqual(sent.map((m) => m.want), ["login", "code", "card"], "one request per copy");
  assert.deepEqual(sent.map((m) => m.asker), ["popup", "popup", "popup"], "each request names the popup as its asker");
});

// PROVES: the popup's fill into the page reaches the app as asked by the tab: the tab's content script redeems the
// popup's one-shot grant, and the one request names the asker "tab".
// RED TODAY: the worker's request names no asker.
test("Safari: the popup's fill into the page goes to the app as asked by the tab that redeems it", async () => {
  const { wd, w } = await safariWorld();
  const answers = tabRedeems(wd, w);
  const filled = await w.popup({ type: "fillFromPopup", itemId: "item-bank", page: BANK });
  assert.equal(filled.ok, true, `the popup's fill is answered: ${JSON.stringify(filled)}`);
  assert.equal(answers.length, 1, "the tab redeemed the fill once");
  assert.deepEqual(secretsSent(wd).map((m) => m.asker), ["tab"], "the request names the tab as its asker");
});

// PROVES: a page's message never makes a request that names the popup, whatever its body says: the tab's redemption
// with a body that says it is the popup goes as "tab", and a web page's `reveal` whose sender names no tab goes as
// "tab" or is refused (only an extension page is the popup). Each is refused, or goes as "tab".
// RED TODAY: the redemption's request names no asker, and the tabless page's `reveal` is taken for the popup's copy.
test("Safari: a page's message that claims the popup still goes to the app as asked by a tab, or is refused", async () => {
  const { wd, w } = await safariWorld();
  tabRedeems(wd, w, { asker: "popup", explicit: true });
  await w.popup({ type: "fillFromPopup", itemId: "item-bank", page: BANK });
  await w.send({ type: "reveal", itemId: "item-bank", host: "bank.example", explicit: true, asker: "popup" }, TABLESS_PAGE);
  const askers = secretsSent(wd).map((m) => m.asker);
  assert.ok(
    askers.every((a) => a === "tab"),
    `every request a page's message made names the tab as its asker: ${JSON.stringify(askers)}`,
  );
});

// PROVES: the popup's message never makes a request that names a tab, whatever its body says: a copy of a password and
// of a one-time code whose bodies say a tab asked still go as "popup".
// RED TODAY: the worker's request names no asker.
test("Safari: the popup's copy that claims a tab still goes to the app as asked by the popup", async () => {
  const { wd, w } = await safariWorld();
  const password = await w.popup({ type: "reveal", itemId: "item-bank", host: "bank.example", explicit: true, asker: "tab" });
  assert.equal(password.ok, true, `the popup's copy of the password is answered: ${JSON.stringify(password)}`);
  const code = await w.popup({ type: "totp", itemId: "item-bank", forCopy: true, asker: "tab" });
  assert.equal(code.ok, true, `the popup's copy of the one-time code is answered: ${JSON.stringify(code)}`);
  assert.deepEqual(secretsSent(wd).map((m) => m.asker), ["popup", "popup"], "each request names the popup as its asker");
});

// PROVES: the copy types are never taken from a page, whatever its body says: a one-time code's copy and a card field's
// copy, from a tab or from a web page whose sender names no tab, and a tab's `reveal` with no grant of the popup's, are
// each refused, and no request for a secret reaches the app.
// RED TODAY: no, green at the base (the sender gate and the grant refuse them); it keeps the asker from opening them.
test("Safari: a page's copy of a one-time code or a card field, or its reveal with no grant, never reaches the app", async () => {
  const { wd, w } = await safariWorld();
  const claims = { asker: "popup", explicit: true, forCopy: true };
  const fromTab = (msg: object) => w.page({ ...msg, ...claims }, 3, BANK);
  const fromTablessPage = (msg: object) => w.send({ ...msg, ...claims }, TABLESS_PAGE);
  for (const [from, send] of [["a tab", fromTab], ["a page that names no tab", fromTablessPage]] as const) {
    assert.notEqual((await send({ type: "totp", itemId: "item-bank" }))?.ok, true, `a one-time code's copy from ${from} is refused`);
    assert.notEqual((await send({ type: "revealCardField", itemId: "card-visa", field: "expiry" }))?.ok, true, `a card field's copy from ${from} is refused`);
  }
  assert.notEqual((await fromTab({ type: "reveal", itemId: "item-bank", host: "bank.example" }))?.ok, true, "a tab's reveal with no grant is refused");
  assert.deepEqual(secretsSent(wd), [], "no request for a secret reached the app");
});
