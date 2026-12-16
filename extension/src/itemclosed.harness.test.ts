// node --test. The worker keeps each item closed: its memory and its storage.session copy hold the closed form beside
// the sealed envelope, and every fill, card copy and one-time code opens the one item it needs for that use only. The
// real background.ts, driven through testing/bgharness.ts; the storage.session copy is opened here with the seal's own
// key, so the test reads exactly what the worker wrote.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { askOff, signedInWorld, settle } from "./testing/bgharness.ts";
import { fromB64 } from "./crypto.ts";
import { originKeyFor } from "./serverurl.ts";
import { slotKey } from "./sessionseal.ts";
import { currentCode } from "./totp.ts";
import { closedFromCopy } from "./itemclosed.ts";

const ORIGIN = "https://vault.smith.example";
const BANK = "https://bank.example";
// Planted values: each is long enough and spelled so that it cannot turn up by chance in a key, an id or an envelope.
const BANK_PW = "kq-bank-pw-wyvern";
const SHARED_PW = "kq-shared-pw-quokka";
const CODE_KEY = "KQZXWVUTSRYXWVKQ";
const CODE_URI = `otpauth://totp/andvari?secret=${CODE_KEY}`;
const NOTE_TEXT = "kq-note-text-marmot";
const EXTRA_VALUE = "kq-unknown-field-gecko";
const PASSKEY_PRIVATE = "kq-passkey-private-heron";
const CARD_NUMBER = "4539578763621486";
const CARD_HOLDER = "Kq Holder Ibex";
const CARD_CODE = "7391";
const CARD_POSTAL = "kq-postal-lynx";
const PLANTED = [BANK_PW, SHARED_PW, CODE_KEY, NOTE_TEXT, EXTRA_VALUE, PASSKEY_PRIVATE, CARD_NUMBER, CARD_HOLDER, CARD_POSTAL];

/** Every field the closed form never keeps, by its key at any depth of a document. */
const CLOSED_KEYS = ["password", "totp", "notes", "passwordHistory", "number", "expMonth", "expYear", "securityCode", "cardholderName", "postalCode", "extra", "fileKey", "privateKey"];

async function world() {
  return signedInWorld({
    origin: ORIGIN,
    setup: ({ acct }) => {
      const v = acct.personalVaultId;
      acct.addItem(v, {
        type: "login",
        name: "bank",
        notes: NOTE_TEXT,
        extra: EXTRA_VALUE,
        login: { username: "alice", password: BANK_PW, totp: CODE_URI, uris: [BANK], passkey: { credentialId: "cred-1", rpId: "bank.example", userName: "alice", privateKey: PASSKEY_PRIVATE } },
      });
      acct.addItem(v, { type: "login", name: "forum", login: { username: "al", password: SHARED_PW, uris: ["https://forum.example"] } });
      acct.addItem(v, { type: "login", name: "shop", login: { username: "al", password: SHARED_PW, uris: ["https://shop.example"] } });
      acct.addItem(v, { type: "card", name: "everyday", card: { number: CARD_NUMBER, expMonth: "4", expYear: "2031", securityCode: CARD_CODE, cardholderName: CARD_HOLDER, postalCode: CARD_POSTAL } }, 2);
    },
  });
}

/** The worker's storage.session copy of its session, opened with the seal's key from the harness's key store. */
async function sessionCopy(wd: { session: Map<string, unknown>; idb: Map<string, Map<string, Map<string, unknown>>> }): Promise<string> {
  const ok = originKeyFor(ORIGIN);
  const rec = wd.session.get(slotKey("session", ok)) as { iv: string; ct: string } | undefined;
  assert.ok(rec, "the worker wrote its session copy");
  const kr = wd.idb.get("andvari-session-seal")?.get("kv")?.get("sealKey") as { key: CryptoKey; epoch: number } | undefined;
  assert.ok(kr, "the seal's key is in its store");
  // The copy is bound to the key's epoch; the bound below is the test's own, so the search always ends.
  for (let epoch = 0; epoch <= kr.epoch + 8; epoch++) {
    const aad = new TextEncoder().encode(JSON.stringify(["andvari/ext-session-seal", 1, "session", ok, epoch]));
    try {
      const pt = await crypto.subtle.decrypt({ name: "AES-GCM", iv: fromB64(rec.iv) as BufferSource, additionalData: aad }, kr.key, fromB64(rec.ct) as BufferSource);
      return new TextDecoder().decode(pt);
    } catch {
      /* another epoch */
    }
  }
  throw new Error("the session copy did not open under the seal's key");
}

