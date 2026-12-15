import { ctEquals } from "./bytes";
import { canonicalPayload, fingerprint, KEY_TYPE_UVK } from "./escrow";
import { requireKey } from "./keyfloor";
import { ed25519PkToCurve25519, type KeyPairBytes } from "./provider";
import { Sealed } from "./sealed";
import { buildSignedStatement, type EscrowUvkStatement } from "./signedstatement";
import { CryptoError } from "./sodium";

/**
 * Tests only: recovery copies of the forms before the hybrid seal, as clients sealed them before the two-part key. Web main seals none
 * of them any more (the sealers `sealUvkV1` and `sealUvkV2` are gone, as in core); history tests build one here to show
 * that today's openers refuse it (`old_seal`, decided by the id byte). Twin of recovery-cli's `sealOldFormCopy` seam.
 */

/** The v1 copy: the JSON payload `{"v":1,"userId",...,"keyType":"uvk"}` under the 0x01 seal (was `sealUvkV1`). */
export async function sealOldFormCopyV1(recoveryPub: Uint8Array, userId: string, uvk: Uint8Array): Promise<Uint8Array> {
  requireKey(uvk);
  return Sealed.seal(recoveryPub, await canonicalPayload(userId, KEY_TYPE_UVK, uvk));
}

/**
 * The statement copy under the 0x01 seal: version 2 when [params.emailNorm] is absent or null (was `sealUvkV2`),
 * version 3 when it names an address (was `sealUvkV3` before the hybrid seal). The fingerprint is the old one-key form,
 * `hex(SHA-256(recoveryPub))`, compared in full, and `signer` must map to `identityPub`, as the old sealer required.
 */
export async function sealOldFormCopy(params: {
  recoveryPub: Uint8Array;
  verifiedRecoveryFp: string;
  userId: string;
  emailNorm?: string | null;
  identityPub: Uint8Array;
  signer: KeyPairBytes;
  uvk: Uint8Array;
  issuedAt: number;
}): Promise<Uint8Array> {
  const { recoveryPub, verifiedRecoveryFp, userId, identityPub, signer, uvk, issuedAt } = params;
  if (recoveryPub.length !== 32) throw new CryptoError("recovery public key must be 32 bytes");
  if (!/^[0-9a-f]{64}$/.test(verifiedRecoveryFp) || (await fingerprint(recoveryPub)) !== verifiedRecoveryFp) {
    throw new CryptoError("recovery public key does not match the verified fingerprint (full compare); refusing to seal escrow");
  }
  if (uvk.length !== 32) throw new CryptoError("escrow uvk must be 32 bytes");
  requireKey(uvk);
  if (!ctEquals(ed25519PkToCurve25519(signer.publicKey), identityPub)) throw new CryptoError("escrow signer does not map to the identity key it would name");
  const st: EscrowUvkStatement = { purpose: "escrow-uvk", userId, identityKey: identityPub, recoveryFp: verifiedRecoveryFp, issuedAt, key: uvk, email: params.emailNorm ?? null };
  const frame = buildSignedStatement(signer, st);
  try {
    return Sealed.seal(recoveryPub, frame);
  } finally {
    frame.fill(0);
  }
}
