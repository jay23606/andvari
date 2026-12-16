// node --test. A login picked from the popup's full list and filled into a page outside its saved sites, after the
// person confirmed that page: the fill puts the master password ask on show first (its use "fill"), as a show or a
// copy does, and the page gets nothing before the yes. It follows the person's ask setting, as a show or a copy does.
// A fill into one of the login's own sites is not asked. The real background.ts, driven through testing/bgharness.ts.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { askOff, settle, signedInWorld } from "./testing/bgharness.ts";

const SHOP = "https://shop.example";
const FORUM = "https://forum.example";
const FORUM_PW = "pw-fo1";

// eslint-disable-next-line @typescript-eslint/no-explicit-any
type Answer = any;

/** A login saved for the forum, the tab on the shop's page, and the content script in its top frame redeeming fills. */
async function world() {
  const made = await signedInWorld({
    setup: ({ acct }) => void acct.addItem(acct.personalVaultId, { type: "login", name: "forum", login: { username: "al", password: FORUM_PW, uris: [FORUM] } }),
  });
  const { world: wd, w } = made;
  const redeemed: { origin: string; secret: unknown }[] = [];
  wd.tabAnswer = async (tabId: number, msg: { type: string; itemId: string }) => {
    if (msg.type !== "fillItem") return undefined;
    const origin = new URL(wd.tabs.get(tabId).url).origin;
    const r = await w.page({ type: "reveal", itemId: msg.itemId, host: new URL(origin).hostname }, tabId, origin);
    redeemed.push({ origin, secret: r?.secret });
    return r?.ok ? { filled: "both" } : { filled: "nothing", code: "no_fields" };
  };
  const forumId = (await w.popup({ type: "allItems" })).items.find((i: { name: string }) => i.name === "forum").itemId as string;
  return { ...made, redeemed, forumId };
}

/** A popup message, sent once: done within the harness's settled turns, or still waiting. */
async function call(w: { popup: (m: object) => Promise<Answer> }, msg: object): Promise<{ done: boolean; value?: Answer; pending: Promise<Answer> }> {
  let out: { value: Answer } | null = null;
  const pending = w.popup(msg).then((value) => {
    out = { value };
    return value;
  });
  await settle();
  return out === null ? { done: false, pending } : { done: true, value: (out as { value: Answer }).value, pending };
}

/** The person's confirmation of a fill of [itemId] on [page]: the token of the question the worker asked first. */
async function confirmed(w: { popup: (m: object) => Promise<Answer> }, itemId: string, page: string): Promise<string> {
  const q = await w.popup({ type: "fillFromPopup", itemId, page });
  assert.equal(q.ok, false, `the other site's question comes first: ${JSON.stringify(q)}`);
  assert.ok(typeof q.needsConfirm?.confirm === "string" && q.needsConfirm.confirm !== "", "the question carries its token");
  return q.needsConfirm.confirm;
}

test("a confirmed fill into a page outside the login's sites puts the master password ask on show, and the page gets nothing before the yes", async () => {
  const { world: wd, w, acct, redeemed, forumId } = await world();
  wd.tabs.set(7, { id: 7, url: `${SHOP}/checkout`, active: true });
  const token = await confirmed(w, forumId, SHOP);
  const fill = await call(w, { type: "fillFromPopup", itemId: forumId, confirmedOtherSite: token, page: SHOP });
  assert.equal(fill.done, false, `the confirmed fill went on with no ask: ${JSON.stringify(fill.value)}`);
  const asked = (await w.popup({ type: "askState" })).ask;
  assert.equal(asked?.use, "fill", `the ask on show is the fill's: ${JSON.stringify(asked)}`);
  assert.equal(asked?.itemId, forumId);
  assert.deepEqual(wd.tabMessages, [], "nothing reached the tab before the yes");
  assert.equal(redeemed.length, 0, "nothing was handed out before the yes");
  // And no grant stands before the yes: the shop's top frame cannot take the login.
  const early = await w.page({ type: "reveal", itemId: forumId, host: "shop.example" }, 7, SHOP);
  assert.equal(early?.ok, false, "the page took the login before the yes");
  assert.equal(early?.secret, undefined);
  assert.equal((await w.popup({ type: "answerAsk", password: acct.password }))?.answer, "ok");
  const done = await fill.pending;
  assert.equal(done.ok, true, `after the yes the confirmed fill fills the page: ${JSON.stringify(done)}`);
  assert.deepEqual(redeemed.map((r) => r.origin), [SHOP]);
  const secret = redeemed[0]!.secret as { username?: string; password?: string };
  assert.deepEqual([secret.username, secret.password], ["al", FORUM_PW]);
});

test("a confirmed fill whose ask is turned away fills nothing and leaves no grant for the page", async () => {
  const { world: wd, w, redeemed, forumId } = await world();
  wd.tabs.set(7, { id: 7, url: `${SHOP}/checkout`, active: true });
  const token = await confirmed(w, forumId, SHOP);
  const fill = await call(w, { type: "fillFromPopup", itemId: forumId, confirmedOtherSite: token, page: SHOP });
  assert.equal(fill.done, false, `the confirmed fill went on with no ask: ${JSON.stringify(fill.value)}`);
  await w.popup({ type: "cancelAsk" });
  const done = await fill.pending;
  assert.equal(done.ok, false, `a turned-away ask filled the page: ${JSON.stringify(done)}`);
  assert.equal(done.code, "not_allowed");
  assert.deepEqual(wd.tabMessages, [], "nothing reached the tab");
  assert.equal(redeemed.length, 0);
  const late = await w.page({ type: "reveal", itemId: forumId, host: "shop.example" }, 7, SHOP);
  assert.equal(late?.ok, false, "a grant was left for the page");
});

test("a fill into one of the login's own sites puts no ask on show", async () => {
  const { world: wd, w, redeemed, forumId } = await world();
  wd.tabs.set(7, { id: 7, url: `${FORUM}/login`, active: true });
  const fill = await call(w, { type: "fillFromPopup", itemId: forumId, page: FORUM });
  assert.equal(fill.done, true, "a fill on the login's own site waited on an ask");
  assert.equal(fill.value?.ok, true, JSON.stringify(fill.value));
  assert.equal((await w.popup({ type: "askState" })).ask, null, "a fill on the login's own site put an ask on show");
  assert.deepEqual(redeemed.map((r) => r.origin), [FORUM]);
});

test("with the ask turned off, a confirmed fill into another site is not asked, as a show or a copy is not", async () => {
  const { world: wd, w, acct, redeemed, forumId } = await world();
  await askOff(w, acct.password);
  wd.tabs.set(7, { id: 7, url: `${SHOP}/checkout`, active: true });
  const token = await confirmed(w, forumId, SHOP);
  const fill = await call(w, { type: "fillFromPopup", itemId: forumId, confirmedOtherSite: token, page: SHOP });
  assert.equal(fill.done, true, "with the ask off the confirmed fill waited on an ask");
  assert.equal(fill.value?.ok, true, JSON.stringify(fill.value));
  assert.equal((await w.popup({ type: "askState" })).ask, null);
  assert.deepEqual(redeemed.map((r) => r.origin), [SHOP]);
});
