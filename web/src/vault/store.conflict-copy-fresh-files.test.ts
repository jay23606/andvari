// A copy made from a marked row that goes up under a fresh id (store.conflict-copy-fresh-id.test.ts) after an earlier try
// already bound its files to the copy id. The server binds a file to one item, so those file ids can never go up again
// under the fresh id: the copy's files take fresh random ids and fresh random keys as well, each kept body opened under
// its first key and sealed again under the new one, all kept at rest in one write before anything is sent. Over the real
// VaultStore, with Bob's copy at rest (conflictfiles.testkit.ts).
import { beforeAll, describe, expect, it } from "vitest";
import { ApiError } from "../api/client";
import type { ItemDoc, Mutation, PushResponse, WireItem } from "../api/types";
import { fromUtf8 } from "../crypto/bytes";
import { initSodium } from "../crypto/sodium";
import {
  BASE_DOC,
  carriesLosingText,
  conflictFamily,
  type ConflictFamily,
  LEASE,
  liveRows,
  LOSING_DOC,
  markOverADisplacedVersion,
  openRow,
  PASSPORT,
  plainOnServer,
  RECEIPT,
  refFor,
  reopenBob,
  settle,
  WINNING_DOC,
} from "./conflictfiles.testkit";
import { copyIdOf } from "./conflictrace.testkit";
import { BOB, type Browser } from "./fakesyncserver.testkit";
import { openVaultCache } from "./idbcache";

beforeAll(async () => {
  await initSodium();
});

interface KeptJob {
  freshId?: string;
  files: { srcId: string; newId: string; newFileKey: string }[];
}

/** The job of [copyId] as Bob's copy at rest keeps it, opened; undefined where none is kept. */
async function keptJob(f: ConflictFamily, copyId: string): Promise<KeptJob | undefined> {
  const cache = await openVaultCache(BOB);
  const row = (await cache.conflictCopyJobs()).find((j) => j.copyId === copyId);
  if (row === undefined) return undefined;
  const plain = f.bob.account.openLocalRecord("conflict-copy", row.sealed);
  expect(plain, "rig: the kept job opens as Bob's").not.toBeNull();
  return JSON.parse(fromUtf8(plain!)) as KeptJob;
}

/** The file ids whose bodies Bob's copy at rest keeps for [copyId]. */
async function keptBodyIds(copyId: string): Promise<string[]> {
  const cache = await openVaultCache(BOB);
  return (await cache.conflictCopyBodies(copyId)).map((b) => b.newId).sort();
}

/** The code of every upload of [who] the server refuses, from now on. */
function uploadRefusals(who: Browser): string[] {
  const codes: string[] = [];
  const wire = (who.store as unknown as { wire: { uploadAttachment: (...a: unknown[]) => Promise<unknown> } }).wire;
  const up = wire.uploadAttachment.bind(wire);
  wire.uploadAttachment = async (...a: unknown[]) => {
    try {
      return await up(...a);
    } catch (e) {
      if (e instanceof ApiError) codes.push(e.code ?? String(e.status));
      throw e;
    }
  };
  return codes;
}

/** The copy jobs of marked rows that wait in [who]. */
const flaggedJobsWaiting = (who: Browser): number =>
  (who.store as unknown as { unmadeConflictCopies: { job?: { road: string } }[] }).unmadeConflictCopies.filter((h) => h.job?.road === "flagged").length;

/** What [who] says about copies, beside what it said before. */
const saidOfCopies = (who: Browser, vaultId: string, before: readonly string[]): string[] =>
  who.store
    .notices()
    .filter((n) => n.vaultId === vaultId)
    .map((n) => n.kind)
    .filter((k) => !before.includes(k) && (k.startsWith("conflict-copy") || k === "item-brought-back" || k === "saved-over-change"));

interface Bound {
  f: ConflictFamily;
  itemId: string;
  copyId: string;
  receiptId: string;
  /** The ids of the files the first try bound to the copy id, and the keys the job kept for them. */
  firstIds: string[];
  firstKeys: string[];
  sourceIds: Set<string>;
  junk: WireItem;
  before: string[];
}

/**
 * Bob's browser holds the item with a passport and a lease; the server marks it over a displaced version (Alice's text,
 * the passport and a receipt) that Bob never pulled. Bob's copy of the displaced version makes its first try: both files
 * go up bound to the copy id, and its put gets no answer. Then a row the copy is not, the item's own sealed value filed
 * under the copy id (it does not open there), lands under that id.
 */
