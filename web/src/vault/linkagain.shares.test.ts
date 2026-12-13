import { beforeAll, describe, expect, it } from "vitest";
import { toB64 } from "../crypto/bytes";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import type { ContactRecord } from "./accountdoc";
import { ALICE, BOB, browser, contact, family, freshDb, listed, namesIn, person, type Person, FakeSyncServer } from "./fakesyncserver.testkit";
import { kemKeyOfSeed } from "./kemkey.testkit";
import { LogActionError } from "./store";

/**
 * What a share that already exists keeps when one side's contact must be linked again (no ML-KEM key in the record, or
 * one other than the key this browser marked), on the web as in core:
 *
 * 1. a vault this person shared WITH that contact keeps it as a member: no remove, its grant row stays, and the contact
 *    still reads the vault; nothing new is shared with the contact;
 * 2. a vault that contact shares is not taken as theirs: no key, no ask, nothing sent and nothing removed; once the
 *    two link again it is asked and opens after the accept;
 * 3. the contact's signed log entries stay: the vault, its items and its member list are kept, and the contact's row
 *    carries no label.
 */
function keyless(c: ContactRecord): ContactRecord {
  const r = { ...c };
  delete r.kemKey;
  delete r.pqSig;
  return r;
}

const writesFor = (server: FakeSyncServer, vaultId: string): string[] => server.writes.filter((w) => w.endsWith(`:${vaultId}`));

