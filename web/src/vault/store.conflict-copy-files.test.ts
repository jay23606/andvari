// A conflict over an item with files (spec 03 §5, §9; spec 02 §6, §7), over the real VaultStore and the real log layer
// against a fake server that keeps the real server's file rules (conflictfiles.testkit.ts). The conflict copy is a new
// item, and the server takes a put only when every file it names is bound to that same item. So the copy carries each
// file of the version it keeps under a fresh id, uploaded bound to the copy, as a copy into another vault does: read
// from the original, sealed under a fresh key, uploaded, and only then the copy is put; the conflict mark comes off only
// after the copy landed (spec 03 §5: a write is never rejected and dropped). The winning item keeps its own files.
import { beforeAll, describe, expect, it } from "vitest";
import type { AttachmentRef, ItemDoc } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { openAskGrace } from "./askanswer.testkit";
import { FakeSyncServer } from "./fakesyncserver.testkit";
import {
  BASE_DOC,
  carriesLosingText,
  carriesWinningText,
  conflictFamily,
  expectCopyLanded,
  expectCopyOrder,
  expectWinnerKept,
  HOUR_MS,
  LEASE,
  liveRows,
  LOSING_DOC,
  markOverADisplacedVersion,
  ORPHAN_TTL_MS,
  openRow,
  PASSPORT,
  type Played,
  plainOnServer,
  playConflict,
  RECEIPT,
  refFor,
  settle,
  SHAPES,
  WINNING_DOC,
} from "./conflictfiles.testkit";
import { copyIdOf, derivedFileIdOf, raceFamily, THIS_DEVICE } from "./conflictrace.testkit";

beforeAll(async () => {
  await initSodium();
});

const noticeKinds = (p: Played): string[] => p.bob.store.notices().filter((n) => n.vaultId === p.vaultId).map((n) => n.kind);

