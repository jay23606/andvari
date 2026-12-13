import { beforeAll, describe, expect, it } from "vitest";
import { memoryStorage } from "../api/devicesecret";
import { fromB64, toB64 } from "../crypto/bytes";
import { AccountKem } from "../crypto/identityf3";
import { MlKem768 } from "../crypto/mlkem";
import { initSodium } from "../crypto/sodium";
import { type AccountDocument, type ContactRecord, EMPTY_DOCUMENT, mergeDocuments } from "./accountdoc";
import { ContactBook, ContactCurrency } from "./contactbook";
import { kemKeyOfSeed } from "./kemkey.testkit";

/**
 * The web contact book stands a contact exactly as core's `ContactUse` does:
 *
 * - a record that holds no ML-KEM key is LINK AGAIN: never current, never prompted, no tap clears it;
 * - this browser's mark binds the ML-KEM key's hash as well as the identity key's, so a record whose ML-KEM key differs
 *   from the one marked (swapped by any holder of the account key) is LINK AGAIN;
 * - a mark written before keys were bound (no ML-KEM hash) leaves a keyed record NOT CURRENT: one tap clears it;
 * - a filled post-quantum signature place this build cannot check is NEEDS NEWER: kept, never current, never prompted;
 * - a keyed record beats a keyless one for the same identity key, in either order, and can then be confirmed.
 *
 * Every vault path of the session reads a contact only through `currentFor` and `current` (sharedlogs.ts: the log
 * host's isCurrentContact, currentContact and labelFor), so a contact that is not current here gets nothing new
 * shared with it (add: not_a_current_contact), its vault waits (connect_first) and its entries carry no label.
 */
const ME = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
const BOB = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";
const KEY1 = "dmn5TI1-jtERdRVMZoWG5QFr3LXPGreVJcHDayMnGio";

let EK1 = "";
let EK2 = "";

const contact = (over: Partial<ContactRecord> = {}): ContactRecord => ({
  userId: BOB, identityPub: KEY1, label: "Qm9i", method: "link", verifiedAt: 100, compared: true, madeOn: "d0000000-0000-4000-8000-000000000001", extra: new Map(), ...over,
});

class State {
  doc: AccountDocument;
  constructor(...contacts: ContactRecord[]) {
    this.doc = { ...EMPTY_DOCUMENT, contacts: new Map(contacts.map((c) => [c.userId, c])) };
  }
  set(c: ContactRecord) {
    this.doc = { ...this.doc, contacts: new Map([[c.userId, c]]) };
  }
  local() {
    return this.doc;
  }
  async update(change: (d: AccountDocument) => AccountDocument) {
    this.doc = change(this.doc);
    return { kind: "written" as const, document: this.doc };
  }
}

function book(state: State) {
  const currency = new ContactCurrency(memoryStorage(), ME);
  currency.setSessionHow("registered");
  return { currency, book: new ContactBook(state, currency) };
}

