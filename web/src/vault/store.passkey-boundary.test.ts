// A login's passkey stays in the personal vault. Out of the personal vault into any other vault, a login holding one is
// refused, as a move and as a copy, before anything is written. From a shared vault into the personal vault (a copy, a
// move, "Copy all to Personal", the copies of items set aside) the login is written without the record and with no line.
// From a shared vault into another shared vault nothing changes. A passkey is a well-typed `login.passkey` record; any
// other value there is an unknown key and travels as one. Driven through the real VaultStore against a fake server.
import { beforeAll, describe, expect, it } from "vitest";
import type { ItemDoc, SyncResponse } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { openAskGrace } from "./askanswer.testkit";
import { BOB, type Browser, family, freshDb, namesIn } from "./fakesyncserver.testkit";
import { openVaultCache } from "./idbcache";

beforeAll(async () => {
  await initSodium();
});

const KEY = "MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgE_PhbalxIB7TzmK4HQbU04-_WjAEjjB3Qdo3fV4axzqhRANCAAR9nOgbIlZQ9pHoepzgaaUkREYx2IWT1lVapWWEkkax3r5B8NIpa0j4FCmAJgfEyrirgjnlGZtxQdxbJRuO2y1e";
/** The shared vectors' record, with an unknown key of its own. */
const PASSKEY = {
  credentialId: "X1yz3kOC7zdKePj0iIWgVA",
  rpId: "example.com",
  rpName: "Example",
  userHandle: "UsDL98hOkjE",
  userName: "sam@example.com",
  userDisplayName: "Sam Example",
  alg: -7,
  privateKey: KEY,
  createdAt: 1764979200000,
  "x-passkey": { kept: [1, "two", null] },
};
/** Odd values where a passkey goes: no passkey, each an unknown key that travels as written. */
const ODD: [string, unknown][] = [
  ["a string", "X1yz3kOC7zdKePj0iIWgVA"],
  ["a record whose alg is a string", { ...PASSKEY, alg: "-7" }],
  ["a record whose createdAt is past 2^53", { ...PASSKEY, createdAt: 9007199254740992 }],
];

const withPasskey = (name: string, passkey: unknown): ItemDoc =>
  ({ type: "login", name, login: { username: "sam", password: "pw-a1", uris: ["https://example.com/"], "x-login": true, passkey } }) as unknown as ItemDoc;
const loginOf = (who: Browser, vaultId: string, name: string): Record<string, unknown> | undefined => {
  const listed = who.store.list().find((i) => i.vaultId === vaultId && i.doc.name === name);
  return listed === undefined ? undefined : (who.store.openItem(listed.itemId)?.doc.login as Record<string, unknown> | undefined);
};
const outcome = (p: Promise<unknown>): Promise<string> => p.then(() => "done", (e: unknown) => (e instanceof Error ? `${e.constructor.name}:${(e as { move?: unknown }).move}` : "refused"));

async function setUp() {
  freshDb();
  const f = await family(await openVaultCache(BOB));
  await openAskGrace(f.bob.store);
  const pv = f.bob.account.personalVaultId!;
  return { ...f, pv };
}