describe("the copy from the displaced value (the browser whose save won)", () => {
  for (const shape of SHAPES) {
    it(`${shape}: the losing version lands as a copy with files of its own, the winner keeps its files, and the mark comes off`, async () => {
      const p = await playConflict(shape);
      await settle(p.bob);
      expectCopyLanded(p, p.losingPlain, true, shape);
      expectWinnerKept(p, shape);
      expect(p.server.items.get(p.itemId)!.conflict, "the mark is cleared once the copy landed").toBe(false);
      expect(noticeKinds(p), "nothing was refused").not.toContain("write-rejected");
    });

    it(`${shape}: each file of the copy is read and uploaded before the copy's put, and the mark comes off only after it`, async () => {
      const p = await playConflict(shape);
      await settle(p.bob);
      const copy = expectCopyLanded(p, p.losingPlain, true, shape);
      expectCopyOrder(p, copy, p.losing, shape);
      // A file of the original that only the losing version named is still on the server when the copy is put, and after
      // it: this browser takes nothing away (only the server's sweep removes it, later).
      for (const ref of p.losing.attachments ?? []) expect(p.server.attachments.has(ref.id), `${ref.name}: the original stays`).toBe(true);
    });

    it(`${shape}: a day after the copy landed the server's sweep leaves every file of both versions, and each opens`, async () => {
      const p = await playConflict(shape);
      await settle(p.bob);
      const copy = expectCopyLanded(p, p.losingPlain, true, shape);
      p.server.clock += ORPHAN_TTL_MS + HOUR_MS;
      p.server.sweepAsTheServerDoes();
      const copyDoc = openRow(p, p.server.items.get(copy.itemId)!);
      const winnerDoc = openRow(p, p.server.items.get(p.itemId)!);
      expect((copyDoc.attachments ?? []).map((r) => r.name).sort()).toEqual([...p.losingPlain.keys()].sort());
      expect((winnerDoc.attachments ?? []).map((r) => r.name).sort()).toEqual([...p.winningPlain.keys()].sort());
      await settle(p.alice, 1);
      await openAskGrace(p.alice.store);
      for (const [itemId, refs, plain] of [
        [copy.itemId, copyDoc.attachments ?? [], p.losingPlain],
        [p.itemId, winnerDoc.attachments ?? [], p.winningPlain],
      ] as [string, AttachmentRef[], Map<string, Uint8Array>][]) {
        for (const ref of refs) {
          expect(plainOnServer(p, ref), `${ref.name} is still on the server and opens`).toEqual(plain.get(ref.name));
          const held = p.alice.store.get(itemId);
          expect(held, "the item reached a member's browser").toBeDefined();
          const shown = (held!.doc.attachments ?? []).find((r) => r.id === ref.id);
          expect(shown, `${ref.name} is named by the item as the browser holds it`).toBeDefined();
          expect(await p.alice.store.downloadAttachment(held!, shown!), `${ref.name} opens in a member's browser`).toEqual(plain.get(ref.name));
        }
      }
    });
  }

  it("the file only the losing version named stays on the server until its sweep, and the copy's own file outlives it", async () => {
    const p = await playConflict("winner-removed-a-file");
    await settle(p.bob);
    const copy = expectCopyLanded(p, p.losingPlain, true, "winner removed a file");
    const only = (p.losing.attachments ?? []).find((l) => !(p.winning.attachments ?? []).some((w) => w.id === l.id))!;
    expect(only.name).toBe(LEASE.name);
    expect(p.server.attachments.has(only.id), "not removed by this browser").toBe(true);
    const own = (openRow(p, copy).attachments ?? []).find((r) => r.name === LEASE.name)!;
    const t = p.server.trail;
    expect(t.indexOf(`download:${only.id}`), "read before its copy went up").toBeGreaterThanOrEqual(0);
    expect(t.indexOf(`download:${only.id}`)).toBeLessThan(t.indexOf(`upload:${own.id}:${copy.itemId}`));
    p.server.clock += ORPHAN_TTL_MS + HOUR_MS;
    const gone = p.server.sweepAsTheServerDoes();
    expect(gone, "the original no live item names goes at the sweep, as the server's rule says").toContain(only.id);
    expect(plainOnServer(p, own), "the copy's own file stays and opens").toEqual(LEASE.bytes());
  });
});

describe("the displaced value left out of the answer: read from the item's history", () => {
  for (const shape of ["loser-added-a-file", "both-kept-the-same-file"] as const) {
    it(`${shape}: the copy still carries the losing version's files, under fresh ids bound to it`, async () => {
      const p = await playConflict(shape, { omitDisplaced: true });
      await settle(p.bob);
      const copy = expectCopyLanded(p, p.losingPlain, true, `${shape}, from history`);
      expectWinnerKept(p, `${shape}, from history`);
      expect(p.server.items.get(p.itemId)!.conflict, "the mark is cleared once the copy landed").toBe(false);
      expectCopyOrder(p, copy, p.losing, `${shape}, from history`);
    });
  }
});

