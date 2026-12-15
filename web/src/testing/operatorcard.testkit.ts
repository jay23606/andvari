import { fromB64, toB64, toHexLower } from "../crypto/bytes";
import { copyOfHybrid } from "../crypto/escrow-v3.testkit";
import { boxKeypairFromSeed, type KeyPairBytes, sha256Sync, signKeypairFromSeed } from "../crypto/provider";
import { RecoveryKeys, recoveryFingerprint } from "../crypto/recoverykeys";
import { signTestRotationV3 } from "../crypto/trust/cardsign.testkit";
import { NONE } from "../crypto/trust/grammar";
import { vector } from "../crypto/trust/vectors";

/**
 * recovery.json's operator instance with TWO-KEY recovery keys (spec 04 section 3), for web tests whose world serves
 * an operator offer. The vector's keys carry the fingerprint over BOTH keys of one seed (X25519 + ML-KEM-768 from
 * `RecoveryKeys.kemFromSeed`), its card chains name those fingerprints, and its rotations are version 3 (instanceId,
 * fromFp, fromKem, fromPqSig, toFp, issuedAt), signed by the outgoing recovery key. This kit hands them out as the
 * vector has them, with each key's pairs made from its seed. Test-only.
 */

/** One of recovery.json's recovery keys, two-key form. */
export interface TwoKeyRecoveryKey {
  readonly seedB64: string;
  /** The X25519 key, base64url (the vector's `publicKeyB64`). */
  readonly publicKeyB64: string;
  readonly box: KeyPairBytes;
  readonly kem: Awaited<ReturnType<typeof RecoveryKeys.kemFromSeed>>;
  /** `GET /recovery-pubkey`'s text: `<x25519>.<mlkem>`, both base64url. */
  readonly keyText: string;
  /** The fingerprint over both keys (the vector's `fingerprint`). */
  readonly fingerprint: string;
  /** The one-key fingerprint of the same seed (SHA-256 of the X25519 key alone), the form before. */
  readonly oneKeyFingerprint: string;
  /** The Ed25519 key of the same seed: signs a rotation away from this key. */
  readonly signer: KeyPairBytes;
}

export interface TwoKeyRecovery {
  readonly instanceId: string;
  readonly keys: Readonly<Record<"recoveryA" | "recoveryB" | "recoveryC", TwoKeyRecoveryKey>>;
  /** The vector's chains named when built, frames as base64url. */
  readonly cardChains: Readonly<Record<string, string[]>>;
  /** The vector's version-3 rotations, base64url: `A-to-B`, `B-to-C`, `A-to-C`. */
  readonly rotationFrames: Readonly<Record<"A-to-B" | "B-to-C" | "A-to-C", string>>;
}

async function twoKeyOf(v: { seedB64: string; publicKeyB64: string; fingerprint: string }): Promise<TwoKeyRecoveryKey> {
  const seed = fromB64(v.seedB64);
  const box = boxKeypairFromSeed(seed);
  if (toB64(box.publicKey) !== v.publicKeyB64) throw new Error("operatorcard testkit: the vector's recovery seed does not make its key");
  const kem = await RecoveryKeys.kemFromSeed(seed);
  const fingerprint = recoveryFingerprint(box.publicKey, kem.publicKey);
  if (fingerprint !== v.fingerprint) throw new Error("operatorcard testkit: the vector's fingerprint is not the one over both keys of its seed");
  return {
    seedB64: v.seedB64, publicKeyB64: v.publicKeyB64, box, kem, keyText: `${toB64(box.publicKey)}.${toB64(kem.publicKey)}`,
    fingerprint, oneKeyFingerprint: toHexLower(sha256Sync(box.publicKey)), signer: signKeypairFromSeed(seed),
  };
}

/** A version-3 rotation from `from` to `to` for `instanceId`, signed by `from`. */
export function twoKeyRotation(from: TwoKeyRecoveryKey, to: TwoKeyRecoveryKey, instanceId: string, issuedAt: number): string {
  return toB64(signTestRotationV3(from.signer, {
    instanceId, fromFp: from.fingerprint, fromKem: toHexLower(sha256Sync(from.kem.publicKey)), fromPqSig: NONE, toFp: to.fingerprint, issuedAt,
  }));
}

/** recovery.json's keys in two-key form and the named chains (default the two the settings tests serve). */
export async function twoKeyRecovery(chains: readonly string[] = ["rotated-once", "turned-on-later"]): Promise<TwoKeyRecovery> {
  const rec = vector("recovery.json");
  const keys = {
    recoveryA: await twoKeyOf(rec.keys.recoveryA),
    recoveryB: await twoKeyOf(rec.keys.recoveryB),
    recoveryC: await twoKeyOf(rec.keys.recoveryC),
  };
  const cardChains: Record<string, string[]> = {};
  for (const name of chains) cardChains[name] = [...(rec.cardChains[name].frames as string[])];
  return {
    instanceId: rec.instanceId as string, keys, cardChains,
    rotationFrames: {
      "A-to-B": rec.rotationFrames["A-to-B"] as string,
      "B-to-C": rec.rotationFrames["B-to-C"] as string,
      "A-to-C": rec.rotationFrames["A-to-C"] as string,
    },
  };
}

/** The version-3 recovery copy `sealedB64` opened with the first of `keys` that opens it (twin of escrow-v3.testkit `copyOfAny`, hybrid copies). */
export async function copyOfAnyHybrid(sealedB64: string, keys: readonly TwoKeyRecoveryKey[]): Promise<{ v: number; email: string | null }> {
  for (const k of keys) {
    try {
      return await copyOfHybrid(sealedB64, k.box, k.kem);
    } catch {
      // not this key's copy
    }
  }
  throw new Error("operatorcard testkit: no recovery key opens the copy");
}
