import { beforeAll, describe, expect, it } from "vitest";
import type { NewDevice } from "../api/wire";
import { fromB64, toB64 } from "../crypto/bytes";
import { copyOfHybrid } from "../crypto/escrow-v3.testkit";
import { HybridSeal } from "../crypto/hybridseal";
import { KDF_MIN_MEM_BYTES, KDF_MIN_OPS, type KdfParams, KdfPolicyError } from "../crypto/keys";
import { boxKeypairFromSeed, randomBytes } from "../crypto/provider";
import { RecoveryKeys, recoveryFingerprint } from "../crypto/recoverykeys";
import { initSodium } from "../crypto/sodium";
import type { WebPin } from "./pinstore";
import { buildRegistration } from "./registration";

/**
 * The recovery choice at sign-up (design §7.7): "the operator may restore" seals the new UVK to the offered key
 * inside buildRegistration, the only place the UVK and the signing key both exist before the account does.
 */
const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 };
const pin = { instanceId: "11111111-1111-4111-8111-111111111111" } as unknown as WebPin;

const base = () => ({
  email: "dana@example.org", displayName: "Dana", password: "correct horse Battery 9 staple", kdfParams: KDF as KdfParams, signupTicket: "t", pin, ageConfirmed: true,
  device: { platform: "web", name: "x", deviceSecret: "A".repeat(43) } as NewDevice, nowMs: 1_763_164_800_000,
});

/** An offered org recovery key: X25519 and ML-KEM from one seed, the fingerprint over both (spec 04 section 3). */
async function offeredKey(): Promise<{ recoveryPub: Uint8Array; recoveryEk: Uint8Array; fp: string }> {
  const seed = randomBytes(32);
  const recoveryPub = boxKeypairFromSeed(seed).publicKey;
  const recoveryEk = (await RecoveryKeys.kemFromSeed(seed)).publicKey;
  return { recoveryPub, recoveryEk, fp: recoveryFingerprint(recoveryPub, recoveryEk) };
}

describe("buildRegistration and the operator-recovery choice", () => {
  beforeAll(async () => {
    await initSodium();
  });

  it("without a choice the account registers private, with no escrow", async () => {
    const reg = await buildRegistration(base());
    expect(reg.request.recovery).toEqual({ posture: "private" });
  }, 60_000);

  it("with the offered key the escrow is sealed and named by the key's full fingerprint", async () => {
    const { recoveryPub, recoveryEk, fp } = await offeredKey();
    const reg = await buildRegistration({ ...base(), operatorEscrow: { recoveryPub, recoveryEk, fp } });
    expect(reg.request.recovery.posture).toBe("operator");
    const r = reg.request.recovery as { posture: "operator"; escrow: { sealed: string; fingerprint: string } };
    expect(r.escrow.fingerprint).toBe(fp);
    expect(r.escrow.sealed.length).toBeGreaterThan(100);
  }, 60_000);

  it("spec 04 §3: the copy is version 3 and names the address this registration sends, in its emailNorm", async () => {
    const seed = randomBytes(32);
    const kp = boxKeypairFromSeed(seed);
    const kem = await RecoveryKeys.kemFromSeed(seed);
    const fp = recoveryFingerprint(kp.publicKey, kem.publicKey);
    for (const [typed, named] of [["dana@example.org", "dana@example.org"], [" Dana@Example.ORG", "dana@example.org"]] as const) {
      const reg = await buildRegistration({ ...base(), email: typed, operatorEscrow: { recoveryPub: kp.publicKey, recoveryEk: kem.publicKey, fp } });
      const r = reg.request.recovery as { posture: "operator"; escrow: { sealed: string } };
      expect(await copyOfHybrid(r.escrow.sealed, kp, kem)).toEqual({ v: 3, email: named });
      // The copy's size with a 13-digit issuedAt: its signed frame (407 + E bytes, E the characters of the address's
      // base64url) plus the hybrid seal's overhead, its id 0x02 in front (spec 01 section 6.7). The server refuses every other size.
      expect(fromB64(r.escrow.sealed).length).toBe(407 + toB64(new TextEncoder().encode(named)).length + HybridSeal.OVERHEAD);
      expect(fromB64(r.escrow.sealed)[0]).toBe(HybridSeal.ID);
    }
  }, 120_000);

  it("a key that does not hash to the verified fingerprint registers nothing", async () => {
    const { recoveryPub, recoveryEk } = await offeredKey();
    const other = (await offeredKey()).fp;
    await expect(buildRegistration({ ...base(), operatorEscrow: { recoveryPub, recoveryEk, fp: other } })).rejects.toThrow();
  }, 60_000);

  it("a cost below the client fence registers nothing: the live builder refuses it before any key is derived", async () => {
    for (const low of [
      { ...KDF, memBytes: 8192, ops: 1 },
      { ...KDF, memBytes: KDF_MIN_MEM_BYTES - 1024 },
      { ...KDF, ops: KDF_MIN_OPS - 1 },
    ]) {
      const refused = await buildRegistration({ ...base(), kdfParams: low as KdfParams }).then(
        () => null,
        (e: unknown) => e,
      );
      expect(refused).toBeInstanceOf(KdfPolicyError);
      expect((refused as KdfPolicyError).code).toBe("kdf_below_floor");
    }
  });
});
