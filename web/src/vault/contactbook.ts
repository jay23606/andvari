import type { KeyValue } from "../api/devicesecret";
import { toHexLower } from "../crypto/bytes";
import { sha256Sync } from "../crypto/provider";
import { decodeName, fromB64Canonical, fromB64Exact, isHex64, isUuid } from "../crypto/trust/grammar";
import { type ContactRecord, kemKeyInGrammar, PQ_SIG_NONE, removeContact } from "./accountdoc";
import type { AccountStateStore } from "./accountdocstore";

/**
 * When a contact counts on this browser (design §6.9, §8.5). A contact record syncs to every device in the
 * UVK-sealed account state, but any holder of the UVK can write one (a page from a dishonest server included,
 * T-R6), so a record alone makes nothing current. On the web a contact becomes CURRENT only by the person's own
 * act in this browser:
 *
 * - (c) they confirmed it here: "New person from your *device*: *label*. Use on this device?", one tap each;
 * - (d) they confirmed the one-tap list "People you've connected with", shown once to a browser that signed in
 *   with only the password (every web session that did not create the account).
 *
 * The web never processes or answers a link and is never linked (§13), so (a) and (b) do not exist here, and the web
 * creates no contact. Only a current contact makes a grant adoptable (§3.6), is offered when adding a member to a
 * vault this account owns (§13), and gets its label shown (§3.9).
 *
 * This browser keeps `pins.confirmed = {userId, keyHash, ekHash}` in its device storage, keyed by the hex SHA-256 of the
 * contact's raw key and bound to the hex SHA-256 of its ML-KEM key, so a record for one key never makes another key
 * current, a record with no ML-KEM key is never current, and a swapped ML-KEM key must be connected again. A list that does not decode reads as
 * empty: nothing is current until confirmed again (fail closed). Behaviour twin of core `ContactCurrency` and
 * `AccountContactBook`.
 */
export type Currency = "confirmed" | "one_tap";

/** How this browser's session for the account came to be (§8.5): only a browser that registered the account skips the one-tap list. */
export type SessionHow = "registered" | "password" | "recovered";

/**
 * How one contact stands on this browser, as core's `ContactUse`. `current`: the record's keys are the ones this
 * browser marked; the only standing whose grants and labels count and that anything is shared with. `not_current`: a
 * keyed record made elsewhere (or marked before keys were bound); one tap makes it current. `link_again`: the record
 * holds no ML-KEM key, or one this browser's mark does not cover for the same identity key; only a new connect link
 * clears it. `needs_newer`: the record names a post-quantum signature key this build cannot check; kept, never used.
 */
export type ContactUse = "current" | "not_current" | "link_again" | "needs_newer";

/** [ekHash]: the hex SHA-256 of the contact's ML-KEM key this browser marked; absent on a row written before keys were bound. */
interface Stored {
  userId: string;
  keyHash: string;
  how: Currency;
  ekHash?: string;
}

/** This browser's mark of one contact: how it became current, and the hex SHA-256 of the ML-KEM key it covers (or null). */
export interface Anchor {
  readonly how: Currency;
  readonly ekHash: string | null;
}

/** The lowercase hex SHA-256 of a `b64_32` key; null when it is not one. */
export function keyHash(identityPubB64: string): string | null {
  const key = fromB64Exact(identityPubB64, 32);
  return key === null ? null : toHexLower(sha256Sync(key));
}

/** The lowercase hex SHA-256 of a record's `kemKey`; null when it is not a key FIPS 203 passes. */
export function kemHash(kemKeyB64: string): string | null {
  if (!kemKeyInGrammar(kemKeyB64)) return null;
  const ek = fromB64Canonical(kemKeyB64);
  return ek === null ? null : toHexLower(sha256Sync(ek));
}

export class ContactCurrency {
  private readonly key: string;
  private readonly oneTapKey: string;
  private readonly howKey: string;

  constructor(
    private readonly storage: KeyValue,
    userId: string,
  ) {
    this.key = `andvari.current.${userId}`;
    this.oneTapKey = `andvari.onetap.${userId}`;
    this.howKey = `andvari.how.${userId}`;
  }

