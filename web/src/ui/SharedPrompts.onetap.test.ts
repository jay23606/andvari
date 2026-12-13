import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { beforeAll, describe, expect, it } from "vitest";
import { memoryStorage } from "../api/devicesecret";
import { toB64, utf8 } from "../crypto/bytes";
import { boxKeypairFromSeed, randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { type AccountDocument, type ContactRecord, EMPTY_DOCUMENT, PQ_SIG_NONE } from "../vault/accountdoc";
import { ContactBook, ContactCurrency } from "../vault/contactbook";
import { kemKeyOfSeed } from "../vault/kemkey.testkit";
import type { SharedLogSession } from "../vault/sharedlogs";
import { ONE_TAP_TITLE } from "./copy";
import { SharedPrompts } from "./SharedPrompts";

/**
 * The one-tap list on a browser that did not create the account lists only the contacts one tap can make current, as
 * the apps' list does: a record with no ML-KEM key, one whose ML-KEM key differs from the one this browser marked, and
 * one whose signature place this build cannot check never appear in it; a keyed record not yet marked here does.
 * Rendered from the real contact book.
 */
const ME = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
const KEYLESS = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";
const SWAPPED = "cccccccc-cccc-4ccc-8ccc-cccccccccccc";
const KEYED = "dddddddd-dddd-4ddd-8ddd-dddddddddddd";
const NEWER = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee";

function someone(userId: string, name: string, keyed: boolean): { record: ContactRecord; seed: Uint8Array } {
  const seed = randomBytes(32);
  const record: ContactRecord = {
    userId,
    identityPub: toB64(boxKeypairFromSeed(seed).publicKey),
    label: toB64(utf8(name)),
    method: "link",
    verifiedAt: 1,
    compared: true,
    madeOn: "ffffffff-ffff-4fff-8fff-ffffffffffff",
    extra: new Map(),
  };
  return { record: keyed ? { ...record, kemKey: kemKeyOfSeed(seed), pqSig: PQ_SIG_NONE } : record, seed };
}

class State {
  constructor(public doc: AccountDocument) {}
  local() {
    return this.doc;
  }
  async update(change: (d: AccountDocument) => AccountDocument) {
    this.doc = change(this.doc);
    return { kind: "written" as const, document: this.doc };
  }
}

function session(book: ContactBook): SharedLogSession {
  return { contacts: book, pendingAsks: () => [], undecided: () => [], outcome: () => null } as unknown as SharedLogSession;
}

const render = (shared: SharedLogSession) => renderToStaticMarkup(createElement(SharedPrompts, { shared, onChanged: () => {} }));

describe("the web one-tap list", () => {
  beforeAll(async () => {
    await initSodium();
  });

  it("lists a keyed contact that is not current here, and never a link-again or needs-newer one", () => {
    const keyless = someone(KEYLESS, "Bob", false);
    const swapped = someone(SWAPPED, "Cy", true);
    const keyed = someone(KEYED, "Dee", true);
    const newer = someone(NEWER, "Eve", true);
    const currency = new ContactCurrency(memoryStorage(), ME);
    currency.setSessionHow("password");
    // This browser marked Cy under the ML-KEM key it knew; a holder of the account key then swapped that key.
    currency.mark(SWAPPED, swapped.record.identityPub, "confirmed", swapped.record.kemKey);
    currency.mark(KEYLESS, keyless.record.identityPub, "confirmed");
    const cySwapped: ContactRecord = { ...swapped.record, kemKey: kemKeyOfSeed(randomBytes(32)) };
    const eveNewer: ContactRecord = { ...newer.record, pqSig: "AAAA" };
    const state = new State({ ...EMPTY_DOCUMENT, contacts: new Map([keyless.record, cySwapped, keyed.record, eveNewer].map((r) => [r.userId, r])) });
    const book = new ContactBook(state, currency);
    // The standing each one has, read first, so the list below is the list's own doing.
    expect(Object.fromEntries(book.list().map((e) => [e.labelText, e.use]))).toEqual({ Bob: "link_again", Cy: "link_again", Dee: "not_current", Eve: "needs_newer" });
    expect(book.oneTapListDue()).toBe(true);

    const html = render(session(book));
    expect(html).toContain(ONE_TAP_TITLE.replace(/'/g, "&#x27;"));
    expect(html).toContain("Dee</label>");
    expect(html).not.toContain("Bob");
    expect(html).not.toContain("Cy");
    expect(html).not.toContain("Eve");
  });

  it("with only link-again contacts there is no one-tap list at all", () => {
    const keyless = someone(KEYLESS, "Bob", false);
    const currency = new ContactCurrency(memoryStorage(), ME);
    currency.setSessionHow("recovered");
    const book = new ContactBook(new State({ ...EMPTY_DOCUMENT, contacts: new Map([[KEYLESS, keyless.record]]) }), currency);
    expect(book.list()[0]!.use).toBe("link_again");
    const html = render(session(book));
    expect(html).not.toContain(ONE_TAP_TITLE.replace(/'/g, "&#x27;"));
    expect(html).not.toContain("Bob");
  });
});
