import { beforeAll, beforeEach, describe, expect, it } from "vitest";
import type { ItemDoc, Mutation, WireItem } from "../api/types";
import { toB64 } from "../crypto/bytes";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { type Browser, freshDb } from "./fakesyncserver.testkit";
import { KIND, OLDER_WON } from "./itemCounterSeam";
import { edit, FIRST_PASSWORD, itemAt, passwordAt, passwordOf, SECOND_PASSWORD, withPassword } from "./itemcounter.testkit";
import { reloadLeavingItsSync, withPersistentStorage } from "./itemcountercheck.testkit";
import { copyRig, type CopyRig, replayAt } from "./itemcountercopy.testkit";
import { conflictCopyId } from "./store";

/**
 * The conflict copy a browser owes from the newer version it holds, in the web store (spec 02 section 3, the conflict
 * path; spec 03 section 5). A row below the browser's mark came with the conflict flag: that older row is the item now,
 * and the newer version held here is owed as a copy. The id such a copy would take is a digest of the item's id and the
 * flagged row's rev, which a server can work out: a server that serves what it likes can put a row of its own under that
 * id, or serve a flagged row again at the rev of an earlier conflict whose copy this browser holds. The rule these rows
 * pin, beside the rows of store.item-counter.test.ts and store.item-counter-check.test.ts, which they change in nothing:
 * - the copy's job ends only on this browser's own answer that the server kept the copy's put (applied, or a conflict
 *   that kept it; a re-send of the same put answered from the server's journal counts, also after the page is loaded
 *   again). A row found under the copy's id, opened or not, never ends the job, and never lets the flag's clear go first;
 * - where this browser holds a row under the id the copy would take that is not the newer version (it does not open,
 *   or it opens to another document), the copy takes a fresh id, kept with the copy before its put leaves;
 * - the line that an older version won is said on that answer, once over every page of the browser.
 *
 * Over the real VaultStore, SharedLogSession and log layer, on the counter server of itemcounter.testkit.ts with the
 * additions of itemcountercopy.testkit.ts. The server grades puts as the real one does, and answers honestly once the
 * rows of each case are served. After the sync that brings those rows, each case syncs again until a sync sends nothing
 * (at most three more), then reads what the server holds and what it stored, in order; last, one more sync must send
 * no put of any kind, answered or not, so that the browser is at rest. A version is named by its password
 * (itemcounter.testkit.ts); the newer version held is the one written at 5. Change an assertion only with a written
 * security review.
 */

/** The counter of the newer version Bob's browser holds when the older row comes flagged. */
const NEWER = 5;

/** Whether [doc] is the newer version's document, its name aside: the login written at 5. */
const isNewer = (doc: ItemDoc): boolean => doc.type === "login" && doc.login?.username === "admin" && doc.login?.password === passwordAt(NEWER);

/** Whether [row] opens under its vault's key, as its own item, to the newer version's document (its name aside). */
function opensToNewer(g: CopyRig, row: WireItem): boolean {
  try {
    return row.blob !== null && isNewer(g.openRow(row));
  } catch {
    return false;
  }
}

/** The live rows of the shared vault other than [x] and [others] that open to the newer version: the copies of it. */
const rowsHoldingNewer = (g: CopyRig, x: string, others: readonly string[]): WireItem[] =>
  g.liveRows().filter((r) => r.itemId !== x && !others.includes(r.itemId) && opensToNewer(g, r));

/** The live rows of the shared vault, the item itself included, that open to the newer version. */
const allRowsHoldingNewer = (g: CopyRig): WireItem[] => g.liveRows().filter((r) => opensToNewer(g, r));

/** Up to three more syncs of Bob's page, until one sends nothing. */
async function syncToQuiet(g: CopyRig): Promise<void> {
  for (let i = 0; i < 3; i++) {
    const before = g.server.tried.length;
    await g.bob.store.sync();
    if (g.server.tried.length === before) return;
  }
}

/**
 * One more sync of Bob's page: answers how many puts, of any kind, the browser tried to send during it, answered or not
 * (a re-send of a put the server took before counts as well).
 */
