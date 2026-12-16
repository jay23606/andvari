// A conflict copy of an item with files that can never be sent as it is (spec 03 §5, §9; core ConflictCopyGiveUpTest
// twin), over the real VaultStore against the fake server of conflictfiles.testkit.ts: a source file that downloads and
// does not open is counted per separate sync and, after its 3rd failed sync, the copy lands without it; a copy whose vault
// is now reader-only or gone for this account, whose record no longer opens, or whose kept version no longer opens under
// the key held for its vault, is given up once, its record and bodies removed. A fault waits. Each copy and notice
// carries its road: push (a push answer) or flagged (a flagged row with no push answer).
//
// Every push case plays "winner-removed-a-file": the losing version names the passport and the lease.
import { beforeAll, describe, expect, it } from "vitest";
import { ApiError } from "../api/client";
import type { AttachmentRef, WireItem } from "../api/types";
import { fromUtf8, toB64, utf8 } from "../crypto/bytes";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { BOB, type Browser } from "./fakesyncserver.testkit";
import { fileBodiesKept, toldCopyWaits } from "./conflictCopyFilesSeam";
import { BASE_DOC, carriesLosingText, type ConflictFamily, expectCopyLanded, LEASE, LOSING_DOC, liveRows, openRow, PASSPORT, type Played, playConflict, refFor, reopenBob, settle } from "./conflictfiles.testkit";
import { openVaultCache } from "./idbcache";

beforeAll(async () => {
  await initSodium();
});

/** A notice read loosely: the fields of this stage are read by name. */
type Loose = { kind: string; vaultId: string; road?: string; reason?: string; copyId?: string; itemName?: string; fileNames?: string[]; unopenableNames?: string[]; parkedCount?: number };
const notices = (b: Browser, kind: string): Loose[] => (b.store.notices() as unknown as Loose[]).filter((n) => n.kind === kind);
const LEFT_OUT = "conflict-copy-files-left-out";
const GIVEN_UP = "conflict-copy-given-up";
const WAITS = "conflict-copy-waits";

const fault = (): ApiError => new ApiError(500, "internal", "internal");
const gone = (): ApiError => new ApiError(403, "no_grant", "no grant");
const losingRef = (f: ConflictFamily, itemId: string, name: string): AttachmentRef => (openRow(f, f.server.items.get(itemId)!).attachments ?? []).find((r) => r.name === name)!;
const copies = (p: Played): WireItem[] => liveRows(p).filter((r) => r.itemId !== p.itemId);
const passportOnly = (): Map<string, Uint8Array> => new Map([[PASSPORT.name, PASSPORT.bytes()]]);

/** The file [id] on the server with one byte changed: it downloads whole and does not open. */
function spoil(f: ConflictFamily, id: string): void {
  const held = f.server.attachments.get(id)!;
  const body = held.body.slice();
  body[body.length - 1] = body[body.length - 1]! ^ 0x5a;
  f.server.attachments.set(id, { ...held, body });
}
const leaseFaults = (f: ConflictFamily, itemId: string): void => {
  const lease = losingRef(f, itemId, LEASE.name);
  f.server.refuseDownload = (id) => (id === lease.id ? fault() : null);
};
/**
 * Every download faults: the owner's own flagged-road copy of the item (the same copy id), made from the displaced version
 * the item's history keeps (served as the real server serves it), waits too, and never lands first.
 */
const allFault = (f: ConflictFamily): void => {
  f.server.refuseDownload = () => fault();
  f.server.keepsTrash = true;
};
const jobRecords = async () => (await openVaultCache(BOB)).conflictCopyJobs();

/** One given-up notice with [reason] and [road], the record and bodies gone, no copy, said once only. */
async function givenUpOnce(p: Played, b: Browser, reason: string, road: string | undefined, why: string): Promise<void> {
  const said = notices(b, GIVEN_UP);
  expect(said, `one notice (${why})`).toHaveLength(1);
  expect(said[0]!.reason, `its reason (${why})`).toBe(reason);
  expect(said[0]!.road, `its road (${why})`).toBe(road);
  expect(typeof said[0]!.copyId, `it names the copy (${why})`).toBe("string");
  expect(await fileBodiesKept(b), `its kept bodies are removed (${why})`).toEqual([]);
  expect(copies(p), `no copy landed (${why})`).toEqual([]);
  expect(toldCopyWaits(b, p.vaultId), `nothing is said to wait any more (${why})`).toBe(false);
  await settle(b, 2);
  expect(notices(b, GIVEN_UP), `said once (${why})`).toHaveLength(1);
  expect(copies(p), `no copy is made again later (${why})`).toEqual([]);
}

