import type { VaultInfo, VaultStore } from "../vault/store";
import { fill, VAULT_OPTION_OWNER_JOIN, VAULT_OWNED_BY, VAULT_OWNED_BY_INLINE, VAULT_OWNER_NOT_A_CONTACT, VAULT_OWNER_YOURS } from "./copy";
import { shownName } from "./itemtext";

/**
 * The owner of a vault drawn beside it wherever a vault is chosen or listed, so that a vault another person named to look
 * like one of the person's own never passes for it: the person's own vaults say they are theirs, another owner is named
 * only by this browser's own label for a current contact (cleaned as every shown name is), and anyone else by fixed words.
 * The owner comes from the vault's verified log as the store's member roster reads it (SharedLogSession.roster: the log's
 * owner, whose key in the log is the log's owner key, labelled only by ContactBook.currentFor), never the server's member
 * list, a display name, a role or the vault's own name.
 */

/**
 * Who owns a vault, as this browser knows it: the person's own ("yours": the personal vault, or a shared vault whose
 * verified log names this account its owner); another person this browser keeps as a current contact for the very owner
 * key the log names ("contact", with this browser's own label for them, as written); or anyone else ("stranger": not a
 * current contact here for that key, or no verified log held).
 */
export type VaultOwner = { readonly kind: "yours" } | { readonly kind: "contact"; readonly label: string } | { readonly kind: "stranger" };

/** Who owns vault [v] by [store]'s roster of its verified log; a store or a log that cannot tell is never taken to say a
 *  shared vault is the person's own. */
export function ownerOf(store: Pick<VaultStore, "memberRoster"> | null | undefined, v: Pick<VaultInfo, "vaultId" | "type">): VaultOwner {
  if (v.type === "personal") return { kind: "yours" };
  const roster = typeof store?.memberRoster === "function" ? store.memberRoster(v.vaultId) : null;
  const owner = Array.isArray(roster?.rows) ? roster.rows.find((r) => r.role === "owner") : undefined;
  if (owner === undefined) return { kind: "stranger" };
  if (owner.self) return { kind: "yours" };
  return owner.label === null ? { kind: "stranger" } : { kind: "contact", label: owner.label };
}

/** The contact's label as drawn, or null where it cleans to nothing (then the owner is drawn by the fixed words). */
function labelOf(o: VaultOwner): string | null {
  if (o.kind !== "contact") return null;
  const label = shownName(o.label);
  return label === "" ? null : label;
}

/** The owner's own line, under the vault's name (the Sharing list, the backup list): "Owned by …", or "Yours". */
export function ownerLine(o: VaultOwner): string {
  if (o.kind === "yours") return VAULT_OWNER_YOURS;
  return fill(VAULT_OWNED_BY, labelOf(o) ?? VAULT_OWNER_NOT_A_CONTACT);
}

/**
 * The owner words on one line, after a vault picker option's label: a contact's label in quotes, so free text the owner
 * chose cannot pass for the option's own words; the fixed words and "Yours" unquoted.
 */
export function ownerInline(o: VaultOwner): string {
  if (o.kind === "yours") return VAULT_OWNER_YOURS;
  const label = labelOf(o);
  return label === null ? fill(VAULT_OWNED_BY, VAULT_OWNER_NOT_A_CONTACT) : fill(VAULT_OWNED_BY_INLINE, label);
}

/** A vault picker option's whole text: [label] (with any "Shared:" marker and same-name tail) then the owner words. */
export function optionWithOwner(label: string, o: VaultOwner): string {
  return fill(VAULT_OPTION_OWNER_JOIN, label, ownerInline(o));
}
