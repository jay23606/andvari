import { copyOfBytes, toHexLower, utf8 } from "./bytes";
import { hkdfSha256 } from "./hkdf";
import { MlKem768, type MlKemKeyPair } from "./mlkem";
import { sha256Sync } from "./provider";
import { CryptoError } from "./sodium";

/**
 * The instance recovery key set (spec 04 section 1): the sheet's X25519 key, its ML-KEM-768 key from the same seed, and
 * the recovery fingerprint over both. Twin of core `crypto/IdentityF3.kt` `RecoveryKeys` and `Escrow.recoveryFingerprint`.
 */

const RECOVERY_KEM_INFO = "andvari/v2|recovery-mlkem768";
const SEED_BYTES = 32;
const RECOVERY_FP_LABEL = "andvari/v2|recovery-f3";

/**
 * The ML-KEM-768 pair of a sheet's 32-byte `seed`: HKDF-SHA-256 with an empty salt and its own info to the 64-byte seed,
 * then the checked key generation. This module's copies of the seed and the 64-byte seed are wiped as soon as the pair
 * is made; the caller's seed stays the caller's to wipe.
 */
async function kemFromSeed(seed: Uint8Array): Promise<MlKemKeyPair> {
  const own = copyOfBytes(seed);
  let kemSeed: Uint8Array | null = null;
  try {
    if (own === null || own.length !== SEED_BYTES) throw new CryptoError(`recovery seed must be ${SEED_BYTES} bytes`);
    kemSeed = await hkdfSha256(own, new Uint8Array(0), utf8(RECOVERY_KEM_INFO), MlKem768.SEED_BYTES);
    return await MlKem768.keypairFromSeed(kemSeed);
  } finally {
    own?.fill(0);
    kemSeed?.fill(0);
  }
}

export const RecoveryKeys = Object.freeze({ INFO: RECOVERY_KEM_INFO, SEED_BYTES, kemFromSeed });

/** True when [ek] is a usable ML-KEM-768 encapsulation key for the operator's recovery key (1,184 bytes, the FIPS 203 check). */
export function recoveryEkPasses(ek: Uint8Array): boolean {
  return MlKem768.ekPasses(ek);
}

/**
 * The recovery fingerprint from the SHA-256 of the ML-KEM key, 64 lowercase hex:
 * `SHA-256("andvari/v2|recovery-f3" 00 pub (32) SHA-256(ek) (32) 00 00 00)`. Null for a wrong length.
 */
export function recoveryFingerprintFromEkHash(pub: Uint8Array, ekSha256: Uint8Array): string | null {
  if (!(pub instanceof Uint8Array) || !(ekSha256 instanceof Uint8Array) || pub.length !== 32 || ekSha256.length !== 32) return null;
  const label = utf8(RECOVERY_FP_LABEL);
  const input = new Uint8Array(label.length + 1 + 32 + 32 + 3);
  input.set(label, 0);
  input.set(pub, label.length + 1);
  input.set(ekSha256, label.length + 1 + 32);
  return toHexLower(sha256Sync(input));
}

/** {@link recoveryFingerprint}, or null for keys it refuses. */
export function recoveryFingerprintOrNull(pub: Uint8Array, ek: Uint8Array): string | null {
  const key = copyOfBytes(ek);
  if (key === null || !(pub instanceof Uint8Array) || pub.length !== 32 || !MlKem768.ekPasses(key)) return null;
  return recoveryFingerprintFromEkHash(pub, sha256Sync(key));
}

/**
 * The recovery fingerprint over BOTH keys (spec 04 section 1). Refuses (`CryptoError`) a `pub` that is not 32 bytes and an
 * `ek` the FIPS 203 checks refuse. Every web road that names a recovery key uses this one function.
 */
export function recoveryFingerprint(pub: Uint8Array, ek: Uint8Array): string {
  const fp = recoveryFingerprintOrNull(pub, ek);
  if (fp === null) throw new CryptoError("not a recovery key pair: an X25519 key of 32 bytes and an ML-KEM-768 key the FIPS 203 checks pass");
  return fp;
}
