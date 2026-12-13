import { createHmac } from "node:crypto";
import { beforeAll, describe, expect, it } from "vitest";
import * as S from "./pqseam.testkit";
import { HybridSpec, Oracle, concat, hex, toHex } from "./pqrows.testkit";
import { withSpy } from "./pqspy.testkit";
import { initSodium } from "./sodium";
import { OUTER_PURPOSE, b64u, deviceLinkFile, type OuterRow } from "./devicelinkvectors.testkit";

/**
 * The hybrid device-link vectors (the file core's device-link tests read, written by the independent oracle), on the web.
 * The web client runs no device link (design section 13), so it grades what it shares with the other clients: the hybrid
 * seal under purpose `device-link-outer`, and the file's MAC and code rows from Node's own primitives.
 *
 * - The new device's keys are what their seeds give, on the web's checked ML-KEM key generation.
 * - Every outer row a seal wrote is sealed again through the web's shipped sealer with the row's ephemeral secret and ML-KEM
 *   message fixed, and must be the row's bytes; its AEAD part is recomputed from independent primitives too.
 * - Every row made by a change is its base row changed as it says.
 * - Every hybrid outer row opens under `device-link-outer` with both of the new device's keys exactly when the row says;
 *   the 0x01 rows are `old_seal`, any other id, a bare seal and the empty blob `needs_newer_andvari`; the same blob under
 *   any other purpose never opens.
 * - The approveMac of every row is right for its bytes under the key the row names, and wrong under any other: so where a
 *   row's verdict is a seal refusal, the MAC did not decide it.
 * - The claim MAC and the comparison code rows are recomputed from their inputs, and cover nKem.
 * - Every refusal row is refused by the web's shipped sealer before any encapsulation, with no X25519-only seal.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

const f = deviceLinkFile();
const byName = new Map(f.outer.map((r) => [r.name, r] as const));
const sealed = f.outer.filter((r) => r.seal !== undefined);

interface Keys {
  skX: Uint8Array;
  pkX: Uint8Array;
  ek: Uint8Array;
  dk: Uint8Array;
}

const keys = new Map<string, Keys>();

beforeAll(async () => {
  await initSodium();
  for (const [name, d] of Object.entries(f.devices)) {
    const skX = b64u(d.nSecB64);
    const pair = await S.kemKeypairFromSeed(b64u(d.kemSeedB64));
    if (!pair.ok) throw new Error(`${name}: the web refused the key seed`);
    keys.set(name, { skX, pkX: Oracle.x25519Base(skX), ek: pair.value.ek, dk: pair.value.dk });
  }
});

function keysOf(name: string): Keys {
  const k = keys.get(name);
  if (!k) throw new Error(`no device ${name}`);
  return k;
}

const hmac = (key: Uint8Array, text: string): string => createHmac("sha256", key).update(Buffer.from(text, "utf8")).digest("base64url");

function changed(r: OuterRow): Uint8Array {
  const ch = r.changed!;
  const base = b64u(byName.get(ch.from)!.outerB64);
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
      throw new Error(`${r.name}: a change this test does not know`);
  }
}

describe("DeviceLinkHybridVectorTest", () => {
  it("theSizesAreTheSpecs", () => {
    expect(f.sizes.overhead).toBe(HybridSpec.OVERHEAD);
    expect(f.sizes.outerPlaintextMaxBytes).toBe(1050 - 49);
    expect(f.sizes.outerMaxBytes).toBe(f.sizes.outerPlaintextMaxBytes + HybridSpec.OVERHEAD);
    expect(f.sizes.outerMaxChars).toBe(Math.ceil((4 * f.sizes.outerMaxBytes) / 3));
    expect(f.sizes.outerMaxChars).toBe(2851);
    expect(f.sizes.onePastChars).toBe(2852);
    expect(f.outer.some((r) => r.kind === "at-the-cap" && r.outerChars === 2851), "a row at the cap").toBe(true);
    expect(f.outer.some((r) => r.kind === "one-past-the-cap" && r.outerChars > 2851), "a row past the cap").toBe(true);
  });

  it("theNewDevicesKeysAreWhatTheirSeedsGive", () => {
    for (const [name, d] of Object.entries(f.devices)) {
      const k = keysOf(name);
      expect(Buffer.from(k.pkX).toString("base64url"), `nPub of ${name}`).toBe(d.nPubB64);
      expect(Buffer.from(k.ek).toString("base64url"), `nKem of ${name}`).toBe(d.nKemB64);
      expect(toHex(Oracle.sha256(k.ek)), `SHA-256(nKem) of ${name}`).toBe(d.nKemHashHex);
    }
  });

  it("everyRowASealWroteIsTheShippedSealOfItsInputsByteForByte", async () => {
    expect(sealed.length).toBeGreaterThanOrEqual(15);
    for (const r of sealed) {
      const seal = r.seal!;
      const ek = keysOf(seal.mlkem).ek;
      const pkX = keysOf(seal.x25519).pkX;
      const plaintext = b64u(seal.plaintextB64);
      const ephPriv = b64u(seal.ephPrivB64);
      const m = b64u(seal.mB64);
      const out = await S.sealDeterministic(seal.purpose, pkX, ek, Oracle.sha256(ek), plaintext, ephPriv, m);
      expect(out.kind, r.name).toBe("blob");
      if (out.kind !== "blob") continue;
      expect(toHex(out.blob), `${r.name}: the shipped seal of the row's inputs`).toBe(toHex(b64u(r.outerB64)));

      const e = await S.kemEncapsWithMessage(ek, m);
      expect(e.ok, r.name).toBe(true);
      if (!e.ok) continue;
      const eph = Oracle.x25519Base(ephPriv);
      const ssX = Oracle.x25519(ephPriv, pkX);
      const okm = Oracle.hkdf(concat(e.value.ss, ssX), HybridSpec.info(e.value.ct, eph, ek, pkX, seal.purpose), HybridSpec.OKM_BYTES);
      const aead = Oracle.aeadEncrypt(okm.subarray(0, 32), okm.subarray(32, 56), plaintext, HybridSpec.ad(seal.purpose));
      expect(toHex(HybridSpec.blob(eph, e.value.ct, aead)), `${r.name}: recomputed from independent primitives`).toBe(toHex(b64u(r.outerB64)));
    }
  });

  it("everyChangedRowIsItsBaseRowChangedAsItSays", () => {
    const rows = f.outer.filter((r) => r.changed !== undefined);
    expect(rows.length).toBeGreaterThan(0);
    for (const r of rows) expect(toHex(changed(r)), r.name).toBe(toHex(b64u(r.outerB64)));
  });

  it("everyHybridRowOpensUnderTheDeviceLinkPurposeExactlyWhenItSays_andUnderNoOther", async () => {
    const n = keysOf("newDevice");
    expect(f.outer.some((r) => r.sealOpens), "a row that opens, so the refusals below are the rows' own").toBe(true);
    for (const r of f.outer.filter((x) => x.form === "hybrid")) {
      const blob = b64u(r.outerB64);
      if (blob.length === 0 || blob[0] !== HybridSpec.ID) continue; // the id rows are graded below
      const out = await S.open(OUTER_PURPOSE, n.skX, n.pkX, n.dk, n.ek, blob);
      if (r.sealOpens) {
        expect(out.kind, `${r.name}: ${r.why}`).toBe("opened");
        if (out.kind === "opened" && r.seal) expect(toHex(out.plaintext), r.name).toBe(toHex(b64u(r.seal.plaintextB64)));
        for (const p of HybridSpec.PURPOSES.filter((x) => x !== OUTER_PURPOSE)) {
          const other = await S.open(p, n.skX, n.pkX, n.dk, n.ek, blob);
          expect(other.kind === "refused" ? other.verdict : other.kind, `${r.name} under ${p}`).toBe("UNOPENABLE");
        }
      } else {
        expect(out.kind === "refused" ? out.verdict : out.kind, `${r.name}: ${r.why}`).toBe("UNOPENABLE");
      }
    }
  });

  it("everyOldRowIsOldSeal_andEveryOtherIdNeedsANewerAndvari", async () => {
    const n = keysOf("newDevice");
    const idRows = f.outer.filter((r) => {
      const b = b64u(r.outerB64);
      return b.length === 0 || b[0] !== HybridSpec.ID;
    });
    expect(idRows.some((r) => r.opensAsOld === true), "a working old-form row").toBe(true);
    for (const r of idRows) {
      const blob = b64u(r.outerB64);
      await withSpy("real", async (spy) => {
        const out = await S.open(OUTER_PURPOSE, n.skX, n.pkX, n.dk, n.ek, blob);
        const want = blob.length > 0 && blob[0] === HybridSpec.OLD_ID ? "OLD_SEAL" : "NEEDS_NEWER_ANDVARI";
        expect(out.kind === "refused" ? out.verdict : out.kind, r.name).toBe(want);
        expect(spy.engineCalls, `${r.name}: nothing decapsulated`).toBe(0);
        expect(spy.aeadDecrypts, `${r.name}: no AEAD tried`).toBe(0);
      });
    }
  });

  it("everyApproveMacIsRightForItsBytesUnderTheKeyItNames", () => {
    const linkKey = b64u(f.link.macKeyB64);
    const earlierKey = b64u(f.earlierLink.macKeyB64);
    const approve = (key: Uint8Array, linkId: string, outer: Uint8Array) =>
      hmac(key, `andvari/v2|device-link|approve|${linkId}|${toHex(Oracle.sha256(outer))}`);
    for (const r of f.outer) {
      const outer = b64u(r.outerB64);
      const underLink = approve(linkKey, f.link.linkId, outer);
      const underEarlier = approve(earlierKey, f.earlierLink.linkId, outer);
      if (r.approveMacBy === "link") expect(r.approveMac, r.name).toBe(underLink);
      if (r.approveMacBy === "earlier-link") {
        expect(r.approveMac, r.name).toBe(underEarlier);
        expect(r.expect.verdict, `${r.name}: a MAC under another link is bad_mac first`).toBe("bad_mac");
      }
      if (r.approveMacBy === "valid-row") {
        expect(r.approveMac, r.name).not.toBe(underLink);
        expect(r.expect.verdict, `${r.name}: the genuine MAC over other bytes is bad_mac`).toBe("bad_mac");
      }
    }
    for (const a of f.macs.approve) expect(a.approveMac).toBe(approve(b64u(a.macKeyB64), a.linkId, b64u(a.outerB64)));
  });

  it("theClaimMacAndTheCodeCoverNKem", () => {
    for (const r of f.macs.claim) {
      const text = `andvari/v2|device-link|claim|${r.linkId}|${r.nPub}|${r.nKemHashHex}|${r.name}|${r.platform}|${r.commitN}`;
      expect(r.inputUtf8, r.why).toBe(text);
      expect(r.mac, r.why).toBe(hmac(b64u(r.macKeyB64), text));
    }
    expect(new Set(f.macs.claim.map((r) => r.mac)).size, "other keys give another MAC").toBe(f.macs.claim.length);
    for (const r of f.code) {
      const text = `andvari/v2|device-link|code|${r.linkId}|${r.nPubB64}|${r.nKemHashHex}|${r.nonceNB64}|${r.nonceEB64}`;
      expect(r.inputUtf8, r.why).toBe(text);
      const d = Oracle.sha256(Buffer.from(text, "utf8"));
      const u32 = ((d[0]! << 24) >>> 0) + (d[1]! << 16) + (d[2]! << 8) + d[3]!;
      expect(r.code, r.why).toBe(String(u32 % 1000000).padStart(6, "0"));
    }
    const first = f.code[0]!;
    expect(first.oldFormCode, "the form before nKem is given beside the first row").toBeDefined();
    expect(first.oldFormCode, "and it is other digits").not.toBe(first.code);
    expect(f.code.filter((r) => r.nKemHashHex !== first.nKemHashHex).every((r) => r.code !== first.code), "another nKem gives other digits").toBe(true);
  });

  it("everySealRefusalRowIsRefusedByTheShippedSealerBeforeAnyEncapsulation", async () => {
    expect(new Set(f.sealRefusals.map((r) => r.expect))).toEqual(new Set(["ek_not_anchored", "ek_input", "recipient_key"]));
    const plaintext = b64u(byName.get("valid")!.seal!.plaintextB64);
    for (const r of f.sealRefusals) {
      await withSpy("real", async (spy) => {
        const out = await S.seal(OUTER_PURPOSE, b64u(r.nPubB64), b64u(r.nKemB64), hex(r.anchorEkSha256Hex), plaintext);
        const want = { ek_not_anchored: "EK_NOT_ANCHORED", ek_input: "EK_INPUT", recipient_key: "RECIPIENT_X25519" }[r.expect];
        expect(out.kind === "refused" ? out.refusal : out.kind, `${r.name}: ${r.why}`).toBe(want);
        expect(spy.engineCalls, `${r.name}: no encapsulation`).toBe(0);
        expect(spy.aeadEncrypts, `${r.name}: nothing encrypted`).toBe(0);
        expect(spy.sealTos, `${r.name}: no fall-back to crypto_box_seal`).toBe(0);
      });
    }
  });
});
