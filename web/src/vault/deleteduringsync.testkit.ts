// Support for the web tests of a delete made while a sync writes on its own, and of two clears of one conflict flag
// (store.delete-during-sync.test.ts), on top of itemcounter.testkit.ts and itemcountercheck.testkit.ts, which are
// imported here and never changed. What it adds:
// - GradingServer: the check server, grading every change as the real server does. One revision count for the whole
//   server. A put at a stale base is kept and flagged, and the answer is a conflict with the row it displaced. A put over
//   a deletion is answered as a conflict with the deletion and brings the item back unflagged. A delete at a stale base
//   is refused with the live row and stores nothing. Every applied or conflicting answer is journaled, and a refused
//   delete sent again is answered with the row live then. Every change that reaches it is logged with its answer
//   ([answered]); a read of an item's versions can be held ([pauseAtVersionsOf], [atVersionsOf]); a push's answer can be
//   lost after it was stored ([loseAnswerFor]); [afterPush] runs after each push is stored.
// - deleteRig: Alice owns "Family", Bob is a writer with an offline copy, set up exactly as itemcountercheck.testkit.ts
//   checkRig sets them up, on a GradingServer; each page's ask grace is opened through its real gate, as checkRig does.
// - a second page of Bob's over the same offline copy (its grace opened the same way), and small reads the tests share.
// - editLeavingItsSave: an edit whose save's outcome a test leaves aside, the item read through readable() first, so a
//   closed ask throws and is never left aside as a failed save.
// - for the later scenes: putsFromBelow, the puts of an item that went from below a revision; replaceRow, the server
//   writing a given blob as an item's live row, flagged or not; rowThatDoesNotOpen, a blob sealed with
//   itemcounter.testkit.ts's sealWithCounter under a random key, so it does not open under the vault's key;
//   saveFromAnOlderOpen, an editor's save from the revision it was opened at, the item read through readable() first,
//   settled with its outcome.
// - HoldingServer and holdingRig: the next push carrying a change a test names is held before it is graded, until the
//   test releases it ([HoldingServer.pauseAtPushOf]); holdingRig sets up as deleteRig does, on a HoldingServer.
// Apart from that edit, which opens and saves an item as an editor does, nothing here asks the code under test to seal,
// open or judge anything.
// The helpers for the later scenes hold to that too, apart from saveFromAnOlderOpen, which opens and saves an item as an
// editor does, and rowThatDoesNotOpen, which seals a blob with sealWithCounter.
import { expect } from "vitest";
import type { ItemDoc, Mutation, MutationResult, PushResponse, WireItem } from "../api/types";
import { randomBytes } from "../crypto/provider";
import { openAskGrace } from "./askanswer.testkit";
import { ALICE, BOB, browser, type Browser, contact, listed, person } from "./fakesyncserver.testkit";
import { openVaultCache } from "./idbcache";
import { readable, sealWithCounter } from "./itemcounter.testkit";
import { CheckRig, CheckServer } from "./itemcountercheck.testkit";

/** One change that reached the server, and the status it was answered with. */
export interface Answered {
  readonly m: Mutation;
  readonly status: string;
}

/** A hold at a read of an item's versions: [reached] once the read waits, [release] lets it go on. */
export interface Pause {
  readonly reached: Promise<void>;
  release(): void;
}

/** The check server, grading as the real server does; see the head of this file. */
export class GradingServer extends CheckServer {
  answered: Answered[] = [];
  loseAnswerFor: ((m: Mutation) => boolean) | null = null;
  lost = false;
  afterPush: ((mutations: Mutation[], results: MutationResult[]) => void) | null = null;
  private hold: (() => Promise<void>) | null = null;
  private holdItem: string | null = null;

  /** The next read of [itemId]'s versions waits until the answer's [Pause.release] is called. */
  pauseAtVersionsOf(itemId: string): Pause {
    let reached: () => void = () => {};
    const atHold = new Promise<void>((r) => (reached = r));
    let release: () => void = () => {};
    const released = new Promise<void>((r) => (release = r));
    this.holdItem = itemId;
    this.hold = async () => {
      reached();
      await released;
    };
    return { reached: atHold, release };
  }

  /** At the next read of [itemId]'s versions, [during] runs to its end before the read is answered. */
  atVersionsOf(itemId: string, during: () => Promise<void> | void): void {
    this.holdItem = itemId;
    this.hold = async () => {
      await during();
    };
  }

