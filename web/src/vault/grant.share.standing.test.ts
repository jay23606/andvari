import { beforeAll, describe, expect, it } from "vitest";
import * as H from "../crypto/pqseam.testkit";
import { type SodiumSpy, withSpy } from "../crypto/pqspy.testkit";
import { randomBytes } from "../crypto/provider";
import { initSodium, sodium } from "../crypto/sodium";
import { fromB64Canonical } from "../crypto/trust/grammar";
import type { ContactRecord } from "./accountdoc";
import * as S from "./pqmirror.seam.testkit";
import { A, B, C, NOW, PV_A, Server, b64, label, person, recordingStorage, snapshot, withContacts } from "./pqmirror.rig.testkit";

/**
 * Sharing a vault from the web, by how the member stands in this browser's contact book (the same cases as core's
 * grant engine and contact-standing tests):
 *
 * - a CURRENT contact (a keyed record, marked here with exactly its ML-KEM key) gets a grant sealed with the hybrid
 *   seal under purpose `grant` to its X25519 key and that ML-KEM key, with one encapsulation and no X25519-only seal;
 * - a contact to LINK AGAIN (a record with no ML-KEM key, compared or not; a record whose ML-KEM key is not the one
 *   marked here, either way round; a contact that became so after an earlier share) is refused as exactly
 *   `link_again`;
 * - a contact NOT CURRENT here (no mark; a mark from before keys were bound) is refused as `not_a_current_contact`,
 *   never `link_again`; one that uses something this build cannot check is refused;
 * - on every refusal nothing is sent, held or stored, nothing is encapsulated or sealed;
 * - a held addition is sent again only while the member stands as when it was signed; one whose member became a
 *   contact to link again, or whose key changed since, is let go and never sent; one whose grant is in the X25519-only
 *   form (made by an earlier build) is let go under its own outcome, which says whether it may have been made.
 *
 * Every refusal is read after the state it claims (the book's standing) and beside a control in the same rig.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

/** The hybrid seal's overhead over its plaintext, as spec 01 section 6.8 writes it. */
const SEAL_OVERHEAD = 1_137;

const encapsOf = (spy: SodiumSpy): number => spy.engineCallNames.filter((n) => /_enc(_deterministic)?$/.test(n)).length;

interface Owner {
  readonly server: Server;
  readonly side: ReturnType<typeof S.newSession>;
  readonly storage: ReturnType<typeof recordingStorage>;
  readonly v: string;
}

interface Pair {
  readonly a: S.Person;
  readonly b: S.Person;
  readonly c: S.Person;
}

let pair: Pair;

beforeAll(async () => {
  await initSodium();
  pair = { a: await person(A), b: await person(B), c: await person(C) };
});

const bPub = (): string => b64(pair.b.identity.publicKey);
const ekText = (p: S.Person): string => b64(p.kem.ek);

/** A's browser with [record] as its only contact, [mark] applied to its currency, and a vault "Family" it owns. */
async function owner(record: ContactRecord, mark: (o: Omit<Owner, "v">) => void): Promise<Owner> {
  const server = new Server();
  server.seedState(A, pair.a.uvk, withContacts(record));
  const acct = await S.accountOf(pair.a, PV_A, randomBytes(32));
  const storage = recordingStorage();
  const side = S.newSession(pair.a, server.wireFor(A), storage, acct.logKeyRing(), NOW);
  await side.refreshState();
  mark({ server, side, storage });
  const created = await side.logs.append(null, { kind: "create", name: "Family" });
  if (created.kind !== "appended") throw new Error(`test: create: ${created.kind}`);
  return { server, side, storage, v: created.vaultId };
}

const keyed = (ek: string, pqSig: string = S.PQ_SIG_UNUSED): ContactRecord => S.keyedRecord(pair.b, bPub(), label("Bob"), ek, pqSig);
const markKem = (ek: string) => (o: Omit<Owner, "v">): void => {
  expect(S.markWithKem(o.side.currency, B, bPub(), ek), "the mark is written").toBe(true);
};
const markIdOnly = (o: Omit<Owner, "v">): void => {
  expect(S.markIdentityOnly(o.side.currency, B, bPub()), "the identity-only mark is written").toBe(true);
};

