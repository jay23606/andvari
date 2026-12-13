// A name another person chose, as the web shows it, against core's rule for the same name (ItemText.label).
//
// PROVES: the web's shown form of a name (shownName, the seam) is core ItemText.label's output on every case of one table:
//   zero-width characters, direction controls, low and high control characters, line and paragraph separators, runs
//   of white space, a long name cut at 200 UTF-16 units, surrogate pairs at the cut, and plain names left as they are.
//   Every expected output is read from core: ItemText.kt (core/src/commonMain/kotlin/io/silencelen/andvari/core/app/
//   content/ItemText.kt) by line, and core's own tests where a case is theirs, both in core/src/commonTest/kotlin/io/
//   silencelen/andvari/core/app/content/: KeptCopyNameTest.kt, and "content test", the test there whose class comment
//   begins "Item documents the content did not write".
// RED TODAY: the web has no such function; the seam hands back the name as written, so "Family\u200B" stays
//   "Family\u200B" (not "Family"), "F" x 300 stays 300 long (not 200 + an ellipsis), "A\u2028B" keeps its separator.
// GREEN WITH: core's label ported to TypeScript and named in shownNamesSeam.ts (shownName).
import { describe, expect, it } from "vitest";
import { shownName } from "./shownNamesSeam";

/** [input, core's label of it, where core says so]. */
type Case = readonly [input: string, expected: string, from: string];

const ELLIPSIS = "\u2026";
const SMILE = "\uD83D\uDE00"; // one character, two UTF-16 units

const ZERO_WIDTH: Case[] = [
  ["Family\u200B", "Family", "ItemText.kt:32 (Cf dropped)"],
  ["Fam\u200Cily", "Family", "ItemText.kt:32"],
  ["Fam\u200Dily", "Family", "ItemText.kt:32"],
  ["\u2060Family", "Family", "ItemText.kt:32"],
  ["\uFEFFFamily", "Family", "ItemText.kt:32"],
  ["Fam\u00ADily", "Family", "ItemText.kt:32 (the soft hyphen is Cf)"],
  ["Family\u200B\u200B\u200B", "Family", "ItemText.kt:32"],
  ["Family\u2028Your copy is open\u200D again.", "Family Your copy is open again.", "KeptCopyNameTest.kt:117-118"],
];

const BIDI: Case[] = [
  ...[0x202a, 0x202b, 0x202c, 0x202d, 0x202e, 0x2066, 0x2067, 0x2068, 0x2069].map(
    (cp): Case => [`Fam${String.fromCodePoint(cp)}ily`, "Family", `ItemText.kt:32 (U+${cp.toString(16).toUpperCase()} is Cf)`],
  ),
  ["Family\u200E", "Family", "ItemText.kt:32 (left-to-right mark)"],
  ["Family\u200F", "Family", "ItemText.kt:32 (right-to-left mark)"],
  ["Family\u202E.siht ecived siht morf seog ti", "Family.siht ecived siht morf seog ti", "KeptCopyNameTest.kt:84"],
  ["Bank\u202Emoc.evil\u202C\u0000\nsecond line\u2028\u200B\u2066x\u2069", "Bankmoc.evil second line x", "content test :33 and :38"],
];

const LOW_CONTROLS: Case[] = [
  ["Family\u0000x", "Family x", "ItemText.kt:26-31 (Cc becomes one space)"],
  ["Family\nYour copy is open again.", "Family Your copy is open again.", "KeptCopyNameTest.kt:88"],
  ["\tFamily\r\n", "Family", "ItemText.kt:20 (no space at the start), :52 (none at the end)"],
  ["A\u0007B", "A B", "ItemText.kt:26"],
  ["A\u001BB", "A B", "ItemText.kt:26"],
  ["A\u001FB", "A B", "ItemText.kt:26"],
  ["A\u007FB", "A B", "ItemText.kt:26 (DEL is Cc)"],
  ["A\u0000\u0001\u0002B", "A B", "ItemText.kt:28-31 (a run is one space)"],
];

const HIGH_CONTROLS: Case[] = [
  ["A\u0080B", "A B", "ItemText.kt:26"],
  ["A\u0085B", "A B", "ItemText.kt:26"],
  ["A\u009BB", "A B", "ItemText.kt:26"],
  ["A\u009FB", "A B", "ItemText.kt:26"],
];

const SEPARATORS: Case[] = [
  ["A\u2028B", "A B", "ItemText.kt:26 (line separator)"],
  ["A\u2029B", "A B", "ItemText.kt:26 (paragraph separator)"],
  ["Family\u2028", "Family", "ItemText.kt:26, :52"],
];

