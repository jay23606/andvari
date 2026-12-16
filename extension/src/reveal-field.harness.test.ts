// node --test. The popup's reveal names the one field it shows or copies (`field`: the username, the password or the
// one-time code), and the worker hands over that field alone; the other two come back null. A page's reveal is a
// fill, which needs the whole login, so a tab still gets all three, whatever field its message names. The real
// background.ts, driven through testing/bgharness.ts.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { askOff, signedInWorld } from "./testing/bgharness.ts";

const BANK = "https://bank.example";
const PW = "pw-r6";
const OTP = "otpauth://totp/andvari?secret=GEZDGNBVGY3TQOJQ";

/** A login with a username, a password and a one-time code, saved for the bank; the tab on the bank's page. */
async function world() {
  const made = await signedInWorld({
    setup: ({ acct }) => void acct.addItem(acct.personalVaultId, { type: "login", name: "bank", login: { username: "alice", password: PW, totp: OTP, uris: [BANK] } }),
  });
  made.world.tabs.set(7, { id: 7, url: `${BANK}/login`, active: true });
  const bankId = (await made.w.page({ type: "matches", host: "bank.example" }, 7, BANK)).matches[0].itemId as string;
  return { ...made, bankId };
}

const isCode = (v: unknown) => typeof v === "string" && /^[0-9]{6}$/.test(v);

test("the popup's reveal of one field hands over that field alone: the username, the password or the code", async () => {
  const { w, acct, bankId } = await world();
  // The ask before a show is not the subject here (askagain.worker.harness.test.ts, askticker.harness.test.ts).
  await askOff(w, acct.password);
  const username = await w.popup({ type: "reveal", itemId: bankId, host: BANK, explicit: true, field: "username" });
  assert.equal(username?.ok, true, JSON.stringify(username));
  assert.deepEqual(username.secret, { username: "alice", password: null, totpCode: null });
  const password = await w.popup({ type: "reveal", itemId: bankId, host: BANK, explicit: true, field: "password" });
  assert.equal(password?.ok, true, JSON.stringify(password));
  assert.deepEqual(password.secret, { username: null, password: PW, totpCode: null });
  const code = await w.popup({ type: "reveal", itemId: bankId, host: BANK, explicit: true, field: "code" });
  assert.equal(code?.ok, true, JSON.stringify(code));
  assert.equal(code.secret?.username, null);
  assert.equal(code.secret?.password, null);
  assert.ok(isCode(code.secret?.totpCode), `the code alone: ${JSON.stringify(code.secret?.totpCode)}`);
});

test("a tab's fill of its own login still gets the whole login, and a field its message names changes nothing", async () => {
  const { w, bankId } = await world();
  for (const field of [undefined, "username", "password", "code"]) {
    const msg = field === undefined ? { type: "reveal", itemId: bankId, host: "bank.example" } : { type: "reveal", itemId: bankId, host: "bank.example", field };
    const r = await w.page(msg, 7, BANK);
    assert.equal(r?.ok, true, `${field}: ${JSON.stringify(r)}`);
    assert.equal(r.secret?.username, "alice", `${field}: the fill lost the username`);
    assert.equal(r.secret?.password, PW, `${field}: the fill lost the password`);
    assert.ok(isCode(r.secret?.totpCode), `${field}: the fill lost the code`);
  }
});
