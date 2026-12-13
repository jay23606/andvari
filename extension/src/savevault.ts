import * as T from "./copy.ts";
import { fillApproved } from "./errors.ts";
import { nameFold, shownName } from "./itemtext.ts";
import type { ListedVault, RowOwner, RowReason, SaveVaultRow } from "./messages.ts";
import type { OwnerContact } from "./accountstate.ts";
import type { VaultState } from "./vaultlogchain.ts";
import { sharedWriteHead, type WriteGateFacts } from "./writegate.ts";

/**
 * Where a new login is saved (decided on 4 December 2026): the toolbar popup's switch names the vault, the options page
 * holds the default. The default starts at the personal vault and is kept until changed; the switch starts at the
 * default and holds until andvari locks or the browser closes; changing the default also sets the switch. A vault the
 * write gate refuses is never swapped for another without a word: it is shown by its own name and the save waits for
 * the person's choice. LEAF module: no chrome.
 */

export type { ListedVault, RowOwner, RowReason, SaveVaultRow };

/** The gate's facts about one shared vault, with what the row needs besides. */
export interface RowFacts extends WriteGateFacts {
  /** The held log is still short of a head the server named (vaultloghold.ts `HeldJudgement.partRead`). */
  readonly partRead: boolean;
  /** A check of this vault can still end in this session ({@link CHECK_SETTLES}). */
  readonly checkOpen: boolean;
}

/** How many settles of the shared vaults a vault may stay "still checking" before its row is left out. */
export const CHECK_SETTLES = 3;

/** The extension's own standings for a log it could not read (vaultloghold.ts `LogStanding`). */
const OWN_UNREAD = new Set(["unavailable", "unreadable", "too_long", "refused", "unreachable"]);

/**
 * The row of one shared vault, from the gate's facts, in one fixed order; null where the vault gets no row. Under a fork
 * block or a session the server ended no vault is listed; a vault this account is not a member of, or one purged, gets
 * no row; then a waiting delete, a frozen log, a log that failed or could not be read, a check not ended yet, a
 * withheld log, the reader's role; a role the gate does not know gets no row. Only an owner or a writer the gate lets
 * write reads as choosable.
 */
export function vaultRowReason(f: RowFacts): RowReason | null {
  if (f.forkBlock || f.serverEnded) return null;
  const kind = f.standing?.kind ?? "unknown";
  if (kind === "purged" || kind === "removed") return null;
  const s = f.standing?.state ?? null;
  if (s !== null && !Object.prototype.hasOwnProperty.call(s.members, f.me)) return null;
  if (s !== null && s.deleteId !== null) return "deleted";
  if (kind === "frozen") return "frozen";
  if (kind === "failed" || OWN_UNREAD.has(kind)) return "failed";
  const m = s === null ? undefined : s.members[f.me];
  const keyPending = !f.keyHeld || f.keyAdd === undefined || (m !== undefined && f.keyAdd !== (m.addSeq ?? 0)) || f.readOnly !== undefined;
  if (kind === "unknown" || (kind === "withheld" && f.partRead) || keyPending) return f.checkOpen ? "checking" : null;
  if (kind === "withheld") return "withheld";
  if (kind !== "verified" || m === undefined) return null;
  if (m.role === "reader") return "reader";
  if (m.role !== "owner" && m.role !== "writer") return null;
  return sharedWriteHead(f) !== null ? m.role : null;
}

/** Whether a new login may be saved in a vault with this row. */
export function choosable(reason: RowReason | null): boolean {
  return reason === "owner" || reason === "writer";
}

/** A vault's name as andvari shows it (vaultname.ts). */
export { shownVaultName } from "./vaultname.ts";

const SECOND: Record<RowReason, string> = {
  owner: T.VAULT_ROW_OWNER,
  writer: T.VAULT_ROW_WRITER,
  reader: T.VAULT_ROW_READER,
  checking: T.VAULT_ROW_CHECKING,
  withheld: T.VAULT_ROW_WITHHELD,
  failed: T.VAULT_ROW_FAILED,
  frozen: T.VAULT_ROW_FROZEN,
  deleted: T.VAULT_ROW_DELETED,
};

/**
 * Who owns a shared vault ({@link RowOwner}), from the verified state of its log held here ([state]: its `owner` and
 * `ownerKey`) and the account's own contact records ([contacts], by user id): this account ([me]) is the person's own;
 * another owner is named only where the account keeps a contact for that user whose identity key is the very owner key
 * the log names; anyone else, and a vault with no verified state held, by the fixed words. Never the server's member
 * list, a display name, a role or the vault's own name.
 */