/** An add of B to [o]'s vault, read after the book's standing, that must be refused as [reason] with nothing done. */
async function refusedAdd(o: Owner, standing: S.Standing, reason: string | null, why: string, releaseUncompared = false): Promise<void> {
  expect(S.standingOf(o.side.contacts, B), `${why}: the book stands the contact as the case says`).toBe(standing);
  const posted = o.server.posted.length;
  const before = snapshot(o.storage);
  await withSpy("real", async (spy) => {
    const out = await o.side.logs.append(o.v, { kind: "add", contactUserId: B, role: "writer", releaseUncompared });
    expect(out.kind, why).toBe("not_allowed");
    if (out.kind === "not_allowed" && reason !== null) expect(out.reason, why).toBe(reason);
    if (out.kind === "not_allowed") expect(out.reason === S.LINK_AGAIN, `${why}: link again only where the contact is to link again`).toBe(standing === "link_again");
    expect(encapsOf(spy), `${why}: no encapsulation`).toBe(0);
    expect(spy.sealTos, `${why}: no X25519-only seal in its place`).toBe(0);
    expect(spy.aeadEncrypts, `${why}: nothing encrypted`).toBe(0);
  });
  expect(o.server.posted.length, `${why}: no request was sent`).toBe(posted);
  expect(o.server.logs.get(o.v)?.length, `${why}: the log holds the genesis only`).toBe(1);
  expect(o.server.grantOf(o.v, B), `${why}: no grant row`).toBeNull();
  expect(o.side.logs.heldChange(o.v), `${why}: nothing is held to be sent later`).toBeNull();
  expect(snapshot(o.storage), `${why}: nothing was stored`).toBe(before);
}

/** The grant row B holds in [v] opens for B under purpose `grant` with both of B's keys. */
async function opensForB(o: Owner, v: string): Promise<Uint8Array> {
  const text = o.server.grantOf(v, B);
  expect(text, "a grant row").not.toBeNull();
  expect(text!.length, "within the client's cap").toBeLessThanOrEqual(S.GRANT_SEALED_MAX_CHARS);
  const blob = fromB64Canonical(text!)!;
  expect(blob[0], "the hybrid seal").toBe(0x02);
  const out = await H.open("grant", pair.b.identity.privateKey, pair.b.identity.publicKey, pair.b.kem.dk, pair.b.kem.ek, blob);
  expect(out.kind, "it opens with both of B's keys").toBe("opened");
  if (out.kind === "opened") expect(out.plaintext.length + SEAL_OVERHEAD, "the frame plus the seal's overhead").toBe(blob.length);
  return blob;
}

/** Holds an add of B to [o]'s vault: its first post fails with [error] before the server stores anything. */
async function heldAdd(o: Owner, error: ReturnType<typeof Server.lost>): Promise<string> {
  o.server.failNext = error;
  const out = await o.side.logs.append(o.v, { kind: "add", contactUserId: B, role: "writer", releaseUncompared: false });
  expect(out.kind, "the answer did not come: the addition is held").toBe("pending");
  expect(o.side.logs.heldChange(o.v)?.kind, "held as an addition").toBe("add");
  const grant = o.server.posted[o.server.posted.length - 1]?.grant;
  expect(grant, "the first post carried the grant").toBeDefined();
  expect(fromB64Canonical(grant!)![0], "sealed with the hybrid seal").toBe(0x02);
  return grant!;
}

/** Replaces the contact record of B in [o]'s account state with [record] (another device's write, synced here). */
async function replaceRecord(o: Owner, record: ContactRecord): Promise<void> {
  const w = await o.side.accountState.update((d) => ({ ...d, contacts: new Map([[B, record]]) }));
  expect(w.kind, "the account state took the record").toBe("written");
}

