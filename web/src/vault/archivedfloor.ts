// The floor a seal over a flagged row goes above: one above the item's archived versions that open under the vault's
// key. The store's own sends and the one attempt to send what waits before the offline copy is wiped
// (vault/policywipe.ts) both seal there, from the same versions read.
import type { ItemVersion, Mutation, WireItem } from "../api/types";
import type { Account } from "./account";
import { nextItemCounter } from "./itemcounter";
import { envelopeProvenance } from "./itemhome";

/** What a seal above the archived versions needs of the open account. */
export type SealsAbove = Pick<Account, "canSealUnder" | "decryptItemCounted" | "openKeptItemCounted" | "sealItem">;

/**
 * The lowest counter a seal over [itemId]'s flagged row may write: one above the highest counter among its archived
 * [versions] that open under [vaultId]'s key as that item (1 where none does, so the seal's own next value stands).
 */
export function floorOverVersions(account: SealsAbove, itemId: string, vaultId: string, versions: readonly ItemVersion[]): number {
  let top = 0;
  for (const v of versions) {
    try {
      const row: WireItem = { itemId, vaultId, rev: v.rev, createdAt: v.archivedAt, updatedAt: v.archivedAt, deleted: false, conflict: false, formatVersion: v.formatVersion, attachmentIds: [], blob: v.blob };
      top = Math.max(top, account.decryptItemCounted(row).itemV);
    } catch {
      /* a version that does not open as this item never counts */
    }
  }
  return nextItemCounter(null, top, null);
}

/**
 * [m], a put, sealed again at [floor] where its own counter is below it (the same mutation id, so the server answers a
 * re-send once); answered as it is otherwise. Throws where the put does not open here.
 */
export function sealedAtFloor(account: SealsAbove, m: Mutation, floor: number): Mutation {
  if (m.op !== "put" || m.item === undefined) return m;
  const row: WireItem = { itemId: m.itemId, vaultId: m.vaultId, rev: 0, createdAt: 0, updatedAt: 0, deleted: false, conflict: false, formatVersion: m.item.formatVersion, attachmentIds: [...m.item.attachmentIds], blob: m.item.blob };
  const sent = account.openKeptItemCounted(row);
  if (sent.itemV >= floor) return m;
  const upload = account.sealItem(envelopeProvenance(m.vaultId), m.itemId, sent.doc, floor);
  return { ...m, item: { ...m.item, formatVersion: upload.formatVersion, blob: upload.blob } };
}

/**
 * [m], a put over a flagged row, sealed again above the item's archived [versions] as the store's own sends seal it;
 * null where it cannot be sealed here (its vault may not be sealed under now, or the put does not open).
 */
export function sealedAboveVersions(account: SealsAbove, m: Mutation, versions: readonly ItemVersion[]): Mutation | null {
  if (m.op !== "put" || m.item === undefined) return m;
  if (!account.canSealUnder(m.vaultId)) return null;
  try {
    return sealedAtFloor(account, m, floorOverVersions(account, m.itemId, m.vaultId, versions));
  } catch {
    return null;
  }
}
