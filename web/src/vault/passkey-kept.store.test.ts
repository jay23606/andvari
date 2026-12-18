// The web editor never edits a login's passkey. Every save of an editor's copy takes the login's passkey from the item
// as the store holds it at the save, whatever the copy says: a passkey another device replaced while the editor was
// open is kept whole, one it removed stays removed, one it added is kept, and an unchanged one is kept as it was. The
// fields the person edited are saved. A shared vault's passkey never reaches the personal vault this way. Driven through
// the real VaultStore against the fake sync server; the other device's writes land on the server as that device seals
// them.
import { beforeAll, describe, expect, it } from "vitest";
import type { ItemDoc } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { openAskGrace } from "./askanswer.testkit";
import { BOB, family, freshDb } from "./fakesyncserver.testkit";
import { openVaultCache } from "./idbcache";
import { P1, P1_REWRITTEN, P2, SHED, SHED_PW, elsewhere, idOf, names, passkeyIn, shed, storedAtServer } from "./passkey-kept.testkit";

beforeAll(async () => {
  await initSodium();
});

type Rec = Record<string, unknown>;

async function setUp() {
  freshDb();
  const f = await family(await openVaultCache(BOB));
  await openAskGrace(f.bob.store);
  await openAskGrace(f.alice.store);
  const pv = f.bob.account.personalVaultId!;
  return { ...f, pv };
}

/** The editor's copy with the person's edits: a new name and user name, made the way the editor spreads its fields. */
function edited(form: ItemDoc): ItemDoc {
  return { ...form, name: `${SHED} 2`, login: { ...(form.login as Rec), username: "sam.r" } } as unknown as ItemDoc;
}

/** What a test reads back of the login: its passkey, name, user name and password, at the store and at the server. */
function after(f: Awaited<ReturnType<typeof setUp>>, itemId: string) {
  const here = f.bob.store.openItem(itemId)!.doc;
  const there = storedAtServer(f.server, f.bob, itemId);
  return {
    passkey: passkeyIn(here),
    passkeyAtServer: passkeyIn(there),
    name: here.name,
    username: here.login?.username,
    password: here.login?.password,
  };
}

describe("an editor save over a passkey changed elsewhere while the editor was open", () => {
  it("replaced elsewhere (a new credential id): the new passkey is kept whole and the edits are saved", async () => {
    const f = await setUp();
    await f.bob.store.save(null, shed(P1), [], undefined, f.pv);
    const id = idOf(f.bob, f.pv, SHED);
    const form = f.bob.store.editItem(id)!.doc;
    elsewhere(f.server, f.bob, f.pv, id, shed(P2));
    await f.bob.store.sync();
    expect(passkeyIn(f.bob.store.openItem(id)!.doc), "the other device's change reached this browser").toEqual(P2);
    await f.bob.store.save(id, edited(form), [], undefined, f.pv);
    expect(after(f, id)).toEqual({ passkey: P2, passkeyAtServer: P2, name: `${SHED} 2`, username: "sam.r", password: SHED_PW });
  });

  it("rewritten elsewhere under the same credential id: the stored record is kept whole, none of the copy's fields", async () => {
    const f = await setUp();
    await f.bob.store.save(null, shed(P1), [], undefined, f.pv);
    const id = idOf(f.bob, f.pv, SHED);
    const form = f.bob.store.editItem(id)!.doc;
    elsewhere(f.server, f.bob, f.pv, id, shed(P1_REWRITTEN));
    await f.bob.store.sync();
    await f.bob.store.save(id, edited(form), [], undefined, f.pv);
    expect(after(f, id)).toEqual({ passkey: P1_REWRITTEN, passkeyAtServer: P1_REWRITTEN, name: `${SHED} 2`, username: "sam.r", password: SHED_PW });
  });

  it("removed elsewhere: it stays removed, and no record of it (with or without a key) is written back", async () => {
    const f = await setUp();
    await f.bob.store.save(null, shed(P1), [], undefined, f.pv);
    const id = idOf(f.bob, f.pv, SHED);
    const form = f.bob.store.editItem(id)!.doc;
    elsewhere(f.server, f.bob, f.pv, id, shed());
    await f.bob.store.sync();
    await f.bob.store.save(id, edited(form), [], undefined, f.pv);
    expect(after(f, id)).toEqual({ passkey: undefined, passkeyAtServer: undefined, name: `${SHED} 2`, username: "sam.r", password: SHED_PW });
    expect(names(f.bob.store.openItem(id)!.doc, P1.credentialId)).toBe(false);
    expect(names(storedAtServer(f.server, f.bob, id), P1.credentialId)).toBe(false);
  });

  it("added elsewhere to a login that had none: the new passkey is kept whole", async () => {
    const f = await setUp();
    await f.bob.store.save(null, shed(), [], undefined, f.pv);
    const id = idOf(f.bob, f.pv, SHED);
    const form = f.bob.store.editItem(id)!.doc;
    elsewhere(f.server, f.bob, f.pv, id, shed(P2));
    await f.bob.store.sync();
    await f.bob.store.save(id, edited(form), [], undefined, f.pv);
    expect(after(f, id)).toEqual({ passkey: P2, passkeyAtServer: P2, name: `${SHED} 2`, username: "sam.r", password: SHED_PW });
  });

  it("control: unchanged elsewhere, the passkey is kept as it was, its key and unknown key included", async () => {
    const f = await setUp();
    await f.bob.store.save(null, shed(P1), [], undefined, f.pv);
    const id = idOf(f.bob, f.pv, SHED);
    const form = f.bob.store.editItem(id)!.doc;
    await f.bob.store.save(id, edited(form), [], undefined, f.pv);
    expect(after(f, id)).toEqual({ passkey: P1, passkeyAtServer: P1, name: `${SHED} 2`, username: "sam.r", password: SHED_PW });
  });
});

