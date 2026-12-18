import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiError } from "../api/client";
import type { AttachmentRef, WireItem } from "../api/types";
import { initSodium } from "../crypto/sodium";
import {
  COPY_GIVEN_UP_OWED_ONE,
  COPY_GIVEN_UP_OWED_PAGE_ONE,
  fill,
  GIVEN_UP_IN_PAGE_MANY,
  GIVEN_UP_STAY_MANY,
  GIVEN_UP_STAY_ONE,
  HELD_REMOVE_CONFIRM,
  HELD_REMOVE_GIVEN_UP_MANY,
} from "../ui/copy";
import { copiesOwedAtEnd } from "../ui/opensession";
import { wipeVaultCache } from "../ui/session";
import { keptChangesLine } from "../ui/sessionend";
import { heldRemoveConfirm } from "../ui/Sharing";
import { conflictCopyBody } from "../ui/Vault";
import { BASE_DOC, conflictFamily, type ConflictFamily, openRow, PASSPORT, refFor, reopenBob, settle, WINNING_DOC } from "./conflictfiles.testkit";
import { BOB, type Browser } from "./fakesyncserver.testkit";
import { owedCopyRowsAtRest } from "./idbcache";
import { toldBy } from "./itemcounter.testkit";
import { OLDER_WON } from "./itemCounterSeam";
import { webStorage } from "./policywipe-held.testkit";
import { copiesGivenUpAtRest, copiesGivenUpOnlyInPage, copyMarkId, givenUpKeptWithHolds } from "./store";

/**
 * A browser that owes the conflict copy of a newer version it holds, where a later newer version of the same item is
 * displaced too: X's copy is given up (or still waits), X is edited again here, and the server serves an older row of
 * X with the conflict flag. Every newer version a flagged older row displaces is kept as the source of a copy of its
 * own, whatever source the item holds already: none is replaced or skipped, each copy lands or is given up on its own,
 * and each is counted apart at every end. Over the real VaultStore, on the fake server of conflictfiles.testkit.ts,
 * which keeps the real server's rules for files and conflicts.
 */

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  vi.stubGlobal("localStorage", webStorage());
  vi.stubGlobal("sessionStorage", webStorage());
  vi.spyOn(console, "warn").mockImplementation(() => undefined);
});
afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

const GIVEN_UP = "conflict-copy-given-up";

/** The family, the item X with its one file, and the first version of X as the server first held it. */
interface Owed {
  f: ConflictFamily;
  x: string;
  ref: AttachmentRef;
  first: { blob: string; formatVersion: number };
}

/**
 * The family's item X with one file: Alice saves it, Bob takes it and saves two newer versions of it, each naming the
 * same file; then the server serves the first version again as the live row with the conflict flag, and keeps no
 * history of the newer ones. Bob's browser holds the newer version ("third"), so it owes the copy of it, and syncs.
 * [copies] "refused": every put of a new item in the vault (a copy) is refused for good, so that copy is given up;
 * "fault": every read of a file fails with a fault, so that copy's job waits.
 */
async function firstCopyOwed(durable: boolean, copies: "refused" | "fault"): Promise<Owed> {
  const f = await conflictFamily({ durable });
  const ref = refFor(PASSPORT);
  await f.alice.store.save(null, { ...BASE_DOC, attachments: [ref] }, [{ id: ref.id, data: PASSPORT.bytes() }], undefined, f.vaultId);
  const x = f.alice.store.list().find((i) => i.doc.name === BASE_DOC.name)!.itemId;
  await f.bob.store.sync();
  expect(f.bob.store.get(x), "rig: Bob's browser holds the item").toBeDefined();
  await f.bob.store.save(x, { ...WINNING_DOC, attachments: [ref], notes: "second" }, [], undefined, f.vaultId);
  await f.bob.store.save(x, { ...WINNING_DOC, attachments: [ref], notes: "third" }, [], undefined, f.vaultId);
  const kept = f.server.versions.get(x) ?? [];
  const first = kept.reduce((a, b) => (b.rev < a.rev ? b : a));
  f.server.keepsTrash = true;
  if (copies === "refused") f.server.refuseRowFor = (m) => (m.op === "put" && m.itemId !== x && m.baseItemRev === 0 ? "item_attachment_quota" : null);
  else f.server.refuseDownload = () => new ApiError(500, "internal", "internal");
  const o: Owed = { f, x, ref, first: { blob: first.blob, formatVersion: first.formatVersion } };
  servedOlderFlagged(o);
  await settle(f.bob);
  return o;
}

/** The server serves the first version of X again as the live row, with the conflict flag, at a new revision, and keeps no history of X. */
function servedOlderFlagged(o: Owed): void {
  const live = o.f.server.items.get(o.x)!;
  const rev = ++o.f.server.rev;
  o.f.server.versions.set(o.x, []);
  o.f.server.items.set(o.x, { ...live, rev, updatedAt: rev, conflict: true, formatVersion: o.first.formatVersion, blob: o.first.blob, attachmentIds: [o.ref.id] });
}