async function putsSentByOneMoreSync(g: CopyRig): Promise<number> {
  const puts = (): number => g.server.tried.filter((m) => m.op === "put").length;
  const before = puts();
  await g.bob.store.sync();
  return puts() - before;
}

/**
 * What the checks read for item [x], from now on: the puts the server stores, in order, and the older-won lines said in
 * the shared vault over [pages] (the pages of Bob's browser, a page loaded again added as it comes). A line is counted
 * once by its notice's own id, at each look; [atAnswers] holds how many had been said as each answer to a push carrying
 * the copy's put left the server. The copy's put is a put of another item of the shared vault that opens to the newer
 * version's document.
 */
function watch(g: CopyRig, x: string, pages: Browser[]) {
  const from = g.server.stored.length;
  const isCopyPut = (m: Mutation): boolean => {
    if (m.op !== "put" || m.item === undefined || m.vaultId !== g.shared || m.itemId === x) return false;
    try {
      return isNewer(g.openPut(m));
    } catch {
      return false;
    }
  };
  const lineIds = (): string[] =>
    pages.flatMap((p) =>
      p.store
        .notices()
        .filter((n) => n.kind === KIND && n.reason === OLDER_WON && n.vaultId === g.shared)
        .map((n) => n.id),
    );
  const before = new Set(lineIds());
  const said = new Set<string>();
  const look = (): number => {
    for (const id of lineIds()) if (!before.has(id)) said.add(id);
    return said.size;
  };
  const atAnswers: number[] = [];
  g.server.onAnswer = (answered) => {
    if (answered.some(isCopyPut)) atAnswers.push(look());
  };
  /** The place of the first copy's put, and of the first put of the item that cleared its flag, among the puts stored from now on (-1: none). */
  const order = (): { copy: number; clear: number } => {
    const stored = g.server.stored.slice(from);
    return {
      copy: stored.findIndex((s) => isCopyPut(s.m)),
      clear: stored.findIndex((s) => s.m.op === "put" && s.m.itemId === x && s.flaggedBefore && s.status === "applied"),
    };
  };
  /** Whether a put of the item that cleared its flag was stored before any copy's put. */
  const clearWentFirst = (): boolean => {
    const o = order();
    return o.clear !== -1 && (o.copy === -1 || o.clear < o.copy);
  };
  return { isCopyPut, look, atAnswers, order, clearWentFirst };
}

/**
 * Item X held by Bob's browser at 3; then an earlier conflict, a genuine one: another device's edit, made offline over the
 * version at 1, is sent late and wins as the live row at 2 with the flag, so Bob's browser makes its copy of the version
 * at 3 it held, under the id derived from that row's rev, and clears the flag; then the version at 5 is written and Bob's
 * browser takes it. Answers the item, the earlier copy's id and the rev of that earlier flagged row.
 */
async function earlierConflictThenNewer(g: CopyRig): Promise<{ x: string; earlierId: string; earlierRev: number }> {
  const x = await g.itemSeenAt([1, 2, 3]);
  const late = g.peerWrites(x, withPassword(itemAt(1), SECOND_PASSWORD), 2, true);
  await g.bob.store.sync();
  expect(g.server.items.get(x)!.conflict, "rig: Bob's browser cleared that conflict's flag").toBe(false);
  g.peerWrites(x, itemAt(NEWER), NEWER);
  await g.bob.store.sync();
  const earlierId = await conflictCopyId(x, late.rev);
  expect(passwordOf(g.bob, earlierId), "rig: Bob's browser holds its copy of the version at 3, under the id of that conflict").toBe(passwordAt(3));
  expect(passwordOf(g.bob, x), "rig: and the version at 5").toBe(passwordAt(NEWER));
  return { x, earlierId, earlierRev: late.rev };
}

