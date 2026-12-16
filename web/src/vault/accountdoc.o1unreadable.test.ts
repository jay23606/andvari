import { describe, expect, it } from "vitest";
import { type AccountDocument, boundDocument, decodeDocument, DEFAULT_LIMITS, encodeDocument, holdsRecovery, mergeDocuments, notWritten, withRecovery } from "./accountdoc";
import { docText, HEX, recoveryKeys, SHAPES, sealedCharsOf, U, withAt } from "./o1unreadable.testkit";

/**
 * A recovery record this build cannot read (spec 02 §9, design §4.5, §5.4): kept as it came through every read, write
 * and merge of the document, never read as a choice, counted as present, replaced only by the person's explicit choice,
 * and never shed alone by the size rule. Twin of core's O1UnreadableRecoveryCodecTest and O1UnreadableRecoveryMergeTest.
 */
const doc = (text: string): AccountDocument => {
  const d = decodeDocument(U, text);
  if (d === null) throw new Error(`refused: ${text}`);
  return d.document;
};
const again = (text: string): string => encodeDocument(U, doc(text));
const keeps = (out: string, raw: string): { kept: boolean; keys: number } => ({ kept: out.includes(`"recovery":${raw}`), keys: recoveryKeys(out) });

describe("an unreadable recovery record is kept (rule 1)", () => {
  it.each(SHAPES)("%s: survives a read and a write byte for byte", (_name, raw) => {
    expect(keeps(again(docText(raw, 4)), raw)).toEqual({ kept: true, keys: 1 });
  });

  it.each(SHAPES)("%s: survives two reads and writes", (_name, raw) => {
    expect(keeps(encodeDocument(U, doc(again(docText(raw, 4)))), raw)).toEqual({ kept: true, keys: 1 });
  });

  it.each(SHAPES)("%s: kept beside the other records and an unknown key", (_name, raw) => {
    const maps = `"contacts":{},"contactTombstones":{},"vaults":{"22222222-2222-4222-8222-222222222222":{"genesisHash":"${"c".repeat(64)}","seq":4,"hash":"${"d".repeat(64)}","parted":1}},"accepted":{}`;
    const out = again(docText(raw, 4, maps, `,"zz":{"k":1}`));
    expect({ ...keeps(out, raw), zz: out.includes(`"zz":{"k":1}`), parted: out.includes(`"parted":1`) }).toEqual({ kept: true, keys: 1, zz: true, parted: true });
  });

  it("a readable record reads and writes as today", () => {
    const raw = `{"posture":"private","fp":"none","at":5,"hint":null}`;
    const d = decodeDocument(U, docText(raw))!;
    expect({ posture: d.document.recovery?.posture, at: d.document.recovery?.at, dropped: d.dropped, out: keeps(encodeDocument(U, d.document), raw) }).toEqual({
      posture: "private", at: 5, dropped: 0, out: { kept: true, keys: 1 },
    });
  });
});

describe("the merge keeps it (rules 1 and 3)", () => {
  const seqs = [[3, 2], [2, 3], [3, 3]] as const;

  it.each(SHAPES)("%s: both copies hold it", (_name, raw) => {
    for (const [ls, ss] of seqs) expect(keeps(encodeDocument(U, mergeDocuments(doc(docText(raw, ls)), doc(docText(raw, ss))).document), raw), `${ls}/${ss}`).toEqual({ kept: true, keys: 1 });
  });

  it.each(SHAPES)("%s: one copy holds it, whichever side and seq", (_name, raw) => {
    for (const [ws, os] of seqs) {
      const withIt = doc(docText(raw, ws));
      const without = doc(docText(null, os));
      expect(keeps(encodeDocument(U, mergeDocuments(withIt, without).document), raw), `local ${ws}/${os}`).toEqual({ kept: true, keys: 1 });
      expect(keeps(encodeDocument(U, mergeDocuments(without, withIt).document), raw), `served ${ws}/${os}`).toEqual({ kept: true, keys: 1 });
    }
  });

  it.each(withAt(9_000))("%s: an older readable record loses to it", (_name, raw) => {
    const older = `{"posture":"private","fp":"none","at":5}`;
    for (const [rs, us] of [[3, 2], [2, 3]] as const) {
      const readable = doc(docText(older, rs));
      const unreadable = doc(docText(raw, us));
      expect(keeps(encodeDocument(U, mergeDocuments(readable, unreadable).document), raw)).toEqual({ kept: true, keys: 1 });
      expect(keeps(encodeDocument(U, mergeDocuments(unreadable, readable).document), raw)).toEqual({ kept: true, keys: 1 });
    }
  });
});