  /** Whether a hold is armed and not yet reached. */
  holding(): boolean {
    return this.hold !== null;
  }

  override wireFor(userId: string) {
    const w = super.wireFor(userId);
    const versions = w.itemVersions;
    w.itemVersions = async (itemId: string) => {
      const h = this.hold;
      if (h !== null && itemId === this.holdItem) {
        this.hold = null;
        await h();
      }
      return versions(itemId);
    };
    const push = w.pushMutations;
    w.pushMutations = async (mutations: Mutation[]): Promise<PushResponse> => {
      const noAnswer = this.noAnswerFor;
      if (noAnswer !== null && mutations.some((m) => noAnswer(m))) {
        this.tried.push(...mutations);
        throw new TypeError("Failed to fetch");
      }
      const results: MutationResult[] = [];
      for (const m of mutations) {
        const done = this.pushed.get(m.mutationId);
        if (done !== undefined) {
          // Answered before: the journal's answer, a refused delete with the row live now.
          this.tried.push(m);
          this.sent.push(m);
          const again: MutationResult = { ...done };
          const live = this.items.get(m.itemId);
          if (m.op === "delete" && done.status === "conflict" && live !== undefined) {
            again.newItemRev = live.rev;
            again.serverItem = { ...live };
          }
          this.answered.push({ m, status: again.status });
          results.push(again);
          continue;
        }
        const prev = this.items.get(m.itemId);
        if (m.op === "delete" && prev !== undefined && !prev.deleted && m.baseItemRev < prev.rev) {
          // A delete at a stale base: refused with the live row; nothing is stored.
          this.tried.push(m);
          this.sent.push(m);
          const r: MutationResult = { mutationId: m.mutationId, status: "conflict", newItemRev: prev.rev, serverItem: { ...prev } };
          this.pushed.set(m.mutationId, r);
          this.answered.push({ m, status: r.status });
          results.push(r);
          continue;
        }
        const resp = await push([m]);
        const r = resp.results[0];
        if (r === undefined) continue;
        if (r.status === "applied" && m.op === "put" && prev !== undefined && (prev.deleted || m.baseItemRev < prev.rev)) {
          // Kept: over a deletion it brings the item back unflagged; at a stale base it is flagged. Either way the
          // answer is a conflict carrying the row it displaced.
          r.status = "conflict";
          r.serverItem = { ...prev };
          const stored = this.items.get(m.itemId);
          if (!prev.deleted && stored !== undefined) this.items.set(m.itemId, { ...stored, conflict: true });
        }
        this.answered.push({ m, status: r.status });
        results.push(r);
      }
      this.afterPush?.(mutations, results);
      const lose = this.loseAnswerFor;
      if (lose !== null && mutations.some((m) => lose(m))) {
        this.loseAnswerFor = null;
        this.lost = true;
        throw new TypeError("Failed to fetch");
      }
      return { rev: this.rev, results };
    };
    return w;
  }
}

/** The rig of itemcountercheck.testkit.ts on a {@link GradingServer}. */
export class DeleteRig extends CheckRig {
  declare readonly server: GradingServer;
}

/**
 * Alice owns "Family" (with one login of her own) and Bob is a writer of it who accepted, set up exactly as
 * itemcountercheck.testkit.ts checkRig sets it up, on a {@link GradingServer} that keeps a trash and old versions. Bob
 * keeps an offline copy.
 */
export async function deleteRig(): Promise<DeleteRig> {
  const server = new GradingServer();
  server.keepsTrash = true;
  const a = person(ALICE);
  const b = person(BOB);
  const cache = await openVaultCache(BOB);
  const alice = await browser(server, a, [contact(b, "Bob")]);
  const bob = await browser(server, b, [contact(a, "Alice")], { cache });
  const shared = await alice.store.createSharedVault("Family");
  await alice.store.addVaultMember(shared, BOB, "writer");
  await alice.store.save(null, { type: "login", name: "bank", login: { username: "a", password: "pw1" } }, [], undefined, shared);
  await bob.store.sync();
  expect((await bob.shared.answer(bob.shared.pendingAsks()[0]!, true)).kind, "rig: Bob accepts the vault").toBe("adopted");
  await bob.store.sync();
  expect(listed(bob.store, shared), "rig: Bob lists the vault").toBe(true);
  // The ask before a show is not the subject here: each page's grace is opened through its real gate, as checkRig does.
  await openAskGrace(alice.store);
  await openAskGrace(bob.store);
  return new DeleteRig(server, alice, bob, shared, true, cache) as DeleteRig;
}