/** Bob edits X again in [b] ([notes]) and the server takes it; then it serves the first version of X again, flagged, and [b] syncs. */
async function editedAgainThenDisplaced(o: Owed, b: Browser, notes: string): Promise<void> {
  await b.store.save(o.x, { ...WINNING_DOC, attachments: [o.ref], notes }, [], undefined, o.f.vaultId);
  expect(openRow(o.f, o.f.server.items.get(o.x)!).notes, "rig: the edit is the live row").toBe(notes);
  servedOlderFlagged(o);
  await settle(b);
}

/** The words of each given-up notice [b] holds. */
const givenUpSaid = (b: Browser): string[] => b.store.notices().filter((n) => n.kind === GIVEN_UP).map((n) => conflictCopyBody(n));

/** The copies of X on the server (the vault's other live rows), opened to their notes, in the order the server took their puts. */
function copiesInOrder(o: Owed): string[] {
  const ids: string[] = [];
  for (const t of o.f.server.trail) {
    const m = /^put:([^:]+):applied$/.exec(t);
    const id = m?.[1];
    if (id === undefined || id === o.x || ids.includes(id)) continue;
    const row = o.f.server.items.get(id);
    if (row !== undefined && !row.deleted && row.vaultId === o.f.vaultId) ids.push(id);
  }
  return ids.map((id) => openRow(o.f, o.f.server.items.get(id)!).notes ?? "");
}

/** The versions of X that Bob's copy keeps at rest as the sources of owed copies: each opened to its notes, with the state of its copy's mark, in notes order. */
async function versionsAtRest(o: Owed): Promise<[string, string][]> {
  const rows = await owedCopyRowsAtRest(BOB);
  const out: [string, string][] = [];
  for (const value of rows?.sources.values() ?? []) {
    const s = value as WireItem;
    if (s.itemId !== o.x || s.blob === null) continue;
    const state = rows!.marks.get(await copyMarkId(o.x, s.blob))?.state ?? "none";
    out.push([openRow(o.f, { ...s, conflict: false }).notes ?? "", state]);
  }
  return out.sort((a, b) => a[0].localeCompare(b[0]));
}

/** The notes of the version [b] holds as the source of a copy owed for X (the first one kept); null where none is held. */
function heldNotes(b: Browser, x: string): string | null {
  const s = b.store.copySourceOf(x);
  if (s === null) return null;
  return b.account.decryptItem({ itemId: s.itemId, vaultId: s.vaultId, rev: 0, createdAt: 0, updatedAt: 0, deleted: false, conflict: false, formatVersion: s.formatVersion, attachmentIds: [], blob: s.blob }).notes ?? null;
}

/** Alice removes Bob from the vault and Bob's browser syncs: the vault leaves his account and is held. */
async function vaultLeaves(f: ConflictFamily, b: Browser): Promise<void> {
  await f.alice.store.removeVaultMember(f.vaultId, BOB);
  await settle(b, 2);
  expect(b.store.heldVaults().map((h) => h.vaultId), "rig: the vault is held").toEqual([f.vaultId]);
}