  private all(): Stored[] {
    const text = this.storage.get(this.key);
    if (text === null) return [];
    try {
      const rows = JSON.parse(text) as unknown;
      if (!Array.isArray(rows)) return [];
      const out: Stored[] = [];
      for (const r of rows as Partial<Stored>[]) {
        // One malformed row empties the list: a record this browser cannot read vouches for nothing.
        if (r === null || typeof r !== "object" || typeof r.userId !== "string" || !isUuid(r.userId) || typeof r.keyHash !== "string" || !isHex64(r.keyHash)) return [];
        if (r.how !== "confirmed" && r.how !== "one_tap") return [];
        if (r.ekHash !== undefined && (typeof r.ekHash !== "string" || !isHex64(r.ekHash))) return [];
        out.push(r.ekHash === undefined ? { userId: r.userId, keyHash: r.keyHash, how: r.how } : { userId: r.userId, keyHash: r.keyHash, how: r.how, ekHash: r.ekHash });
      }
      return out;
    } catch {
      return [];
    }
  }

  private write(rows: Stored[]): void {
    if (rows.length === 0) this.storage.remove(this.key);
    else this.storage.set(this.key, JSON.stringify(rows));
  }

  /**
   * This browser's mark of [userId] under the identity key [identityPubB64], or null when there is none (or it does
   * not read). The caller compares [Anchor.ekHash] with the record's ML-KEM key; nothing here decides currency.
   */
  anchor(userId: string, identityPubB64: string): Anchor | null {
    const h = keyHash(identityPubB64);
    if (h === null) return null;
    const s = this.all().find((r) => r.userId === userId && r.keyHash === h);
    return s === undefined ? null : { how: s.how, ekHash: s.ekHash ?? null };
  }

  /**
   * How [userId] is current here under [identityPubB64] AND the ML-KEM key [kemKeyB64], or null when it is not: a
   * record with no ML-KEM key, or a mark that covers none or another one, makes nothing current.
   */
  currency(userId: string, identityPubB64: string, kemKeyB64?: string): Currency | null {
    if (kemKeyB64 === undefined) return null;
    const a = this.anchor(userId, identityPubB64);
    const ek = kemHash(kemKeyB64);
    return a !== null && a.ekHash !== null && ek !== null && a.ekHash === ek ? a.how : null;
  }

  /**
   * Marks [userId] under [identityPubB64] and the ML-KEM key [kemKeyB64], replacing any record for another key of that
   * user. Without [kemKeyB64] the mark covers the identity key alone, which makes a keyed record no more than not current.
   */
  mark(userId: string, identityPubB64: string, how: Currency, kemKeyB64?: string): boolean {
    const h = keyHash(identityPubB64);
    if (h === null || !isUuid(userId)) return false;
    const ek = kemKeyB64 === undefined ? undefined : kemHash(kemKeyB64);
    if (ek === null) return false;
    this.write([...this.all().filter((s) => s.userId !== userId), ek === undefined ? { userId, keyHash: h, how } : { userId, keyHash: h, how, ekHash: ek }]);
    return true;
  }

  drop(userId: string): void {
    this.write(this.all().filter((s) => s.userId !== userId));
  }

  oneTapShown(): boolean {
    return this.storage.get(this.oneTapKey) === "1";
  }

  setOneTapShown(): void {
    this.storage.set(this.oneTapKey, "1");
  }

  /** Recorded when the session is made (register, sign-in, kit recovery); kept across reloads of that session. */
  setSessionHow(how: SessionHow): void {
    this.storage.set(this.howKey, how);
  }

  /** A browser with no record of how its session came to be reads as password-only: the list is only a prompt. */
  sessionHow(): SessionHow {
    const h = this.storage.get(this.howKey);
    return h === "registered" || h === "recovered" ? h : "password";
  }
}

/** One contact as this browser sees it. `labelText` is the decoded name, to render as plain text only. */
export interface ContactEntry {
  readonly record: ContactRecord;
  readonly current: Currency | null;
  readonly labelText: string;
  /** How the contact stands here; [current] is set only when this is `current`. */
  readonly use: ContactUse;
}

/** The record's three keys (identity key, ML-KEM key, signature place) equal [b]'s. */
const sameKeys = (a: ContactRecord, b: ContactRecord): boolean => a.identityPub === b.identityPub && a.kemKey === b.kemKey && a.pqSig === b.pqSig;

/** A contact made on another device and not yet current here. Carries the record the person was shown. */
export interface ContactPrompt {
  readonly record: ContactRecord;
  readonly labelText: string;
}