async function firstTryBoundThenAnotherRow(): Promise<Bound> {
  const f = await conflictFamily();
  const refs = [refFor(PASSPORT), refFor(LEASE)];
  await f.alice.store.save(null, { ...WINNING_DOC, attachments: refs }, [
    { id: refs[0]!.id, data: PASSPORT.bytes() },
    { id: refs[1]!.id, data: LEASE.bytes() },
  ], undefined, f.vaultId);
  const itemId = f.alice.store.list().find((i) => i.doc.name === BASE_DOC.name)!.itemId;
  await settle(f.bob, 1);
  const receipt = refFor(RECEIPT);
  const displaced: ItemDoc = { ...LOSING_DOC, attachments: [refs[0]!, receipt] };
  const { marked } = await markOverADisplacedVersion(f, itemId, displaced, [{ id: receipt.id, data: RECEIPT.bytes() }]);
  const copyId = copyIdOf(itemId, marked.rev);
  f.server.refusePush = (ms: Mutation[]) => (ms.some((m) => m.itemId === copyId) ? new ApiError(503, "unavailable", "unavailable") : null);
  await settle(f.bob, 1);
  f.server.refusePush = null;
  const firstIds = [...f.server.bound].filter(([, b]) => b.itemId === copyId).map(([id]) => id).sort();
  expect(firstIds.length, `rig: the first try bound both files to the copy id: ${f.server.trail.join(" ")}`).toBe(2);
  expect(f.server.items.get(copyId), "rig: no copy landed on the first try").toBeUndefined();
  const first = await keptJob(f, copyId);
  expect(first?.freshId, "rig: the first try went under the copy id").toBeUndefined();
  expect(first!.files.map((x) => x.newId).sort(), "rig: the job keeps the ids the first try bound").toEqual(firstIds);
  const junk: WireItem = { ...marked, itemId: copyId, conflict: false, attachmentIds: [], rev: ++f.server.rev };
  f.server.items.set(copyId, junk);
  const before = f.bob.store.notices().filter((n) => n.vaultId === f.vaultId).map((n) => n.kind);
  return { f, itemId, copyId, receiptId: receipt.id, firstIds, firstKeys: first!.files.map((x) => x.newFileKey), sourceIds: new Set([...refs, receipt].map((r) => r.id)), junk, before };
}

/** The live rows of the vault other than the item and the row under the copy id. */
const elsewhere = (b: Bound): WireItem[] => liveRows(b.f).filter((x) => x.itemId !== b.itemId && x.itemId !== b.copyId);

/** [row] is the copy of the displaced version under a fresh id, holding the files named [names] under fresh ids and keys. */
function expectFreshCopy(b: Bound, row: WireItem, names: string[], why: string): void {
  const doc = openRow(b.f, row);
  expect(doc.name.startsWith(`${BASE_DOC.name} (conflict `), `the copy is named as a conflict copy: ${doc.name} (${why})`).toBe(true);
  expect(carriesLosingText(doc), `the copy holds the displaced version's text (${why})`).toBe(true);
  const refs = doc.attachments ?? [];
  expect(refs.map((r) => r.name).sort(), `the copy holds these files of the displaced version, and no other (${why})`).toEqual([...names].sort());
  expect(row.attachmentIds, `the copy's row names exactly the files its document names (${why})`).toEqual(refs.map((r) => r.id));
  for (const ref of refs) {
    expect(b.firstIds, `${ref.name}: never an id the first try bound to the copy id (${why})`).not.toContain(ref.id);
    expect(b.sourceIds.has(ref.id), `${ref.name}: never the source's id (${why})`).toBe(false);
    expect(b.firstKeys, `${ref.name}: never a key the first try sealed under (${why})`).not.toContain(ref.fileKey);
    expect(b.f.server.bound.get(ref.id)?.itemId, `${ref.name}: bound to the copy (${why})`).toBe(row.itemId);
    const plain = ref.name === RECEIPT.name ? RECEIPT.bytes() : PASSPORT.bytes();
    expect(plainOnServer(b.f, ref), `${ref.name}: opens to the displaced version's bytes (${why})`).toEqual(plain);
  }
}