/** Every path (a.b.c) under [v] whose key is one of [keys] and whose value is set (not "", not empty). */
function setClosedFields(v: unknown, keys: readonly string[], path = ""): string[] {
  if (Array.isArray(v)) return v.flatMap((x, i) => setClosedFields(x, keys, `${path}[${i}]`));
  if (typeof v !== "object" || v === null) return [];
  const out: string[] = [];
  for (const [k, x] of Object.entries(v)) {
    const here = path === "" ? k : `${path}.${k}`;
    if (keys.includes(k) && x !== "" && x !== undefined && x !== null && !(typeof x === "object" && Object.keys(x).length === 0)) out.push(here);
    out.push(...setClosedFields(x, keys, here));
  }
  return out;
}

/** What the session copy says about its items: no hidden field, each item closed and with its envelope. */
function assertClosedCopy(text: string, what: string): void {
  for (const p of PLANTED) assert.ok(!text.includes(p), `${what}: a planted value is in the worker's session copy`);
  const snap = JSON.parse(text) as { items: { doc: Record<string, unknown>; blob?: unknown; facts?: unknown }[] };
  assert.equal(snap.items.length, 4, `${what}: every item is held`);
  for (const it of snap.items) {
    assert.ok(closedFromCopy(it.doc as never, it.facts) !== null, `${what}: ${String(it.doc.name)} is held in its closed form, its facts beside it`);
    assert.ok(!("andvari.closed" in it.doc), `${what}: ${String(it.doc.name)} carries no mark in its text`);
    assert.equal(typeof it.blob, "string", `${what}: ${String(it.doc.name)} is held with its sealed envelope`);
    assert.deepEqual(setClosedFields(it.doc, CLOSED_KEYS), [], `${what}: ${String(it.doc.name)} keeps no hidden field`);
  }
}

test("after the unlock and a full match pass, the worker's session copy holds closed items and their envelopes only", async () => {
  const { world: wd, w } = await world();
  wd.tabs.set(7, { id: 7, url: `${BANK}/login`, active: true });
  const matched = await w.page({ type: "matches", host: "bank.example" }, 7, BANK);
  assert.deepEqual(matched.matches.map((m: { name: string }) => m.name), ["bank"]);
  assert.equal(matched.matches[0].hasTotp, true, "the list still knows that the login has a one-time code");
  const all = await w.popup({ type: "allItems" });
  assert.deepEqual(all.items.map((i: { name: string }) => i.name), ["bank", "forum", "shop"]);
  const cards = await w.popup({ type: "cardItems" });
  assert.deepEqual(cards.items, [{ itemId: cards.items[0].itemId, name: "everyday", subtitle: "Visa ••1486", hasNumber: true, hasExpiry: true, hasCvv: true, hasName: true }]);
  await settle();
  assertClosedCopy(await sessionCopy(wd), "after the unlock");
  // A pull installs the items again: still closed.
  await w.alarm("resync");
  await settle();
  assertClosedCopy(await sessionCopy(wd), "after a pull");
});

