// The names the tests of how the extension's save switch shows a vault's name take from the product. Only the
// right-hand side of an entry may be replaced, by a call that keeps what the entry says it MEANS; nothing else in this
// file changes without a written review. An entry never cleans, folds or cuts a name on the test's behalf: what the
// product draws is its answer.
import { rowLines, type SaveVaultRow } from "./savevault.ts";

/**
 * The lines the toolbar popup's switch and the options page's default draw for each of [rows] (the worker's
 * "saveVaults" answer), in the rows' order: exactly the texts vaultrows.ts renderVaultRows writes into each row, the
 * first line (the name) and the second line (or null). Where the fix draws more for a row (a made date, a third line),
 * this entry hands that back too, in [second] or appended to it. Today: rowLines of each row on its own.
 */
export function drawnRowLines(rows: readonly SaveVaultRow[]): { vaultId: string; first: string; second: string | null }[] {
  return rows.map((r) => ({ vaultId: r.vaultId, ...rowLines(r, rows) }));
}