describe("link again on the web, as core's ContactUse", () => {
  beforeAll(async () => {
    await initSodium();
    EK1 = toB64((await MlKem768.keypairFromSeed(new Uint8Array(MlKem768.SEED_BYTES).fill(1))).publicKey);
    EK2 = toB64((await MlKem768.keypairFromSeed(new Uint8Array(MlKem768.SEED_BYTES).fill(2))).publicKey);
  });

  it("a keyless contact is link again: not current even under a mark of its identity key, never prompted, no tap clears it", () => {
    const state = new State(contact());
    const { currency, book: b } = book(state);
    currency.mark(BOB, KEY1, "confirmed");
    expect(b.list()[0]).toMatchObject({ use: "link_again", current: null });
    expect(currency.currency(BOB, KEY1)).toBeNull();
    expect(b.currentFor(BOB, KEY1)).toBeNull();
    expect(b.current(BOB)).toBeNull();
    expect(b.prompts()).toEqual([]);
    expect(b.confirmHere({ record: contact(), labelText: "Bob" })).toBe(false);
    expect(b.current(BOB)).toBeNull();
  });

  it("a keyless contact stays link again through the one-tap list", () => {
    const state = new State(contact());
    const currency = new ContactCurrency(memoryStorage(), ME);
    const b = new ContactBook(state, currency);
    expect(b.oneTapListDue()).toBe(true);
    expect(b.confirmOneTap(new Set([BOB]))).toBe(true);
    expect(b.current(BOB)).toBeNull();
    expect(b.list()[0]!.use).toBe("link_again");
  });

  it("a keyed contact confirmed here is current; the same record with another ML-KEM key is link again, and no tap clears it", () => {
    const state = new State(contact({ kemKey: EK1, pqSig: "none" }));
    const { currency, book: b } = book(state);
    expect(b.list()[0]!.use).toBe("not_current");
    const [prompt] = b.prompts();
    expect(b.confirmHere(prompt!)).toBe(true);
    expect(b.currentFor(BOB, KEY1)).toMatchObject({ use: "current", current: "confirmed", labelText: "Bob" });
    expect(currency.currency(BOB, KEY1, EK1)).toBe("confirmed");
    // A holder of the account key swaps the ML-KEM key under the same identity key.
    state.set(contact({ kemKey: EK2, pqSig: "none" }));
    expect(b.list()[0]).toMatchObject({ use: "link_again", current: null });
    expect(currency.currency(BOB, KEY1, EK2)).toBeNull();
    expect(b.currentFor(BOB, KEY1)).toBeNull();
    expect(b.current(BOB)).toBeNull();
    expect(b.prompts()).toEqual([]);
    expect(b.confirmHere({ record: contact({ kemKey: EK2, pqSig: "none" }), labelText: "Bob" })).toBe(false);
    expect(b.current(BOB)).toBeNull();
    // Dropping the key does not help either: keyless is link again too.
    state.set(contact());
    expect(b.current(BOB)).toBeNull();
    expect(b.list()[0]!.use).toBe("link_again");
  });

  it("a prompt shown for one ML-KEM key confirms nothing once the record holds another", () => {
    const state = new State(contact({ kemKey: EK1, pqSig: "none" }));
    const { book: b } = book(state);
    const [prompt] = b.prompts();
    state.set(contact({ kemKey: EK2, pqSig: "none" }));
    expect(b.confirmHere(prompt!)).toBe(false);
    expect(b.current(BOB)).toBeNull();
    expect(b.list()[0]!.use).toBe("not_current");
  });

  it("a mark written before keys were bound leaves a keyed record not current, and one tap makes it current", () => {
    const state = new State(contact({ kemKey: EK1, pqSig: "none" }));
    const { currency, book: b } = book(state);
    currency.mark(BOB, KEY1, "confirmed");
    expect(b.list()[0]).toMatchObject({ use: "not_current", current: null });
    expect(b.current(BOB)).toBeNull();
    const [prompt] = b.prompts();
    expect(prompt!.record.kemKey).toBe(EK1);
    expect(b.confirmHere(prompt!)).toBe(true);
    expect(b.current(BOB)).toMatchObject({ use: "current", current: "confirmed" });
  });

  it("a stored mark whose ML-KEM hash does not read vouches for nothing", () => {
    const storage = memoryStorage();
    const currency = new ContactCurrency(storage, ME);
    currency.setSessionHow("registered");
    const b = new ContactBook(new State(contact({ kemKey: EK1, pqSig: "none" })), currency);
    expect(b.confirmHere(b.prompts()[0]!)).toBe(true);
    const rows = JSON.parse(storage.get(`andvari.current.${ME}`)!) as { ekHash: string }[];
    expect(rows[0]!.ekHash).toMatch(/^[0-9a-f]{64}$/);
    storage.set(`andvari.current.${ME}`, JSON.stringify([{ ...rows[0], ekHash: "NOT HEX" }]));
    expect(b.current(BOB)).toBeNull();
    expect(currency.currency(BOB, KEY1, EK1)).toBeNull();
  });

  it("a signature place this build cannot check is needs newer: kept, never current, never prompted", () => {
    const state = new State(contact({ kemKey: EK1, pqSig: "ml-dsa-65:abc" }));
    const { currency, book: b } = book(state);
    currency.mark(BOB, KEY1, "confirmed", EK1);
    expect(b.list()[0]).toMatchObject({ use: "needs_newer", current: null });
    expect(b.current(BOB)).toBeNull();
    expect(b.prompts()).toEqual([]);
    expect(b.confirmHere({ record: contact({ kemKey: EK1, pqSig: "ml-dsa-65:abc" }), labelText: "Bob" })).toBe(false);
  });

  it("keyed beats keyless for the same identity key, in either order, and the keyed record can then be confirmed", () => {
    const keyless = { ...EMPTY_DOCUMENT, contacts: new Map([[BOB, contact({ verifiedAt: 200 })]]) };
    const keyed = { ...EMPTY_DOCUMENT, contacts: new Map([[BOB, contact({ kemKey: EK1, pqSig: "none" })]]) };
    for (const [l, s] of [[keyless, keyed], [keyed, keyless]] as const) {
      const state = new State();
      state.doc = mergeDocuments(l, s).document;
      const { book: b } = book(state);
      expect(state.doc.contacts.get(BOB)!.kemKey).toBe(EK1);
      expect(b.list()[0]!.use).toBe("not_current");
      expect(b.confirmHere(b.prompts()[0]!)).toBe(true);
      expect(b.current(BOB)).toMatchObject({ use: "current" });
    }
    // The keyless record alone, after the keyed one was confirmed here, is link again.
    const state = new State(contact({ kemKey: EK1, pqSig: "none" }));
    const { book: b } = book(state);
    b.confirmHere(b.prompts()[0]!);
    state.set(contact());
    expect(b.list()[0]!.use).toBe("link_again");
  });

  it("the fixtures' synchronous ek is the account's real ek from the identity seed", async () => {
    for (const fill of [0x11, 0x5a, 0xee]) {
      const seed = new Uint8Array(AccountKem.IDENTITY_SEED_BYTES).fill(fill);
      seed[0] = 7;
      const real = toB64((await AccountKem.fromIdentitySeed(seed)).publicKey);
      expect(kemKeyOfSeed(seed)).toBe(real);
      expect(fromB64(real).length).toBe(MlKem768.EK_BYTES);
    }
  });
});
