import type { VaultInfo, VaultStore } from "../vault/store";
import { fill, SAME_NAME_MADE, SAME_NAME_NTH, SAME_NAME_UNDATED } from "./copy";
import { nameFold, shownName } from "./itemtext";

/**
 * Whether another vault in [all] reads as [v]'s name: the two names are equal once each is cleaned as it is shown
 * (itemtext.ts shownName, core's label) and NFKC-folded (nameFold), so a zero-width space, a direction mark, a no-break
 * space or fullwidth letters never make a look-alike name pass for a different one.
 */
export function sharesName(v: Pick<VaultInfo, "vaultId" | "name">, all: readonly Pick<VaultInfo, "vaultId" | "name">[]): boolean {
  const fold = nameFold(v.name);
  return all.some((o) => o.vaultId !== v.vaultId && nameFold(o.name) === fold);
}

/**
 * Two vaults of one name in one list (a move's fresh vault beside the one from an earlier try, two vaults a person named
 * alike, a vault another owner named to look like one of the person's): each is shown with when it was made, so that
 * "the one from the earlier try" can be told apart and named. Where the made times cannot tell the group apart (one of
 * them is not known, or two read the same minute), every vault of the group is shown with its place among the group
 * ordered by vault id, and how many (the extension's savevault.ts rowLines does the same), so no two read alike and each
 * keeps its number however the list is ordered. A name no other vault in [all] shares is shown as it is shown
 * everywhere (shownName); the same-name check is {@link sharesName}. [all] is every vault the device lists (the store's
 * whole list), not only the choices drawn beside it, so a look-alike of a vault the person cannot choose there is told
 * apart too.
 */
export function vaultLabel(v: Pick<VaultInfo, "vaultId" | "name" | "createdAt">, all: readonly Pick<VaultInfo, "vaultId" | "name" | "createdAt">[]): string {
  if (!sharesName(v, all)) return shownName(v.name);
  const fold = nameFold(v.name);
  const group = [v, ...all.filter((o) => o.vaultId !== v.vaultId && nameFold(o.name) === fold)];
  const made = group.map((o) => (knownMade(o.createdAt) ? madeWhen(o.createdAt) : null));
  if (made.every((m) => m !== null) && new Set(made).size === group.length) {
    return fill(SAME_NAME_MADE, shownName(v.name), madeWhen(v.createdAt));
  }
  const byId = group.map((o) => o.vaultId).sort((a, b) => (a < b ? -1 : a > b ? 1 : 0));
  return fill(SAME_NAME_NTH, shownName(v.name), String(byId.indexOf(v.vaultId) + 1), String(group.length));
}

/** A made time a date can hold: a time past the year 275760 is as good as none. */
function knownMade(ms: number | undefined): ms is number {
  return !!ms && Number.isFinite(new Date(ms).getTime());
}

/** Every vault's label, by id ({@link vaultLabel}). */
export function vaultLabels(all: readonly Pick<VaultInfo, "vaultId" | "name" | "createdAt">[]): Map<string, string> {
  return new Map(all.map((v) => [v.vaultId, vaultLabel(v, all)] as const));
}

/** The label of [vaultId] among the store's vaults, or [name] as shown when the store does not list it (a name the move kept). */
export function storeVaultLabel(store: Pick<VaultStore, "vaults">, vaultId: string | null, name: string): string {
  const all = store.vaults();
  const v = vaultId === null ? undefined : all.find((x) => x.vaultId === vaultId);
  return v === undefined ? shownName(name) : vaultLabel({ ...v, name }, all);
}

/** "November 16, 9:31 PM": the day and the minute, since the vault from an earlier try is often made the same day. */
export function madeWhen(ms: number | undefined): string {
  if (!ms) return SAME_NAME_UNDATED;
  return new Date(ms).toLocaleString(undefined, { month: "long", day: "numeric", hour: "numeric", minute: "2-digit" });
}
