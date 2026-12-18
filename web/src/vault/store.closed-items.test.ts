import nodeCrypto, { createHash } from "node:crypto";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { ApiClient } from "../api/client";
import type { ItemDoc, Mutation, PushResponse, SyncResponse, WireItem } from "../api/types";
import type { KdfParams } from "../crypto/keys";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { healthRows } from "../ui/Health";
import { duplicateClusters } from "../ui/duplicates";
import { Account } from "./account";
import { NOTES_KEPT_FOR_SEARCH, closeItemDoc, isClosedDoc } from "./itemclosed";
import { openAskGrace } from "./askanswer.testkit";
import { type ItemWire, VaultStore, type VaultItem } from "./store";
import { signedEnroll, testOperatorKey } from "../testing/signedaccount.testkit";

/**
 * The store keeps every item closed: after an unlock and a full read of the list, no hidden field of any item is held
 * in the store; one item is opened from its sealed envelope per use and nothing of it stays. Reuse, duplicates and
 * health compare keyed marks made under a key of this unlock, which a lock drops.
 */

const KDF: KdfParams = { v: 1, alg: "argon2id13", ops: 1, memBytes: 8192 };

const PW_A = "pw-a1-Zq";
const PW_B = "pw-b2-Wx";
const SEED = "JBSWY3DPEHPK3PXP";
const OLD_PW = "pw-old-9";
const NOTE_BODY = "the gate code is 4471";
const LOGIN_NOTE = "kept beside the login";
const CARD_NUMBER = "4242424242424242";
const CARD_CODE = "7373";
const HOLDER = "Robin Holder";
const POSTAL = "90210";
const PASSKEY_PRIVATE = "MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQg";
const UNKNOWN_FIELD = "an unknown field value";

const LOGIN_A: ItemDoc = {
  type: "login",
  name: "Mail",
  notes: LOGIN_NOTE,
  login: { username: "robin", password: PW_A, uris: ["https://mail.example.com"], totp: SEED, passwordHistory: [{ password: OLD_PW, retiredAt: 5 }] },
};
const LOGIN_REUSE: ItemDoc = { type: "login", name: "Forum", login: { username: "robin", password: PW_A, uris: ["https://forum.example.com"] } };
const LOGIN_B: ItemDoc = { type: "login", name: "Shop", login: { username: "robin", password: PW_B, uris: ["https://shop.example.com"] } };
const NOTE: ItemDoc = { type: "note", name: "Gate", notes: NOTE_BODY };
const CARD: ItemDoc = {
  type: "card",
  name: "Blue",
  card: { cardholderName: HOLDER, number: CARD_NUMBER, expMonth: "12", expYear: "2031", securityCode: CARD_CODE, brand: "visa", postalCode: POSTAL },
};
const PASSKEY_LOGIN = {
  type: "login",
  name: "Keys",
  login: {
    username: "robin",
    uris: ["https://keys.example.com"],
    passkey: { credentialId: "cred-1", rpId: "keys.example.com", rpName: "Keys", userHandle: "uh-1", userName: "robin", userDisplayName: "Robin", alg: -7, privateKey: PASSKEY_PRIVATE, createdAt: 9 },
  },
  hidden: { kept: UNKNOWN_FIELD },
} as unknown as ItemDoc;

const HIDDEN_VALUES = [PW_A, PW_B, SEED, OLD_PW, NOTE_BODY, LOGIN_NOTE, CARD_NUMBER, CARD_CODE, HOLDER, POSTAL, PASSKEY_PRIVATE, UNKNOWN_FIELD];

/**
 * Fixed bytes for the key the marks are made under. A random key gives random hex marks, and a short planted value
 * turns up in random hex now and then; under fixed bytes the marks are the same in every run.
 */
const MARK_KEY_BYTES = new Uint8Array(32).map((_, i) => 0xa0 + i);

/**
 * Fixed bytes for the key of the notes word index, which the account derives from its random UVK: under fixed bytes the
 * word marks are the same in every run too.
 */
const WORD_KEY_BYTES = new Uint8Array(32).map((_, i) => 0xc0 + i);