export function rowOwner(
  state: Pick<VaultState, "owner" | "ownerKey"> | null | undefined,
  me: string,
  contacts: Readonly<Record<string, OwnerContact>> | null | undefined,
): RowOwner {
  if (!state) return { kind: "stranger" };
  if (state.owner === me) return { kind: "yours" };
  const c = contacts && Object.prototype.hasOwnProperty.call(contacts, state.owner) ? contacts[state.owner] : undefined;
  return c !== undefined && c.identityPub === state.ownerKey ? { kind: "contact", label: c.label } : { kind: "stranger" };
}

/** The owner line drawn under a row's name: "Yours", or "Owned by" the contact's label as every name is shown, or the
 *  fixed words (a label that cleans to nothing is drawn by them too). Never cut short. */
export function ownerLine(o: RowOwner): string {
  if (o.kind === "yours") return T.VAULT_ROW_YOURS;
  const label = o.kind === "contact" ? shownName(o.label) : "";
  return fillApproved(T.VAULT_ROW_OWNED_BY, label === "" ? T.VAULT_ROW_OWNER_NOT_A_CONTACT : label);
}

/**
 * A row's lines: the name, then the owner line ({@link ownerLine}: the personal row is always the person's own; a shared
 * row has one where the worker handed its owner), then the kind line ({@link kindLines}). [second] holds the owner line
 * and the kind line in that order, one per line ("\n" between them: neither line can hold one, every name in it being
 * cleaned to one line); vaultrows.ts draws each as its own line.
 */
export function rowLines(r: SaveVaultRow, all: readonly ListedVault[] = [r]): { first: string; second: string | null } {
  const lines = kindLines(r, all);
  const owner = r.personal ? T.VAULT_ROW_YOURS : r.owner === undefined ? null : ownerLine(r.owner);
  if (owner === null) return lines;
  return { first: lines.first, second: lines.second === null ? owner : `${owner}\n${lines.second}` };
}

/**
 * A row's name and kind line: the personal row has its name only; every shared row says it is a shared vault, and why. Among
 * [all] (the rows drawn with it, and every other shared vault the session lists, drawn or not), a shared row whose name reads the same as another's (nameFold: cleaned as shown and
 * NFKC-folded) is told apart in its second line: by when each vault was made where every such row's made time is known
 * and they all differ, else by its place among the rows of that name, so two look-alike vaults never draw alike.
 */
function kindLines(r: SaveVaultRow, all: readonly ListedVault[]): { first: string; second: string | null } {
  if (r.personal) return { first: T.VAULT_ROW_PERSONAL, second: null };
  // The name as every shown name is drawn (itemtext.ts shownName; the worker's name is already so, and cleaning twice
  // changes nothing).
  const first = r.name === null ? T.VAULT_ROW_NAME_UNKNOWN : shownName(r.name);
  const second = SECOND[r.reason];
  const fold = nameFold(first);
  const alike = all.filter((o) => !o.personal && nameFold(o.name ?? T.VAULT_ROW_NAME_UNKNOWN) === fold);
  if (alike.length < 2) return { first, second };
  // A made time no date can hold (past the year 275760) is as good as none: the rows are then told apart by place.
  const made = alike.map((o) => (o.createdAt && Number.isFinite(new Date(o.createdAt).getTime()) ? madeWhen(o.createdAt) : null));
  if (made.every((m) => m !== null) && new Set(made).size === alike.length) {
    return { first, second: fillApproved(T.VAULT_ROW_SAME_NAME_MADE, second, madeWhen(r.createdAt!)) };
  }
  // Ordered by vault id, not by the order the rows came in, so each vault keeps its number from one opening to the next.
  const byId = [...alike].sort((a, b) => (a.vaultId < b.vaultId ? -1 : a.vaultId > b.vaultId ? 1 : 0));
  const place = byId.findIndex((o) => o.vaultId === r.vaultId) + 1;
  return { first, second: fillApproved(T.VAULT_ROW_SAME_NAME_NTH, second, String(place), String(alike.length)) };
}

/**
 * The lines each of [rows] draws (vaultrows.ts renderVaultRows): rows whose names read the same are told apart
 * ({@link rowLines}) among all the rows and every other shared vault the session lists ([listed], from the worker's
 * "saveVaults" answer), so a row whose name reads like a vault that gets no row is told apart too. Only [rows] are drawn.
 */
export function vaultRowLines(rows: readonly SaveVaultRow[], listed: readonly ListedVault[] = []): { first: string; second: string | null }[] {
  const all: readonly ListedVault[] = [...rows, ...listed.filter((o) => !rows.some((r) => r.vaultId === o.vaultId))];
  return rows.map((r) => rowLines(r, all));
}

/** "November 16, 9:31 PM": the day and the minute a vault was made, as the web writes it (web vaultlabel.ts madeWhen). */
export function madeWhen(ms: number): string {
  return new Date(ms).toLocaleString(undefined, { month: "long", day: "numeric", hour: "numeric", minute: "2-digit" });
}