describe("the copy from the flagged row (a browser that never held the losing value)", () => {
  it("a flagged row with files gets a copy with files of its own, and is unmarked only after it", async () => {
    const f = await conflictFamily();
    const refs = [refFor(PASSPORT), refFor(LEASE)];
    await f.alice.store.save(null, { ...WINNING_DOC, attachments: refs }, [
      { id: refs[0]!.id, data: PASSPORT.bytes() },
      { id: refs[1]!.id, data: LEASE.bytes() },
    ], undefined, f.vaultId);
    const itemId = f.alice.store.list().find((i) => i.doc.name === BASE_DOC.name)!.itemId;
    await settle(f.bob, 1);
    // Alice's change (her text, the passport kept, a receipt added) lands, and Bob never pulls it. Another device's put,
    // made from the revision before it, won the conflict over it, and that device never made the copy: the server holds
    // its value, marked, and keeps Alice's change in the item's history as the version it displaced.
    const receipt = refFor(RECEIPT);
    const displaced: ItemDoc = { ...LOSING_DOC, attachments: [refs[0]!, receipt] };
    const { marked } = await markOverADisplacedVersion(f, itemId, displaced, [{ id: receipt.id, data: RECEIPT.bytes() }]);
    const flagged = openRow(f, marked);
    const displacedPlain = new Map([
      [PASSPORT.name, PASSPORT.bytes()],
      [RECEIPT.name, RECEIPT.bytes()],
    ]);
    const flaggedPlain = new Map([
      [PASSPORT.name, PASSPORT.bytes()],
      [LEASE.name, LEASE.bytes()],
    ]);
    const stored = new Map(refs.map((r) => [r.id, f.server.attachments.get(r.id)!.body.slice()]));
    await settle(f.bob);

    const idsSeen = new Set([...refs, receipt].map((r) => r.id));
    const p: Played = { ...f, itemId, losing: displaced, winning: flagged, losingPlain: displacedPlain, winningPlain: flaggedPlain, idsSeen, winningStored: stored, saved: null };
    // The copy holds the version the conflict displaced, read from the item's history, never the marked value.
    const copy = expectCopyLanded(p, displacedPlain, true, "flagged row");
    for (const ref of openRow(p, copy).attachments ?? []) {
      for (const src of displaced.attachments ?? []) {
        expect(ref.id, `${ref.name}: an id of this copy's own, never the one the device that pushed the change derives for its copy (flagged row)`).not.toBe(derivedFileIdOf(copy.itemId, src.id));
      }
    }
    expectWinnerKept(p, "flagged row");
    expect(f.server.items.get(itemId)!.conflict, "the mark is cleared once the copy landed").toBe(false);
    expectCopyOrder(p, copy, displaced, "flagged row");
    expect(noticeKinds(p), "nothing was refused").not.toContain("write-rejected");
  });

  it("a flagged row with no files gets a copy of the version its mark displaced, and is unmarked only after it", async () => {
    const f = await conflictFamily();
    await f.alice.store.save(null, WINNING_DOC, [], undefined, f.vaultId);
    const itemId = f.alice.store.list().find((i) => i.doc.name === BASE_DOC.name)!.itemId;
    await settle(f.bob, 1);
    // Alice's change (her text, no file) lands, and Bob never pulls it. Another device's put, made from the revision
    // before it, won the conflict over it, and that device never made the copy: the server holds its value, marked, and
    // keeps Alice's change in the item's history as the version it displaced.
    const { marked } = await markOverADisplacedVersion(f, itemId, LOSING_DOC, []);
    const flagged = openRow(f, marked);
    await settle(f.bob);

    const why = "flagged row with no files";
    const p: Played = { ...f, itemId, losing: LOSING_DOC, winning: { ...flagged, attachments: flagged.attachments ?? [] }, losingPlain: new Map(), winningPlain: new Map(), idsSeen: new Set(), winningStored: new Map(), saved: null };
    // The copy holds the version the conflict displaced, read from the item's history, with no file; never the marked value.
    const copy = expectCopyLanded(p, new Map(), true, why);
    expect(carriesWinningText(openRow(p, copy)), `the copy never carries the flagged value (${why})`).toBe(false);
    expectWinnerKept(p, why);
    expect(f.server.items.get(itemId)!.conflict, "the mark is cleared once the copy landed").toBe(false);
    expectCopyOrder(p, copy, LOSING_DOC, why);
    expect(noticeKinds(p), "nothing was refused").not.toContain("write-rejected");
  });

  it("a flagged row with no files whose history keeps no version below the mark gets a copy of the flagged value, text only, and is unmarked only after it", async () => {
    const f = await conflictFamily();
    await f.alice.store.save(null, WINNING_DOC, [], undefined, f.vaultId);
    const itemId = f.alice.store.list().find((i) => i.doc.name === BASE_DOC.name)!.itemId;
    await settle(f.bob, 1);
    const { marked } = await markOverADisplacedVersion(f, itemId, LOSING_DOC, []);
    const flagged = openRow(f, marked);
    // The item's history keeps no version below the mark: the server answers its read with an empty list.
    f.server.versions.delete(itemId);
    await settle(f.bob);

    const why = "flagged row with no files, no version kept";
    const p: Played = { ...f, itemId, losing: LOSING_DOC, winning: { ...flagged, attachments: flagged.attachments ?? [] }, losingPlain: new Map(), winningPlain: new Map(), idsSeen: new Set(), winningStored: new Map(), saved: null };
    // Only this answer copies the flagged value, its text only.
    const copy = expectCopyLanded(p, new Map(), false, why);
    expectWinnerKept(p, why);
    expect(f.server.items.get(itemId)!.conflict, "the mark is cleared once the copy landed").toBe(false);
    expectCopyOrder(p, copy, p.winning, why);
    expect(noticeKinds(p), "nothing was refused").not.toContain("write-rejected");
  });

  for (const fault of ["no answer", "503", "404", "403"] as const) {
    it(`a flagged row with no files whose history read fails (${fault}) gets no copy and stays marked, and a later pull makes the copy`, async () => {
      // The race testkit's family, for its server's history switches; only Bob's first browser syncs here.
      const f = await raceFamily();
      await f.alice.store.save(null, WINNING_DOC, [], undefined, f.vaultId);
      const itemId = f.alice.store.list().find((i) => i.doc.name === BASE_DOC.name)!.itemId;
      await settle(f.bob, 1);
      // Alice's change (her text, no file), which Bob never pulls, displaced by another device's put that never made the copy.
      const { marked } = await markOverADisplacedVersion(f, itemId, LOSING_DOC, []);
      if (fault === "no answer") f.server.historyUnreachable = true;
      else f.server.historyFault = Number(fault);
      await settle(f.bob);

      const why = `flagged row with no files, history read: ${fault}`;
      expect(liveRows(f).filter((r) => r.itemId !== itemId).map((r) => openRow(f, r).name), `no copy while the history read fails (${why})`).toEqual([]);
      expect(f.server.items.has(copyIdOf(itemId, marked.rev)), `nothing under the copy id (${why})`).toBe(false);
      expect(f.server.items.get(itemId)!.conflict, `the mark stays for a later pull (${why})`).toBe(true);
      expect(f.server.pushedRows.filter((r) => r.device === THIS_DEVICE && r.m.op === "put" && r.m.itemId !== itemId).map((r) => r.m.itemId), `no put of a copy was sent (${why})`).toEqual([]);
      expect(f.server.trailOf(THIS_DEVICE).some((e) => e.startsWith(`refused-versions:${itemId}:`)), `Bob's browser asked for the item's history (${why}): ${f.server.trailOf(THIS_DEVICE).join(" ")}`).toBe(true);

      f.server.historyUnreachable = false;
      f.server.historyFault = null;
      await settle(f.bob);
      const served = `${why}, then served`;
      const flagged = openRow(f, marked);
      const p: Played = { ...f, itemId, losing: LOSING_DOC, winning: { ...flagged, attachments: flagged.attachments ?? [] }, losingPlain: new Map(), winningPlain: new Map(), idsSeen: new Set(), winningStored: new Map(), saved: null };
      const copy = expectCopyLanded(p, new Map(), true, served);
      expectWinnerKept(p, served);
      expect(f.server.items.get(itemId)!.conflict, `the mark is cleared once the copy landed (${served})`).toBe(false);
      expectCopyOrder(p, copy, LOSING_DOC, served);
    });
  }
});