/**
 * Makes every HMAC key generation return an HMAC key imported from {@link MARK_KEY_BYTES}, with the caller's own
 * algorithm (hash and length), extractable flag and usages; every other generation goes to the real crypto.subtle.
 * Makes Account.noteWordKey, the one derivation of the notes word index key, return an HMAC-SHA-256 key imported from
 * {@link WORD_KEY_BYTES}, never extractable and for signing only, as the real derivation imports it; nothing else of
 * the account changes. The real derivation is checked against the shared vectors in notewords.vectors.test.ts.
 */
function fixMarkKey() {
  const subtle = crypto.subtle;
  const real = subtle.generateKey.bind(subtle);
  const fixed = (algorithm: AlgorithmIdentifier, extractable: boolean, usages: KeyUsage[]) => {
    if (typeof algorithm === "object" && algorithm.name.toUpperCase() === "HMAC") {
      return subtle.importKey("raw", MARK_KEY_BYTES, algorithm as HmacImportParams, extractable, usages);
    }
    return real(algorithm, extractable, usages);
  };
  const markSpy = vi.spyOn(subtle, "generateKey").mockImplementation(fixed as typeof subtle.generateKey);
  const wordSpy = vi
    .spyOn(Account.prototype, "noteWordKey")
    .mockImplementation(() => subtle.importKey("raw", WORD_KEY_BYTES, { name: "HMAC", hash: "SHA-256" }, false, ["sign"]));
  return {
    mockRestore() {
      markSpy.mockRestore();
      wordSpy.mockRestore();
    },
  };
}

/**
 * Makes crypto.randomUUID return fixed version 4 UUIDs, a new one at each call, written only in the hex letters a to f
 * (with the version digit 4 and the variant letter a in their places): an item or vault id then holds no digit run, so
 * no planted value can turn up in the ids the store keeps.
 */
function fixUuids() {
  let calls = 0;
  return vi.spyOn(crypto, "randomUUID").mockImplementation(() => {
    let n = calls++;
    let tail = "";
    for (let i = 0; i < 12; i++) {
      tail = "abcdef"[n % 6] + tail;
      n = Math.floor(n / 6);
    }
    return `aaaaaaaa-bbbb-4ccc-addd-${tail}` as ReturnType<typeof crypto.randomUUID>;
  });
}

/**
 * Makes node:crypto's randomBytes, where libsodium takes every random byte under node (keys, salts, nonces), return a
 * fixed stream: SHA-256 of a fixed seed and a running counter, so no two blocks of one case are equal. The sealed
 * envelopes the store keeps are then the same in every run, and a planted value cannot turn up in them by chance.
 */
function fixRandomBytes() {
  let block = 0;
  const stream = (size: number): Buffer => {
    const out = Buffer.alloc(size);
    for (let at = 0; at < size; at += 32) {
      createHash("sha256").update(`closed-items stream ${block++}`).digest().copy(out, at);
    }
    return out;
  };
  return vi.spyOn(nodeCrypto, "randomBytes").mockImplementation(((size: number, done?: (err: Error | null, buf: Buffer) => void) => {
    const buf = stream(size);
    if (done) {
      done(null, buf);
      return undefined;
    }
    return buf;
  }) as typeof nodeCrypto.randomBytes);
}

class FakeApi {
  queue: SyncResponse[] = [];
  rev = 1;
  async sync(): Promise<SyncResponse> {
    const resp = this.queue.shift() ?? { rev: this.rev, full: false, vaults: [], grants: [], items: [], removedGrants: [] };
    this.rev = Math.max(this.rev, resp.rev);
    return resp;
  }
  async pushMutations(mutations: Mutation[]): Promise<PushResponse> {
    return { rev: ++this.rev, results: mutations.map((m) => ({ mutationId: m.mutationId, status: "applied" as const, newItemRev: 2 })) };
  }
  asClient(): ApiClient {
    return this as unknown as ApiClient;
  }
  asWire(): ItemWire {
    return this as unknown as ItemWire;
  }
}

