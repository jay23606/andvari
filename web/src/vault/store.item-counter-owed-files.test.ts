import { beforeAll, describe, expect, it } from "vitest";
import type { WireItem } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { COPY_GIVEN_UP_OWED_ONE, fill } from "../ui/copy";
import { conflictCopyBody } from "../ui/Vault";
import { BASE_DOC, conflictFamily, liveRows, openRow, PASSPORT, plainOnServer, refFor, settle, WINNING_DOC, type ConflictFamily } from "./conflictfiles.testkit";
import { OLDER_WON } from "./itemCounterSeam";
import { toldBy } from "./itemcounter.testkit";

/**
 * The copy a browser owes of a newer version it holds, where that version names a file (spec 02 section 3, the conflict
 * path). The server binds a file to one item and refuses for good a put that names another item's file, so the copy goes
 * the way every other conflict copy with files goes: its files read, sealed again under keys of its own and uploaded
 * bound to the copy, and only then its put. Over the real VaultStore, on the fake server of conflictfiles.testkit.ts,
 * which keeps the real server's rules for files and conflicts.
 */

/**
 * The family's item with one file (PASSPORT): Alice saves it, Bob takes it and saves two newer versions of it, each
 * naming the same file; then the server serves its first version again as the live row, marked as a conflict, the newer
 * version it displaced kept in the item's history. Bob's browser holds the newer version, so it owes the copy.
 */
async function owedWithAFile(): Promise<{ f: ConflictFamily; x: string; fileId: string; flagged: WireItem }> {
  const f = await conflictFamily();
  const ref = refFor(PASSPORT);
  await f.alice.store.save(null, { ...BASE_DOC, attachments: [ref] }, [{ id: ref.id, data: PASSPORT.bytes() }], undefined, f.vaultId);
  const x = f.alice.store.list().find((i) => i.doc.name === BASE_DOC.name)!.itemId;
  await f.bob.store.sync();
  expect(f.bob.store.get(x), "rig: Bob's browser holds the item").toBeDefined();
  await f.bob.store.save(x, { ...WINNING_DOC, attachments: [ref], notes: "second" }, [], undefined, f.vaultId);
  await f.bob.store.save(x, { ...WINNING_DOC, attachments: [ref], notes: "third" }, [], undefined, f.vaultId);
  const live = f.server.items.get(x)!;
  expect(openRow(f, live).notes, "rig: the server holds Bob's newer version").toBe("third");
  const kept = f.server.versions.get(x) ?? [];
  const first = kept.reduce((a, b) => (b.rev < a.rev ? b : a));
  const rev = ++f.server.rev;
  f.server.versions.set(x, [{ rev: live.rev, blob: live.blob!, formatVersion: live.formatVersion, archivedAt: rev }, ...kept]);
  const flagged: WireItem = { ...live, rev, updatedAt: rev, conflict: true, formatVersion: first.formatVersion, blob: first.blob, attachmentIds: [ref.id] };
  f.server.items.set(x, flagged);
  f.server.keepsTrash = true;
  expect(openRow(f, flagged).notes, "rig: the row served is the first version").toBeUndefined();
  return { f, x, fileId: ref.id, flagged };
}

describe("the copy owed of a newer version held here that names a file", () => {
  beforeAll(async () => {
    await initSodium();
  });

  // PROVES: the copy of the newer version lands as a new item whose file is its own: bound to the copy, under an id the
  //   original never named, opening to the same bytes; the flag is then cleared, and the line that an older version won
  //   is said once.
  it("lands with a file of its own: it names no file of the original, its file opens to the same bytes, and the flag is cleared", async () => {
    const { f, x, fileId } = await owedWithAFile();
    await settle(f.bob);
    const copies = liveRows(f).filter((r) => r.itemId !== x);
    expect(copies.length, `one copy is on the server: ${f.server.trail.join(" ")}`).toBe(1);
    const copy = copies[0]!;
    const doc = openRow(f, copy);
    expect(doc.notes, "it holds the newer version").toBe("third");
    const files = doc.attachments ?? [];
    expect(files.length, "with its one file").toBe(1);
    expect(files[0]!.id, "under an id the original never named").not.toBe(fileId);
    expect(copy.attachmentIds, "the copy's row names no file of the original").not.toContain(fileId);
    expect(f.server.bound.get(files[0]!.id)?.itemId, "its file is bound to the copy").toBe(copy.itemId);
    expect(plainOnServer(f, files[0]!), "and opens to the same bytes").toEqual(PASSPORT.bytes());
    expect(f.server.items.get(x)!.conflict, "the flag is cleared").toBe(false);
    expect(toldBy(f.bob).filter((t) => t.reason === OLDER_WON).length, "the line that an older version won is said once").toBe(1);
  });

  // PROVES: a refusal for good of the copy's put (a reason no retry can pass) gives the copy up and says so, in the words
  //   of a newer version that stays in this browser; nothing of the copy is on the server.
  it("refused for good: the copy is given up and that is said", async () => {
    const { f, x } = await owedWithAFile();
    f.server.refuseRowFor = (m) => (m.op === "put" && m.itemId !== x && m.baseItemRev === 0 ? "item_attachment_quota" : null);
    await settle(f.bob);
    expect(liveRows(f).filter((r) => r.itemId !== x), "no copy is on the server").toEqual([]);
    const said = f.bob.store.notices().filter((n) => n.kind === "conflict-copy-given-up");
    expect(said.map((n) => conflictCopyBody(n)), "the copy given up is said").toEqual([fill(COPY_GIVEN_UP_OWED_ONE, BASE_DOC.name)]);
  });
});
