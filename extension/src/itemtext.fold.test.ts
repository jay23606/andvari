// node --test. The fold two vault names are compared by (itemtext.ts nameFold, the same file as the web's): a name with
// a character the screen draws as nothing folds as the name without it, whatever plane the character is in.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { nameFold } from "./itemtext.ts";
import { rowLines } from "./savevault.ts";
import * as T from "./copy.ts";

const INVISIBLE: readonly string[] = ["\u034f", "\ufe00", "\ufe0f", "\u17b4", "\u3164", "\u{e0001}", "\u{e0020}", "\u{1d173}", "\u200b", "\u2060", "\ufeff", "\u00ad"];

test("a name with a character drawn as nothing folds as the name without it", () => {
  for (const ch of INVISIBLE) {
    assert.equal(nameFold(`Family${ch}`), nameFold("Family"), `U+${ch.codePointAt(0)!.toString(16)}`);
    assert.equal(nameFold(`Fam${ch}ily`), nameFold("Family"), `U+${ch.codePointAt(0)!.toString(16)}`);
  }
  assert.notEqual(nameFold("Family"), nameFold("Familie"));
});

test("two save-switch rows whose names differ only by such a character never draw alike", () => {
  for (const ch of INVISIBLE) {
    const a = { vaultId: "vault-a", personal: false, name: "Family", reason: "writer" as const };
    const b = { vaultId: "vault-b", personal: false, name: `Family${ch}`, reason: "writer" as const };
    const la = rowLines(a, [a, b]);
    const lb = rowLines(b, [a, b]);
    assert.notEqual(`${la.first}\n${la.second}`, `${lb.first}\n${lb.second}`, `U+${ch.codePointAt(0)!.toString(16)}`);
    assert.notEqual(la.second, T.VAULT_ROW_WRITER);
  }
});

test("a made time no date can hold tells rows apart by place, never as an invalid date", () => {
  const a = { vaultId: "vault-a", personal: false, name: "Family", reason: "writer" as const, createdAt: 9e15 };
  const b = { vaultId: "vault-b", personal: false, name: "Family", reason: "writer" as const, createdAt: 1_765_000_000_000 };
  const second = rowLines(a, [a, b]).second ?? "";
  assert.ok(!second.includes("Invalid Date"), second);
  assert.equal(second, String(T.VAULT_ROW_SAME_NAME_NTH).replace("{0}", T.VAULT_ROW_WRITER).replace("{1}", "1").replace("{2}", "2"));
});