describe("sharing from the web, by the member's standing in the contact book", () => {
  it("aCurrentContactGetsA02GrantUnderPurposeGrantToItsAnchoredKeys_control", async () => {
    const o = await owner(keyed(ekText(pair.b)), markKem(ekText(pair.b)));
    expect(S.standingOf(o.side.contacts, B)).toBe("current");
    await withSpy("real", async (spy) => {
      const out = await o.side.logs.append(o.v, { kind: "add", contactUserId: B, role: "writer", releaseUncompared: false });
      expect(S.appended(out), `the add: ${out.kind}`).toBe(true);
      expect(encapsOf(spy), "one encapsulation, to the anchored key").toBe(1);
      expect(spy.sealTos, "no X25519-only seal beside it").toBe(0);
    });
    const blob = await opensForB(o, o.v);
    for (const other of ["recovery-copy", "recovery-answer", "device-link-outer"]) {
      const r = await H.open(other, pair.b.identity.privateKey, pair.b.identity.publicKey, pair.b.kem.dk, pair.b.kem.ek, blob);
      expect(r.kind === "refused" ? r.verdict : r.kind, `under ${other}`).toBe("UNOPENABLE");
    }
    const c = pair.c;
    const xOther = await H.open("grant", c.identity.privateKey, c.identity.publicKey, pair.b.kem.dk, pair.b.kem.ek, blob);
    expect(xOther.kind === "refused" ? xOther.verdict : xOther.kind, "another X25519 half").toBe("UNOPENABLE");
    const kOther = await H.open("grant", pair.b.identity.privateKey, pair.b.identity.publicKey, c.kem.dk, c.kem.ek, blob);
    expect(kOther.kind === "refused" ? kOther.verdict : kOther.kind, "another ML-KEM half").toBe("UNOPENABLE");
  });

  it("aKeylessContactIsLinkAgain_andNothingIsSentSealedOrStored", async () => {
    for (const compared of [true, false]) {
      const o = await owner(S.keylessRecord(pair.b, bPub(), label("Bob"), compared), markIdOnly);
      await refusedAdd(o, "link_again", S.LINK_AGAIN, `a record with no ML-KEM key (compared ${compared})`, !compared);
    }
  });

  it("aContactWhoseKemKeyIsNotTheOneMarkedHere_isLinkAgain_eitherWayRound", async () => {
    const one = await owner(keyed(ekText(pair.c)), markKem(ekText(pair.b)));
    await refusedAdd(one, "link_again", S.LINK_AGAIN, "the record names another ML-KEM key than the one marked");
    const two = await owner(keyed(ekText(pair.b)), markKem(ekText(pair.c)));
    await refusedAdd(two, "link_again", S.LINK_AGAIN, "the mark covers another ML-KEM key than the record's");
  });

  it("aContactThatBecameLinkAgainAfterAnEarlierShare_getsNothingNew_andTheEarlierShareStands", async () => {
    const o = await owner(keyed(ekText(pair.b)), markKem(ekText(pair.b)));
    expect(S.appended(await o.side.logs.append(o.v, { kind: "add", contactUserId: B, role: "writer", releaseUncompared: false })), "the first vault is shared").toBe(true);
    const first = o.server.grantOf(o.v, B);
    await opensForB(o, o.v);
    const second = await o.side.logs.append(null, { kind: "create", name: "Second" });
    if (second.kind !== "appended") throw new Error(`test: create: ${second.kind}`);
    await replaceRecord(o, keyed(ekText(pair.c)));
    expect(S.standingOf(o.side.contacts, B), "the swapped key makes the contact one to link again").toBe("link_again");
    const posted = o.server.posted.length;
    await withSpy("real", async (spy) => {
      const out = await o.side.logs.append(second.vaultId, { kind: "add", contactUserId: B, role: "writer", releaseUncompared: false });
      expect(out).toEqual({ kind: "not_allowed", reason: S.LINK_AGAIN });
      expect(encapsOf(spy) + spy.sealTos, "nothing sealed").toBe(0);
    });
    expect(o.server.posted.length, "no request was sent").toBe(posted);
    expect(o.server.grantOf(second.vaultId, B), "no grant row in the second vault").toBeNull();
    expect(o.side.logs.heldChange(second.vaultId), "nothing held").toBeNull();
    expect(o.server.grantOf(o.v, B), "the earlier share is untouched").toBe(first);
  });

  it("aContactNotCurrentHere_isRefusedAsNotCurrent_neverLinkAgain", async () => {
    const unmarked = await owner(keyed(ekText(pair.b)), () => undefined);
    await refusedAdd(unmarked, "not_current", S.NOT_CURRENT, "a keyed record never marked here");
    const idOnly = await owner(keyed(ekText(pair.b)), markIdOnly);
    await refusedAdd(idOnly, "not_current", S.NOT_CURRENT, "a keyed record under a mark from before keys were bound");
  });

  it("aContactUsingSomethingThisBuildCannotCheck_isRefused_andNothingIsSent", async () => {
    const o = await owner(keyed(ekText(pair.b), "later1"), markKem(ekText(pair.b)));
    await refusedAdd(o, "needs_newer", null, "a filled post-quantum signature place");
  });

  it("aHeldAdditionIsSentAgainWhenTheMemberStandsAsWhenItWasSigned_control", async () => {
    const o = await owner(keyed(ekText(pair.b)), markKem(ekText(pair.b)));
    await heldAdd(o, Server.lost());
    const out = await o.side.logs.retryPending();
    expect(out.map((x) => x.kind), "sent again and made").toEqual(["appended"]);
    expect(o.side.logs.heldChange(o.v), "nothing held any more").toBeNull();
    await opensForB(o, o.v);
  });

  it("aHeldAdditionToAContactThatBecameLinkAgain_isLetGo_andNeverSentAgain", async () => {
    const o = await owner(keyed(ekText(pair.b)), markKem(ekText(pair.b)));
    await heldAdd(o, Server.lost());
    await replaceRecord(o, S.keylessRecord(pair.b, bPub(), label("Bob")));
    expect(S.standingOf(o.side.contacts, B)).toBe("link_again");
    const posted = o.server.posted.length;
    await withSpy("real", async (spy) => {
      const out = await o.side.logs.retryPending();
      expect(out.length, "one held change was dealt with").toBe(1);
      expect(S.isLetGoForContact(out[0]!), `let go: ${JSON.stringify(out[0])}`).toBe(true);
      expect(encapsOf(spy) + spy.sealTos + spy.aeadEncrypts, "nothing sealed").toBe(0);
    });
    expect(o.server.posted.length, "the held addition is not sent again").toBe(posted);
    expect(o.server.grantOf(o.v, B), "no grant row").toBeNull();
    expect(o.side.logs.heldChange(o.v), "nothing is held any more").toBeNull();
    expect(o.side.logs.settledChanges().filter((s) => s.change.kind === "add").length, "the person is told").toBe(1);
  });

  it("aHeldAdditionIsLetGo_whenTheMembersKeyChangedSinceItWasSigned_evenWithTheNewKeyMarked", async () => {
    const o = await owner(keyed(ekText(pair.b)), markKem(ekText(pair.b)));
    await heldAdd(o, Server.lost());
    await replaceRecord(o, keyed(ekText(pair.c)));
    expect(S.markWithKem(o.side.currency, B, bPub(), ekText(pair.c)), "the new key is marked here").toBe(true);
    expect(S.standingOf(o.side.contacts, B), "current again, under another ML-KEM key").toBe("current");
    const posted = o.server.posted.length;
    const out = await o.side.logs.retryPending();
    expect(out.length).toBe(1);
    expect(S.isLetGoForContact(out[0]!), `let go: ${JSON.stringify(out[0])}`).toBe(true);
    expect(o.server.posted.length, "the grant sealed to the earlier key is not sent").toBe(posted);
    expect(o.server.grantOf(o.v, B)).toBeNull();
  });

  it("aHeldAdditionWhoseGrantIsInTheOldForm_isLetGoUnderItsOwnOutcome_neverSent", async () => {
    for (const [error, said] of [[Server.later(), "not_made"], [Server.lost(), "may_be_made"]] as const) {
      const o = await owner(keyed(ekText(pair.b)), markKem(ekText(pair.b)));
      const grant = await heldAdd(o, error);
      // The record an earlier build held: the same addition, its grant in the X25519-only form.
      const old = b64(Uint8Array.of(0x01, ...sodium().crypto_box_seal(randomBytes(400), pair.b.identity.publicKey)));
      const at = [...o.storage.map.entries()].filter(([, v]) => v.includes(grant));
      expect(at.length, "the held record keeps the grant in one place").toBe(1);
      o.storage.set(at[0]![0], at[0]![1].replace(grant, old));
      expect(o.side.logs.heldChange(o.v)?.kind, "still held as an addition").toBe("add");
      const posted = o.server.posted.length;
      await withSpy("real", async (spy) => {
        const out = await o.side.logs.retryPending();
        expect(out.length).toBe(1);
        expect(S.oldFormLetGo(out[0]!), `${said}: ${JSON.stringify(out[0])}`).toBe(said);
        expect(spy.sealOpens + encapsOf(spy) + spy.sealTos, "nothing opened or sealed").toBe(0);
      });
      expect(o.server.posted.length, `${said}: never sent`).toBe(posted);
      expect(o.side.logs.heldChange(o.v), `${said}: nothing held any more`).toBeNull();
      expect(o.side.logs.settledChanges().length, `${said}: the person is told`).toBe(1);
    }
  });
});
