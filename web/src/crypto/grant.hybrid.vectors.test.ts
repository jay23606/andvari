import { beforeAll, describe, expect, it } from "vitest";
import * as S from "./pqseam.testkit";
import { HybridSpec, Oracle, concat, hex, toHex } from "./pqrows.testkit";
import { withSpy } from "./pqspy.testkit";
import { initSodium } from "./sodium";
import { b64u, boxSecretFromSeed, grantFile, type GrantCase, type GrantSeal } from "./grantvectors.testkit";

/**
 * The grant vectors (the file core's grant tests read, written by the independent oracle), at the level of the hybrid
 * seal, on the web:
 *
 * - every row a seal wrote is sealed again through the web's shipped sealer with the row's ephemeral secret and ML-KEM
 *   message fixed through the random source, and must be the row's blob byte for byte; its AEAD part is recomputed here
 *   from independent primitives (Node's HKDF, tweetnacl's X25519, @noble/ciphers' AEAD, with the ML-KEM secret from the
 *   web's checked encapsulation) and must be the row's too;
 * - every row made by a change is its base row changed as it says;
 * - every hybrid row opens under purpose `grant` with the keys of `me` exactly when the row says, to its plaintext;
 *   another purpose, a changed byte in each part, a truncation, a byte added, another recipient, one wrong half, an
 *   ML-KEM key the member no longer holds and one no anchor covers are each `unopenable`;
 * - a 0x01 row is `old_seal`, any other id and the empty blob `needs_newer_andvari`;
 * - a row with `sealInput` (a key its anchor does not cover) is refused by the shipped sealer with nothing encapsulated
 *   and nothing sealed.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

const f = grantFile();
const byName = new Map(f.cases.map((c) => [c.name, c] as const));
const hybrid = f.cases.filter((c) => c.form === "hybrid");
const sealed = hybrid.filter((c) => c.seal !== undefined);

interface Keys {
  skX: Uint8Array;
  pkX: Uint8Array;
  ek: Uint8Array;
  dk: Uint8Array;
}

const keys = new Map<string, Keys>();

beforeAll(async () => {
  await initSodium();
  for (const [name, a] of Object.entries(f.accounts)) {
    const seed = b64u(a.seedB64);
    const skX = boxSecretFromSeed(seed);
    const pair = await S.accountKemFromIdentitySeed(seed);
    keys.set(name, { skX, pkX: Oracle.x25519Base(skX), ek: pair.ek, dk: pair.dk });
  }
});

function keysOf(name: string): Keys {
  const k = keys.get(name);
  if (!k) throw new Error(`no account ${name}`);
  return k;
}

const sealEk = (seal: GrantSeal): Uint8Array => (seal.ekB64 !== undefined ? b64u(seal.ekB64) : keysOf(seal.mlkem).ek);

function changed(c: GrantCase): Uint8Array {
  const ch = c.changed!;
  const base = b64u(byName.get(ch.from)!.sealedB64);
  switch (ch.how) {
    case "flip": {
      const out = base.slice();
      out[ch.at!] = out[ch.at!]! ^ (1 << ch.bit!);
      return out;
    }
    case "truncate":
      return base.slice(0, ch.length!);
    case "append":
      return concat(base, b64u(ch.bytesB64!));
    case "set-id":
      return concat(new Uint8Array([ch.id!]), base.subarray(1));
    case "empty":
      return new Uint8Array(0);
    default:
      throw new Error(`${c.name}: a change this test does not know`);
  }
}

describe("GrantHybridVectorTest", () => {
  it("theAccountsKeysAreWhatTheirSeedsGive", () => {
    for (const [name, a] of Object.entries(f.accounts)) {
      const k = keysOf(name);
      expect(Buffer.from(k.pkX).toString("base64url"), `identity key of ${name}`).toBe(a.identityPubB64);
      expect(toHex(Oracle.sha256(k.ek)), `SHA-256(ek) of ${name}`).toBe(a.ekSha256Hex);
    }
  });

  it("theRowsHoldKnownAnswersAndEveryNegativeKind", () => {
    expect(sealed.some((c) => c.kind === "grant" && c.expect.verdict === "ok"), "a known-answer row the reader adopts").toBe(true);
    const kinds = new Set(hybrid.map((c) => c.kind));
    for (const k of [
      "grant", "purpose-recovery-copy", "purpose-recovery-answer", "purpose-device-link-outer",
      "flip-eph", "flip-ct", "flip-body", "flip-tag", "truncated", "extended",
      "other-recipient", "x25519-only-other", "mlkem-only-other", "stale-ek", "unanchored-ek",
    ]) expect(kinds.has(k), `a hybrid row of kind ${k}`).toBe(true);
    expect(f.cases.some((c) => c.form === "other" && c.kind === "flip-id"), "the id byte changed").toBe(true);
    for (const k of ["stale-ek", "unanchored-ek", "mlkem-only-other"]) {
      expect(hybrid.filter((c) => c.kind === k).every((c) => c.sealInput !== undefined), `${k}: the seal a sender must refuse`).toBe(true);
    }
    for (const c of hybrid) expect(c.seal !== undefined || c.changed !== undefined, `${c.name}: says where its bytes come from`).toBe(true);
    expect(new Set(sealed.map((c) => c.seal!.ephPrivB64)).size, "every seal has its own ephemeral secret").toBe(sealed.length);
    expect(new Set(sealed.map((c) => c.seal!.mB64)).size, "every seal has its own ML-KEM message").toBe(sealed.length);
  });

  it("everyRowASealWroteIsTheShippedSealOfItsInputsByteForByte", async () => {
    expect(sealed.length).toBeGreaterThan(0);
    for (const c of sealed) {
      const seal = c.seal!;
      const ek = sealEk(seal);
      const pkX = keysOf(seal.x25519).pkX;
      const plaintext = b64u(seal.plaintextB64);
      const ephPriv = b64u(seal.ephPrivB64);
      const m = b64u(seal.mB64);
      // The known answer anchors the key it seals to; the anchor rule has its own rows (sealInput).
      const out = await S.sealDeterministic(seal.purpose, pkX, ek, Oracle.sha256(ek), plaintext, ephPriv, m);
      expect(out.kind, c.name).toBe("blob");
      if (out.kind !== "blob") continue;
      expect(toHex(out.blob), `${c.name}: the shipped seal of the row's inputs`).toBe(toHex(b64u(c.sealedB64)));

      // The same blob from independent primitives, the ML-KEM secret from the checked encapsulation.
      const e = await S.kemEncapsWithMessage(ek, m);
      expect(e.ok, c.name).toBe(true);
      if (!e.ok) continue;
      const eph = Oracle.x25519Base(ephPriv);
      const ssX = Oracle.x25519(ephPriv, pkX);
      const okm = Oracle.hkdf(concat(e.value.ss, ssX), HybridSpec.info(e.value.ct, eph, ek, pkX, seal.purpose), HybridSpec.OKM_BYTES);
      const aead = Oracle.aeadEncrypt(okm.subarray(0, 32), okm.subarray(32, 56), plaintext, HybridSpec.ad(seal.purpose));
      expect(toHex(HybridSpec.blob(eph, e.value.ct, aead)), `${c.name}: recomputed from independent primitives`).toBe(toHex(b64u(c.sealedB64)));
    }
  });

  it("everyChangedRowIsItsBaseRowChangedAsItSays", () => {
    const rows = f.cases.filter((c) => c.changed !== undefined);
    expect(rows.length).toBeGreaterThan(0);
    for (const c of rows) expect(toHex(changed(c)), c.name).toBe(toHex(b64u(c.sealedB64)));
  });

  it("everyHybridRowOpensUnderPurposeGrantExactlyWhenItSays", async () => {
    for (const c of hybrid) {
      const k = keysOf(c.me);
      const out = await S.open("grant", k.skX, k.pkX, k.dk, k.ek, b64u(c.sealedB64));
      if (c.sealOpens === true) {
        expect(out.kind, `${c.name}: ${c.why}`).toBe("opened");
        if (out.kind === "opened") expect(toHex(out.plaintext), c.name).toBe(toHex(b64u(c.seal!.plaintextB64)));
      } else {
        expect(c.sealOpens, `${c.name}: says whether it opens`).toBe(false);
        expect(out.kind === "refused" ? out.verdict : out.kind, `${c.name}: ${c.why}`).toBe("UNOPENABLE");
      }
    }
  });

  it("everyOldRowIsOldSealAndEveryOtherIdNeedsANewerAndvari", async () => {
    const k = keysOf("bob");
    for (const c of f.cases.filter((x) => x.form !== "hybrid")) {
      const out = await S.open("grant", k.skX, k.pkX, k.dk, k.ek, b64u(c.sealedB64));
      expect(out.kind === "refused" ? out.verdict : out.kind, c.name).toBe(c.form === "old" ? "OLD_SEAL" : "NEEDS_NEWER_ANDVARI");
    }
  });

  it("aKeyTheAnchorDoesNotCoverIsRefusedWithNothingEncapsulatedOrSealed", async () => {
    const rows = f.cases.filter((c) => c.sealInput !== undefined);
    expect(rows.length).toBeGreaterThan(0);
    for (const c of rows) {
      const input = c.sealInput!;
      const ek = sealEk(c.seal!);
      expect(toHex(Oracle.sha256(ek)), `${c.name}: the row's key is the one it names`).toBe(input.ekSha256Hex);
      expect(input.anchorEkSha256Hex, `${c.name}: the anchor covers another key`).not.toBe(input.ekSha256Hex);
      expect(input.expect).toBe("ek_not_anchored");
      await withSpy("real", async (spy) => {
        const out = await S.seal("grant", b64u(input.memberKeyB64), ek, hex(input.anchorEkSha256Hex), b64u(c.seal!.plaintextB64));
        expect(out.kind === "refused" ? out.refusal : out.kind, `${c.name}: ${c.why}`).toBe("EK_NOT_ANCHORED");
        expect(spy.engineCalls, `${c.name}: no encapsulation`).toBe(0);
        expect(spy.aeadEncrypts, `${c.name}: nothing encrypted`).toBe(0);
        expect(spy.sealTos, `${c.name}: no fall-back to crypto_box_seal`).toBe(0);
      });
    }
  });
});
