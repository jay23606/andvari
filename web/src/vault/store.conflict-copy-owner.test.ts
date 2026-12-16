// Each record kept at rest for a conflict copy (its job row and each of its body rows) names its owner account in the
// clear beside the seal, and the seal's associated data names that account, so a swapped owner does not open (core
// ConflictCopyOwnerTest and KeptBodiesAtRestTest twin). Only a record of THIS account that does not open is given up:
// once, removed with its bodies, one notice. A record of another account, one that names no owner (kept before owners
// were named), and one whose owner was swapped are left as they are: never opened as given up, never removed, never
// counted as this account's.
//
// Every case plays "winner-removed-a-file" with the lease failing to download: Bob's copy waits with the passport's body kept.
import { beforeAll, describe, expect, it } from "vitest";
import { ApiError } from "../api/client";
import type { AttachmentRef } from "../api/types";
import { utf8 } from "../crypto/bytes";
import { initSodium } from "../crypto/sodium";
import { ALICE, BOB, type Browser } from "./fakesyncserver.testkit";
import { toldCopyWaits } from "./conflictCopyFilesSeam";
import { type ConflictFamily, LEASE, openRow, type Played, playConflict, reopenBob, settle } from "./conflictfiles.testkit";
import { type KeptConflictBody, type KeptConflictCopy, openVaultCache, readWaiting } from "./idbcache";

beforeAll(async () => {
  await initSodium();
});

const GIVEN_UP = "conflict-copy-given-up";
const givenUp = (b: Browser): { kind: string; reason?: string }[] => (b.store.notices() as unknown as { kind: string; reason?: string }[]).filter((n) => n.kind === GIVEN_UP);
const fault = (): ApiError => new ApiError(500, "internal", "internal");
const losingRef = (f: ConflictFamily, itemId: string, name: string): AttachmentRef => (openRow(f, f.server.items.get(itemId)!).attachments ?? []).find((r) => r.name === name)!;
const leaseFaults = (f: ConflictFamily, itemId: string): void => {
  const lease = losingRef(f, itemId, LEASE.name);
  f.server.refuseDownload = (id) => (id === lease.id ? fault() : null);
};
const waiting = (): Promise<Played> => playConflict("winner-removed-a-file", { beforeSave: leaseFaults });

/** Bob's kept rows as stored: every job row, and the body rows of each copy id in [also] and of each job. */
async function kept(also: string[] = []): Promise<{ jobs: KeptConflictCopy[]; bodies: KeptConflictBody[] }> {
  const cache = await openVaultCache(BOB);
  const jobs = await cache.conflictCopyJobs();
  const bodies: KeptConflictBody[] = [];
  for (const copyId of new Set([...jobs.map((j) => j.copyId), ...also])) bodies.push(...(await cache.conflictCopyBodies(copyId)));
  return { jobs, bodies };
}

/** How many conflict copies Bob's store counts as his changes not sent: its count less his queue's rows. */
async function copiesCounted(b: Browser): Promise<number> {
  const cache = await openVaultCache(BOB);
  const queue = (await cache.pending()).length + (await cache.stagedDenied()).length;
  return (await b.store.queuedMutationCount()) - queue;
}

async function copiesAtRest(): Promise<number> {
  const w = await readWaiting(BOB);
  return w.kind === "read" ? w.conflictCopies : -1;
}

/** Bob reloaded, the server answering nothing: only what the reload does is judged. */
async function reopenOffline(p: Played): Promise<Browser> {
  p.server.refuseDownload = null;
  p.server.offline = true;
  const bob = await reopenBob(p);
  await settle(bob, 1);
  return bob;
}

/** The rows as they were, nothing resumed, nothing said, nothing counted. */
async function leftAlone(p: Played, bob: Browser, before: Awaited<ReturnType<typeof kept>>, why: string): Promise<void> {
  expect(await kept(), `the rows stay as they were (${why})`).toEqual(before);
  expect(toldCopyWaits(bob, p.vaultId), `nothing resumed from them (${why})`).toBe(false);
  expect(givenUp(bob), `never given up (${why})`).toEqual([]);
  expect(await copiesCounted(bob), `never counted as this account's (${why})`).toBe(0);
  expect(await copiesAtRest(), `never counted at rest as this account's (${why})`).toBe(0);
}

