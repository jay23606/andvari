import { describe, expect, it } from "vitest";
import { type AccountDocument, decodeDocument, encodeDocument, mergeDocuments, withRecovery } from "./accountdoc";
import { docText, HEX, recoveryKeys, SHAPES, U, withAt } from "./o1unreadable.testkit";

/**
 * The time a person's recovery choice made over a record this build cannot read is stamped with: one past that record's
 * integer `at` when it is not below the choice's own time, else the choice's own time; a shape with no integer `at`
 * takes the choice's own time. Either way the choice wins every later merge with the copy that still holds the record.
 * Twin of core's O1ChoiceStampTest.
 */
const NOW = 1_000;
const NO_INTEGER_AT = ["private without at", "private with at as text", "a text", "an array", "a number"];
const CHOICES = [{ posture: "private", fp: "none" }, { posture: "operator", fp: HEX }] as const;

const doc = (text: string): AccountDocument => {
  const d = decodeDocument(U, text);
  if (d === null) throw new Error(`refused: ${text}`);
  return d.document;
};

/** The choice made at NOW over [raw], then merged both ways with the copy that still holds [raw]: what is in force each time. */
function choiceOver(raw: string, choice: (typeof CHOICES)[number]) {
  const held = doc(docText(raw, 2));
  const chosen = { ...withRecovery(held, { ...choice, at: NOW }), seq: 3 };
  const inForce = (d: AccountDocument) => ({ posture: d.recovery?.posture, fp: d.recovery?.fp, at: d.recovery?.at });
  return {
    stamped: inForce(chosen),
    merged: ([[chosen, held], [held, chosen]] as const).map(([l, s]) => {
      const m = mergeDocuments(l, s).document;
      const out = encodeDocument(U, m);
      return { ...inForce(m), kept: out.includes(`"recovery":${raw}`), keys: recoveryKeys(out) };
    }),
  };
}

const expected = (choice: (typeof CHOICES)[number], at: number) => {
  const r = { posture: choice.posture, fp: choice.fp, at };
  return { stamped: r, merged: [{ ...r, kept: false, keys: 1 }, { ...r, kept: false, keys: 1 }] };
};

describe("a choice made over a record this build cannot read is stamped so that it wins every later merge", () => {
  it("an integer at not below now: one past it (below now: now)", () => {
    for (const [at, stamp] of [[NOW, NOW + 1], [9_000, 9_001], [5, NOW]] as const) {
      for (const [name, raw] of withAt(at)) {
        for (const choice of CHOICES) expect(choiceOver(raw, choice), `${name}, at ${at}, ${choice.posture}`).toEqual(expected(choice, stamp));
      }
    }
  });

  it("a shape with no integer at: now", () => {
    const shapes = SHAPES.filter(([name]) => NO_INTEGER_AT.includes(name));
    expect(shapes.map(([name]) => name), "every shape with no integer at is asked").toEqual(NO_INTEGER_AT);
    for (const [name, raw] of shapes) {
      for (const choice of CHOICES) expect(choiceOver(raw, choice), `${name}, ${choice.posture}`).toEqual(expected(choice, NOW));
    }
  });
});