const SPACES: Case[] = [
  ["Family\u00A0", "Family", "ItemText.kt:26 (white space), :52"],
  ["Family" + "\u00A0".repeat(300), "Family", "ItemText.kt:26-31, :52"],
  ["\u00A0".repeat(300) + "Family", "Family", "ItemText.kt:20, :26-31"],
  ["A \u00A0\u00A0 B", "A B", "ItemText.kt:28-31"],
  ["My   vault", "My vault", "ItemText.kt:28-31"],
  [" \u200B\t\u2060 \u202E\u00A0 ", "", "KeptCopyNameTest.kt:99-100"],
];

const CUT: Case[] = [
  ["F".repeat(300), "F".repeat(200) + ELLIPSIS, "ItemText.kt:15, :47-55; KeptCopyNameTest.kt:92"],
  ["F".repeat(201), "F".repeat(200) + ELLIPSIS, "ItemText.kt:47-55"],
  ["\u200B".repeat(100) + "F".repeat(200), "F".repeat(200), "ItemText.kt:32, :47 (counted after cleaning)"],
  ["F".repeat(199) + " " + "G".repeat(50), "F".repeat(199) + ELLIPSIS, "ItemText.kt:55 (trimmed before the ellipsis)"],
  [SMILE.repeat(300), SMILE.repeat(100) + ELLIPSIS, "ItemText.kt:47-55; content test :66-67"],
  ["x" + SMILE.repeat(150), "x" + SMILE.repeat(99) + ELLIPSIS, "ItemText.kt:53-54 (never cut inside a pair)"],
  ["\uDE00x\uD83D", "x", "ItemText.kt:33-41; content test :68 (a lone half is dropped)"],
];

const PLAIN: Case[] = [
  ["Family", "Family", "ItemText.kt:42-45; KeptCopyNameTest.kt:109"],
  ["Bank of Example", "Bank of Example", "ItemText.kt:28-31 (one space kept)"],
  ["Caf\u00E9 \u00FCber", "Caf\u00E9 \u00FCber", "ItemText.kt:42-45"],
  ["\uFF26\uFF41\uFF4D\uFF49\uFF4C\uFF59", "\uFF26\uFF41\uFF4D\uFF49\uFF4C\uFF59", "ItemText.kt:42-45 (the label does not fold)"],
  ["\uD83C\uDFE0 Home", "\uD83C\uDFE0 Home", "ItemText.kt:34-40"],
  ["F".repeat(200), "F".repeat(200), "ItemText.kt:47 (200 is not cut)"],
];

/** Each case that differs from core, as `from: input -> got (wanted)` with the characters written as code points. */
function misses(cases: readonly Case[]): string[] {
  const show = (s: string) => [...s].map((c) => { const cp = c.codePointAt(0)!; return cp >= 0x20 && cp < 0x7f ? c : `<${cp.toString(16)}>`; }).join("");
  return cases.flatMap(([input, expected, from]) => {
    const got = shownName(input);
    return got === expected ? [] : [`${from}: ${show(input).slice(0, 80)} -> ${show(got).slice(0, 80)} (wanted ${show(expected).slice(0, 80)})`];
  });
}

describe("a name as the web shows it is core ItemText.label's line", () => {
  it("zero-width characters and the soft hyphen are dropped", () => {
    expect(misses(ZERO_WIDTH)).toEqual([]);
  });

  it("direction controls (embeddings, overrides, isolates, marks) are dropped", () => {
    expect(misses(BIDI)).toEqual([]);
  });

  it("low control characters (U+0000-U+001F, U+007F) become one space, none at either end", () => {
    expect(misses(LOW_CONTROLS)).toEqual([]);
  });

  it("high control characters (U+0080-U+009F) become one space", () => {
    expect(misses(HIGH_CONTROLS)).toEqual([]);
  });

  it("line and paragraph separators become one space", () => {
    expect(misses(SEPARATORS)).toEqual([]);
  });

  it("runs of white space, no-break spaces included, become one space; a name of nothing seen is empty", () => {
    expect(misses(SPACES)).toEqual([]);
  });

  it("a long name is cut at 200 UTF-16 units with an ellipsis, counted after cleaning, never inside a pair", () => {
    expect(misses(CUT)).toEqual([]);
  });
});

describe("control (green today): a plain name is shown as it is written", () => {
  it("plain names, accents, fullwidth letters, a pair and exactly 200 units are unchanged", () => {
    expect(misses(PLAIN)).toEqual([]);
  });
});