describe("every newer version a flagged older row displaces keeps an owed copy of its own", () => {
  it("the first copy given up: the later version's copy is made and lands, the first is never sent again, and it stays kept, counted once", async () => {
    const o = await firstCopyOwed(true, "refused");
    expect(givenUpSaid(o.f.bob), "rig: the first copy is given up").toEqual([fill(COPY_GIVEN_UP_OWED_ONE, BASE_DOC.name)]);
    o.f.server.refuseRowFor = null;
    await editedAgainThenDisplaced(o, o.f.bob, "fourth");
    expect(copiesInOrder(o), "the later version's copy landed, and only it").toEqual(["fourth"]);
    expect(toldBy(o.f.bob).filter((t) => t.reason === OLDER_WON).map((t) => t.count), "its line is said once").toEqual([1]);
    await settle(o.f.bob, 2);
    await o.f.bob.store.sendOwedCopiesOnce();
    expect(copiesInOrder(o), "nothing sends the given-up version").toEqual(["fourth"]);
    expect((await versionsAtRest(o)).filter(([, state]) => state === "given-up"), "the given-up version stays kept").toEqual([["third", "given-up"]]);
    const owed = await copiesOwedAtEnd(BOB, o.f.bob.store);
    expect([owed.atRest, owed.givenUpAtRest], "counted once, as given up, and no copy waits").toEqual([0, 1]);
    expect(keptChangesLine(0, owed), "the line counts it once").toBe(GIVEN_UP_STAY_ONE);
  });

  it("the first copy still waiting while a file read faults: both versions stay kept, and both copies land once the file reads, in order", async () => {
    const o = await firstCopyOwed(true, "fault");
    expect(copiesInOrder(o), "rig: the first copy waits").toEqual([]);
    await editedAgainThenDisplaced(o, o.f.bob, "fourth");
    expect(await versionsAtRest(o), "both versions kept, each owing its own copy").toEqual([
      ["fourth", "put"],
      ["third", "put"],
    ]);
    expect(copiesInOrder(o), "nothing lands while the file read faults").toEqual([]);
    o.f.server.refuseDownload = null;
    await settle(o.f.bob, 3);
    expect(copiesInOrder(o), "both copies landed, the first version's first").toEqual(["third", "fourth"]);
    expect(await versionsAtRest(o), "nothing is owed after").toEqual([]);
    expect(o.f.server.items.get(o.x)!.conflict, "the flag's clear went once both had landed").toBe(false);
  });

  it("the first copy given up, then a reload with the offline copy: the later version's copy lands, and after another reload the first stays kept, marked given up, counted once, and nothing is sent again", async () => {
    const o = await firstCopyOwed(true, "refused");
    expect(givenUpSaid(o.f.bob), "rig: the first copy is given up").toHaveLength(1);
    o.f.bob.store.close();
    const again = await reopenBob(o.f);
    o.f.server.refuseRowFor = null;
    await editedAgainThenDisplaced(o, again, "fourth");
    expect(copiesInOrder(o), "the later version's copy landed, and only it").toEqual(["fourth"]);
    again.store.close();
    const later = await reopenBob(o.f);
    await settle(later, 2);
    await later.store.sendOwedCopiesOnce();
    expect(copiesInOrder(o), "nothing is sent again after a reload").toEqual(["fourth"]);
    expect((await versionsAtRest(o)).filter(([, state]) => state === "given-up"), "the given-up version stays kept, marked given up").toEqual([["third", "given-up"]]);
    const owed = await copiesOwedAtEnd(BOB, later.store);
    expect([owed.atRest, owed.givenUpAtRest], "counted once").toEqual([0, 1]);
  });

  it("the first copy given up without the offline copy: the later version's copy lands, and the first stays kept in the page, counted once", async () => {
    const o = await firstCopyOwed(false, "refused");
    expect(givenUpSaid(o.f.bob), "rig: the first copy is given up, in the page").toEqual([fill(COPY_GIVEN_UP_OWED_PAGE_ONE, BASE_DOC.name)]);
    o.f.server.refuseRowFor = null;
    await editedAgainThenDisplaced(o, o.f.bob, "fourth");
    expect(copiesInOrder(o), "the later version's copy landed, and only it").toEqual(["fourth"]);
    await settle(o.f.bob, 2);
    expect(copiesInOrder(o), "nothing sends the given-up version").toEqual(["fourth"]);
    expect(heldNotes(o.f.bob, o.x), "the given-up version stays held in the page").toBe("third");
    expect(await copiesGivenUpOnlyInPage(o.f.bob.store), "counted once, in the page").toBe(1);
    expect(await o.f.bob.store.copiesOwedOnlyInPage(), "no copy waits").toBe(0);
  });

  it("two given-up versions of one item count as two in the lines: with the offline copy, in the page, and with the held copy when the vault leaves", async () => {
    for (const durable of [true, false]) {
      const o = await firstCopyOwed(durable, "refused");
      await editedAgainThenDisplaced(o, o.f.bob, "fourth");
      const where = durable ? "with the offline copy" : "in the page";
      const one = fill(durable ? COPY_GIVEN_UP_OWED_ONE : COPY_GIVEN_UP_OWED_PAGE_ONE, BASE_DOC.name);
      expect(givenUpSaid(o.f.bob), `each give-up is said (${where})`).toEqual([one, one]);
      expect(copiesInOrder(o), `no copy of either landed (${where})`).toEqual([]);
      const owed = await copiesOwedAtEnd(BOB, o.f.bob.store);
      if (durable) {
        expect(await copiesGivenUpAtRest(BOB), "two kept at rest").toBe(2);
        expect(keptChangesLine(0, owed), "the line counts two").toBe(fill(GIVEN_UP_STAY_MANY, "2"));
      } else {
        expect(await copiesGivenUpOnlyInPage(o.f.bob.store), "two kept in the page").toBe(2);
        expect(keptChangesLine(0, owed), "the line counts two").toBe(fill(GIVEN_UP_IN_PAGE_MANY, "2"));
      }
    }
    const o = await firstCopyOwed(true, "refused");
    await editedAgainThenDisplaced(o, o.f.bob, "fourth");
    await vaultLeaves(o.f, o.f.bob);
    expect(await givenUpKeptWithHolds(BOB), "both kept with the held vault").toBe(2);
    const h = o.f.bob.store.heldVaults()[0]!;
    expect(heldRemoveConfirm({ name: "Family", givenUp: (h as unknown as { givenUp?: number }).givenUp }), "the held copy's removal counts two").toBe(
      `${fill(HELD_REMOVE_CONFIRM, "Family")} ${fill(HELD_REMOVE_GIVEN_UP_MANY, "2")}`,
    );
    await wipeVaultCache(BOB, { keepHeld: true });
    expect(await givenUpKeptWithHolds(BOB), "an end the person did not ask for keeps both with the held copy").toBe(2);
  });
});
