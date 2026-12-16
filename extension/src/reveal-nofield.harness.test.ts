// node --test. The popup's reveal that names no field hands over the password alone: the username, the one-time code
// and anything else the item holds stay in the worker. An item with no password hands over nothing (the answer is
// empty, as for a field the item does not have), and a card item hands over nothing. A page's reveal is a fill, which
// still gets the whole login. The real background.ts, driven through testing/bgharness.ts.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { askOff, signedInWorld } from "./testing/bgharness.ts";

const BANK = "https://bank.example";
const PW = "pw-n7";
const OTP = "otpauth://totp/andvari?secret=GEZDGNBVGY3TQOJQ";
const NUMBER = "4000056655665556";
const CVC = "7319";

const EMPTY = { username: null, password: null, totpCode: null };

/**
 * A login with a username, a password, a one-time code and a card part, saved for the bank; a login with no password;
 * a card item. The tab on the bank's page.
 */
async function world() {
  const ids: { bank?: string; nopw?: string; card?: string } = {};
  const made = await signedInWorld({
    setup: ({ acct }) => {
      const v = acct.personalVaultId;
      ids.bank = acct.addItem(v, {
        type: "login",
        name: "bank",
        login: { username: "alice", password: PW, totp: OTP, uris: [BANK] },
        card: { number: NUMBER, expMonth: "4", expYear: "2031", securityCode: CVC, cardholderName: "A Holder" },
      });
      ids.nopw = acct.addItem(v, { type: "login", name: "no pw", login: { username: "bob", totp: OTP, uris: [BANK] } });
      ids.card = acct.addItem(v, { type: "card", name: "everyday", card: { number: NUMBER, expMonth: "4", expYear: "2031", securityCode: CVC, cardholderName: "A Holder" } }, 2);
    },
  });
  made.world.tabs.set(7, { id: 7, url: `${BANK}/login`, active: true });
  return { ...made, ids: ids as { bank: string; nopw: string; card: string } };
}

const isCode = (v: unknown) => typeof v === "string" && /^[0-9]{6}$/.test(v);
const holdsNothingOf = (r: unknown, what: string) => {
  const said = JSON.stringify(r ?? null);
  for (const v of ["alice", "bob", NUMBER, CVC, "A Holder"]) assert.ok(!said.includes(v), `${what} handed out ${v}: ${said}`);
};

test("the popup's reveal that names no field hands over the password alone", async () => {
  const { w, acct, ids } = await world();
  await askOff(w, acct.password);
  const r = await w.popup({ type: "reveal", itemId: ids.bank, host: BANK, explicit: true });
  assert.equal(r?.ok, true, JSON.stringify(r));
  assert.deepEqual(r.secret, { username: null, password: PW, totpCode: null });
  holdsNothingOf(r, "the no-field reveal");
});

test("the popup's reveal that names no field hands over nothing of an item with no password, or of a card item", async () => {
  const { w, acct, ids } = await world();
  await askOff(w, acct.password);
  const nopw = await w.popup({ type: "reveal", itemId: ids.nopw, host: BANK, explicit: true });
  if (nopw?.ok === true) assert.deepEqual(nopw.secret, EMPTY, "an item with no password hands over nothing");
  holdsNothingOf(nopw, "the no-field reveal of a login with no password");
  assert.ok(!isCode(nopw?.secret?.totpCode), "the code stays in the worker");
  const card = await w.popup({ type: "reveal", itemId: ids.card, host: BANK, explicit: true });
  if (card?.ok === true) assert.deepEqual(card.secret, EMPTY, "a card item hands over nothing");
  holdsNothingOf(card, "the no-field reveal of a card item");
});

test("a tab's fill still gets the whole login: username, password and code", async () => {
  const { w, ids } = await world();
  const r = await w.page({ type: "reveal", itemId: ids.bank, host: "bank.example" }, 7, BANK);
  assert.equal(r?.ok, true, JSON.stringify(r));
  assert.equal(r.secret?.username, "alice");
  assert.equal(r.secret?.password, PW);
  assert.ok(isCode(r.secret?.totpCode), `the fill lost the code: ${JSON.stringify(r.secret)}`);
});
