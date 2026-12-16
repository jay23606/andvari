// The names the tests of a conflict copy of an item with files take from the web vault's store. Only the right-hand side
// of an entry may be replaced, by a call that keeps what the entry says it MEANS; nothing else in this file changes
// without a written review (old -> new). An entry never filters, retries, sends or repairs anything: what the store did
// is its answer.
import type { ItemDoc, Mutation, WireItem } from "../api/types";
import type { Browser } from "./fakesyncserver.testkit";
import type { VaultCache } from "./idbcache";

/**
 * 1. Whether [b]'s store tells the person, for [vaultId], that a conflict copy has not reached the server yet and is kept
 * in this browser: the structure the page reads (a notice's kind, or a conflict state the store keeps), never its words.
 * A notice whose meaning is that a change was dropped or could never be applied ("write-rejected" as it stands) does not
 * count: the copy is not dropped. PLACEHOLDER: nothing says it today.
 */
export function toldCopyWaits(b: Browser, vaultId: string): boolean {
  return b.store.notices().some((n) => n.vaultId === vaultId && n.kind === "conflict-copy-waits");
}

/**
 * 2. Every version of an item [b]'s browser keeps to send again, opened whole: the puts waiting in its kept queue, and
 * the conflict copies it holds in memory for the next send. Where the change keeps a losing version that waits for its
 * copy somewhere else (a record of its own, the displaced row as served), that place is added here, opened the same way.
 * Today: the kept queue and the copies held in memory.
 */
export async function versionsKept(b: Browser): Promise<ItemDoc[]> {
  const store = b.store as unknown as { cache: VaultCache; unmadeConflictCopies: { displaced: { item: WireItem } }[] };
  const out: ItemDoc[] = [];
  const open = (row: WireItem): void => {
    try {
      out.push(b.account.decryptItem(row));
    } catch {
      /* a row this browser cannot open is not a version it keeps for this vault */
    }
  };
  const queued: Mutation[] = await store.cache.pending();
  for (const m of queued) {
    if (m.op !== "put" || m.item === undefined) continue;
    open({ itemId: m.itemId, vaultId: m.vaultId, rev: 0, createdAt: 0, updatedAt: 0, deleted: false, conflict: false, formatVersion: m.item.formatVersion, attachmentIds: m.item.attachmentIds, blob: m.item.blob });
  }
  for (const held of store.unmadeConflictCopies) open(held.displaced.item);
  return out;
}

/**
 * 3. Every body [b]'s browser keeps at rest for a conflict copy that has not landed: the stored form of the losing
 * version's files (whatever record the store keeps them in, read as it is stored, never opened), so that the copy can be
 * uploaded from them after the server has swept the originals. Today: nothing is kept. PLACEHOLDER.
 */
export async function fileBodiesKept(b: Browser): Promise<Uint8Array[]> {
  const cache = (b.store as unknown as { cache: VaultCache }).cache;
  const out: Uint8Array[] = [];
  for (const job of await cache.conflictCopyJobs()) for (const body of await cache.conflictCopyBodies(job.copyId)) out.push(body.sealed);
  return out;
}

/**
 * 4. The line the person is told, once, when [b]'s store gives up a conflict copy of the item named [itemName] because
 * the server refused the copy for good: the approved wording that says the copy could not be saved and that the change is
 * still in the item's history, as the page words that notice (the same call the page uses). The tests match the store's
 * lines against this, never against a literal. PLACEHOLDER: no such line today.
 */
export function givenUpLine(itemName: string): string | null {
  // The page's own call (Vault.tsx noticeBody), reached by the bundler's eager glob import: this file names no module.
  // @ts-expect-error -- import.meta.glob is the bundler's, typed nowhere in this build
  const page = import.meta.glob("../ui/Vault.tsx", { eager: true })["../ui/Vault.tsx"] as { noticeBody: (n: unknown) => { body: string } };
  return page.noticeBody({ id: "", vaultId: "", vaultName: "", kind: "conflict-copy-given-up", reason: "refused", itemName, road: "push" }).body;
}

/**
 * 5. The words of every notice [b]'s store holds for [vaultId], as the page says them: each notice turned into its line by
 * the same call the page uses. PLACEHOLDER: nothing is turned into words here today.
 */
export function linesSaid(b: Browser, vaultId: string): string[] {
  // The page's own call (Vault.tsx noticeBody), reached by the bundler's eager glob import: this file names no module.
  // @ts-expect-error -- import.meta.glob is the bundler's, typed nowhere in this build
  const page = import.meta.glob("../ui/Vault.tsx", { eager: true })["../ui/Vault.tsx"] as { noticeBody: (n: unknown) => { body: string } };
  return b.store.notices().filter((n) => n.vaultId === vaultId).map((n) => page.noticeBody(n).body);
}