/**
 * A second page of Bob's over the same offline copy, open before what follows; it has not synced yet. Its grace is
 * opened through its real gate, as the rig's other pages are.
 */
export async function secondPage(g: DeleteRig): Promise<Browser> {
  const page = await browser(g.server, g.bob.person, g.bob.contacts, { cache: await openVaultCache(BOB), again: g.bob.profile, sync: false });
  await openAskGrace(page.store);
  return page;
}

/**
 * An edit of [itemId] as itemcounter.testkit.ts `edit` makes one (the whole document [who] shows, changed by [change],
 * saved to its vault), for a test that leaves the save's own outcome aside (a save made offline, or one held at a read
 * of the versions). The item is read through readable() at once, outside that outcome: a closed ask, or an item that is
 * not shown, throws here and is never left aside as a failed save. Answers the save, settled with its outcome.
 */
export function editLeavingItsSave(who: Browser, itemId: string, change: (doc: ItemDoc) => ItemDoc): Promise<unknown> {
  const it = readable(who).openItem(itemId);
  if (it === undefined) throw new Error(`rig: ${itemId} is not shown`);
  return who.store.save(itemId, change(it.doc), [], undefined, it.vaultId).catch((e: unknown) => e);
}

/** [who] syncs [n] times; each outcome is left aside. */
export async function syncs(who: Browser, n: number): Promise<void> {
  for (let i = 0; i < n; i++) await who.store.sync().catch(() => undefined);
}

/** Waits, a millisecond at a time, until [cond] holds; a rig failure naming [what] after about four seconds. */
export async function waitFor(cond: () => boolean, what: string): Promise<void> {
  for (let i = 0; i < 4000; i++) {
    if (cond()) return;
    await new Promise((r) => setTimeout(r, 1));
  }
  throw new Error(`rig: waited in vain until ${what}`);
}

/** The server's row of [itemId] in a line: "deleted", or live with its rev, its flag and its password. */
export function rowLine(g: DeleteRig, itemId: string): string {
  const row = g.server.items.get(itemId);
  if (row === undefined) return "no row";
  if (row.deleted) return "deleted";
  let password: string | null;
  try {
    password = g.openRow(row).login?.password ?? null;
  } catch {
    password = "(does not open)";
  }
  return `live at rev ${row.rev}${row.conflict ? ", flagged" : ""}, ${password}`;
}

/** The vault's live rows other than [itemId] and the set-up's own, each as the password it opens to: its copies. */
export function copies(g: DeleteRig, itemId: string): (string | null)[] {
  return g.copiesOf(itemId).map((r) => {
    try {
      return g.openRow(r).login?.password ?? null;
    } catch {
      return "(does not open)";
    }
  });
}

/** The server writes [itemId]'s live row back as the live row with the flag, at a new rev, the live row archived first. */
export function reflag(g: DeleteRig, itemId: string): void {
  const live = g.server.items.get(itemId);
  if (live === undefined || live.deleted || !live.blob) throw new Error("rig: the item is live");
  const rev = ++g.server.rev;
  g.server.versions.set(itemId, [{ rev: live.rev, blob: live.blob, formatVersion: live.formatVersion, archivedAt: rev }, ...(g.server.versions.get(itemId) ?? [])]);
  g.server.items.set(itemId, { ...live, rev, updatedAt: rev, conflict: true });
}

/** The puts of [itemId] that reached the server from index [from] of its [GradingServer.answered] log on. */
export function putsSince(g: DeleteRig, itemId: string, from: number): Answered[] {
  return g.server.answered.slice(from).filter((a) => a.m.itemId === itemId && a.m.op === "put");
}

// ---- for the scenes of a row this page never opened, a delete made after a clear's request left, and an edit saved
// from an older opening ----

/** The puts of [itemId] from index [from] of the answered log on that went from a revision below [rev]. */
export function putsFromBelow(g: DeleteRig, itemId: string, rev: number, from: number): Answered[] {
  return putsSince(g, itemId, from).filter((a) => a.m.baseItemRev < rev);
}