async function unlocked(): Promise<{ store: VaultStore; account: Account; ids: Record<string, string> }> {
  const recovery = await testOperatorKey();
  const { account } = await signedEnroll({
    inviteToken: "clsd-t1",
    email: "closed@example.com",
    displayName: "closed",
    password: "pw-enrl",
    kdfParams: KDF,
    recoveryPublicKey: recovery.publicKey,
    recoveryEk: recovery.ek, recoveryFingerprint: recovery.fp,
  });
  const vaultId = account.personalVaultId;
  const docs: Record<string, ItemDoc> = { a: LOGIN_A, reuse: LOGIN_REUSE, b: LOGIN_B, note: NOTE, card: CARD, keys: PASSKEY_LOGIN };
  const ids: Record<string, string> = {};
  const items: WireItem[] = [];
  for (const [k, doc] of Object.entries(docs)) {
    const itemId = account.newItemId();
    ids[k] = itemId;
    const up = account.encryptItem(vaultId, itemId, doc);
    items.push({ itemId, vaultId, rev: 1, createdAt: 0, updatedAt: 1, deleted: false, conflict: false, formatVersion: up.formatVersion, attachmentIds: [], blob: up.blob });
  }
  const api = new FakeApi();
  api.queue.push({ rev: 2, full: true, vaults: [], grants: [], items, removedGrants: [] });
  const store = new VaultStore(api.asClient(), account, undefined, undefined, api.asWire());
  await store.sync();
  return { store, account, ids };
}

/** Everything the store holds of its items, as text: each kept field, at any depth. */
function heldText(store: VaultStore): string {
  const held = store as unknown as { itemsById: Map<string, VaultItem> };
  return JSON.stringify([...held.itemsById.values()]) + JSON.stringify(store.list());
}