describe("whatever the editor's copy says about the passkey, the stored one is kept", () => {
  const copies: [string, (login: Rec) => Rec][] = [
    ["a key of its own under the stored credential id", (l) => ({ ...l, passkey: { ...(l.passkey as Rec), privateKey: "Zm9yZ2VkLWtleS1mcm9tLXRoZS1wYWdl" } })],
    ["another whole record", (l) => ({ ...l, passkey: P2 })],
    [
      "no passkey at all",
      (l) => {
        const out = { ...l };
        delete out.passkey;
        return out;
      },
    ],
    ["a null passkey", (l) => ({ ...l, passkey: null })],
  ];
  for (const [what, change] of copies) {
    it(`a copy holding ${what}`, async () => {
      const f = await setUp();
      await f.bob.store.save(null, shed(P1), [], undefined, f.pv);
      const id = idOf(f.bob, f.pv, SHED);
      const form = edited(f.bob.store.editItem(id)!.doc);
      const copy = { ...form, login: change(form.login as Rec) } as unknown as ItemDoc;
      await f.bob.store.save(id, copy, [], undefined, f.pv);
      expect(after(f, id)).toEqual({ passkey: P1, passkeyAtServer: P1, name: `${SHED} 2`, username: "sam.r", password: SHED_PW });
    });
  }
});

describe("a shared vault's passkey", () => {
  it("replaced by another member while this member's editor was open: kept whole in the shared vault, nothing in the personal vault", async () => {
    const f = await setUp();
    await f.alice.store.save(null, shed(P1), [], undefined, f.old);
    await f.bob.store.sync();
    const id = idOf(f.bob, f.old, SHED);
    const form = f.bob.store.editItem(id)!.doc;
    const whole = f.alice.store.openItem(id)!.doc;
    await f.alice.store.save(id, { ...whole, login: { ...(whole.login as Rec), passkey: P2 } } as unknown as ItemDoc, [], undefined, f.old);
    await f.bob.store.sync();
    expect(passkeyIn(f.bob.store.openItem(id)!.doc), "the other member's change reached this browser").toEqual(P2);
    await f.bob.store.save(id, edited(form), [], undefined, f.old);
    expect(after(f, id)).toEqual({ passkey: P2, passkeyAtServer: P2, name: `${SHED} 2`, username: "sam.r", password: SHED_PW });
    expect(f.bob.store.get(id)!.vaultId).toBe(f.old);
    const personal = f.bob.store.list().filter((i) => i.vaultId === f.pv);
    expect(personal.filter((i) => names(f.bob.store.openItem(i.itemId)!.doc, P1.credentialId) || names(f.bob.store.openItem(i.itemId)!.doc, P2.credentialId))).toEqual([]);
  });

  it("an editor's copy of a shared login saved as a new item of the personal vault carries no passkey into it", async () => {
    const f = await setUp();
    await f.alice.store.save(null, shed(P1), [], undefined, f.old);
    await f.bob.store.sync();
    const form = f.bob.store.editItem(idOf(f.bob, f.old, SHED))!.doc;
    const writesBefore = f.server.writes.length;
    // Saved or refused: either way nothing of the shared record may land in the personal vault.
    await f.bob.store.save(null, { ...form, name: "Shed copy" } as ItemDoc, [], undefined, f.pv).catch(() => undefined);
    const inPersonal = f.bob.store.list().filter((i) => i.vaultId === f.pv).map((i) => f.bob.store.openItem(i.itemId)!.doc);
    const atServer = [...f.server.items.values()].filter((r) => r.vaultId === f.pv && !r.deleted).map((r) => f.bob.account.openKeptItem(r));
    expect({
      here: inPersonal.filter((d) => passkeyIn(d) !== undefined || names(d, P1.credentialId)).map((d) => d.name),
      there: atServer.filter((d) => passkeyIn(d) !== undefined || names(d, P1.credentialId)).map((d) => d.name),
      sentToShared: f.server.writes.slice(writesBefore).filter((w) => w.includes(f.old)),
    }).toEqual({ here: [], there: [], sentToShared: [] });
  });
});

describe("control: a restore from the item's history is not an editor save", () => {
  it("the version's passkey comes back whole, with its key", async () => {
    const f = await setUp();
    f.server.keepsTrash = true;
    await f.bob.store.save(null, shed(P1), [], undefined, f.pv);
    const id = idOf(f.bob, f.pv, SHED);
    elsewhere(f.server, f.bob, f.pv, id, shed(P2));
    await f.bob.store.sync();
    const versions = await f.bob.store.itemVersions(id, f.pv);
    const v = versions.find((x) => (passkeyIn(x.doc) as Rec | undefined)?.credentialId === P1.credentialId);
    expect(v, "the version holding the first passkey is in the history").toBeDefined();
    const whole = f.bob.store.openItemVersion(id, f.pv, v!.rev)!;
    await f.bob.store.save(id, whole, [], undefined, f.pv);
    expect(after(f, id)).toEqual({ passkey: P1, passkeyAtServer: P1, name: SHED, username: "sam", password: SHED_PW });
  });
});