describe("a kept conflict copy record names its owner", () => {
  it("is written naming this account, beside a seal that opens only as this account's", async () => {
    const p = await waiting();
    const { jobs, bodies } = await kept();
    expect(jobs, "one job kept").toHaveLength(1);
    expect(bodies.length, "a body kept").toBeGreaterThan(0);
    for (const r of [...jobs, ...bodies]) {
      expect(r.owner, "the owner beside it").toBe(BOB);
      expect(p.bob.account.openLocalRecord("conflict-copy", r.sealed), "opens as Bob's").not.toBeNull();
      expect(p.alice.account.openLocalRecord("conflict-copy", r.sealed), "never as another account's").toBeNull();
    }
    expect(await copiesAtRest(), "counted as Bob's").toBe(1);
  });

  it("gives up a damaged record of this account once, removed with its bodies", async () => {
    const p = await waiting();
    const cache = await openVaultCache(BOB);
    const [job] = await cache.conflictCopyJobs();
    expect((await cache.conflictCopyBodies(job!.copyId)).length, "bed: a body is kept").toBeGreaterThan(0);
    await cache.putConflictCopyJob(job!.copyId, new Uint8Array(80).fill(7), job!.owner);
    const bob = await reopenBob(p);
    await settle(bob, 1);
    const said = givenUp(bob);
    expect(said, "one notice").toHaveLength(1);
    expect(said[0]!.reason).toBe("unreadable");
    expect(await kept([job!.copyId]), "the record and its bodies are removed").toEqual({ jobs: [], bodies: [] });
    expect(await copiesAtRest()).toBe(0);
    await settle(bob, 2);
    expect(givenUp(bob), "said once").toHaveLength(1);
  });

  it("leaves another account's waiting job and bodies untouched, and never counts them", async () => {
    const p = await waiting();
    const cache = await openVaultCache(BOB);
    const [mine] = await cache.conflictCopyJobs();
    // Alice's own job and body for a copy of hers, sealed with her key and naming her, in Bob's copy beside his.
    const theirs = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee";
    const sealedJob = p.alice.account.sealLocalRecord("conflict-copy", utf8(JSON.stringify({ copyId: theirs })));
    const sealedBody = p.alice.account.sealLocalRecord("conflict-copy", utf8("a body of hers"));
    await cache.putConflictCopyJob(theirs, sealedJob, ALICE);
    await cache.putConflictCopyBodies(theirs, [{ newId: "ffffffff-ffff-4fff-8fff-ffffffffffff", sealed: sealedBody }], ALICE);
    const foreign = async () => {
      const k = await kept([theirs]);
      return { jobs: k.jobs.filter((r) => r.owner === ALICE), bodies: k.bodies.filter((r) => r.owner === ALICE) };
    };
    const before = await foreign();
    expect(before.jobs, "bed: her record is kept").toHaveLength(1);
    const bob = await reopenBob(p);
    await settle(bob, 1);
    expect(await foreign(), "her job and body stay as they were").toEqual(before);
    expect(givenUp(bob), "never given up").toEqual([]);
    expect(toldCopyWaits(bob, p.vaultId), "Bob's own copy still waits").toBe(true);
    expect(await copiesCounted(bob), "only Bob's copy is counted").toBe(1);
    expect(await copiesAtRest(), "only Bob's copy is counted at rest").toBe(1);
    expect((await kept()).jobs.map((j) => j.copyId).sort(), "both records are kept").toEqual([mine!.copyId, theirs].sort());
  });

  it("leaves a record that names no owner alone", async () => {
    const p = await waiting();
    const cache = await openVaultCache(BOB);
    // The rows as a build before owners were named kept them: the same seals, no owner beside them.
    const { jobs, bodies } = await kept();
    for (const j of jobs) {
      await cache.putConflictCopyJob(j.copyId, j.sealed);
      await cache.putConflictCopyBodies(j.copyId, (await cache.conflictCopyBodies(j.copyId)).map((b) => ({ newId: b.newId, sealed: b.sealed })));
    }
    const before = await kept();
    expect(before.jobs.map((j) => j.owner), "bed: no owner").toEqual([undefined]);
    expect(before.bodies.map((b) => b.owner), "bed: no owner").toEqual(bodies.map(() => undefined));
    const bob = await reopenOffline(p);
    await leftAlone(p, bob, before, "no owner");
  });

  it("leaves a record whose owner was swapped alone: it does not open as the swapped account's", async () => {
    const p = await waiting();
    const cache = await openVaultCache(BOB);
    const [job] = await cache.conflictCopyJobs();
    // Bob's own record with the owner beside it swapped to Alice.
    await cache.putConflictCopyJob(job!.copyId, job!.sealed, ALICE);
    expect(p.alice.account.openLocalRecord("conflict-copy", job!.sealed), "it does not open as the swapped account's").toBeNull();
    const before = await kept();
    expect(before.jobs.map((j) => j.owner), "bed: the owner is swapped").toEqual([ALICE]);
    const bob = await reopenOffline(p);
    await leftAlone(p, bob, before, "owner swapped");
  });
});
