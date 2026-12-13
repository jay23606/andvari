// node --test. The save switch's rows (toolbar popup and options page) compare a vault's name against every shared
// vault the session lists, not only the rows drawn: a listed vault the gate gives no row (a role the gate does not know,
// a read-only record) still makes a drawn row whose name reads like its name say its place, so the drawn row never
// reads as the only vault of that name. The lines are those renderVaultRows draws from the worker's "saveVaults"
// answer: its rows, and its other listed vaults (savevault.ts vaultRowLines).
import { strict as assert } from "node:assert";
import { test } from "node:test";
import * as T from "./copy.ts";
import { fillApproved } from "./errors.ts";
import * as SV from "./savevault.ts";

type Lines = { first: string; second: string | null };

/** The lines renderVaultRows draws for an answer's rows; where the build has no vaultRowLines, what its renderVaultRows
 *  drew: rowLines of each row among the rows alone. */
const drawn = (rows: SV.SaveVaultRow[], listed: object[]): Lines[] => {
  const of = (SV as unknown as { vaultRowLines?: (rows: SV.SaveVaultRow[], listed?: object[]) => Lines[] }).vaultRowLines;
  return of ? of(rows, listed) : rows.map((r) => SV.rowLines(r, rows));
};

const PERSONAL: SV.SaveVaultRow = { vaultId: "vault-0", personal: true, name: T.VAULT_ROW_PERSONAL, reason: "owner" };
const FAMILY: SV.SaveVaultRow = { vaultId: "vault-b", personal: false, name: "Family", reason: "writer" };
const nth = (place: number) => fillApproved(T.VAULT_ROW_SAME_NAME_NTH, T.VAULT_ROW_WRITER, String(place), "2");

for (const [why, hidden] of [["written alike", "Family"], ["with a combining grapheme joiner", "Family\u034F"], ["in fullwidth letters", "Ｆamily"]] as const) {
  test(`a drawn row whose name reads like a listed vault with no row (${why}) says its place among the two`, () => {
    for (const [id, place] of [["vault-a", 2], ["vault-c", 1]] as const) {
      const listed = [{ vaultId: id, personal: false, name: hidden }];
      for (const rows of [[PERSONAL, FAMILY], [FAMILY, PERSONAL]]) {
        const lines = drawn(rows, listed);
        assert.deepEqual(lines[rows.indexOf(FAMILY)], { first: "Family", second: nth(place) }, `${id} ${rows.map((r) => r.vaultId)}`);
        assert.deepEqual(lines[rows.indexOf(PERSONAL)], { first: T.VAULT_ROW_PERSONAL, second: "Yours" });
      }
    }
  });
}

test("a listed vault with no row whose name reads differently leaves the drawn row as it is (control)", () => {
  const lines = drawn([PERSONAL, FAMILY], [{ vaultId: "vault-a", personal: false, name: "Work" }]);
  assert.deepEqual(lines[1], { first: "Family", second: T.VAULT_ROW_WRITER });
});
