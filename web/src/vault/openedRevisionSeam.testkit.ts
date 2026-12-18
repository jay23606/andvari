import type { ItemDoc, Mutation } from "../api/types";
import { conflictCopyId, type PendingUpload, type VaultItem, type VaultStore } from "./store";

/**
 * THE SEAM OF THE WEB TESTS of this set: the only web test file that whoever makes the change may edit, and only to
 * align a name (a function, a parameter, a field) with the code the change adds. The tests were written ahead of the
 * change, from a written review; no assertion, fixture value or rig step outside this file changes without that
 * review's written yes.
 *
 * Each entry says what it must MEAN. The right-hand side is today's code. Entries marked PLACEHOLDER stand in for
 * something today's code does not do: today they type-check against the real code and do not do what they mean, so the
 * tests that need them fail; the change replaces the body with a call to the product's own code of that meaning. A body
 * only calls product code with the test's values mapped: no test of a revision, no filter, no retry, no read of the
 * server. An entry that cannot keep its meaning with the real code is a question for the written review, not an edit.
 *
 * The defect these tests pin: the vault's editor saves the copy of the item it made as it opened (its name, user name,
 * addresses, a card's plain fields, the favourite mark, the check record and the list of files) on top of a change that
 * reached this browser meanwhile. The put goes from the revision the browser holds NOW, so the server sees no conflict,
 * makes no conflict copy, and the newer change is reverted without a word. The fix chosen: the editor's save goes from
 * the revision the editor OPENED ON, so a change made meanwhile meets the conflict handling that exists today. Neither
 * version is lost.
 */

/**
 * MEANING: the copy of item [itemId] that the vault's editor opens on (its hidden fields held closed), with the item's
 * vault and the revision it was made from ([VaultItem.rev]). The rig takes the editor's own copy of its document from it,
 * as the editor does.
 *
 * TODAY: [VaultStore.editItem]. MUST BECOME: unchanged, or the product's call the vault's editor opens on.
 */
export function openEditor(store: VaultStore, itemId: string): VaultItem {
  const it = store.editItem(itemId);
  if (it === undefined) throw new Error("the item does not open for an edit");
  return it;
}

/**
 * PLACEHOLDER. MEANING: the editor of [opened] saves [doc] (with [files] new files, as the editor sends them): the put
 * goes from the revision the editor OPENED ON ([opened].rev), never from the one the browser holds at the save, so a
 * change that reached this browser meanwhile meets the conflict handling and is kept. This is the save the vault's
 * editor makes (`Vault.tsx`, its `save`).
 *
 * TODAY: [VaultStore.save] as the vault's editor calls it, which passes no revision: the store goes from the item it
 * holds now (`existing?.rev`). MUST BECOME: the product's save with the opened revision passed, as the vault's editor
 * makes it.
 */
export async function saveEdit(store: VaultStore, opened: VaultItem, doc: ItemDoc, files: PendingUpload[] = []): Promise<void> {
  await store.save(opened.itemId, doc, files, undefined, opened.vaultId, opened.rev);
}

/** MEANING: a new item saved into the personal vault. TODAY and after: [VaultStore.save] with no item. */
export async function addItem(store: VaultStore, doc: ItemDoc): Promise<void> {
  await store.save(null, doc);
}

/**
 * MEANING: the base revision of the first put of item [itemId] among [sent], the mutations the server received from the
 * moment a save began (the store's put as it left the browser); null where none.
 *
 * TODAY and after: read as it is.
 */
export function sentBase(sent: readonly Mutation[], itemId: string): number | null {
  return sent.find((m) => m.itemId === itemId && m.op === "put")?.baseItemRev ?? null;
}

/**
 * MEANING: the conflict copies of item [itemId] that the person can see in this browser: the items of the vault list
 * ([VaultStore.list]) whose id is a conflict copy's id of the item at a revision up to [upToRev], by the shared
 * derivation ([conflictCopyId]). Ids, in the list's order.
 *
 * TODAY and after: the list, read as it is.
 */
export async function copiesOf(store: VaultStore, itemId: string, upToRev: number): Promise<string[]> {
  const ids = new Set<string>();
  for (let rev = 1; rev <= upToRev; rev++) ids.add(await conflictCopyId(itemId, rev));
  return store
    .list()
    .map((i) => i.itemId)
    .filter((id) => ids.has(id));
}

/**
 * MEANING: the person in this browser is told that item [itemId] met a change made elsewhere, the way a conflict copy is
 * told today: the copy stands in the vault list as an item of its own, beside the item. A conflict copy raises no notice
 * of its own today (no kind of [VaultStore.notices] is about one), so no other notice is asked.
 *
 * TODAY and after: whether [copiesOf] lists one. MUST BECOME: unchanged, unless a written decision adds a notice for a
 * conflict copy; then the read of that notice for [itemId].
 */
export async function told(store: VaultStore, itemId: string, upToRev: number): Promise<boolean> {
  return (await copiesOf(store, itemId, upToRev)).length > 0;
}