describe("a conflict copy that cannot be sent as it is", () => {
  it("lands without a file that does not open on the third failed sync, not before", async () => {
    const p = await playConflict("winner-removed-a-file", { beforeSave: (f, itemId) => spoil(f, losingRef(f, itemId, LEASE.name).id) });
    // The save's own sync is the first failed sync, the next sync the second.
    await settle(p.bob, 1);
    expect(copies(p), "no copy after two failed syncs").toEqual([]);
    expect(toldCopyWaits(p.bob, p.vaultId), "said to wait").toBe(true);
    expect(notices(p.bob, LEFT_OUT), "nothing said of a left-out file yet").toEqual([]);
    await settle(p.bob, 1);
    expectCopyLanded(p, passportOnly(), true, "third failed sync");
    const said = notices(p.bob, LEFT_OUT);
    expect(said).toHaveLength(1);
    expect(said[0]!.unopenableNames, "named as not opening").toEqual([LEASE.name]);
    expect(said[0]!.fileNames ?? [], "none the server no longer holds").toEqual([]);
    expect(said[0]!.road, "the push road").toBe("push");
    await settle(p.bob, 2);
    expect(notices(p.bob, LEFT_OUT), "said once").toHaveLength(1);
  });

  it("keeps the fail count over a reload", async () => {
    const p = await playConflict("winner-removed-a-file", { beforeSave: (f, itemId) => spoil(f, losingRef(f, itemId, LEASE.name).id) });
    await settle(p.bob, 1);
    expect(copies(p), "no copy after two failed syncs").toEqual([]);
    const bob = await reopenBob(p);
    await settle(bob, 1);
    expectCopyLanded(p, passportOnly(), true, "third failed sync, after a reload");
    expect(notices(bob, LEFT_OUT)[0]?.unopenableNames).toEqual([LEASE.name]);
  });

  it("gives one notice with both lists for a gone file and an unopenable file in one copy", async () => {
    const p = await playConflict("winner-removed-a-file", {
      beforeSave: (f, itemId) => {
        spoil(f, losingRef(f, itemId, PASSPORT.name).id);
        const lease = losingRef(f, itemId, LEASE.name);
        f.server.refuseDownload = (id) => (id === lease.id ? gone() : null);
      },
    });
    await settle(p.bob, 2);
    expect(copies(p), "the copy landed").toHaveLength(1);
    const doc = openRow(p, copies(p)[0]!);
    expect(doc.attachments ?? [], "with neither file").toEqual([]);
    expect(carriesLosingText(doc), "with its text").toBe(true);
    const said = notices(p.bob, LEFT_OUT);
    expect(said, "ONE notice").toHaveLength(1);
    expect(said[0]!.fileNames, "gone").toEqual([LEASE.name]);
    expect(said[0]!.unopenableNames, "unopenable").toEqual([PASSPORT.name]);
  });

  it("still waits on a fault and is never given up", async () => {
    const p = await playConflict("winner-removed-a-file", { beforeSave: leaseFaults });
    await settle(p.bob, 5);
    expect(copies(p)).toEqual([]);
    expect(notices(p.bob, GIVEN_UP), "never given up").toEqual([]);
    expect(await jobRecords(), "the job is kept").toHaveLength(1);
    expect(notices(p.bob, WAITS).map((n) => n.road), "said to wait, on the push road").toEqual(["push"]);
  });

  it("gives up once and removes the record when the vault is now reader-only", async () => {
    const p = await playConflict("winner-removed-a-file", { beforeSave: allFault });
    expect(await jobRecords(), "the job waits").toHaveLength(1);
    await p.alice.store.setMemberRole(p.vaultId, BOB, "reader");
    await settle(p.bob, 2);
    await givenUpOnce(p, p.bob, "reader", "push", "reader-only");
    expect(await jobRecords(), "the record is removed").toEqual([]);
    expect(notices(p.bob, GIVEN_UP)[0]!.itemName, "the item's name").toBe(BASE_DOC.name);
  });

  it("gives up once and removes the record when the vault is gone for this account", async () => {
    const p = await playConflict("winner-removed-a-file", { beforeSave: allFault });
    await p.alice.store.removeVaultMember(p.vaultId, BOB);
    await settle(p.bob, 2);
    await givenUpOnce(p, p.bob, "gone", "push", "gone");
    expect(await jobRecords(), "the record is removed").toEqual([]);
  });

  it("gives up once and removes the record when it no longer opens", async () => {
    const p = await playConflict("winner-removed-a-file", { beforeSave: leaseFaults });
    const cache = await openVaultCache(BOB);
    const [kept] = await cache.conflictCopyJobs();
    await cache.putConflictCopyJob(kept!.copyId, new Uint8Array(80).fill(7), kept!.owner);
    const bob = await reopenBob(p);
    await settle(bob, 1);
    await givenUpOnce(p, bob, "unreadable", undefined, "record unreadable");
    expect(await jobRecords(), "the record is removed").toEqual([]);
  });

  /** The job record rewritten by [change] (sealed again with Bob's own key), then Bob reloaded. */
  async function rewriteJob(p: Played, change: (row: WireItem) => WireItem): Promise<Browser> {
    const cache = await openVaultCache(BOB);
    const [kept] = await cache.conflictCopyJobs();
    const job = JSON.parse(fromUtf8(p.bob.account.openLocalRecord("conflict-copy", kept!.sealed)!)) as { row: WireItem };
    job.row = change(job.row);
    await cache.putConflictCopyJob(kept!.copyId, p.bob.account.sealLocalRecord("conflict-copy", utf8(JSON.stringify(job))), kept!.owner);
    return reopenBob(p);
  }

  it("gives up as unreadable when the kept version does not open under the key held for its vault", async () => {
    const p = await playConflict("winner-removed-a-file", { beforeSave: leaseFaults });
    const bob = await rewriteJob(p, (row) => ({ ...row, blob: toB64(randomBytes(200)) }));
    await settle(bob, 1);
    await givenUpOnce(p, bob, "unreadable", "push", "row unreadable under the held key");
  });

  it("waits when the kept version cannot be opened now (a format newer than this build)", async () => {
    const p = await playConflict("winner-removed-a-file", { beforeSave: leaseFaults });
    const bob = await rewriteJob(p, (row) => ({ ...row, formatVersion: 99 }));
    await settle(bob, 3);
    expect(notices(bob, GIVEN_UP), "not given up").toEqual([]);
    expect(await jobRecords(), "the job is kept").toHaveLength(1);
  });

  it("waits when the key for the copy's vault is not held", async () => {
    const p = await playConflict("winner-removed-a-file", { beforeSave: leaseFaults });
    p.server.refuseDownload = null;
    const bob = await reopenBob(p);
    (bob.account as unknown as { vaultKeys: Map<string, Uint8Array> }).vaultKeys.delete(p.vaultId);
    p.server.offline = true;
    await settle(bob, 2);
    expect(notices(bob, GIVEN_UP), "not given up").toEqual([]);
    expect(await jobRecords(), "the job is kept").toHaveLength(1);
  });

  it("says nothing on the flagged road for a flagged row with no push answer", async () => {
    const p = await playConflict("winner-removed-a-file", { beforeSave: allFault });
    // A second item, flagged by the server with no push answer of Bob's: its copy is the row as flagged.
    const leaseRef = refFor(LEASE);
    await p.alice.store.save(null, { ...LOSING_DOC, name: "Flagged one", attachments: [leaseRef] }, [{ id: leaseRef.id, data: LEASE.bytes() }], undefined, p.vaultId);
    await settle(p.bob, 1);
    const flaggedId = [...p.server.items.values()].find((r) => !r.deleted && r.attachmentIds.includes(leaseRef.id))!.itemId;
    p.server.items.set(flaggedId, { ...p.server.items.get(flaggedId)!, conflict: true, rev: ++p.server.rev });
    p.server.refuseDownload = () => fault();
    await settle(p.bob, 1);
    expect(notices(p.bob, WAITS).map((n) => n.road).sort(), "said to wait on the push road only: a flagged row's copy says nothing").toEqual(["push"]);
    expect(notices(p.bob, WAITS).find((n) => n.road === "push")?.parkedCount, "only the pushed item's copy waits on the push road").toBe(1);
  });
});