describe("it is never read as a choice, and counts as present (rules 2 and 3)", () => {
  it.each(SHAPES)("%s: no record this build acts on, and the document holds one", (_name, raw) => {
    const d = doc(docText(raw));
    expect({ recovery: d.recovery, holds: holdsRecovery(d) }).toEqual({ recovery: null, holds: true });
  });

  it.each(SHAPES)("%s: still held after a merge with a copy that has none", (_name, raw) => {
    const merged = mergeDocuments(doc(docText(null, 5)), doc(docText(raw, 2))).document;
    expect({ recovery: merged.recovery, holds: holdsRecovery(merged) }).toEqual({ recovery: null, holds: true });
  });
});

describe("the person's explicit choice replaces it (rule 4)", () => {
  it.each(SHAPES)("%s: the choice is the one recovery key written", (_name, raw) => {
    for (const choice of [{ posture: "private", fp: "none" }, { posture: "operator", fp: HEX }] as const) {
      const out = encodeDocument(U, withRecovery(doc(docText(raw, 2)), { ...choice, at: 1_000 }));
      expect({ kept: out.includes(`"recovery":${raw}`), keys: recoveryKeys(out), chosen: out.includes(`"recovery":{"posture":"${choice.posture}","fp":"${choice.fp}",`) }).toEqual({ kept: false, keys: 1, chosen: true });
    }
  });

  it.each(withAt(9_000))("%s: the choice wins the merge against the copy that still holds it", (_name, raw) => {
    const held = doc(docText(raw, 2));
    const chosen = { ...withRecovery(held, { posture: "private", fp: "none", at: 1_000 }), seq: 3 };
    for (const [l, s] of [[chosen, held], [held, chosen]] as const) {
      const merged = mergeDocuments(l, s).document;
      const out = encodeDocument(U, merged);
      expect({ posture: merged.recovery?.posture, atOrAfter: (merged.recovery?.at ?? 0) >= 1_000, kept: out.includes(`"recovery":${raw}`), keys: recoveryKeys(out) }).toEqual({
        posture: "private", atOrAfter: true, kept: false, keys: 1,
      });
    }
  });
});

describe("the size rule never sheds it alone (rule 6)", () => {
  const big = `{"posture":"org","fp":"none","at":5,"pad":"${"x".repeat(2000)}"}`;

  it("over the size, the other unknown keys go and the record stays", () => {
    const zz = `,"zz":"${"y".repeat(500)}"`;
    const zy = `,"zy":1`;
    const limits = { ...DEFAULT_LIMITS, sealedChars: sealedCharsOf(docText(big, 4, undefined, zy)) };
    const b = boundDocument(doc(docText(big, 4, undefined, zy + zz)), limits);
    const out = encodeDocument(U, b.document);
    expect({ fits: b.fits, kept: out.includes(`"recovery":${big}`), zz: out.includes(`"zz":`), zy: out.includes(`"zy":1`) }).toEqual({ fits: true, kept: true, zz: false, zy: true });
  });

  it("a document that fits only without the record is not written, and keeps it", () => {
    const limits = { ...DEFAULT_LIMITS, sealedChars: sealedCharsOf(docText(null, 4)) + 1 };
    const b = boundDocument(doc(docText(big, 4)), limits);
    expect({ fits: b.fits, kept: encodeDocument(U, b.document).includes(`"recovery":${big}`), notWritten: notWritten({ document: b.document, anomalies: [], fits: b.fits }) }).toEqual({
      fits: false, kept: true, notWritten: "account_state_full",
    });
  });
});
