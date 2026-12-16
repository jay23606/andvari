// A conflict copy whose source file the server no longer holds (spec 03 §5, §9; core ConflictCopyLeftOutTest twin), over
// the real VaultStore against the fake server of conflictfiles.testkit.ts. The server answers such a file 403 no_grant,
// and only that answer leaves the file out: the copy lands with its text and every other file, its document names no file
// that is not there, and the store says once, after the copy landed, how many files were left out and their names
// ("conflict-copy-files-left-out"). Any other answer (a server fault) waits with the mark and the kept version, sending
// nothing. A file whose bytes this browser still holds is used, whatever the server answers.
//
// Every case plays "winner-removed-a-file": the losing version names the passport and the lease, the winner only the
// passport, so the lease is the file only the losing version names.
import { beforeAll, describe, expect, it } from "vitest";
import { ApiError } from "../api/client";
import type { AttachmentRef } from "../api/types";
import { initSodium } from "../crypto/sodium";
import type { Browser } from "./fakesyncserver.testkit";
import { fileBodiesKept, toldCopyWaits, versionsKept } from "./conflictCopyFilesSeam";
import { carriesLosingText, type ConflictFamily, expectCopyLanded, expectWinnerKept, LEASE, liveRows, openRow, ORPHAN_TTL_MS, PASSPORT, type Played, playConflict, plainOnServer, reopenBob, settle } from "./conflictfiles.testkit";
import type { LifecycleNotice } from "./store";

beforeAll(async () => {
  await initSodium();
});

const LEFT_OUT = "conflict-copy-files-left-out";
/** The server's answer for a file it does not hold for this account. */
const gone = (): ApiError => new ApiError(403, "no_grant", "no grant");
const fault = (): ApiError => new ApiError(500, "internal", "internal");

/** The losing version's ref of the file named [name], read from the server's row before Bob saves. */
const losingRef = (f: ConflictFamily, itemId: string, name: string): AttachmentRef => (openRow(f, f.server.items.get(itemId)!).attachments ?? []).find((r) => r.name === name)!;
const refNamed = (p: Played, name: string): AttachmentRef => (p.losing.attachments ?? []).find((r) => r.name === name)!;
const leftOutNotices = (b: Browser): (LifecycleNotice & { fileNames?: string[] })[] => b.store.notices().filter((n) => (n.kind as string) === LEFT_OUT);
const passportOnly = (): Map<string, Uint8Array> => new Map([[PASSPORT.name, PASSPORT.bytes()]]);

/** The copy has not landed, nothing was sent for it, the mark and the losing version stay, the person is told. */
async function waitsSendingNothing(p: Played, b: Browser, why: string): Promise<void> {
  expect(p.server.items.get(p.itemId)!.conflict, `the mark stays (${why})`).toBe(true);
  expect(liveRows(p).filter((r) => r.itemId !== p.itemId), `no copy landed (${why})`).toEqual([]);
  const t = p.server.trail;
  expect(t.filter((e) => e.startsWith("upload:") && !e.endsWith(`:${p.itemId}`)), `no file went up for the copy (${why})`).toEqual([]);
  expect(t.filter((e) => e.startsWith("put:") && !e.startsWith(`put:${p.itemId}:`)), `no put of a copy was sent (${why})`).toEqual([]);
  expect((await versionsKept(b)).some(carriesLosingText), `the losing version is kept in the browser (${why})`).toBe(true);
  expect(toldCopyWaits(b, p.vaultId), `the person is told the copy waits (${why})`).toBe(true);
  expect(leftOutNotices(b), `nothing is said of left-out files before the copy landed (${why})`).toEqual([]);
}

/** The copy landed with the passport alone, the mark came off after it, and the lease is said once, by name. */
async function landedLeavingOutTheLease(p: Played, b: Browser, why: string): Promise<void> {
  const copy = expectCopyLanded(p, passportOnly(), true, why);
  expectWinnerKept(p, why);
  expect(p.server.items.get(p.itemId)!.conflict, `the mark is cleared once the copy landed (${why})`).toBe(false);
  const t = p.server.trail;
  expect(t.indexOf(`put:${copy.itemId}:applied`)).toBeGreaterThanOrEqual(0);
  expect(t.indexOf(`unmarked:${p.itemId}`), `the mark came off after the copy was applied (${why}): ${t.join(" ")}`).toBeGreaterThan(t.indexOf(`put:${copy.itemId}:applied`));
  expect(toldCopyWaits(b, p.vaultId), `no copy waits any more (${why})`).toBe(false);
  expect(await fileBodiesKept(b), `the kept bodies went with the job once the copy landed (${why})`).toEqual([]);
  const said = leftOutNotices(b);
  expect(said, `one notice for the copy (${why})`).toHaveLength(1);
  expect(said[0]!.vaultId, `in the copy's vault (${why})`).toBe(p.vaultId);
  expect(said[0]!.parkedCount, `one file left out (${why})`).toBe(1);
  expect(said[0]!.fileNames, `named as the kept version names it (${why})`).toEqual([LEASE.name]);
  expect(said[0]!.itemName, `about the copy (${why})`).toBe(openRow(p, copy).name);
  await settle(b, 2);
  expect(leftOutNotices(b), `said once per copy, not again at later syncs (${why})`).toHaveLength(1);
}

