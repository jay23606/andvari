import { toB64, utf8 } from "../crypto/bytes";
import { AccountKem } from "../crypto/identityf3";
import type { MlKemKeyPair } from "../crypto/mlkem";
import { sha256Sync } from "../crypto/provider";
import { sodium } from "../crypto/sodium";

/**
 * The person's real ML-KEM key (`ek`, unpadded base64url) from their identity seed, as `AccountKem.fromIdentitySeed`
 * makes it, but synchronously, so a fixture contact can carry it: HKDF-SHA-256 with an empty salt and the account KEM
 * info to the 64-byte seed, then the engine's seeded key generation. contactbook.linkagain.test.ts holds it equal.
 */
export function kemKeyOfSeed(identitySeed: Uint8Array): string {
  const pair = kemPairOfSeed(identitySeed);
  pair.privateKey.fill(0);
  return toB64(pair.publicKey);
}

/** The whole ML-KEM pair the person's account holds, made as {@link kemKeyOfSeed} makes its public half. */
export function kemPairOfSeed(identitySeed: Uint8Array): MlKemKeyPair {
  const s = sodium();
  const prk = s.crypto_auth_hmacsha256(identitySeed, new Uint8Array(32));
  const info = utf8(AccountKem.INFO);
  const t1 = s.crypto_auth_hmacsha256(new Uint8Array([...info, 1]), prk);
  const t2 = s.crypto_auth_hmacsha256(new Uint8Array([...t1, ...info, 2]), prk);
  const seed = new Uint8Array([...t1, ...t2]);
  const pair = s.crypto_kem_mlkem768_seed_keypair(seed);
  seed.fill(0);
  prk.fill(0);
  return { publicKey: pair.publicKey, privateKey: pair.privateKey };
}

/** The ML-KEM keys of the people a test made with {@link heldKemOf}, by their identity key (base64url). */
const ekByIdentityKey = new Map<string, Uint8Array>();

/** The pair the account with [identitySeed] holds, remembered under its identity key for {@link contactKemOf}. */
export function heldKemOf(identityPubB64: string, identitySeed: Uint8Array): MlKemKeyPair {
  const pair = kemPairOfSeed(identitySeed);
  ekByIdentityKey.set(identityPubB64, pair.publicKey.slice());
  return pair;
}

/**
 * What a current contact carries for the person with that identity key: the ML-KEM key their account derives and the
 * SHA-256 a mark of it covers. Nothing for a key no person of the test holds (such a contact is one to link again).
 */
export function contactKemOf(identityPubB64: string): { ek?: Uint8Array; anchorEkSha256?: Uint8Array } {
  const ek = ekByIdentityKey.get(identityPubB64);
  return ek === undefined ? {} : { ek, anchorEkSha256: sha256Sync(ek) };
}
