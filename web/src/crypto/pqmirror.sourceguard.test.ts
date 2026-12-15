import { describe, expect, it } from "vitest";
import { webProductSources, withoutComments } from "../vault/pqmirror.rig.testkit";
import * as S from "../vault/pqmirror.seam.testkit";

/**
 * Source facts of the web vault once grants and recovery copies are sealed with the hybrid seal (the same facts core's
 * grant and recovery-copy source guards pin for core). Each scanner is first run on planted text, so a scanner that
 * finds nothing because it is broken goes red.
 *
 * - No product file of the web calls the X25519-only sealed box any more (`Sealed.seal` / `open` / `isKnown`,
 *   `sealTo`, `sealOpen`, `crypto_box_seal(_open)`), outside the two modules that define it.
 * - The hybrid seal is called by exactly three product modules, each under its own purpose only, given as a literal:
 *   the grant module (`grant`, seal and open), the recovery-copy module (`recovery-copy`) and the recovery-answer module
 *   (`recovery-answer`). No purpose is read from text; no other file seals or opens; the web seals and opens no device
 *   link, so no product file but the hybrid module names its purpose.
 * - Every site that seals a recovery copy calls the one copy sealer.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

const productSources = webProductSources;
const code = withoutComments;

const oldFormCall = /\bSealed\s*\.\s*(seal|open|isKnown)\s*\(|\bsealTo\s*\(|\bsealOpen\s*\(|\bcrypto_box_seal(_open)?\b/;

/** Each call of the hybrid seal in [text]: which one, and its first argument when that is a string literal (else null). */
function hybridCalls(text: string): Array<[string, string | null]> {
  const out: Array<[string, string | null]> = [];
  const re = /\bHybridSeal\s*\.\s*(seal|open)\s*\(\s*([^,)]*)/g;
  const src = code(text);
  for (let m = re.exec(src); m !== null; m = re.exec(src)) {
    const arg = m[2]!.trim();
    const lit = /^"([^"]*)"$/.exec(arg) ?? /^'([^']*)'$/.exec(arg);
    out.push([m[1]!, lit === null ? null : lit[1]!]);
  }
  return out;
}

const PURPOSE_OF = new Map<string, string>([
  [S.GRANT_SOURCE, "grant"],
  [S.COPY_SOURCE, "recovery-copy"],
  [S.ANSWER_SOURCE, "recovery-answer"],
]);

describe("the web's sealed forms, from its sources", () => {
  it("theScannersFindWhatTheyLookFor_onPlantedText", () => {
    for (const hit of ["Sealed.open(pub, priv, blob)", "Sealed . seal(pk, frame)", "if (!Sealed.isKnown(b))", "sealOpen(a, b, c)", "sealTo(pk, x)", "s.crypto_box_seal_open(b, p, k)"]) {
      expect(oldFormCall.test(code(hit)), hit).toBe(true);
    }
    for (const miss of ["// Sealed.open(pub, priv, blob)", "/* sealOpen(a) */", "HybridSeal.open(\"grant\", a, b, c, d, e)", "const u = \"https://x.example.com\"; // sealTo(pk)"]) {
      expect(oldFormCall.test(code(miss)), miss).toBe(false);
    }
    expect(hybridCalls("await HybridSeal.seal(\"grant\", pkX, ek, anchor, frame)")).toEqual([["seal", "grant"]]);
    expect(hybridCalls("HybridSeal.open(\n  'recovery-copy',\n  sk, pk, dk, ek, blob)")).toEqual([["open", "recovery-copy"]]);
    expect(hybridCalls("HybridSeal.open(purpose, sk, pk, dk, ek, blob)")).toEqual([["open", null]]);
    expect(hybridCalls("/* HybridSeal.seal(\"grant\", a) */ x")).toEqual([]);
    expect(code("a(\"device-link-outer\") // \"device-link-outer\"").match(/device-link-outer/g)?.length).toBe(1);
  });

  it("theProductSourcesAreRead", () => {
    const files = productSources();
    for (const p of [S.GRANT_SOURCE, S.COPY_SOURCE, S.ANSWER_SOURCE, S.HYBRID_SOURCE, S.GRANT_SITE, ...S.COPY_SEAL_SITES, ...S.OLD_FORM_SOURCES]) {
      expect(files.has(p), `${p} is read`).toBe(true);
    }
    expect([...files.keys()].some((p) => p.endsWith(".test.ts") || p.endsWith(".testkit.ts")), "no test file is read as product").toBe(false);
  });

  it("noWebProductFileCallsTheX25519OnlySealedBoxAnyMore", () => {
    const callers = [...productSources()].filter(([, t]) => oldFormCall.test(code(t))).map(([p]) => p);
    expect(callers.filter((p) => !S.OLD_FORM_SOURCES.includes(p)), "callers of the X25519-only sealed box").toEqual([]);
  });

  it("theHybridSealIsCalledByTheGrantCopyAndAnswerModulesOnly_eachUnderItsOwnLiteralPurpose", () => {
    const files = productSources();
    for (const [p, text] of files) {
      if (p === S.HYBRID_SOURCE) continue;
      const calls = hybridCalls(text);
      if (calls.length === 0) continue;
      const own = PURPOSE_OF.get(p);
      expect(own, `${p} calls the hybrid seal`).toBeDefined();
      for (const [which, purpose] of calls) expect(purpose, `${p}: ${which} under its own purpose, as a literal`).toBe(own);
    }
    const kinds = (p: string): Set<string> => new Set(hybridCalls(files.get(p) ?? "").map(([w]) => w));
    expect([...kinds(S.GRANT_SOURCE)].sort(), "the grant module seals and opens").toEqual(["open", "seal"]);
    expect(kinds(S.COPY_SOURCE).has("seal"), "the recovery-copy module seals").toBe(true);
    expect(kinds(S.ANSWER_SOURCE).has("open"), "the recovery-answer module opens").toBe(true);
  });

  it("noWebProductFileButTheHybridModuleNamesTheDeviceLinkPurpose", () => {
    const naming = [...productSources()].filter(([p, t]) => p !== S.HYBRID_SOURCE && code(t).includes("device-link-outer")).map(([p]) => p);
    expect(naming).toEqual([]);
  });

  it("everySiteThatSealsARecoveryCopyCallsTheOneCopySealer", () => {
    const files = productSources();
    const call = new RegExp(`\\b${S.COPY_SEALER_CALL}\\s*\\(`);
    for (const site of S.COPY_SEAL_SITES) expect(call.test(code(files.get(site) ?? "")), `${site} calls ${S.COPY_SEALER_CALL}`).toBe(true);
    const others = [...files].filter(([p, t]) => p !== S.COPY_SOURCE && !S.COPY_SEAL_SITES.includes(p) && call.test(code(t))).map(([p]) => p);
    expect(others, "a site that seals a copy and is not listed").toEqual([]);
  });
});
