// A conflict copy's kept bodies, one account's beside another's (core ConflictCopyRecordSlotTest twin), over the real
// VaultStore against the fake server of conflictfiles.testkit.ts. In a browser each account keeps its records in its own
// database, one slot per copy and file. A record in this account's own slot that another account sealed is never used:
// this account's own write of the same record replaces it, and then opens as this account's. Another account's body for
// the same copy and file, kept in that account's own database, survives this account making its own, and each opens for
// its own owner only.
//
// Every case plays "winner-removed-a-file" with the lease failing to download: the copy waits with the passport's body
// kept, and each later run makes that body again from its source when none of this account's opens.
import { beforeAll, describe, expect, it } from "vitest";
import { ApiError } from "../api/client";
import { initSodium } from "../crypto/sodium";
import { toldCopyWaits } from "./conflictCopyFilesSeam";
import { type ConflictFamily, LEASE, openRow, type Played, playConflict, settle } from "./conflictfiles.testkit";
import { ALICE, BOB } from "./fakesyncserver.testkit";
import { openVaultCache, type VaultCache } from "./idbcache";

beforeAll(async () => {
  await initSodium();
});

/** What every kept body is sealed for, and the header it starts with, as the store writes them. */
const PURPOSE = "conflict-copy";
const tag = (copyId: string, newId: string): Uint8Array => new TextEncoder().encode(`conflict-copy-body|${copyId}|${newId}|`);
const startsWith = (plain: Uint8Array | null, head: Uint8Array): boolean => plain !== null && plain.length >= head.length && head.every((x, i) => plain[i] === x);

const cacheOf = (p: Played): VaultCache => (p.bob.store as unknown as { cache: VaultCache }).cache;
const givenUp = (p: Played) => p.bob.store.notices().filter((n) => (n.kind as string) === "conflict-copy-given-up");

async function waiting(): Promise<Played> {
  const p = await playConflict("winner-removed-a-file", {
    beforeSave: (f: ConflictFamily, itemId: string) => {
      const lease = (openRow(f, f.server.items.get(itemId)!).attachments ?? []).find((r) => r.name === LEASE.name)!;
      f.server.refuseDownload = (id) => (id === lease.id ? new ApiError(500, "internal", "internal") : null);
    },
  });
  await settle(p.bob);
  return p;
}

/** Bob's one kept body: its copy, its file, the record as stored and the account it is kept for. */
async function keptBody(p: Played) {
  const cache = cacheOf(p);
  const jobs = await cache.conflictCopyJobs();
  expect(jobs, "bed: one copy waits at rest").toHaveLength(1);
  const copyId = jobs[0]!.copyId;
  const bodies = await cache.conflictCopyBodies(copyId);
  expect(bodies, "bed: one body is kept (the passport's)").toHaveLength(1);
  return { cache, copyId, newId: bodies[0]!.newId, sealed: bodies[0]!.sealed, owner: bodies[0]!.owner };
}

describe("a conflict copy's kept bodies, one account's beside another's", () => {
  it("a record in this account's own slot sealed by another account is replaced by this account's own write, which then opens", async () => {
    const p = await waiting();
    const k = await keptBody(p);
    expect(k.owner, "bed: the body is kept as Bob's").toBe(BOB);
    const plain = p.bob.account.openLocalRecord(PURPOSE, k.sealed);
    expect(startsWith(plain, tag(k.copyId, k.newId)), "bed: the body opens as Bob's, for that copy and file").toBe(true);
    // The same record sealed by Alice, put in Bob's own slot.
    const foreign = p.alice.account.sealLocalRecord(PURPOSE, plain!);
    await k.cache.putConflictCopyBodies(k.copyId, [{ newId: k.newId, sealed: foreign }], BOB);
    await settle(p.bob, 1);

    const now = (await k.cache.conflictCopyBodies(k.copyId)).filter((b) => b.newId === k.newId);
    expect(now, "one record in the slot").toHaveLength(1);
    expect(now[0]!.owner, "kept as Bob's").toBe(BOB);
    expect(now[0]!.sealed, "the record Alice sealed was replaced by Bob's own write").not.toEqual(foreign);
    expect(startsWith(p.bob.account.openLocalRecord(PURPOSE, now[0]!.sealed), tag(k.copyId, k.newId)), "it opens as Bob's body, for that copy and file").toBe(true);
    expect(givenUp(p), "never given up for it").toEqual([]);
    expect(toldCopyWaits(p.bob, p.vaultId), "the copy still waits").toBe(true);
  });

  it("another account's body for the same copy and file survives this account making its own, and each opens for its own owner only", async () => {
    const p = await waiting();
    const k = await keptBody(p);
    const plain = p.bob.account.openLocalRecord(PURPOSE, k.sealed)!;
    // Alice's body for the same copy and file: the same upload-ready bytes, sealed by her, kept in her own database.
    const theirs = p.alice.account.sealLocalRecord(PURPOSE, plain);
    const aliceCache = await openVaultCache(ALICE);
    await aliceCache.putConflictCopyBodies(k.copyId, [{ newId: k.newId, sealed: theirs }], ALICE);
    // Bob's record no longer opens: his next run makes his body again.
    await k.cache.putConflictCopyBodies(k.copyId, [{ newId: k.newId, sealed: new Uint8Array(64).fill(3) }], BOB);
    await settle(p.bob, 1);

    const made = (await k.cache.conflictCopyBodies(k.copyId)).find((b) => b.newId === k.newId)!;
    expect(await aliceCache.conflictCopyBodies(k.copyId), "Alice's body survives, byte for byte").toEqual([{ newId: k.newId, sealed: theirs, owner: ALICE }]);
    expect(made.owner, "Bob's body is kept as Bob's").toBe(BOB);
    expect(startsWith(p.bob.account.openLocalRecord(PURPOSE, made.sealed), tag(k.copyId, k.newId)), "Bob made his body again, and it opens for Bob").toBe(true);
    expect(p.alice.account.openLocalRecord(PURPOSE, made.sealed), "Bob's body does not open for Alice").toBeNull();
    expect(p.alice.account.openLocalRecord(PURPOSE, theirs), "Alice's body opens for Alice, as she made it").toEqual(plain);
    expect(p.bob.account.openLocalRecord(PURPOSE, theirs), "Alice's body does not open for Bob").toBeNull();
    expect(toldCopyWaits(p.bob, p.vaultId), "Bob's copy still waits").toBe(true);
  });
});