test("a fill and each card copy open the item for that use and give its values, in this worker life and the next", async () => {
  const { world: wd, w, acct } = await world();
  await askOff(w, acct.password); // the rig: this test is not about the ask before a show or copy
  wd.tabs.set(7, { id: 7, url: `${BANK}/login`, active: true });
  const bankId = (await w.page({ type: "matches", host: "bank.example" }, 7, BANK)).matches[0].itemId as string;
  const cardId = (await w.popup({ type: "cardItems" })).items[0].itemId as string;
  const check = async (lw: typeof w, what: string) => {
    const before = currentCode(CODE_URI, Date.now()).code;
    const r = await lw.page({ type: "reveal", itemId: bankId, host: "bank.example" }, 7, BANK);
    const after = currentCode(CODE_URI, Date.now()).code;
    assert.equal(r.ok, true, `${what}: ${JSON.stringify(r)}`);
    assert.equal(r.secret.username, "alice", what);
    assert.equal(r.secret.password, BANK_PW, what);
    assert.ok([before, after].includes(r.secret.totpCode), `${what}: the fill carries the current one-time code`);
    const field = async (f: string) => (await lw.popup({ type: "revealCardField", itemId: cardId, field: f })).value;
    assert.deepEqual([await field("number"), await field("expiry"), await field("name"), await field("cvv")], [CARD_NUMBER, "04/31", CARD_HOLDER, CARD_CODE], what);
  };
  await check(w, "this life");
  await settle();
  assertClosedCopy(await sessionCopy(wd), "after the fill and the copies");
  // A new worker life restores the session from its copy: the closed items open from their envelopes as before.
  const next = await wd.start();
  await check(next, "the next life");
});

test("an item sealed with the closed form's mark in its document is closed by the worker, with its own facts, in this life and the next", async () => {
  const MARKED_PW = "kq-marked-pw-tapir";
  const planted = { hasPassword: false, hasTotp: false, hasNotes: false, hasNumber: true, hasExpiry: false, hasSecurityCode: false, hasHolder: false, last4: "0000" };
  const { world: wd, w, server } = await signedInWorld({
    origin: ORIGIN,
    setup: ({ acct }) => {
      const v = acct.personalVaultId;
      acct.addItem(v, { type: "login", name: "marked", notes: NOTE_TEXT, "andvari.closed": planted, login: { username: "mal", password: MARKED_PW, totp: CODE_URI, uris: [BANK] } });
      acct.addItem(v, { type: "card", name: "marked card", "andvari.closed": planted, card: { number: CARD_NUMBER, expMonth: "4", expYear: "2031", securityCode: CARD_CODE, cardholderName: CARD_HOLDER } }, 2);
    },
  });
  wd.tabs.set(7, { id: 7, url: `${BANK}/login`, active: true });
  const look = async (lw: typeof w, what: string) => {
    const m = (await lw.page({ type: "matches", host: "bank.example" }, 7, BANK)).matches;
    assert.deepEqual(m.map((x: { name: string }) => x.name), ["marked"], what);
    assert.equal(m[0].hasTotp, true, `${what}: the fact is the item's own`);
    const cards = (await lw.popup({ type: "cardItems" })).items;
    assert.deepEqual(cards.map((c: { subtitle: string; hasExpiry: boolean; hasCvv: boolean; hasName: boolean }) => [c.subtitle, c.hasExpiry, c.hasCvv, c.hasName]), [["Visa ••1486", true, true, true]], what);
    const r = await lw.page({ type: "reveal", itemId: m[0].itemId, host: "bank.example" }, 7, BANK);
    assert.equal(r.ok, true, `${what}: ${JSON.stringify(r)}`);
    assert.equal(r.secret.password, MARKED_PW, what);
    return m[0].itemId as string;
  };
  const itemId = await look(w, "this life");
  await settle();
  const copy = await sessionCopy(wd);
  for (const p of [MARKED_PW, NOTE_TEXT, CARD_NUMBER, CARD_HOLDER, "andvari.closed"]) assert.ok(!copy.includes(p), `${p} is not in the session copy`);
  // An edit opens the item and seals it again.
  const pushes = server.pushes.length;
  assert.equal((await w.popup({ type: "linkUri", itemId, host: "login.bank.example" })).ok, true);
  assert.equal(server.pushes.length, pushes + 1, "the edit was sealed and sent");
  await settle();
  await look(await wd.start(), "the next life");
});