describe("link again keeps what was shared before", () => {
  beforeAll(async () => {
    await initSodium();
    freshDb();
  });

  for (const how of ["keyless", "swapped ML-KEM key"] as const) {
    it(`a vault shared WITH a contact who is now link again (${how}) keeps them as a member, and nothing new is shared with them`, async () => {
      const { server, alice, bob, old } = await family();
      const a: Person = alice.person;
      const b: Person = bob.person;
      const logBefore = server.logs.get(old)!.length;
      const rowBefore = server.grantRowOf(old, BOB);
      // keyless: another browser of the owner, where the contact's record has no ML-KEM key. swapped: the owner's own
      // browser now holds a mark of another ML-KEM key than the record's (the record's key was swapped after the mark).
      let there = alice;
      if (how === "keyless") {
        there = await browser(server, a, [keyless(contact(b, "Bob"))]);
      } else {
        expect(alice.shared.currency.mark(BOB, toB64(b.identity.publicKey), "confirmed", kemKeyOfSeed(randomBytes(32)))).toBe(true);
        await alice.store.sync();
      }
      expect(there.shared.contacts.list().map((e) => e.use)).toEqual(["link_again"]);
      expect(there.shared.contacts.current(BOB)).toBeNull();

      // Nothing removed: the log has no new entry, the contact's grant row is unchanged and not revoked.
      expect(listed(there.store, old)).toBe(true);
      expect(namesIn(there, old)).toEqual(["bank"]);
      expect(server.logs.get(old)!.length).toBe(logBefore);
      expect(server.grantRowOf(old, BOB)).toEqual(rowBefore);
      expect(server.grants.get(old)!.get(BOB)!.revoked).toBe(false);
      const row = there.shared.roster(old, ALICE)!.rows.find((r) => r.userId === BOB)!;
      expect([row.role, row.label]).toEqual(["writer", null]);
      // The contact still reads it.
      await bob.store.sync();
      expect(listed(bob.store, old)).toBe(true);
      expect(namesIn(bob, old)).toEqual(["bank"]);

      // Nothing new: an add of the contact is refused and sends nothing.
      const trips = await there.store.createSharedVault("Trips");
      const sent = writesFor(server, trips).length;
      const refused = await there.store.addVaultMember(trips, BOB, "reader").then(
        () => null,
        (e: unknown) => e,
      );
      expect(refused).toBeInstanceOf(LogActionError);
      expect((refused as LogActionError).outcome).toEqual({ kind: "not_allowed", reason: "link_again" });
      expect(writesFor(server, trips).length).toBe(sent);
      expect(server.grants.get(trips)!.has(BOB)).toBe(false);
    });
  }

  it("a vault a link-again contact shares is not taken as theirs and nothing is wiped; after linking again it is asked and opens", async () => {
    const server = new FakeSyncServer();
    const a = person(ALICE);
    const b = person(BOB);
    const alice = await browser(server, a, [contact(b, "Bob")]);
    const bob = await browser(server, b, [keyless(contact(a, "Alice"))]);
    await bob.store.save(null, { type: "login", name: "mine", login: { username: "b", password: "pw2" } }, []);
    expect(bob.shared.contacts.list().map((e) => e.use)).toEqual(["link_again"]);

    const v = await alice.store.createSharedVault("Trips");
    await alice.store.save(null, { type: "login", name: "map", login: { username: "a", password: "pw1" } }, [], undefined, v);
    await alice.store.addVaultMember(v, BOB, "writer");
    const row = server.grantRowOf(v, BOB);
    const sent = writesFor(server, v).length;

    await bob.store.sync();
    expect(bob.shared.outcome(v)?.kind).toBe("connect_first");
    expect(bob.account.hasVault(v)).toBe(false);
    expect(listed(bob.store, v)).toBe(false);
    expect(bob.shared.pendingAsks()).toEqual([]);
    // Nothing sent for it, its grant row untouched, and nothing of this person's own removed.
    expect(writesFor(server, v).length).toBe(sent);
    expect(server.grantRowOf(v, BOB)).toEqual(row);
    expect(server.grants.get(v)!.get(BOB)!.revoked).toBe(false);
    expect(namesIn(bob, bob.profile.personalVaultId)).toEqual(["mine"]);

    // Linking again: the record now holds the contact's ML-KEM key and this browser marks it.
    await bob.shared.accountState.update((d) => ({ ...d, contacts: new Map([...d.contacts, [ALICE, contact(a, "Alice")]]) }));
    expect(bob.shared.currency.mark(ALICE, toB64(a.identity.publicKey), "confirmed", kemKeyOfSeed(a.seed))).toBe(true);
    expect(bob.shared.contacts.current(ALICE)?.use).toBe("current");
    await bob.store.sync();
    const [ask] = bob.shared.pendingAsks();
    expect(ask).toMatchObject({ kind: "ask", vaultId: v, owner: ALICE, ownerLabel: "Alice", vaultName: "Trips" });
    expect((await bob.shared.answer(ask!, true)).kind).toBe("adopted");
    await bob.store.sync();
    expect(listed(bob.store, v)).toBe(true);
    expect(namesIn(bob, v)).toEqual(["map"]);
    expect(namesIn(bob, bob.profile.personalVaultId)).toEqual(["mine"]);
  });

  it("the entries a link-again contact signed are kept, and the contact's row carries no label", async () => {
    const { server, alice, bob, old } = await family();
    const a: Person = alice.person;
    // The control, on the browser where the owner is current: the owner's row is labelled.
    expect(bob.shared.roster(old, BOB)!.rows.find((r) => r.userId === ALICE)!.label).toBe("Alice");
    const logBefore = server.logs.get(old)!.length;

    // The member's browser now holds a mark of another ML-KEM key than the owner's record names: link again.
    expect(bob.shared.currency.mark(ALICE, toB64(a.identity.publicKey), "confirmed", kemKeyOfSeed(randomBytes(32)))).toBe(true);
    const there = bob;
    await there.store.sync();
    expect(there.shared.contacts.list().map((e) => e.use)).toEqual(["link_again"]);
    expect(listed(there.store, old)).toBe(true);
    expect(namesIn(there, old)).toEqual(["bank"]);
    const r = there.shared.roster(old, BOB)!;
    expect(r.rows.map((x) => [x.userId, x.role, x.label])).toEqual([
      [ALICE, "owner", null],
      [BOB, "writer", null],
    ]);
    expect(server.logs.get(old)!.length).toBe(logBefore);
  });
});
