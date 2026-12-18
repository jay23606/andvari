// Support for the web rows of the conflict copy owed from a newer version held (store.item-counter-copy.test.ts), on top
// of itemcounter.testkit.ts and itemcountercheck.testkit.ts, which are imported here and never changed. What it adds:
// - CopyServer: the check server of itemcountercheck.testkit.ts that also keeps, in order, every mutation it stored (a
//   change it took: answered applied, or conflict), each with whether the item's live row carried the conflict flag just
//   before; that takes one push carrying a mutation a test names and then loses its answer, once; and that tells a test
//   as each answer leaves it, with the mutations the answer is for (a lost answer never leaves);
// - copyRig: the same two browsers and shared vault as checkRig, set up the same way, on a CopyServer;
// - replayAt: the archived version of an item that was the live row at a given rev, served again as the live row under
//   that same rev, with the conflict flag.
// Nothing here asks the code under test to seal, open or judge anything. Change an assertion only with a written security
// review.
import "fake-indexeddb/auto";
import { expect } from "vitest";
import type { Mutation, PushResponse, WireItem } from "../api/types";
import { openAskGrace } from "./askanswer.testkit";
import { ALICE, BOB, browser, contact, listed, person } from "./fakesyncserver.testkit";
import { openVaultCache } from "./idbcache";
import type { CounterRig } from "./itemcounter.testkit";
import { CheckRig, CheckServer } from "./itemcountercheck.testkit";

/** One mutation the server stored, in the order it stored them. */
export interface Stored {
  readonly m: Mutation;
  /** How it was answered: `applied`, or `conflict` (taken all the same, over a live row whose rev was not its base). */
  readonly status: "applied" | "conflict";
  /** Whether the item's live row carried the conflict flag just before (read once per push, before the push is taken). */
  readonly flaggedBefore: boolean;
}

/**
 * The check server of itemcountercheck.testkit.ts with three additions. [stored]: every mutation the server stored, in
 * order; a re-send of a mutation id it has seen is answered from its journal and is not stored again. [loseAnswerOnce]:
 * a push carrying a mutation this answers true for is taken as sent, and then its answer is lost (the request fails as
 * with no answer); it is cleared as it fires, so the next push is answered. [onAnswer]: called as each answer leaves the
 * server, with the mutations of the push it answers.
 */
export class CopyServer extends CheckServer {
  stored: Stored[] = [];
  loseAnswerOnce: ((m: Mutation) => boolean) | null = null;
  onAnswer: ((answered: readonly Mutation[]) => void) | null = null;

  override wireFor(userId: string) {
    const w = super.wireFor(userId);
    const push = w.pushMutations;
    w.pushMutations = async (mutations: Mutation[]): Promise<PushResponse> => {
      const before = mutations.map((m) => {
        const row = this.items.get(m.itemId);
        return { m, fresh: !this.pushed.has(m.mutationId), flaggedBefore: row !== undefined && !row.deleted && row.conflict };
      });
      const resp = await push(mutations);
      for (const b of before) {
        const status = resp.results.find((r) => r.mutationId === b.m.mutationId)?.status;
        if (b.fresh && (status === "applied" || status === "conflict")) this.stored.push({ m: b.m, status, flaggedBefore: b.flaggedBefore });
      }
      const lose = this.loseAnswerOnce;
      if (lose !== null && mutations.some((m) => lose(m))) {
        this.loseAnswerOnce = null;
        throw new TypeError("Failed to fetch");
      }
      this.onAnswer?.(mutations);
      return resp;
    };
    return w;
  }
}

/** The rig of itemcounter.testkit.ts on a {@link CopyServer}. */
export class CopyRig extends CheckRig {
  declare readonly server: CopyServer;
}

/**
 * Alice owns "Family" (with one login of her own) and Bob is a writer of it who accepted, set up exactly as
 * itemcountercheck.testkit.ts checkRig sets it up, on a {@link CopyServer} that keeps a trash and old versions. Bob keeps
 * an offline copy.
 */
export async function copyRig(): Promise<CopyRig> {
  const server = new CopyServer();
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
  // The ask before a show is not the subject here: each page's grace is opened through its real gate.
  await openAskGrace(alice.store);
  await openAskGrace(bob.store);
  return new CopyRig(server, alice, bob, shared, true, cache);
}

/**
 * The server writes the archived version of [itemId] that was its live row at [rev] back as the live row, under that
 * same rev and with the conflict flag (the live version archived first; the server's counter moves on, as at any write).
 * Answers the row served.
 */
export function replayAt(g: CounterRig, itemId: string, rev: number): WireItem {
  const live = g.server.items.get(itemId);
  if (live === undefined) throw new Error(`rig: the server holds no row of ${itemId}`);
  const versions = g.server.versions.get(itemId) ?? [];
  const old = versions.find((v) => v.rev === rev);
  if (old === undefined) throw new Error(`rig: the server keeps no version of ${itemId} at rev ${rev}`);
  const archived = !live.deleted && live.blob ? [{ rev: live.rev, blob: live.blob, formatVersion: live.formatVersion, archivedAt: g.server.rev + 1 }] : [];
  g.server.versions.set(itemId, [...archived, ...versions]);
  g.server.rev++;
  const row: WireItem = { ...live, rev, updatedAt: rev, deleted: false, conflict: true, formatVersion: old.formatVersion, attachmentIds: [], blob: old.blob };
  g.server.items.set(itemId, row);
  return row;
}
