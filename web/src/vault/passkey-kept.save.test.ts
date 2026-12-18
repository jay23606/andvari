// A passkey record whose private key is a blank text (empty, white space, or padding with nothing before it) cannot
// sign. On the web it is no passkey on every read. A save that would ADD such a record to an item, or CHANGE an item's
// passkey to one, is refused: nothing is sent, nothing is queued or kept on this device, and the item stays as it was.
// An editor's save of an item that ALREADY holds one drops it and saves the item, its other fields kept (the one case
// where the editor's save changes a passkey). A record with no key at all or a null key is no passkey by the shape rule
// and travels as written, as before. The refusal belongs to the outgoing save only: a removed vault's held copy, which
// re-seals what this device already holds, is made as before. Driven through the real VaultStore and fake sync server.
import { beforeAll, describe, expect, it } from "vitest";
import type { ItemDoc } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { openAskGrace } from "./askanswer.testkit";
import { BOB, family, freshDb, heldOf } from "./fakesyncserver.testkit";
import { openVaultCache } from "./idbcache";
import { passkeyKey, passkeyOf } from "./passkey-boundary";
import { BLANK_KEYS, KEPT_VALUES, P1, SHED, SHED_PW, elsewhere, holdsBlankKey, idOf, passkeyIn, shed, storedAtServer } from "./passkey-kept.testkit";
import { SEAL_REFUSAL } from "./passkeyKeptSeam";

beforeAll(async () => {
  await initSodium();
});

type Rec = Record<string, unknown>;

async function setUp() {
  freshDb();
  const cache = await openVaultCache(BOB);
  const f = await family(cache);
  await openAskGrace(f.bob.store);
  const pv = f.bob.account.personalVaultId!;
  return { ...f, pv, cache };
}
type World = Awaited<ReturnType<typeof setUp>>;

/** What this browser and the server hold of [vaultId]: names, revisions, opened documents, envelopes and the queue. */
async function holdings(f: World, vaultId: string) {
  const items = f.bob.store
    .list()
    .filter((i) => i.vaultId === vaultId)
    .map((i) => ({ name: i.doc.name, rev: i.rev, updatedAt: i.updatedAt, doc: JSON.stringify(f.bob.store.openItem(i.itemId)!.doc) }));
  const envelopes = (await f.cache.envelopes()).filter((e) => e.vaultId === vaultId).map((e) => `${e.itemId}:${e.rev}:${e.blob}`).sort();
  const atServer = [...f.server.items.values()].filter((r) => r.vaultId === vaultId).map((r) => `${r.itemId}:${r.rev}:${r.blob}`).sort();
  return { items, envelopes, atServer, queued: (await f.cache.pending()).length };
}

/** A login planted in [vaultId] as another writer sealed it (an older client for a blank key); its id, once pulled. */
async function planted(f: World, vaultId: string, doc: ItemDoc): Promise<string> {
  const id = f.bob.account.newItemId();
  elsewhere(f.server, vaultId === f.pv ? f.bob : f.alice, vaultId, id, doc);
  await f.bob.store.sync();
  expect(idOf(f.bob, vaultId, doc.name), "the planted item reached this browser").toBe(id);
  return id;
}

/** [save] is refused with the seal's refusal, nothing is sent, and [vaultId] is held as it was. */
async function refusedAndUnchanged(f: World, vaultId: string, save: () => Promise<void>): Promise<void> {
  const before = await holdings(f, vaultId);
  const writes = f.server.writes.length;
  await expect(save()).rejects.toThrow(SEAL_REFUSAL);
  expect({ sent: f.server.writes.slice(writes), now: await holdings(f, vaultId) }).toEqual({ sent: [], now: before });
}

const withPasskey = (doc: ItemDoc, passkey: unknown): ItemDoc => ({ ...doc, login: { ...(doc.login as Rec), passkey } }) as unknown as ItemDoc;

describe("on every read a blank-key record is no passkey", () => {
  for (const [what, blank] of BLANK_KEYS) {
    it(`${what}: no passkey, and no passkey key`, () => {
      expect({ record: passkeyOf(shed(blank(P1))), key: passkeyKey(shed(blank(P1))) }).toEqual({ record: null, key: null });
    });
  }

  it("control: a record with its key is a passkey; a record with no key or a null key is none, as before", () => {
    expect(passkeyOf(shed(P1))).not.toBeNull();
    for (const [what, kept] of KEPT_VALUES) expect(passkeyOf(shed(kept(P1))), what).toBeNull();
  });
});

describe("a save that would ADD a blank-key record is refused", () => {
  for (const [what, blank] of BLANK_KEYS) {
    for (const vault of ["personal", "shared"] as const) {
      it(`a new login with ${what}, into the ${vault} vault: nothing sent, nothing kept`, async () => {
        const f = await setUp();
        const vaultId = vault === "personal" ? f.pv : f.old;
        await refusedAndUnchanged(f, vaultId, () => f.bob.store.save(null, shed(blank(P1), "Dead key"), [], undefined, vaultId));
      });
    }

    it(`an edit putting ${what} on a stored login that had no passkey: nothing sent, the item stays as it was`, async () => {
      const f = await setUp();
      const id = await planted(f, f.pv, shed());
      const whole = f.bob.store.openItem(id)!.doc;
      await refusedAndUnchanged(f, f.pv, () => f.bob.store.save(id, withPasskey(whole, blank(P1)), [], undefined, f.pv));
    });
  }
});