describe("controls: green today; a red control means the rig is wrong, not the product", () => {
  it("a conflict over an item with no files still makes its copy and clears the mark", async () => {
    const f = await conflictFamily();
    await f.alice.store.save(null, BASE_DOC, [], undefined, f.vaultId);
    const itemId = f.alice.store.list().find((i) => i.doc.name === BASE_DOC.name)!.itemId;
    await settle(f.bob, 1);
    await f.alice.store.save(itemId, LOSING_DOC, [], undefined, f.vaultId);
    await f.bob.store.save(itemId, WINNING_DOC, [], undefined, f.vaultId);
    await settle(f.bob);
    const others = liveRows(f).filter((r) => r.itemId !== itemId);
    expect(others).toHaveLength(1);
    const copy = openRow(f, others[0]!);
    expect(copy.name.startsWith(`${BASE_DOC.name} (conflict `), copy.name).toBe(true);
    expect(carriesLosingText(copy), "the copy keeps the losing version").toBe(true);
    expect(copy.attachments ?? []).toEqual([]);
    expect(carriesWinningText(openRow(f, f.server.items.get(itemId)!))).toBe(true);
    expect(f.server.items.get(itemId)!.conflict, "the mark is cleared").toBe(false);
    const t = f.server.trail;
    expect(t.indexOf(`put:${others[0]!.itemId}:applied`)).toBeGreaterThanOrEqual(0);
    expect(t.indexOf(`unmarked:${itemId}`)).toBeGreaterThan(t.indexOf(`put:${others[0]!.itemId}:applied`));
    expect(f.bob.store.notices().map((n) => n.kind)).not.toContain("write-rejected");
  });

  it("a save that conflicts with nothing sends its files bound to its own item and makes no copy", async () => {
    const f = await conflictFamily();
    const ref = refFor(RECEIPT);
    await f.bob.store.save(null, { ...WINNING_DOC, attachments: [ref] }, [{ id: ref.id, data: RECEIPT.bytes() }], undefined, f.vaultId);
    await settle(f.bob, 1);
    const itemId = f.server.bound.get(ref.id)!.itemId;
    expect(f.server.items.get(itemId)!.attachmentIds).toEqual([ref.id]);
    expect(plainOnServer(f, ref)).toEqual(RECEIPT.bytes());
    const more = refFor(LEASE);
    await f.bob.store.save(itemId, { ...WINNING_DOC, attachments: [ref, more] }, [{ id: more.id, data: LEASE.bytes() }], undefined, f.vaultId);
    await settle(f.bob, 1);
    expect(liveRows(f).map((r) => r.itemId), "no copy of anything").toEqual([itemId]);
    expect(f.server.items.get(itemId)!.attachmentIds).toEqual([ref.id, more.id]);
    expect(f.server.bound.get(more.id)?.itemId, "bound to its own item").toBe(itemId);
    expect(f.server.trail.filter((e) => e.startsWith("download:")), "nothing was read back").toEqual([]);
  });

  it("the rig refuses a put naming a file bound to another item (attachment_mismatch), where the plain fake server takes it", async () => {
    const f = await conflictFamily();
    const ref = refFor(PASSPORT);
    await f.alice.store.save(null, { ...BASE_DOC, attachments: [ref] }, [{ id: ref.id, data: PASSPORT.bytes() }], undefined, f.vaultId);
    await f.alice.store.save(null, { ...BASE_DOC, name: "Other" }, [], undefined, f.vaultId);
    const other = f.alice.store.list().find((i) => i.doc.name === "Other")!;
    const upload = f.alice.account.encryptItem(f.vaultId, other.itemId, { ...BASE_DOC, name: "Other", attachments: [ref] });
    const put = { mutationId: crypto.randomUUID(), op: "put" as const, itemId: other.itemId, vaultId: f.vaultId, baseItemRev: other.rev, item: { formatVersion: upload.formatVersion, attachmentIds: [ref.id], blob: upload.blob } };
    const answer = await f.server.wireFor(f.alice.person.userId).pushMutations([put]);
    expect(answer.results[0]).toMatchObject({ status: "rejected", reason: "attachment_mismatch" });

    const lax = new FakeSyncServer();
    lax.personals.set(f.vaultId, f.alice.person.userId);
    const laxAnswer = await lax.wireFor(f.alice.person.userId).pushMutations([{ ...put, mutationId: crypto.randomUUID() }]);
    expect(laxAnswer.results[0]?.status, "the plain fake server takes it: the rig is what makes these tests mean something").toBe("applied");
  });
});