describe("a conflict copy whose source file the server no longer holds", () => {
  it("leaves out only a file answered 403 no_grant, and lands with its text and the other files", async () => {
    const p = await playConflict("winner-removed-a-file", {
      beforeSave: (f, itemId) => {
        const lease = losingRef(f, itemId, LEASE.name);
        f.server.refuseDownload = (id) => (id === lease.id ? gone() : null);
      },
    });
    await settle(p.bob);
    await landedLeavingOutTheLease(p, p.bob, "lease answered 403 no_grant");
  });

  it("waits on a server fault with the mark kept and nothing sent, and after the sweep lands without that file", async () => {
    const p = await playConflict("winner-removed-a-file", {
      beforeSave: (f, itemId) => {
        const lease = losingRef(f, itemId, LEASE.name);
        f.server.refuseDownload = (id) => (id === lease.id ? fault() : null);
      },
    });
    await settle(p.bob, 3);
    await waitsSendingNothing(p, p.bob, "lease answered 500");
    // Two days on, the server sweeps the lease (only the losing version named it) and hides it as 403; the fault is over.
    const lease = refNamed(p, LEASE.name);
    p.server.clock += 2 * ORPHAN_TTL_MS;
    expect(p.server.sweepAsTheServerDoes(), "the lease is swept on the server").toContain(lease.id);
    p.server.refuseDownload = (id) => (p.server.attachments.has(id) ? null : gone());
    await settle(p.bob, 3);
    await landedLeavingOutTheLease(p, p.bob, "lease swept after a 500");
  });

  it("a job waiting after a server fault resumes after a reload and lands", async () => {
    const p = await playConflict("winner-removed-a-file", {
      beforeSave: (f, itemId) => {
        const lease = losingRef(f, itemId, LEASE.name);
        f.server.refuseDownload = (id) => (id === lease.id ? fault() : null);
      },
    });
    await settle(p.bob);
    await waitsSendingNothing(p, p.bob, "lease answered 500, before the reload");
    const lease = refNamed(p, LEASE.name);
    p.server.clock += 2 * ORPHAN_TTL_MS;
    expect(p.server.sweepAsTheServerDoes(), "the lease is swept on the server").toContain(lease.id);
    p.server.refuseDownload = (id) => (p.server.attachments.has(id) ? null : gone());
    const bob = await reopenBob(p);
    await settle(bob, 3);
    await landedLeavingOutTheLease(p, bob, "after a reload");
  });

  it("uses a file this browser holds, even when the server answers 403 no_grant for it", async () => {
    const p = await playConflict("winner-removed-a-file", {
      beforeSave: (f, itemId) => {
        const lease = losingRef(f, itemId, LEASE.name);
        f.server.refuseDownload = (id) => (id === lease.id ? fault() : null);
      },
    });
    await settle(p.bob);
    const passport = refNamed(p, PASSPORT.name);
    const lease = refNamed(p, LEASE.name);
    expect(p.server.trail, "the passport was read while the lease failed").toContain(`download:${passport.id}`);
    expect(liveRows(p).filter((r) => r.itemId !== p.itemId), "no copy landed while the lease failed").toEqual([]);
    expect((await fileBodiesKept(p.bob)).length, "the passport's body is kept in the browser").toBeGreaterThan(0);
    // Now the server answers the passport 403 no_grant, and serves the lease again.
    p.server.refuseDownload = (id) => (id === passport.id ? gone() : null);
    const readsBefore = p.server.trail.filter((e) => e === `download:${passport.id}`).length;
    await settle(p.bob, 3);
    const copy = expectCopyLanded(p, p.losingPlain, true, "the passport from this browser");
    expectWinnerKept(p, "the passport from this browser");
    expect(p.server.items.get(p.itemId)!.conflict, "the mark is cleared once the copy landed").toBe(false);
    expect(p.server.trail.filter((e) => e === `download:${passport.id}`).length, "the passport was not read again: the kept body went up").toBe(readsBefore);
    expect(p.server.trail, "the lease was read").toContain(`download:${lease.id}`);
    expect(leftOutNotices(p.bob), "no file was left out, so nothing is said of one").toEqual([]);
    for (const ref of openRow(p, copy).attachments ?? []) expect(plainOnServer(p, ref), `${ref.name} byte for byte`).toEqual(p.losingPlain.get(ref.name));
  });
});