describe("a save that would CHANGE a passkey to a blank-key record is refused", () => {
  for (const [what, blank] of BLANK_KEYS) {
    it(`a stored login's passkey changed to ${what}: nothing sent, the item keeps its passkey`, async () => {
      const f = await setUp();
      const id = await planted(f, f.pv, shed(P1));
      const whole = f.bob.store.openItem(id)!.doc;
      await refusedAndUnchanged(f, f.pv, () => f.bob.store.save(id, withPasskey(whole, blank(P1)), [], undefined, f.pv));
      expect(passkeyIn(storedAtServer(f.server, f.bob, id))).toEqual(P1);
    });
  }

  it("in the shared vault too", async () => {
    const f = await setUp();
    const id = await planted(f, f.old, shed(P1));
    const whole = f.bob.store.openItem(id)!.doc;
    await refusedAndUnchanged(f, f.old, () => f.bob.store.save(id, withPasskey(whole, BLANK_KEYS[0]![1](P1)), [], undefined, f.old));
  });

  it("a restore from history of a version holding an empty key, over a login holding its passkey: nothing sent", async () => {
    const f = await setUp();
    f.server.keepsTrash = true;
    const id = await planted(f, f.pv, shed(BLANK_KEYS[0]![1](P1)));
    elsewhere(f.server, f.bob, f.pv, id, shed(P1));
    await f.bob.store.sync();
    expect(passkeyIn(f.bob.store.openItem(id)!.doc), "the keyed passkey is the live one").toEqual(P1);
    const [version] = await f.bob.store.itemVersions(id, f.pv);
    const whole = f.bob.store.openItemVersion(id, f.pv, version!.rev)!;
    expect(holdsBlankKey(whole), "the version holds the empty key").toBe(true);
    await refusedAndUnchanged(f, f.pv, () => f.bob.store.save(id, whole, [], undefined, f.pv));
  });
});

describe("an editor's save of a login that already holds a blank-key record drops it and saves the login", () => {
  for (const [what, blank] of BLANK_KEYS) {
    for (const vault of ["personal", "shared"] as const) {
      it(`${what}, ${vault} vault: saved with no passkey field, every other field kept`, async () => {
        const f = await setUp();
        const vaultId = vault === "personal" ? f.pv : f.old;
        const id = await planted(f, vaultId, shed(blank(P1)));
        const form = f.bob.store.editItem(id)!.doc;
        await f.bob.store.save(id, { ...form, name: `${SHED} 2`, login: { ...(form.login as Rec), username: "sam.r" } } as unknown as ItemDoc, [], undefined, vaultId);
        for (const [where, doc] of [
          ["this browser", f.bob.store.openItem(id)!.doc],
          ["the server", storedAtServer(f.server, f.bob, id)],
        ] as const) {
          const login = doc.login as Rec;
          expect(
            { passkeyField: "passkey" in login, name: doc.name, username: login.username, password: login.password, uris: login.uris, notes: doc.notes, vault: f.bob.store.get(id)!.vaultId },
            where,
          ).toEqual({ passkeyField: false, name: `${SHED} 2`, username: "sam.r", password: SHED_PW, uris: ["https://example.com/"], notes: shed().notes, vault: vaultId });
        }
      });
    }
  }
});

describe("controls", () => {
  it("an edit of a login whose passkey has its key is sent, and the key is kept", async () => {
    const f = await setUp();
    const id = await planted(f, f.pv, shed(P1));
    const form = f.bob.store.editItem(id)!.doc;
    await f.bob.store.save(id, { ...form, name: `${SHED} 2` } as ItemDoc, [], undefined, f.pv);
    const there = storedAtServer(f.server, f.bob, id);
    expect({ name: there.name, passkey: passkeyIn(there) }).toEqual({ name: `${SHED} 2`, passkey: P1 });
  });

  for (const [what, kept] of KEPT_VALUES) {
    it(`a record with ${what} is saved as written, new or edited through the editor`, async () => {
      const f = await setUp();
      await f.bob.store.save(null, shed(kept(P1), "Kept value"), [], undefined, f.pv);
      const fresh = idOf(f.bob, f.pv, "Kept value");
      expect(passkeyIn(storedAtServer(f.server, f.bob, fresh))).toEqual(kept(P1));
      const id = await planted(f, f.pv, shed(kept(P1)));
      const form = f.bob.store.editItem(id)!.doc;
      await f.bob.store.save(id, { ...form, name: `${SHED} 2` } as ItemDoc, [], undefined, f.pv);
      expect(passkeyIn(storedAtServer(f.server, f.bob, id))).toEqual(kept(P1));
    });
  }

  it("a shared vault holding a login with an empty key still goes to the held copy when this member is removed", async () => {
    const f = await setUp();
    await planted(f, f.old, shed(BLANK_KEYS[0]![1](P1)));
    await f.alice.store.removeVaultMember(f.old, BOB);
    await f.bob.store.sync();
    expect(heldOf(f.bob)).toEqual([f.old]);
  });
});