describe("the store keeps items closed", () => {
  beforeAll(async () => {
    await initSodium();
  });

  let markKeySpy: ReturnType<typeof fixMarkKey> | null = null;
  let uuidSpy: ReturnType<typeof fixUuids> | null = null;
  let bytesSpy: ReturnType<typeof fixRandomBytes> | null = null;
  beforeEach(() => {
    markKeySpy = fixMarkKey();
    uuidSpy = fixUuids();
    bytesSpy = fixRandomBytes();
  });
  afterEach(() => {
    markKeySpy?.mockRestore();
    markKeySpy = null;
    uuidSpy?.mockRestore();
    uuidSpy = null;
    bytesSpy?.mockRestore();
    bytesSpy = null;
  });

  it("after unlock and a full list read, no hidden field of any item is in the store", async () => {
    const { store } = await unlocked();
    const listed = store.list();
    expect(listed.map((it) => it.doc.name).sort()).toEqual(["Blue", "Forum", "Gate", "Keys", "Mail", "Shop"]);
    for (const it of listed) store.get(it.itemId);
    const text = heldText(store);
    for (const v of HIDDEN_VALUES) expect(text.includes(v), v).toBe(false);
    expect(NOTES_KEPT_FOR_SEARCH).toBe(false);
  });

  it("keeps what the list, search, sort, icons and fill matching read", async () => {
    const { store, ids } = await unlocked();
    const mail = store.get(ids.a!)!.doc;
    expect(isClosedDoc(mail)).toBe(true);
    expect(mail.login?.username).toBe("robin");
    expect(mail.login?.uris).toEqual(["https://mail.example.com"]);
    const keys = store.get(ids.keys!)!.doc as unknown as { login: { passkey: Record<string, unknown> } };
    expect(keys.login.passkey.rpId).toBe("keys.example.com");
    expect(keys.login.passkey.privateKey).toBe("");
  });

  it("the opening point gives the right values and keeps nothing", async () => {
    const { store, ids } = await unlocked();
    await openAskGrace(store);
    const mail = store.openItem(ids.a!)!.doc;
    expect(mail.login?.password).toBe(PW_A);
    expect(mail.login?.totp).toBe(SEED);
    expect(mail.login?.passwordHistory?.[0]?.password).toBe(OLD_PW);
    expect(mail.notes).toBe(LOGIN_NOTE);
    const card = store.openItem(ids.card!)!.doc;
    expect(card.card?.number).toBe(CARD_NUMBER);
    expect(card.card?.securityCode).toBe(CARD_CODE);
    expect(store.openItem(ids.note!)!.doc.notes).toBe(NOTE_BODY);
    const keys = store.openItem(ids.keys!)!.doc as unknown as { hidden: { kept: string } };
    expect(keys.hidden.kept).toBe(UNKNOWN_FIELD);
    const text = heldText(store);
    for (const v of HIDDEN_VALUES) expect(text.includes(v), v).toBe(false);
  });

  it("an edit through the opened document saves the whole item, and the store keeps it closed", async () => {
    const { store, ids } = await unlocked();
    await openAskGrace(store);
    const opened = store.openItem(ids.b!)!;
    await store.save(ids.b!, { ...opened.doc, name: "Shop 2" }, [], undefined, opened.vaultId);
    expect(store.get(ids.b!)!.doc.name).toBe("Shop 2");
    expect(store.openItem(ids.b!)!.doc.login?.password).toBe(PW_B);
    expect(heldText(store).includes(PW_B)).toBe(false);
  });

  it("reuse, duplicates and health give the same answers from keyed marks as from whole items", async () => {
    const { store } = await unlocked();
    await openAskGrace(store);
    const whole = store.list().map((it) => store.openItem(it.itemId)!);
    const marks = await store.itemMarks();
    const fromMarks = healthRows(store.list(), marks).map((r) => [r.itemId, r.reused, r.strength, r.hasTotp]);
    const fromWhole = healthRows(whole).map((r) => [r.itemId, r.reused, r.strength, r.hasTotp]);
    expect(fromMarks).toEqual(fromWhole);
    const role = () => "owner";
    const clusters = (cs: ReturnType<typeof duplicateClusters>) => cs.map((c) => [c.kind, c.members.map((m) => m.itemId)]);
    expect(clusters(duplicateClusters(store.list(), role, marks))).toEqual(clusters(duplicateClusters(whole, role)));
    for (const m of marks.values()) for (const v of HIDDEN_VALUES) expect(JSON.stringify(m).includes(v), v).toBe(false);
  });

  it("a lock drops the key the marks are made under", async () => {
    const { store } = await unlocked();
    await store.itemMarks();
    const held = store as unknown as { markKey: CryptoKey | null };
    expect(held.markKey).not.toBeNull();
    expect(held.markKey!.extractable).toBe(false);
    store.close();
    expect(held.markKey).toBeNull();
    await expect(store.itemMarks()).rejects.toThrow();
  });

  it("notes are found by whole words through the keyed index; a part of a word is not; nothing of the text is kept", async () => {
    const { store, ids } = await unlocked();
    expect([...(await store.noteSearch("gate CODE"))]).toEqual([ids.note]);
    expect([...(await store.noteSearch("kept beside"))]).toEqual([ids.a]);
    expect((await store.noteSearch("gat")).size).toBe(0);
    expect((await store.noteSearch("447")).size).toBe(0);
    expect((await store.noteSearch("gate missing")).size).toBe(0);
    const held = store as unknown as { marksById: Map<string, unknown> };
    const text = heldText(store) + JSON.stringify([...held.marksById.values()]);
    for (const w of ["gate", "code", "4471", "kept", "beside"]) expect(text.includes(w), w).toBe(false);
  });

  it("a lock drops the word index and its key", async () => {
    const { store } = await unlocked();
    await store.noteSearch("gate");
    const held = store as unknown as { wordKey: CryptoKey | null; marksById: Map<string, unknown> };
    expect(held.wordKey).not.toBeNull();
    expect(held.wordKey!.extractable).toBe(false);
    store.close();
    expect(held.wordKey).toBeNull();
    expect(held.marksById.size).toBe(0);
    await expect(store.noteSearch("gate")).rejects.toThrow();
  });

  it("a closed form is never sealed over the item it stands for", async () => {
    const { account } = await unlocked();
    const closed = closeItemDoc(LOGIN_A);
    expect(() => account.encryptItem(account.personalVaultId, account.newItemId(), closed)).toThrow();
  });
});
