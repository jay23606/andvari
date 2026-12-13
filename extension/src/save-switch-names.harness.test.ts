// node --test. The vault names in the switch that says where a new login is saved (toolbar popup and options page),
// in the real worker (testing/bgharness.ts), when another owner names a shared vault to look like another.
//
// PROVES: (1) four shared vaults bob writes to, named "Family", "Family" + U+200B, "Family" + a no-break space and
//   "Family" + a right-to-left mark, are drawn as four rows that read differently, so that bob can tell which vault a
//   new login goes to; (2) each row's first line (the vault's name) carries no format or control character and is
//   core ItemText.label's line of the name (ItemText.kt:18-56): overrides, isolates, a zero-width space, a NUL, a line
//   feed and a line separator give "Bankmoc.evil second line x", and a 300-letter name 200 letters and an ellipsis.
//   The rows are the worker's own "saveVaults" answer; the lines are what vaultrows.ts draws (drawnRowLines, the seam).
// RED TODAY: the worker names a shared vault by shownVaultName (vaultname.ts), which hands back the name as written,
//   and rowLines draws it as the first line; the second line says only the vault's kind and role. The four rows read
//   "Family" / "Shared vault ..." alike, and the first lines keep U+200B, U+202E, U+0000 and all 300 letters.
// GREEN WITH: core's label in TypeScript for the switch's names, and rows whose names are the same once cleaned and
//   NFKC-folded told apart in what the row draws.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { settle, signedInWorld } from "./testing/bgharness.ts";
import { drawnRowLines } from "./shownNamesSeam.ts";

const UNSEEN = /[\p{Cc}\p{Cf}\u2028\u2029]/u;
/** How a text reads: without what draws nothing, white space as one space. */
const reads = (s: string) => s.replace(/[\p{Cc}\p{Cf}\u2028\u2029]/gu, "").replace(/\s+/gu, " ").trim();
const shown = (s: string) => [...s].map((c) => { const cp = c.codePointAt(0)!; return cp >= 0x20 && cp < 0x7f ? c : `<${cp.toString(16)}>`; }).join("");

type Acct = { addSharedVault(o?: object): string; vaultNames?: Map<string, string> };
type Row = { vaultId: string; first: string; second: string | null };

/** A signed-in worker whose account writes to one shared vault per name; the switch's drawn rows, in [names]' order. */
async function switchRows(names: readonly string[]): Promise<Row[]> {
  const ids: string[] = [];
  const made = await signedInWorld({
    setup: ({ acct }: { acct: Acct }) => {
      for (const _ of names) ids.push(acct.addSharedVault({ role: "writer" }));
      acct.vaultNames = new Map(ids.map((id, i) => [id, names[i]!] as const));
    },
  });
  await settle(80);
  const w = made.w as unknown as { popup(m: { type: string }): Promise<any> };
  const answer = await w.popup({ type: "saveVaults" });
  // The rig: the switch is offered, and every shared vault has a row.
  assert.equal(answer?.locked, false, JSON.stringify(answer));
  assert.equal(answer?.offered, true);
  const lines = drawnRowLines(answer.rows);
  return ids.map((id) => {
    const row = lines.find((l) => l.vaultId === id);
    assert.ok(row !== undefined, `no row for ${id}`);
    return row;
  });
}

test("four shared vaults that read as \"Family\" are drawn as four rows that read differently", async () => {
  const rows = await switchRows(["Family", "Family\u200B", "Family\u00A0", "Family\u200F"]);
  const read = rows.map((r) => reads(`${r.first} ${r.second ?? ""}`));
  assert.equal(new Set(read).size, rows.length, `rows read alike: ${rows.map((r) => shown(`${r.first} | ${r.second}`)).join(" || ")}`);
});

test("a row's name carries no format or control character and is core's label of the name", async () => {
  const names = ["Bank\u202Emoc.evil\u202C\u0000\nsecond line\u2028\u200B\u2066x\u2069", "N".repeat(300)];
  const rows = await switchRows(names);
  assert.deepEqual(
    rows.map((r) => ({ first: shown(r.first), unseen: UNSEEN.test(r.first) })),
    [{ first: "Bankmoc.evil second line x", unseen: false }, { first: "N".repeat(200) + "<2026>", unseen: false }],
  );
});