export class ContactBook {
  constructor(
    private readonly account: Pick<AccountStateStore, "local" | "update">,
    readonly currency: ContactCurrency,
    private readonly clock: () => number = Date.now,
  ) {}

  private records(): ContactRecord[] {
    return [...this.account.local().contacts.values()].sort((a, b) => (a.userId < b.userId ? -1 : a.userId > b.userId ? 1 : 0));
  }

  /**
   * How [r] stands here, as core's `AccountContactBook.useOf`: a filled signature place is needs_newer; no usable
   * ML-KEM key is link_again; a mark of this identity key that covers another ML-KEM key is link_again (no tap clears
   * it); a mark covering exactly this ML-KEM key is current; no mark, or one written before keys were bound, is
   * not_current.
   */
  private useOf(r: ContactRecord): { use: ContactUse; how: Currency | null } {
    if (r.pqSig !== undefined && r.pqSig !== PQ_SIG_NONE) return { use: "needs_newer", how: null };
    const ek = r.kemKey === undefined ? null : kemHash(r.kemKey);
    if (ek === null) return { use: "link_again", how: null };
    const a = this.currency.anchor(r.userId, r.identityPub);
    if (a === null || a.ekHash === null) return { use: "not_current", how: null };
    return a.ekHash === ek ? { use: "current", how: a.how } : { use: "link_again", how: null };
  }

  private entry(r: ContactRecord): ContactEntry {
    const { use, how } = this.useOf(r);
    return { record: r, current: how, labelText: decodeName(r.label) ?? "", use };
  }

  list(): ContactEntry[] {
    return this.records().map((r) => this.entry(r));
  }

  /** The contact for [userId] whose key is exactly [identityPub] and is current here: the only source of a label. */
  currentFor(userId: string, identityPub: string): ContactEntry | null {
    const r = this.account.local().contacts.get(userId);
    if (!r || r.identityPub !== identityPub) return null;
    const e = this.entry(r);
    return e.use === "current" ? e : null;
  }

  /** The current contact for [userId], whatever its key: what an `add` of that person would use. */
  current(userId: string): ContactEntry | null {
    const r = this.account.local().contacts.get(userId);
    return r ? this.currentFor(userId, r.identityPub) : null;
  }

  /** True while the one-tap list is still to be shown: a browser that did not create the account, once (§8.5). */
  oneTapListDue(): boolean {
    return this.currency.sessionHow() !== "registered" && !this.currency.oneTapShown();
  }

  /**
   * Contacts made elsewhere that wait for one tap each (§6.9 (c)). While the one-tap list is due they are shown
   * there instead, all at once, so this is empty until that list was answered.
   */
  prompts(): ContactPrompt[] {
    if (this.oneTapListDue()) return [];
    return this.records()
      .filter((r) => this.useOf(r).use === "not_current")
      .map((r) => ({ record: r, labelText: decodeName(r.label) ?? "" }));
  }

  /**
   * The person confirmed [prompt] here. Refused when the record changed since it was shown (any of its keys), or does
   * not stand as not current (a link-again or needs-newer record is never confirmed by a tap).
   */
  confirmHere(prompt: ContactPrompt): boolean {
    const now = this.account.local().contacts.get(prompt.record.userId);
    if (!now || !sameKeys(now, prompt.record) || now.kemKey === undefined) return false;
    if (this.useOf(now).use !== "not_current") return false;
    return this.currency.mark(now.userId, now.identityPub, "confirmed", now.kemKey);
  }

  /** The person confirmed the one-tap list with [userIds] ticked; the rest stay not current. Shown once. */
  confirmOneTap(userIds: ReadonlySet<string>): boolean {
    if (!this.oneTapListDue()) return false;
    const contacts = this.account.local().contacts;
    for (const id of userIds) {
      const r = contacts.get(id);
      if (r && r.kemKey !== undefined && this.useOf(r).use === "not_current") this.currency.mark(r.userId, r.identityPub, "one_tap", r.kemKey);
    }
    this.currency.setOneTapShown();
    return true;
  }

  /** Removes a contact: a tombstone stamped later than the pin (§5.4), then this browser's own record of it. */
  async remove(userId: string): Promise<boolean> {
    const w = await this.account.update((doc) => removeContact(doc, userId, this.clock()));
    const ok = w.kind === "written" || w.kind === "unchanged";
    if (ok) this.currency.drop(userId);
    return ok;
  }
}
