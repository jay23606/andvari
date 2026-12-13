// Two vaults that read as one name are told apart by when each was made, whatever unseen or look-alike characters one
// of them carries.
//
// PROVES: the label every vault list and the new-item vault picker show (sameNameLabel, the seam) treats two names as
//   the SAME name when they are equal once cleaned (core ItemText.label: ItemText.kt:18-56) and NFKC-folded: "Family"
//   against "Family" + U+200B, fullwidth "Family" (U+FF26...), "Family" + a no-break space, "Family" + a right-to-left
//   mark, and "Family" inside a direction isolate. Both then get the made-date form (SAME_NAME_MADE), with the shown
//   (cleaned) name in it, and no label carries a format or control character. A name no other vault shares is shown
//   cleaned. Two truly different names keep their plain labels (control).
// RED TODAY: vaultlabel.ts compares the names as written (`o.name === v.name`), so "Family" and "Family\u200B" are
//   labelled "Family" and "Family\u200B": no dates, and both read "Family" on the screen. A lone "Fam\u200Bily" is
//   labelled with its U+200B.
// GREEN WITH: vaultlabel.ts's same-name check on the cleaned, NFKC-folded name, and the shown name in every label.
import { describe, expect, it } from "vitest";
import { fill, SAME_NAME_MADE } from "./copy";
import { sameNameLabel } from "./shownNamesSeam";
import { madeWhen } from "./vaultlabel";

/** A format or control character, or a line or paragraph separator: nothing of these may reach the screen. */
const UNSEEN = /[\p{Cc}\p{Cf}\u2028\u2029]/u;
const MADE_FAMILY = Date.UTC(2026, 10, 16, 21, 31);
const MADE_OTHER = Date.UTC(2026, 10, 18, 9, 5);
const FAMILY = { vaultId: "a0000000-0000-4000-8000-000000000001", name: "Family", createdAt: MADE_FAMILY };
const madeForm = (shown: string, at: number) => fill(SAME_NAME_MADE, shown, madeWhen(at));

/** [the other vault's name, its shown (cleaned) name, why it is the same name as "Family"]. */
const SAME: readonly (readonly [string, string, string])[] = [
  ["Family\u200B", "Family", "a zero-width space"],
  ["\uFF26\uFF41\uFF4D\uFF49\uFF4C\uFF59", "\uFF26\uFF41\uFF4D\uFF49\uFF4C\uFF59", "fullwidth letters (NFKC)"],
  ["Family\u00A0", "Family", "a trailing no-break space"],
  ["Family\u200F", "Family", "a trailing right-to-left mark"],
  ["\u2066Family\u2069", "Family", "a direction isolate"],
];

describe("two names that are one name once cleaned and folded both get the made-date form", () => {
  for (const [name, shown, why] of SAME) {
    it(`"Family" and "Family" with ${why}`, () => {
      const other = { vaultId: "b0000000-0000-4000-8000-000000000002", name, createdAt: MADE_OTHER };
      const all = [FAMILY, other];
      const labels = { family: sameNameLabel(FAMILY, all), other: sameNameLabel(other, all) };
      expect(labels).toEqual({ family: madeForm("Family", MADE_FAMILY), other: madeForm(shown, MADE_OTHER) });
      expect(UNSEEN.test(labels.family) || UNSEEN.test(labels.other)).toBe(false);
    });
  }
});

describe("a name no other vault shares is shown cleaned", () => {
  it("a lone name with a zero-width space and an override is shown without them", () => {
    const lone = { vaultId: "c0000000-0000-4000-8000-000000000003", name: "Fam\u200Bily\u202E", createdAt: MADE_OTHER };
    expect(sameNameLabel(lone, [lone, { vaultId: "d0000000-0000-4000-8000-000000000004", name: "Work" }])).toBe("Family");
  });
});

describe("control (green today): truly different names keep their plain labels; one name twice gets dates", () => {
  it("\"Family\" and \"Work\", \"Family\" and \"Family 2\": no dates", () => {
    for (const name of ["Work", "Family 2"]) {
      const other = { vaultId: "b0000000-0000-4000-8000-000000000002", name, createdAt: MADE_OTHER };
      expect([sameNameLabel(FAMILY, [FAMILY, other]), sameNameLabel(other, [FAMILY, other])]).toEqual(["Family", name]);
    }
  });

  it("\"Family\" twice, written alike: both with dates", () => {
    const other = { vaultId: "b0000000-0000-4000-8000-000000000002", name: "Family", createdAt: MADE_OTHER };
    expect([sameNameLabel(FAMILY, [FAMILY, other]), sameNameLabel(other, [FAMILY, other])]).toEqual([madeForm("Family", MADE_FAMILY), madeForm("Family", MADE_OTHER)]);
  });
});