describe("out of the personal vault: a login holding a passkey is refused before anything is written", () => {
  for (const move of [true, false]) {
    it(`as a ${move ? "move" : "copy"} into a shared vault`, async () => {
      const { server, bob, old, pv } = await setUp();
      await bob.store.save(null, withPasskey("mine", PASSKEY), [], undefined, pv);
      const mine = bob.store.list().find((i) => i.doc.name === "mine")!;
      const before = server.writes.length;
      const r = await outcome(bob.store.runGesture(bob.store.newMoveGesture(mine.itemId, old, move)));
      expect({ r, sent: server.writes.slice(before), inOld: namesIn(bob, old), inOwn: namesIn(bob, pv) }).toEqual({
        r: `PasskeyStaysPersonalError:${move}`,
        sent: [],
        inOld: ["bank"],
        inOwn: ["mine"],
      });
    });
  }

  // With no personal vault id in force (an account part-way through being restored), no road may let a passkey out. A
  // move is asked first whether its source may still be written, which such a vault may not; a copy only reads it.
  for (const none of ["", null]) {
    for (const move of [true, false]) {
      it(`as a ${move ? "move" : "copy"} into a shared vault while the personal vault id is ${JSON.stringify(none)}`, async () => {
        const { server, bob, old, pv } = await setUp();
        await bob.store.save(null, withPasskey("mine", PASSKEY), [], undefined, pv);
        const mine = bob.store.list().find((i) => i.doc.name === "mine")!;
        const gesture = bob.store.newMoveGesture(mine.itemId, old, move);
        (bob.account as unknown as { personalVaultIdValue: string | null }).personalVaultIdValue = none;
        const before = server.writes.length;
        const r = await outcome(bob.store.runGesture(gesture));
        expect({ r, sent: server.writes.slice(before), inOld: namesIn(bob, old), inOwn: namesIn(bob, pv) }).toEqual({
          r: move ? "VaultKeyNotVerifiedError:undefined" : "PasskeyStaysPersonalError:false",
          sent: [],
          inOld: ["bank"],
          inOwn: ["mine"],
        });
      });
    }
  }

  for (const [what, odd] of ODD) {
    it(`${what} is no passkey: the move goes ahead and the value travels untouched`, async () => {
      const { bob, old, pv } = await setUp();
      await bob.store.save(null, withPasskey("mine", odd), [], undefined, pv);
      const mine = bob.store.list().find((i) => i.doc.name === "mine")!;
      await bob.store.runGesture(bob.store.newMoveGesture(mine.itemId, old, true));
      expect(namesIn(bob, pv)).toEqual([]);
      expect(loginOf(bob, old, "mine")?.passkey).toEqual(odd);
    });
  }

  it("a login without one moves as before", async () => {
    const { bob, old, pv } = await setUp();
    await bob.store.save(null, { type: "login", name: "plain", login: { username: "sam" } }, [], undefined, pv);
    const plain = bob.store.list().find((i) => i.doc.name === "plain")!;
    await bob.store.runGesture(bob.store.newMoveGesture(plain.itemId, old, true));
    expect(namesIn(bob, old).sort()).toEqual(["bank", "plain"]);
  });
});

describe("from a shared vault into the personal vault: written without the record", () => {
  for (const move of [true, false]) {
    it(`a ${move ? "move" : "copy"}: the login's other fields and unknown keys stay`, async () => {
      const { alice, bob, old, pv } = await setUp();
      await alice.store.save(null, withPasskey("theirs", PASSKEY), [], undefined, old);
      await bob.store.sync();
      const theirs = bob.store.list().find((i) => i.doc.name === "theirs")!;
      expect(await outcome(bob.store.runGesture(bob.store.newMoveGesture(theirs.itemId, pv, move)))).toBe("done");
      const l = loginOf(bob, pv, "theirs");
      expect(l).toBeDefined();
      expect({ has: "passkey" in l!, user: l!.username, extra: l!["x-login"] }).toEqual({ has: false, user: "sam", extra: true });
    });
  }

  for (const [what, odd] of ODD) {
    it(`${what} is no passkey: it travels untouched`, async () => {
      const { alice, bob, old, pv } = await setUp();
      await alice.store.save(null, withPasskey("theirs", odd), [], undefined, old);
      await bob.store.sync();
      const theirs = bob.store.list().find((i) => i.doc.name === "theirs")!;
      await bob.store.runGesture(bob.store.newMoveGesture(theirs.itemId, pv, false));
      expect(loginOf(bob, pv, "theirs")?.passkey).toEqual(odd);
    });
  }

  it('"Copy all to Personal"', async () => {
    const { alice, bob, old, pv } = await setUp();
    await alice.store.save(null, withPasskey("theirs", PASSKEY), [], undefined, old);
    await bob.store.sync();
    await bob.store.copyAllToPersonal(old);
    expect(namesIn(bob, pv).sort()).toEqual(["bank", "theirs"]);
    expect("passkey" in loginOf(bob, pv, "theirs")!).toBe(false);
  });

  it("the copies of a shared vault's items set aside", async () => {
    const { server, alice, bob, old, pv } = await setUp();
    await alice.store.save(null, withPasskey("theirs", PASSKEY), [], undefined, old);
    await bob.store.sync();
    server.tamper = (r: SyncResponse, _since: number, userId: string) => (userId === BOB && r.full ? ({ ...r, items: r.items.filter((i) => i.vaultId !== old) } as SyncResponse) : r);
    server.forgetHistory();
    await bob.store.sync();
    expect(namesIn(bob, old)).toEqual([]);
    await bob.store.copySetAsideToPersonal(old);
    expect(namesIn(bob, pv).sort()).toEqual(["bank", "theirs"]);
    expect("passkey" in loginOf(bob, pv, "theirs")!).toBe(false);
  });

  it("the copies of the personal vault's own items set aside keep theirs", async () => {
    const { server, bob, pv } = await setUp();
    await bob.store.save(null, withPasskey("mine", PASSKEY), [], undefined, pv);
    await bob.store.sync();
    server.tamper = (r: SyncResponse, _since: number, userId: string) =>
      userId === BOB && r.full ? ({ ...r, items: r.items.filter((i) => i.vaultId !== pv), grants: r.grants.filter((g) => g.vaultId !== pv), vaults: r.vaults.filter((v) => v.vaultId !== pv) } as SyncResponse) : r;
    server.forgetHistory();
    await bob.store.sync();
    expect(namesIn(bob, pv)).toEqual([]);
    server.tamper = null;
    await bob.store.copySetAsideToPersonal(pv);
    const copies = bob.store.list().filter((i) => i.vaultId === pv && i.doc.name === "mine");
    expect(copies.length).toBeGreaterThan(0);
    for (const c of copies) expect((bob.store.openItem(c.itemId)!.doc.login as Record<string, unknown>).passkey).toEqual(PASSKEY);
  });
});