describe("the conflict copy owed from a newer version held: its job ends only on this browser's own answer", () => {
  beforeAll(async () => {
    await initSodium();
  });
  beforeEach(() => {
    freshDb();
  });

  // PROVES: on the road with nothing under the copy's id (the older version served again with the flag, under a fresh
  //   rev), the copy of the newer version lands under the id derived from that rev, its put is stored before the flag's
  //   clear, the line is said once, after the copy's answer, exactly one row holds the newer version, and one more sync,
  //   once nothing is sent, sends no put: the checks of the rows below read true on this road, and the order they read
  //   is the one the server stored.
  // RED TODAY: none: a control, green today.
  // GREEN WITH: green as it is.
  it("control: with no row under the copy's id, the copy lands under the id derived from the flagged row's rev, before the flag's clear, and the line is said once, after its answer", async () => {
    const g = await copyRig();
    g.server.grades = true;
    const x = await g.itemSeenAt([2, NEWER]);
    const w = watch(g, x, [g.bob]);
    const flagged = g.replay(x, 2, true);
    await g.bob.store.sync();
    expect(passwordOf(g.bob, x), "rig: the flagged row is the item").toBe(passwordAt(2));
    await syncToQuiet(g);
    expect(rowsHoldingNewer(g, x, []).map((r) => r.itemId), "S1: one copy holds the newer version, under the id derived from the flagged row's rev").toEqual([await conflictCopyId(x, flagged.rev)]);
    const o = w.order();
    expect(o.copy, "S2: the copy's put is stored").toBeGreaterThanOrEqual(0);
    expect(o.clear, "S2: and the flag's clear after it").toBeGreaterThan(o.copy);
    expect(g.server.items.get(x)!.conflict, "the flag is cleared").toBe(false);
    expect(w.look(), "S3: the line that an older version won is said once").toBe(1);
    expect(w.atAnswers[0], "S3: and only after the answer to the copy's put").toBe(0);
    expect(allRowsHoldingNewer(g).length, "S6: exactly one row holds the newer version").toBe(1);
    expect(await putsSentByOneMoreSync(g), "quiet: one more sync, once nothing is sent, sends no put of any kind").toBe(0);
  });

  // PROVES: a live row of random bytes, served in the same answer as the flagged older row under the id the copy would
  //   take, never ends the copy's job: a copy of the newer version is on the server under an id other than that row's,
  //   no put of the item that clears its flag is stored before the copy's put, the line is said once, only after the
  //   answer to the copy's put, the row under that id is left as it is (a row this browser cannot open may be another
  //   device's genuine copy under a key it lacks: the copy never goes over it, and takes a fresh id instead), exactly one
  //   row holds the newer version, and one more sync, once nothing is sent, sends no put of any kind.
  // RED TODAY: the row under the copy's id does not open, so the copy's put is sent under that id; the server answers it
  //   as a conflict (the id is taken), and the job waits for an applied answer. The displaced row is put back and the
  //   newer version kept under an id derived from the copy's, and the same happens again at every sync: the line is
  //   never said, the flag is never cleared, a further copy of the newer version is made at each sync, and the browser
  //   never comes to rest.
  // GREEN WITH: a row held under the id the copy would take that does not open makes the copy take a fresh id, kept with
  //   the copy before its put leaves; the job ends on the answer to the copy's own put, which says the line.
  it("a row that does not open, served under the id the copy would take, never ends the copy's job and is left as it is: the newer version is copied under an id of its own, before the flag's clear, and the line is said once, after the copy's answer", async () => {
    const g = await copyRig();
    g.server.grades = true;
    const x = await g.itemSeenAt([2, NEWER]);
    const w = watch(g, x, [g.bob]);
    // In one answer: the version at 2 served again with the flag under a new rev, and a live row of random bytes in the
    // item's vault under the id derived from that rev.
    const flagged = g.replay(x, 2, true);
    const junkId = await conflictCopyId(x, flagged.rev);
    const junk = { ...g.serveRaw(junkId, toB64(randomBytes(96))) };
    expect(() => g.openRow(g.server.items.get(junkId)!), "rig: the row under the copy's id opens nowhere").toThrow();
    await g.bob.store.sync();
    expect(passwordOf(g.bob, x), "rig: the flagged row is the item").toBe(passwordAt(2));
    await syncToQuiet(g);
    expect(rowsHoldingNewer(g, x, [junkId]).length, "S1: a copy of the newer version is on the server, under an id other than the row of random bytes").toBeGreaterThan(0);
    expect(w.clearWentFirst(), "S2: no put of the item that clears its flag is stored before the copy's put").toBe(false);
    expect(w.look(), "S3: the line that an older version won is said once").toBe(1);
    expect(w.atAnswers[0], "S3: and only after the answer to the copy's put").toBe(0);
    const now = g.server.items.get(junkId)!;
    expect({ rev: now.rev, blob: now.blob, deleted: now.deleted }, "S5: the row under the id the copy would take is left as it is").toEqual({ rev: junk.rev, blob: junk.blob, deleted: false });
    expect(allRowsHoldingNewer(g).length, "S6: exactly one row holds the newer version").toBe(1);
    expect(await putsSentByOneMoreSync(g), "quiet: one more sync, once nothing is sent, sends no put of any kind").toBe(0);
  });

  // PROVES: the flagged older row served again at the rev of an earlier conflict, whose copy (of the version at 3) this
  //   browser holds and opens, never ends the copy's job: a copy of the newer version is on the server under an id other
  //   than the earlier copy's, no put of the item that clears its flag is stored before the copy's put, the line is said
  //   once, only after the answer to the copy's put, the earlier copy's row is left as it is, exactly one row holds the
  //   newer version, and one more sync, once nothing is sent, sends no put of any kind.
  // RED TODAY: the id the copy would take is the earlier copy's, which opens here, so no copy is sent and the job ends;
  //   the flag's clear then carries the older version, the newer one goes from the device, and nothing is said.
  // GREEN WITH: a row held under the id the copy would take that opens to another document makes the copy take a fresh
  //   id; a row found under the copy's id never ends the job.
  it("a flagged row served again at the rev of an earlier conflict, whose copy this browser holds, never ends the copy's job: the newer version is copied under an id of its own, before the flag's clear, the earlier copy is left as it is, and the line is said once, after the copy's answer", async () => {
    const g = await copyRig();
    g.server.grades = true;
    const { x, earlierId, earlierRev } = await earlierConflictThenNewer(g);
    const earlier = { ...g.server.items.get(earlierId)! };
    const w = watch(g, x, [g.bob]);
    replayAt(g, x, earlierRev);
    await g.bob.store.sync();
    expect(passwordOf(g.bob, x), "rig: the flagged row is the item").toBe(SECOND_PASSWORD);
    await syncToQuiet(g);
    expect(rowsHoldingNewer(g, x, [earlierId]).length, "S1: a copy of the newer version is on the server, under an id other than the earlier copy's").toBeGreaterThan(0);
    expect(w.clearWentFirst(), "S2: no put of the item that clears its flag is stored before the copy's put").toBe(false);
    expect(w.look(), "S3: the line that an older version won is said once").toBe(1);
    expect(w.atAnswers[0], "S3: and only after the answer to the copy's put").toBe(0);
    const now = g.server.items.get(earlierId)!;
    expect({ rev: now.rev, blob: now.blob, deleted: now.deleted }, "S4: the earlier copy's row is left as it is").toEqual({ rev: earlier.rev, blob: earlier.blob, deleted: false });
    expect(allRowsHoldingNewer(g).length, "S6: exactly one row holds the newer version").toBe(1);
    expect(await putsSentByOneMoreSync(g), "quiet: one more sync, once nothing is sent, sends no put of any kind").toBe(0);
  });

  // PROVES: as the row above, where the server takes the copy's put and its answer is lost, and the page is loaded again
  //   on the same offline copy: one row holds the newer version, the flag's clear is stored after the copy's put, the
  //   earlier copy is left as it is, the line is said once over both pages, only after an answer to the copy's put (the
  //   same put sent again and answered from the server's journal), and one more sync, once nothing is sent, sends no put
  //   of any kind. Bob's browser keeps its offline copy on persistent storage.
  // RED TODAY: as in the row above, no copy is sent at all: the newer version goes before the page is loaded again, and
  //   nothing is said on either page.
  // GREEN WITH: the copy's fresh id and its put are kept with the copy at rest before the put leaves; after a reload the
  //   job ends only on an answer to that put (sent again under its own change id), which says the line once.
  it("after the copy's put is taken and its answer lost, the page loaded again ends the job only on an answer to that put: one row holds the newer version, the flag's clear comes after the copy's put, and the line is said once over both pages", async () => {
    await withPersistentStorage(async () => {
      const g = await copyRig();
      g.server.grades = true;
      const { x, earlierId, earlierRev } = await earlierConflictThenNewer(g);
      const earlier = { ...g.server.items.get(earlierId)! };
      const pages: Browser[] = [g.bob];
      const w = watch(g, x, pages);
      // The server takes the copy's put, and its answer is lost on the way, once.
      g.server.loseAnswerOnce = w.isCopyPut;
      replayAt(g, x, earlierRev);
      await g.bob.store.sync().catch(() => undefined);
      const again = await reloadLeavingItsSync(g);
      pages.push(again);
      await syncToQuiet(g);
      expect(rowsHoldingNewer(g, x, [earlierId]).length, "S1: a copy of the newer version is on the server, under an id other than the earlier copy's").toBeGreaterThan(0);
      expect(w.clearWentFirst(), "S2: no put of the item that clears its flag is stored before the copy's put").toBe(false);
      expect(w.look(), "S3: the line that an older version won is said once, over both pages").toBe(1);
      expect(w.atAnswers[0], "S3: and only after an answer to the copy's put").toBe(0);
      const now = g.server.items.get(earlierId)!;
      expect({ rev: now.rev, blob: now.blob, deleted: now.deleted }, "S4: the earlier copy's row is left as it is").toEqual({ rev: earlier.rev, blob: earlier.blob, deleted: false });
      expect(allRowsHoldingNewer(g).length, "S6: exactly one row holds the newer version").toBe(1);
      expect(await putsSentByOneMoreSync(g), "quiet: one more sync, once nothing is sent, sends no put of any kind").toBe(0);
      expect(g.server.loseAnswerOnce, "rig: the copy's put was taken and its answer lost").toBeNull();
    });
  });

  // ==== the rig's own additions ====

  // PROVES: the additions of itemcountercopy.testkit.ts do what the rows above rely on: a push whose answer is lost is
  //   taken all the same, once, and its answer is not told; the change then waits on the device, and the same put sent
  //   again is answered from the server's journal, told once, and stored once.
  // RED TODAY: none: a control of the rig, green today.
  // GREEN WITH: green as it is; it reads nothing the change adds.
  it("rig: a push whose answer is lost is taken once and not told; the same put sent again is answered from the journal, told, and stored once", async () => {
    await withPersistentStorage(async () => {
      const g = await copyRig();
      const x = await g.itemSeenAt([3]);
      const told: Mutation[] = [];
      g.server.onAnswer = (answered) => told.push(...answered.filter((m) => m.itemId === x));
      g.server.loseAnswerOnce = (m) => m.op === "put" && m.itemId === x;
      const from = g.server.stored.length;
      await edit(g.bob, x, (d) => withPassword(d, FIRST_PASSWORD));
      expect(g.server.loseAnswerOnce, "the answer was lost, once").toBeNull();
      expect(g.openRow(g.server.items.get(x)!).login?.password, "the put was taken all the same").toBe(FIRST_PASSWORD);
      expect(told, "a lost answer is not told").toEqual([]);
      expect(g.bob.store.hasPendingSync(x), "the change waits on the device").toBe(true);
      await g.bob.store.sync();
      const puts = g.server.tried.filter((m) => m.op === "put" && m.itemId === x);
      expect(puts.length, "the put was sent again").toBeGreaterThanOrEqual(2);
      expect(new Set(puts.map((m) => m.mutationId)).size, "always under its own change id").toBe(1);
      expect(told.length, "the journal's answer is told").toBeGreaterThan(0);
      expect(g.server.stored.slice(from).filter((s) => s.m.itemId === x).length, "and the put is stored once").toBe(1);
      expect(g.bob.store.hasPendingSync(x), "nothing waits any more").toBe(false);
    });
  });
});