describe("a copy of a marked row that moves to a fresh id after an earlier try bound its files to the copy id", () => {
  it("lands whole under fresh item and file ids, with no upload refused, the job ended and nothing said", async () => {
    const b = await firstTryBoundThenAnotherRow();
    const refused = uploadRefusals(b.f.bob);
    await settle(b.f.bob, 2);
    expect(refused, `no upload of the copy is refused: ${b.f.server.trail.join(" ")}`).toEqual([]);
    expect(b.f.server.items.get(b.copyId)!.blob, "the row under the copy id stands").toBe(b.junk.blob);
    const fresh = elsewhere(b);
    expect(fresh.length, `the displaced version is copied once, under an id of its own: ${b.f.server.trail.join(" ")}`).toBe(1);
    expectFreshCopy(b, fresh[0]!, [PASSPORT.name, RECEIPT.name], "fresh ids");
    expect(flaggedJobsWaiting(b.f.bob), "the copy's job ended").toBe(0);
    expect(await keptJob(b.f, b.copyId), "its record is gone").toBeUndefined();
    expect(await keptBodyIds(b.copyId), "its bodies are gone").toEqual([]);
    expect(saidOfCopies(b.f.bob, b.f.vaultId, b.before), "nothing is said").toEqual([]);
  });

  it("after a reload once the fresh ids are kept and before the put is answered, sends again under the same item and file ids: one copy", async () => {
    const b = await firstTryBoundThenAnotherRow();
    // The copy's put under its fresh id lands, and its answer is lost; the page reloads before another try.
    const lost: Mutation[] = [];
    const wire = (b.f.bob.store as unknown as { wire: { pushMutations: (ms: Mutation[]) => Promise<PushResponse> } }).wire;
    const push = wire.pushMutations.bind(wire);
    const isFreshPut = (m: Mutation): boolean => m.op === "put" && m.baseItemRev === 0 && m.itemId !== b.itemId && m.itemId !== b.copyId;
    wire.pushMutations = async (ms: Mutation[]) => {
      const resp = await push(ms);
      if (!ms.some(isFreshPut)) return resp;
      lost.push(...ms.filter(isFreshPut));
      throw new TypeError("Failed to fetch");
    };
    await settle(b.f.bob, 1);
    expect(lost.length, `rig: the copy's put under a fresh id was sent and its answer lost: ${b.f.server.trail.join(" ")}`).toBeGreaterThan(0);
    const freshItem = lost[0]!.itemId;
    const freshFiles = [...lost[0]!.item!.attachmentIds].sort();
    const kept = await keptJob(b.f, b.copyId);
    expect(kept?.freshId, "the fresh id is kept with the job").toBe(freshItem);
    expect(kept!.files.map((x) => x.newId).sort(), "the fresh file ids are kept with the job").toEqual(freshFiles);
    expect(await keptBodyIds(b.copyId), "only the fresh files' bodies are kept: the first ones went in the same write").toEqual(freshFiles);

    const again = await reopenBob(b.f);
    await settle(again, 2);
    const fresh = elsewhere(b);
    expect(fresh.map((x) => x.itemId), `one copy, under the same fresh id: ${b.f.server.trail.join(" ")}`).toEqual([freshItem]);
    expect([...fresh[0]!.attachmentIds].sort(), "under the same fresh file ids").toEqual(freshFiles);
    expect(b.f.server.trail.filter((e) => e === `put:${freshItem}:applied`), "its put applied once").toHaveLength(1);
    expectFreshCopy(b, fresh[0]!, [PASSPORT.name, RECEIPT.name], "after a reload");
    expect(flaggedJobsWaiting(again), "the copy's job ended").toBe(0);
    expect(await keptJob(b.f, b.copyId), "its record is gone").toBeUndefined();
    expect(saidOfCopies(again, b.f.vaultId, []), "nothing is said").toEqual([]);
  });

  it("a kept body that does not open under its first key is left out: the copy lands with the text and the other file, nothing said", async () => {
    const b = await firstTryBoundThenAnotherRow();
    // The receipt's kept body is damaged at rest: its record opens, the body inside does not open under its key.
    const cache = await openVaultCache(BOB);
    const job = await keptJob(b.f, b.copyId);
    const receiptNewId = job!.files.find((x) => x.srcId === b.receiptId)!.newId;
    const record = (await cache.conflictCopyBodies(b.copyId)).find((x) => x.newId === receiptNewId);
    expect(record, "rig: the receipt's body is kept").toBeDefined();
    const plain = b.f.bob.account.openLocalRecord("conflict-copy", record!.sealed)!;
    plain[plain.length - 1] = plain[plain.length - 1]! ^ 0x5a;
    await cache.putConflictCopyBodies(b.copyId, [{ newId: receiptNewId, sealed: b.f.bob.account.sealLocalRecord("conflict-copy", plain) }], BOB);
    await settle(b.f.bob, 2);
    const fresh = elsewhere(b);
    expect(fresh.length, `the displaced version is copied once, under an id of its own: ${b.f.server.trail.join(" ")}`).toBe(1);
    expectFreshCopy(b, fresh[0]!, [PASSPORT.name], "one body damaged");
    expect(flaggedJobsWaiting(b.f.bob), "the copy's job ended").toBe(0);
    expect(await keptJob(b.f, b.copyId), "its record is gone").toBeUndefined();
    expect(saidOfCopies(b.f.bob, b.f.vaultId, b.before), "nothing is said").toEqual([]);
  });
});
