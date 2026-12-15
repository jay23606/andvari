import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import * as S from "../vault/pqmirror.seam.testkit";
import { fill } from "./copy";

/**
 * The web's words for contacts to link again, contacts that need a newer build, shares in the old form and held
 * additions in the old form are the approved lines, matched BY KEY: each approved line has a name in the seam, the web
 * exports a string under that name, and the web's approved-words fixture (which the existing approved-words test holds
 * equal to the string, byte for byte) lists it under the same name. These tests never copy the words: they pin that each
 * line exists under its key, is the fixture's, sits under the approved-wording mark with the record's slots, and is the
 * line each outcome shows.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

const here = (p: string): string => fileURLToPath(new URL(p, import.meta.url));
const copyTs = readFileSync(here("./copy.ts"), "utf8");
const fixture = new Map<string, string>(
  readFileSync(here(`./${S.APPROVED_WORDS_FIXTURE}`), "utf8")
    .split("\n")
    .filter((l) => l !== "")
    .map((l) => [l.slice(0, l.indexOf("\t")), l.slice(l.indexOf("\t") + 1)] as [string, string]),
);
const strings = S.copyStrings();
const keys = Object.keys(S.WORD_NAMES) as S.WordKey[];
const line = (k: S.WordKey): string => strings[S.WORD_NAMES[k]] as string;

/** The doc comment directly above `export const <name>` in copy.ts ("" when there is none). */
function docAbove(name: string): string {
  const at = copyTs.indexOf(`\nexport const ${name} =`);
  if (at < 0) return "";
  const before = copyTs.slice(0, at);
  const open = before.lastIndexOf("/**");
  const close = before.lastIndexOf("*/");
  return open > -1 && close > open && before.slice(close + 2).trim() === "" ? before.slice(open, close + 2) : "";
}

/** The distinct `{n}` slots of [text], in order. */
const slotsOf = (text: string): number[] => [...new Set([...text.matchAll(/\{(\d+)\}/g)].map((m) => Number(m[1])))].sort((x, y) => x - y);

const V = "11111111-1111-4111-8111-111111111111";

describe("the web's approved lines for contact keys and the old forms, by key", () => {
  it("everyLineIsAWebStringUnderItsKey", () => {
    expect(keys.length).toBe(8);
    for (const k of keys) {
      expect(typeof strings[S.WORD_NAMES[k]], `${k}: copy.ts exports ${S.WORD_NAMES[k]}`).toBe("string");
      expect(line(k).trim().length, k).toBeGreaterThan(0);
    }
  });

  it("everyLineIsTheApprovedWordsFixturesLineUnderTheSameName", () => {
    for (const k of keys) {
      const name = S.WORD_NAMES[k];
      expect(fixture.has(name), `${k}: the fixture lists ${name}`).toBe(true);
      expect(line(k), `${k}: the string is the fixture's`).toBe(fixture.get(name));
    }
  });

  it("everyLineSitsUnderTheApprovedWordingMark_withTheRecordsSlots", () => {
    for (const k of keys) {
      const doc = docAbove(S.WORD_NAMES[k]);
      expect(doc, `${k}: under the approved-wording mark`).toContain("Approved wording");
      expect(doc, k).not.toContain("PLACEHOLDER");
      expect(slotsOf(line(k)), `${k}: its slots`).toEqual(S.WORD_SLOTS[k] === 0 ? [] : [0]);
    }
  });

  it("theLinesAreDistinct_andNoneIsAnEarlierLineInTheirPlace", () => {
    expect(new Set(keys.map(line)).size, "eight different lines").toBe(keys.length);
    expect(line("pickLinkAgain")).not.toBe(strings.LOG_NOT_CURRENT_CONTACT);
    expect(line("shareFromLinkAgain")).not.toBe(strings.SHARE_CONNECT_FIRST);
    expect(line("shareFromLinkAgainUnnamed")).not.toBe(strings.SHARE_CONNECT_FIRST_UNNAMED);
  });

  it("anAddRefusedForLinkAgainSaysThePickerLine_andNotCurrentKeepsItsOwnLine", () => {
    expect(S.textOfRefusedAdd(S.NOT_CURRENT), "control: not current").toBe(strings.LOG_NOT_CURRENT_CONTACT);
    expect(S.textOfRefusedAdd(S.LINK_AGAIN), "link again").toBe(line("pickLinkAgain"));
  });

  it("theSharePromptsSayTheOldFormAndLinkAgainLines_andConnectFirstStaysAsItWas", () => {
    expect(S.isLinkAgainWait(S.linkAgainWaitOutcome(V)), "the seam's link-again wait is the one the tests read").toBe(true);
    expect(S.refusalOf(S.oldSealOutcome(V)), "the seam's old-form refusal is the one the tests read").toBe(S.OLD_SEAL);
    expect(S.adoptionLine(S.connectFirstOutcome(V, "Alice"), "Alice", false), "control: connect first").toBe(fill(strings.SHARE_CONNECT_FIRST as string, "Alice"));
    expect(S.adoptionLine(S.oldSealOutcome(V), null, false)).toBe(line("shareOldForm"));
    expect(S.adoptionLine(S.oldSealOutcome(V), null, true)).toBe(line("shareOldFormShort"));
    expect(S.adoptionLine(S.linkAgainWaitOutcome(V), "Alice", false)).toBe(fill(line("shareFromLinkAgain"), "Alice"));
    expect(S.adoptionLine(S.linkAgainWaitOutcome(V), null, false)).toBe(line("shareFromLinkAgainUnnamed"));
  });

  it("theHeldOldFormNoticeIsChosenByWhetherAnEarlierTryMayHaveBeenMade", () => {
    expect(S.oldFormLetGo(S.oldFormLetGoOutcome(V, "not_made"))).toBe("not_made");
    expect(S.oldFormLetGo(S.oldFormLetGoOutcome(V, "may_be_made"))).toBe("may_be_made");
    expect(S.resendLine(S.oldFormLetGoOutcome(V, "not_made"), "Family")).toBe(fill(line("heldOldFormNotMade"), "Family"));
    expect(S.resendLine(S.oldFormLetGoOutcome(V, "may_be_made"), "Family")).toBe(fill(line("heldOldFormMayBeMade"), "Family"));
  });

  it("theContactLinesFollowTheStanding", () => {
    expect(S.contactLines("current", "Bob"), "control: a current contact shows neither").toEqual({ detail: null, chip: null });
    // The add-member picker's row: the picker's own line, and no chip.
    expect(S.contactLines("link_again", "Bob")).toEqual({ detail: line("pickLinkAgain"), chip: null });
    expect(S.contactLines("needs_newer", "Bob")).toEqual({ detail: line("pickNeedsNewer"), chip: null });
  });
});