test("a one-time code is worked out from the item opened for it", async () => {
  const { world: wd, w, acct } = await world();
  await askOff(w, acct.password); // the rig: this test is not about the ask before a show or copy
  wd.tabs.set(7, { id: 7, url: `${BANK}/login`, active: true });
  const bankId = (await w.page({ type: "matches", host: "bank.example" }, 7, BANK)).matches[0].itemId as string;
  const before = currentCode(CODE_URI, Date.now()).code;
  const r = await w.popup({ type: "totp", itemId: bankId });
  const after = currentCode(CODE_URI, Date.now()).code;
  assert.equal(r.ok, true, JSON.stringify(r));
  assert.ok([before, after].includes(r.code));
  const none = await w.popup({ type: "totp", itemId: (await w.popup({ type: "allItems" })).items.find((i: { name: string }) => i.name === "forum").itemId });
  assert.equal(none.ok, false, "a login with no one-time code key gives none");
});

/** The reuse notice the popup shows for [tabId] after the page in it settled [typed]. */
async function reuseFor(wd: { tabs: Map<number, unknown> }, w: Awaited<ReturnType<typeof world>>["w"], tabId: number, typed: string) {
  for (const t of wd.tabs.values()) (t as { active: boolean }).active = false;
  wd.tabs.set(tabId, { id: tabId, url: "https://signup.example/", active: true });
  const asked = await w.page({ type: "passwordReuse", password: typed }, tabId, "https://signup.example");
  assert.equal(asked.ok, true);
  return w.popup({ type: "reuseNotice" });
}

test("the reuse alert counts the same logins as before, from keyed marks", async () => {
  const { world: wd, w } = await world();
  assert.deepEqual(await reuseFor(wd, w, 11, SHARED_PW), { count: 2 }, "two logins hold the shared one");
  assert.deepEqual(await reuseFor(wd, w, 12, BANK_PW), { count: 1 });
  assert.equal(await reuseFor(wd, w, 13, "kq-never-saved-pw"), null, "a password no login holds gives no notice");
});

test("the marks' key is made once per unlock, is never extractable, and a lock drops it", async () => {
  const subtle = crypto.subtle as SubtleCrypto & Record<string, unknown>;
  const made: CryptoKey[] = [];
  const signedWith: CryptoKey[] = [];
  const generateKey = subtle.generateKey.bind(subtle);
  const sign = subtle.sign.bind(subtle);
  subtle.generateKey = (async (alg: AlgorithmIdentifier & { name?: string }, ...rest: unknown[]) => {
    const k = await (generateKey as (...a: unknown[]) => Promise<CryptoKey>)(alg, ...rest);
    if (typeof alg === "object" && alg.name === "HMAC") made.push(k);
    return k;
  }) as SubtleCrypto["generateKey"];
  subtle.sign = (async (alg: AlgorithmIdentifier, key: CryptoKey, data: BufferSource) => {
    if (key.algorithm.name === "HMAC") signedWith.push(key);
    return sign(alg, key, data);
  }) as SubtleCrypto["sign"];
  try {
    const { world: wd, w, acct } = await world();
    assert.deepEqual(await reuseFor(wd, w, 11, SHARED_PW), { count: 2 });
    assert.deepEqual(await reuseFor(wd, w, 12, SHARED_PW), { count: 2 });
    assert.equal(made.length, 1, "one key for the unlock's marks");
    const first = made[0]!;
    assert.equal(first.extractable, false);
    assert.deepEqual(first.usages, ["sign"]);
    assert.ok(signedWith.length > 0 && signedWith.every((k) => k === first), "every mark of this unlock is made under its key");
    const locked = await w.popup({ type: "lock" });
    assert.notEqual(locked?.ok, false, JSON.stringify(locked));
    const again = await w.popup({ type: "unlock", email: acct.email, password: acct.password });
    assert.equal(again.ok, true, JSON.stringify(again));
    signedWith.length = 0;
    assert.deepEqual(await reuseFor(wd, w, 13, SHARED_PW), { count: 2 }, "the same answer after the lock and a new unlock");
    assert.equal(made.length, 2, "the new unlock made a new key");
    assert.notEqual(made[1], first);
    assert.ok(signedWith.length > 0 && signedWith.every((k) => k === made[1]), "nothing is marked under the key from before the lock");
  } finally {
    delete subtle.generateKey;
    delete subtle.sign;
  }
});
