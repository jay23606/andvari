// What the tests of a shared vault's owner, shown in the extension's switch that says where a new login is saved, take
// from the product. Only the right-hand side of an entry may be replaced, by a single call or value that keeps what the
// entry says it MEANS; nothing else in this file changes without a written review. An entry never cleans, looks up or
// repairs a name on the test's behalf: what the product draws is its answer.
import { rowLines, type SaveVaultRow } from "./savevault.ts";

/**
 * The lines the toolbar popup's switch and the options page's default draw for each of [rows] (the worker's
 * "saveVaults" answer), in the rows' order: exactly the texts vaultrows.ts renderVaultRows writes into each row, the
 * first line (the name) and the second line (or null). Where the fix draws more for a row (its owner, a third line),
 * this entry hands that back too, in [second] or appended to it. Today: rowLines of each row on its own.
 */
export function drawnOwnerRows(rows: readonly SaveVaultRow[]): { vaultId: string; first: string; second: string | null }[] {
  return rows.map((r) => ({ vaultId: r.vaultId, ...rowLines(r, rows) }));
}

/**
 * A name as the extension shows it: one safe line, the TypeScript twin of core ItemText.label
 * (core/src/commonMain/kotlin/io/silencelen/andvari/core/app/content/ItemText.kt:18-56). The product's own function.
 * PLACEHOLDER: the name as written (the extension has no such function yet).
 */
export const shownName: (raw: string) => string = (raw) => rowLines({ vaultId: "", personal: false, name: raw, reason: "writer" }).first;

/**
 * The fixed words a row draws in place of the owner of a shared vault who is not one of the account's contacts with
 * the owner key the vault's log names. Never a name.
 * Approved wording when filled; until then a text no build draws.
 */
export const NOT_A_CONTACT: string = "someone you're not connected with";

/**
 * What a row draws for the person's own vault (the personal row, or a shared vault this account owns) where it draws an
 * owner: null where it draws nothing, else the fixed words that say it is theirs. Never anyone's name. Today: null.
 */
export const YOURS: string | null = rowLines({ vaultId: "", personal: true, name: null, reason: "owner" }).second;
