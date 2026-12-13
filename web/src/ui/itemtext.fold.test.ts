// The fold two vault names are compared by (itemtext.ts nameFold): a name with a character the screen draws as nothing
// folds as the name without it, whatever plane the character is in, so a look-alike vault is always told apart.
import { describe, expect, it } from "vitest";
import { nameFold } from "./itemtext";

const INVISIBLE: readonly [string, string][] = [
  ["combining grapheme joiner", "\u034f"],
  ["variation selector 1", "\ufe00"],
  ["variation selector 16", "\ufe0f"],
  ["Khmer vowel inherent", "\u17b4"],
  ["Hangul filler", "\u3164"],
  ["tag LANGUAGE", "\u{e0001}"],
  ["tag SPACE", "\u{e0020}"],
  ["musical symbol begin beam", "\u{1d173}"],
  ["zero width space", "\u200b"],
  ["word joiner", "\u2060"],
  ["byte order mark", "\ufeff"],
  ["soft hyphen", "\u00ad"],
];

describe("nameFold", () => {
  for (const [what, ch] of INVISIBLE) {
    it(`folds a name with a ${what} as the name without it`, () => {
      expect(nameFold(`Family${ch}`)).toBe(nameFold("Family"));
      expect(nameFold(`Fam${ch}ily`)).toBe(nameFold("Family"));
      expect(nameFold(`${ch}Family`)).toBe(nameFold("Family"));
    });
  }

  it("folds runs of spaces of any kind as one", () => {
    expect(nameFold("Fam\u00a0\u00a0ily")).toBe(nameFold("Fam ily"));
    expect(nameFold("Fam\u3000ily")).toBe(nameFold("Fam ily"));
  });

  it("still tells different names apart", () => {
    expect(nameFold("Family")).not.toBe(nameFold("Familie"));
    expect(nameFold("Family")).not.toBe(nameFold("Fam ily"));
  });
});
