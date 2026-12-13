import { describe, expect, it } from "vitest";
import { webProductSources, withoutComments } from "../vault/pqmirror.rig.testkit";
import * as S from "../vault/pqmirror.seam.testkit";

/**
 * Source facts of the web vault once grants are sealed with the hybrid seal, while recovery copies and answers still use
 * the earlier seal. Each scanner is first run on planted text, so a scanner that finds nothing because it is broken goes
 * red. When recovery copies move to the hybrid seal, pqmirror.sourceguard.test.ts holds every fact here and more, and
 * this file goes.
 *
 * - The grant module and the site that stores grants call the X25519-only sealed box no more (`Sealed.seal` / `open` /
 *   `isKnown`, `sealTo`, `sealOpen`, `crypto_box_seal(_open)`).
 * - The hybrid seal is called by the grant module only, under the literal purpose `grant`, both to seal and to open. No
 *   purpose is read from text; no other file seals or opens; no product file but the hybrid module names the device
 *   link purpose.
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

describe("the web's grant seal, from its sources", () => {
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

  it("theGrantSourcesAreRead", () => {
    const files = productSources();
    for (const p of [S.GRANT_SOURCE, S.HYBRID_SOURCE, S.GRANT_SITE, ...S.OLD_FORM_SOURCES]) {
      expect(files.has(p), `${p} is read`).toBe(true);
    }
    expect([...files.keys()].some((p) => p.endsWith(".test.ts") || p.endsWith(".testkit.ts")), "no test file is read as product").toBe(false);
  });

  it("theGrantModuleAndTheGrantSiteCallTheX25519OnlySealedBoxNoMore", () => {
    const files = productSources();
    for (const p of [S.GRANT_SOURCE, S.GRANT_SITE]) {
      expect(oldFormCall.test(code(files.get(p) ?? "")), `${p} calls the X25519-only sealed box`).toBe(false);
    }
  });

  it("theHybridSealIsCalledByTheGrantModuleOnly_underItsLiteralPurpose_toSealAndToOpen", () => {
    const files = productSources();
    for (const [p, text] of files) {
      if (p === S.HYBRID_SOURCE) continue;
      const calls = hybridCalls(text);
      if (calls.length === 0) continue;
      expect(p, `${p} calls the hybrid seal`).toBe(S.GRANT_SOURCE);
      for (const [which, purpose] of calls) expect(purpose, `${p}: ${which} under its own purpose, as a literal`).toBe("grant");
    }
    const kinds = new Set(hybridCalls(files.get(S.GRANT_SOURCE) ?? "").map(([w]) => w));
    expect([...kinds].sort(), "the grant module seals and opens").toEqual(["open", "seal"]);
  });

  it("noWebProductFileButTheHybridModuleNamesTheDeviceLinkPurpose", () => {
    const naming = [...productSources()].filter(([p, t]) => p !== S.HYBRID_SOURCE && code(t).includes("device-link-outer")).map(([p]) => p);
    expect(naming).toEqual([]);
  });
});
