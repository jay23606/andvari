import * as T from "./copy.ts";
import { nameFold, shownName } from "./itemtext.ts";

/** Read as it is drawn: cleaned as every shown name is (itemtext.ts shownName, core's label) and NFKC-folded, so a
 *  name that is drawn as the personal row's is read as the personal row's. */
const fold = nameFold;

/**
 * A vault's name as andvari shows it: the personal vault always by the name andvari writes, never read from its data;
 * a shared vault by its own name as every shown name is drawn (itemtext.ts shownName: one line, no format or control
 * character, cut at core's 200), except one that reads as the personal row's, which is shown as a shared vault with no
 * name, so that it never passes for the personal one, and one with nothing to read but spaces.
 * Which sentence a banner or a toast uses comes from the vault's kind, never from this name: the fold is a second line.
 * Kept apart from savevault.ts so that the page's banner can use it without the worker's modules.
 */
export function shownVaultName(name: string | null, personal: boolean): string | null {
  if (personal) return T.VAULT_ROW_PERSONAL;
  if (name === null || fold(name) === "" || fold(name) === fold(T.VAULT_ROW_PERSONAL)) return null;
  return shownName(name);
}

/**
 * The kind of vault an update's login lives in, and the name its banner may show: from the login's vault id
 * ([updatesVaultId]) against the session's personal vault id ([personalVaultId], undefined with no session), or the kind
 * kept when the login was caught ([kept]); never from the name. The personal vault is named by the name andvari writes; a
 * shared vault by shownVaultName. Whatever cannot be told is a shared vault with no name: an update with no vault id (kept
 * by an older worker), no session to compare with and no kind kept, or no personal vault in force ("": nothing is
 * personal then).
 */
export function updateOfferVault(
  updatesVaultId: string | null | undefined,
  kept: boolean | undefined,
  personalVaultId: string | undefined,
  name: string | null,
): { updatesPersonal: boolean; vaultName: string | null } {
  if (typeof updatesVaultId !== "string" || updatesVaultId === "") return { updatesPersonal: false, vaultName: null };
  const personal = typeof kept === "boolean" ? kept : personalVaultId === undefined ? undefined : personalVaultId !== "" && updatesVaultId === personalVaultId;
  if (personal === undefined) return { updatesPersonal: false, vaultName: null };
  return personal ? { updatesPersonal: true, vaultName: T.VAULT_ROW_PERSONAL } : { updatesPersonal: false, vaultName: shownVaultName(name, false) };
}