// The border goes by the record, not by the item's type: any item may hold a `login`, and a well-typed
// `login.passkey` on a note is a passkey as much as on a login.
const noteWith = (name: string, passkey: unknown): ItemDoc =>
  ({ type: "note", name, notes: "n-a1", login: { "x-login": true, passkey } }) as unknown as ItemDoc;

describe("a note holding a well-typed record is a passkey for the border", () => {
  for (const move of [true, false]) {
    it(`out of the personal vault: a ${move ? "move" : "copy"} into a shared vault is refused`, async () => {
      const { server, bob, old, pv } = await setUp();
      await bob.store.save(null, noteWith("mine", PASSKEY), [], undefined, pv);
      const mine = bob.store.list().find((i) => i.doc.name === "mine")!;
      const before = server.writes.length;
      const r = await outcome(bob.store.runGesture(bob.store.newMoveGesture(mine.itemId, old, move)));
      expect({ r, sent: server.writes.slice(before), inOld: namesIn(bob, old), inOwn: namesIn(bob, pv) }).toEqual({
        r: `PasskeyStaysPersonalError:${move}`,
        sent: [],
        inOld: ["bank"],
        inOwn: ["mine"],
      });
    });
  }

  it("from a shared vault into the personal vault: only login.passkey is left out", async () => {
    const { alice, bob, old, pv } = await setUp();
    await alice.store.save(null, noteWith("theirs", PASSKEY), [], undefined, old);
    await bob.store.sync();
    const theirs = bob.store.list().find((i) => i.doc.name === "theirs")!;
    expect(await outcome(bob.store.runGesture(bob.store.newMoveGesture(theirs.itemId, pv, false)))).toBe("done");
    const listed = bob.store.list().find((i) => i.vaultId === pv && i.doc.name === "theirs");
    const doc = (listed === undefined ? undefined : bob.store.openItem(listed.itemId)?.doc) as Record<string, unknown> | undefined;
    expect(doc).toBeDefined();
    expect({ type: doc!.type, notes: doc!.notes, login: doc!.login }).toEqual({ type: "note", notes: "n-a1", login: { "x-login": true } });
  });
});

describe("from a shared vault into another shared vault: untouched", () => {
  it("a move carries the record whole", async () => {
    const { alice, bob, old } = await setUp();
    await alice.store.save(null, withPasskey("theirs", PASSKEY), [], undefined, old);
    await bob.store.sync();
    const work = await bob.store.createSharedVault("Work");
    const theirs = bob.store.list().find((i) => i.doc.name === "theirs")!;
    await bob.store.runGesture(bob.store.newMoveGesture(theirs.itemId, work, true));
    expect(loginOf(bob, work, "theirs")?.passkey).toEqual(PASSKEY);
  });
});