/** A served row made not to open: [doc] sealed for ([vaultId], [itemId]) with the counter [k] under a key that is not the vault's. */
export function rowThatDoesNotOpen(vaultId: string, itemId: string, doc: ItemDoc, k: number): string {
  return sealWithCounter(randomBytes(32), vaultId, itemId, doc, String(k));
}

/** The server writes [blob] as [itemId]'s live row at a new rev, flagged as [conflict] says, the live row archived first. */
export function replaceRow(g: DeleteRig, itemId: string, blob: string, conflict: boolean): WireItem {
  const live = g.server.items.get(itemId);
  if (live === undefined || live.deleted || !live.blob) throw new Error("rig: the item is live");
  const rev = ++g.server.rev;
  g.server.versions.set(itemId, [{ rev: live.rev, blob: live.blob, formatVersion: live.formatVersion, archivedAt: rev }, ...(g.server.versions.get(itemId) ?? [])]);
  const row: WireItem = { ...live, rev, updatedAt: rev, conflict, attachmentIds: [], blob };
  g.server.items.set(itemId, row);
  return row;
}

/**
 * An editor's save of [itemId] whose copy was opened at [openedRev] (the store's save with that revision, as an editor
 * passes it), holding [doc]. The item is read through readable() first, so a closed ask throws here. Answers the save,
 * settled with its outcome.
 */
export function saveFromAnOlderOpen(who: Browser, itemId: string, doc: ItemDoc, openedRev: number): Promise<unknown> {
  const it = readable(who).openItem(itemId);
  if (it === undefined) throw new Error(`rig: ${itemId} is not shown`);
  return who.store.save(itemId, doc, [], undefined, it.vaultId, openedRev).catch((e: unknown) => e);
}

/** The grading server whose next push carrying a mutation a test names waits, before it is graded, until released. */
export class HoldingServer extends GradingServer {
  private pushHold: { when: (m: Mutation) => boolean; hold: () => Promise<void> } | null = null;

  /** The next push that carries a mutation [when] answers true for waits until the answer's [Pause.release] is called. */
  pauseAtPushOf(when: (m: Mutation) => boolean): Pause {
    let reached: () => void = () => {};
    const atHold = new Promise<void>((r) => (reached = r));
    let release: () => void = () => {};
    const released = new Promise<void>((r) => (release = r));
    this.pushHold = {
      when,
      hold: async () => {
        reached();
        await released;
      },
    };
    return { reached: atHold, release };
  }

  override wireFor(userId: string) {
    const w = super.wireFor(userId);
    const push = w.pushMutations;
    w.pushMutations = async (mutations: Mutation[]): Promise<PushResponse> => {
      const h = this.pushHold;
      if (h !== null && mutations.some((m) => h.when(m))) {
        this.pushHold = null;
        await h.hold();
      }
      return push(mutations);
    };
    return w;
  }
}

/** The rig of {@link deleteRig} on a {@link HoldingServer}. */
export class HoldingRig extends DeleteRig {
  declare readonly server: HoldingServer;
}

/** As {@link deleteRig}, set up the same way, on a {@link HoldingServer}. */
export async function holdingRig(): Promise<HoldingRig> {
  const server = new HoldingServer();
  server.keepsTrash = true;
  const a = person(ALICE);
  const b = person(BOB);
  const cache = await openVaultCache(BOB);
  const alice = await browser(server, a, [contact(b, "Bob")]);
  const bob = await browser(server, b, [contact(a, "Alice")], { cache });
  const shared = await alice.store.createSharedVault("Family");
  await alice.store.addVaultMember(shared, BOB, "writer");
  await alice.store.save(null, { type: "login", name: "bank", login: { username: "a", password: "pw1" } }, [], undefined, shared);
  await bob.store.sync();
  expect((await bob.shared.answer(bob.shared.pendingAsks()[0]!, true)).kind, "rig: Bob accepts the vault").toBe("adopted");
  await bob.store.sync();
  expect(listed(bob.store, shared), "rig: Bob lists the vault").toBe(true);
  await openAskGrace(alice.store);
  await openAskGrace(bob.store);
  return new HoldingRig(server, alice, bob, shared, true, cache) as HoldingRig;
}
