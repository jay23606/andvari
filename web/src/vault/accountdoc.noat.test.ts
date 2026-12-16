import { describe, expect, it } from "vitest";
import { type AccountDocument, decodeDocument, encodeDocument, mergeDocuments, withRecovery } from "./accountdoc";
import { docText, HEX, recoveryKeys, SHAPES, U, withAt } from "./o1unreadable.testkit";

/**
 * A recovery record this build cannot read that holds no integer `at`, met in a merge by another record: the record of
 * the copy with the larger seq is kept, the local copy's on a tie, as for unknown keys. So a stale record held in this
 * browser never wins over the newer one the server serves (the browser never shows that stale choice, and its next write
 * never erases the served record), and the person's choice made over it in Settings still wins every later merge.
 * Twin of core's RecoveryNoIntegerAtMergeTest.
 */
const NOW = 1_000;
const NO_INTEGER_AT = ["private without at", "private with at as text", "a text", "an array", "a number"];
const NO_AT_SHAPES = SHAPES.filter(([name]) => NO_INTEGER_AT.includes(name));
const STALE = [{ posture: "private", fp: "none", at: 5 }, { posture: "operator", fp: HEX, at: 5 }] as const;
const CHOICES = [{ posture: "private", fp: "none", at: NOW }, { posture: "operator", fp: HEX, at: NOW }] as const;

type Rec = { readonly posture: string; readonly fp: string; readonly at: number };

const doc = (text: string): AccountDocument => {
  const d = decodeDocument(U, text);
  if (d === null) throw new Error(`refused: ${text}`);
  return d.document;
};
const readable = (r: Rec, seq: number): AccountDocument => doc(docText(`{"posture":"${r.posture}","fp":"${r.fp}","at":${r.at}}`, seq));
const unreadable = (raw: string, seq: number): AccountDocument => doc(docText(raw, seq));

/** What [local] merged with [served] keeps: the record this build reads, whether [raw] is written as it came, and how many recovery keys. */
function kept(local: AccountDocument, served: AccountDocument, raw: string) {
  const m = mergeDocuments(local, served).document;
  const out = encodeDocument(U, m);
  const r = m.recovery;
  return { recovery: r === null ? null : { posture: r.posture, fp: r.fp, at: r.at }, raw: out.includes(`"recovery":${raw}`), keys: recoveryKeys(out) };
}
const RAW = { recovery: null, raw: true, keys: 1 };
const READABLE = (r: Rec) => ({ recovery: { posture: r.posture, fp: r.fp, at: r.at }, raw: false, keys: 1 });

describe("a recovery record this build cannot read, with no integer at, against another record", () => {
  it("a stale readable record held here never wins over the unreadable one served", () => {
    for (const [name, raw] of NO_AT_SHAPES) {
      for (const r of STALE) {
        for (const [ls, ss] of [[2, 3], [1, 9]] as const) {
          expect(kept(readable(r, ls), unreadable(raw, ss), raw), `${name} served at seq ${ss}, ${r.posture} held at seq ${ls}`).toEqual(RAW);
        }
      }
    }
  });

  it("the unreadable record held here at the larger seq stays over a stale readable one served", () => {
    for (const [name, raw] of NO_AT_SHAPES) {
      for (const r of STALE) {
        for (const [ls, ss] of [[3, 2], [9, 1]] as const) {
          expect(kept(unreadable(raw, ls), readable(r, ss), raw), `${name} held at seq ${ls}, ${r.posture} served at seq ${ss}`).toEqual(RAW);
        }
      }
    }
  });

  it("on the same seq the local copy's record stays", () => {
    for (const [name, raw] of NO_AT_SHAPES) {
      for (const r of STALE) {
        expect(kept(unreadable(raw, 3), readable(r, 3), raw), `${name} held, ${r.posture} served`).toEqual(RAW);
        expect(kept(readable(r, 3), unreadable(raw, 3), raw), `${r.posture} held, ${name} served`).toEqual(READABLE(r));
      }
    }
  });

  it("a readable record at the larger seq wins whichever side holds it", () => {
    for (const [name, raw] of NO_AT_SHAPES) {
      for (const r of STALE) {
        expect(kept(readable(r, 3), unreadable(raw, 2), raw), `${r.posture} held at seq 3, ${name} served at seq 2`).toEqual(READABLE(r));
        expect(kept(unreadable(raw, 2), readable(r, 3), raw), `${name} held at seq 2, ${r.posture} served at seq 3`).toEqual(READABLE(r));
      }
    }
  });

  it("between two unreadable records, one with no integer at, the larger-seq copy's is kept", () => {
    const all: [string, string][] = [...SHAPES, ...withAt(9_000).map(([name, raw]): [string, string] => [`${name}, at 9000`, raw])];
    for (const [a, ra] of all) {
      for (const [b, rb] of all) {
        if (ra === rb || (!NO_INTEGER_AT.includes(a) && !NO_INTEGER_AT.includes(b))) continue;
        expect(kept(unreadable(ra, 2), unreadable(rb, 3), rb), `${a} held at seq 2, ${b} served at seq 3`).toEqual(RAW);
        expect(kept(unreadable(ra, 3), unreadable(rb, 2), ra), `${a} held at seq 3, ${b} served at seq 2`).toEqual(RAW);
        expect(kept(unreadable(ra, 3), unreadable(rb, 3), ra), `${a} held, ${b} served, the same seq`).toEqual(RAW);
      }
    }
  });

  it("two unreadable records that both hold an integer at still go by the newest at", () => {
    for (const [a, newer] of withAt(9_000)) {
      for (const [b, older] of SHAPES.filter(([name]) => !NO_INTEGER_AT.includes(name))) {
        expect(kept(unreadable(newer, 2), unreadable(older, 3), newer), `${a} at 9000 held at seq 2, ${b} served at seq 3`).toEqual(RAW);
        expect(kept(unreadable(older, 3), unreadable(newer, 2), newer), `${b} held at seq 3, ${a} at 9000 served at seq 2`).toEqual(RAW);
      }
    }
  });

  it("a choice made in Settings over the served record still wins every later merge", () => {
    for (const [name, raw] of NO_AT_SHAPES) {
      for (const r of STALE) {
        for (const choice of CHOICES) {
          const held = readable(r, 1);
          const served = unreadable(raw, 2);
          expect(kept(held, served, raw), `${name}: the read keeps the served record over the ${r.posture} one held`).toEqual(RAW);
          const chosen = { ...withRecovery(mergeDocuments(held, served).document, choice), seq: 3 };
          for (const [l, s] of [[chosen, served], [served, chosen], [chosen, held], [held, chosen]] as const) {
            expect(kept(l, s, raw), `${name}, ${choice.posture} chosen over it: local seq ${l.seq}, served seq ${s.seq}`).toEqual(READABLE(choice));
          }
        }
      }
    }
  });
});
