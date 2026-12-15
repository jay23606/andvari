import { beforeAll, describe, expect, it } from "vitest";
import { fromB64, toB64, toHexLower } from "./bytes";
import { boxKeypairFromSeed } from "./provider";
import * as H from "./pqseam.testkit";
import { hex, readVector } from "./pqrows.testkit";
import * as R from "./recoverycopy.seam.testkit";
import { initSodium, sodium } from "./sodium";

/**
 * The web grader of the recovery copies' cross-implementation vectors (the file named in the seam), written by the
 * independent oracle from the specification alone. Core's RecoveryCopyVectorTest grades the same rows; the shape of the
 * file is written out there. The web seals and opens copies and opens answers; it reads no token (the reader is core's)
 * and runs no fleet check (the offline tool's), so the `fleet` layer rows and the token rows are named here as another
 * client's, not skipped silently.
 *
 * If the web and the file disagree, the work stops; nobody writes the file again from the web side.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */
// eslint-disable-next-line @typescript-eslint/no-explicit-any
type Row = any;
let v: Row;
const byName = (k: string): Map<string, Row> => new Map((v[k] as Row[]).map((r) => [r.name, r]));

beforeAll(async () => {
  await initSodium();
  v = readVector(R.VECTOR_FILE);
});

const sha256 = (b: Uint8Array): Uint8Array => sodium().crypto_hash_sha256(b);

async function sheetKeys(r: Row) {
  return { box: boxKeypairFromSeed(fromB64(r.seedB64)), kem: await R.recoveryKemOf(fromB64(r.seedB64)) };
}

const identityOf = (a: Row) => ({ encryptedIdentitySeedB64: a.encryptedIdentitySeedB64, identityPubB64: a.identityPubB64, genesisB64: a.genesisB64 });

describe("recovery copies under the hybrid seal: the oracle's vectors", () => {
  it("the file covers every case the Kotlin grader requires", () => {
    for (const k of ["description", "node", "noble", "python", "mlkem"]) expect(String(v.oracle[k]).trim().length, `oracle.${k}`).toBeGreaterThan(0);
    const verdicts = new Set((v.copyOpens as Row[]).map((r) => r.expect.verdict));
    for (const want of ["ok", "unopenable", "old_seal", "needs_newer_andvari", "user_mismatch", "recovery_fp_mismatch", "email_mismatch"]) {
      expect(verdicts.has(want), `a copy row answers ${want}`).toBe(true);
    }
    const answers = new Set((v.answerOpens as Row[]).map((r) => r.expect.verdict));
    for (const want of ["ok", "unopenable", "old_seal", "signer_not_pinned_key", "request_mismatch"]) expect(answers.has(want), want).toBe(true);
  });

  it("every sheet gives its two keys and the fingerprint over both", async () => {
    for (const r of v.sheets as Row[]) {
      const k = await sheetKeys(r);
      expect(toB64(k.box.publicKey), r.name).toBe(r.x25519PubB64);
      expect(toB64(k.kem.ek), `${r.name}: the recovery ML-KEM key`).toBe(r.ekB64);
      expect(toHexLower(sha256(k.kem.ek)), r.name).toBe(r.ekSha256Hex);
      expect(R.recoveryFpOf(k.box.publicKey, k.kem.ek), `${r.name}: the product's fingerprint`).toBe(r.recoveryFp);
      expect(R.recoveryFpOf(k.box.publicKey, k.kem.ek), r.name).not.toBe(r.oldFormFp);
    }
  });

  it("every request code covers both request keys", () => {
    for (const r of v.requests as Row[]) expect(R.requestCodeOf(fromB64(r.rPubB64), fromB64(r.rKemB64)), r.name).toBe(r.requestCode);
  });

  it("every known-answer copy is the web's seal byte for byte and opens", async () => {
    const accounts = byName("accounts");
    const sheets = byName("sheets");
    for (const r of v.copies as Row[]) {
      const sheet = sheets.get(r.sheet);
      const acc = accounts.get(r.account);
      const s = await H.sealDeterministic("recovery-copy", fromB64(sheet.x25519PubB64), fromB64(sheet.ekB64), hex(sheet.ekSha256Hex), fromB64(r.frameB64), hex(r.ephPrivHex), hex(r.mHex));
      expect(s.kind, r.name).toBe("blob");
      if (s.kind !== "blob") continue;
      expect(toB64(s.blob), `${r.name}: the hybrid seal under recovery-copy`).toBe(r.sealedB64);
      expect(s.blob.length, r.name).toBe(Number(r.sealedBytes));
      const k = await sheetKeys(sheet);
      const o = await R.openCopy(k.box, k.kem, s.blob, acc.userId, acc.accountId.slice(0, 32), identityOf(acc));
      expect(o.kind, r.name).toBe("opened");
      if (o.kind === "opened") expect(toB64(o.uvk), r.name).toBe(acc.uvkB64);
    }
  });

  it("every copy-open row at the opener layer is the web's verdict; the other layers are another client's", async () => {
    const accounts = byName("accounts");
    const sheets = byName("sheets");
    let graded = 0;
    for (const r of v.copyOpens as Row[]) {
      if (r.layer !== "opener") {
        expect(["assist", "fleet"], `${r.name}: a layer of the offline tool`).toContain(r.layer);
        continue;
      }
      const acc = accounts.get(r.account);
      const k = await sheetKeys(sheets.get(r.sheet));
      const got = await R.openCopy(k.box, k.kem, fromB64(r.sealedB64), acc.userId, acc.accountId.slice(0, 32), identityOf(acc));
      if (r.expect.verdict === "ok") {
        expect(got.kind, r.name).toBe("opened");
        if (got.kind === "opened") expect(toB64(got.uvk), r.name).toBe(r.expect.uvkB64);
      } else {
        expect(got, `${r.name}: ${r.why}`).toEqual({ kind: "refused", code: r.expect.verdict });
      }
      graded++;
    }
    expect(graded, "at least one row at the opener layer per verdict the opener has").toBeGreaterThanOrEqual(8);
  });

  it("every answer-open row is the web device's verdict", async () => {
    const accounts = byName("accounts");
    const sheets = byName("sheets");
    const requests = byName("requests");
    for (const r of v.answerOpens as Row[]) {
      const req = requests.get(r.request);
      const acc = accounts.get(r.account);
      const sheet = sheets.get(r.sheet);
      const kem = await H.kemKeypairFromSeed(hex(req.rKemSeedHex));
      expect(kem.ok, r.name).toBe(true);
      if (!kem.ok) continue;
      const request = R.requestOf(v.instanceId, null, r.requestId, fromB64(req.rPubB64), fromB64(req.rSecB64), { ek: kem.value.ek, dk: kem.value.dk });
      const got = await R.openAnswer(request, r.tokenVersion, r.typedEmail, fromB64(r.sealedPartB64), sheet.recoveryFp, hex(r.servedEkSha256Hex), {
        encryptedIdentitySeed: fromB64(acc.encryptedIdentitySeedB64), identityPub: fromB64(acc.identityPubB64),
      });
      if (r.expect.verdict === "ok") {
        expect(got.kind, r.name).toBe("opened");
        if (got.kind === "opened") expect(toB64(got.uvk), r.name).toBe(r.expect.uvkB64);
      } else {
        expect(got, `${r.name}: ${r.why}`).toEqual({ kind: "refused", code: r.expect.verdict });
      }
    }
  });

  it("the token rows belong to core's reader and are named, not graded here", () => {
    expect((v.tokens as Row[]).length, "the file carries the reader's rows").toBeGreaterThan(0);
  });
});
