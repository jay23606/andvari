import { OperatorRefusedError } from "../api/client";
import type { AccountKeysV2 } from "../api/wire";
import { adIdkey } from "../crypto/ad";
import { copyOfBytes, ctEquals, fromB64, toB64 } from "../crypto/bytes";
import { openKey } from "../crypto/envelope";
import { AccountKem, IdentityF3 } from "../crypto/identityf3";
import { allZero } from "../crypto/keyfloor";
import { boxKeypairFromSeed, type KeyPairBytes, sha256Sync, signKeypairFromSeed } from "../crypto/provider";
import type { MlKemKeyPair } from "../crypto/mlkem";
import { CryptoError } from "../crypto/sodium";
import { type VerifiedGenesis, personalWrapInForce, verifyGenesis } from "../crypto/trust/genesis";
import { fromB64Canonical, fromB64Exact } from "../crypto/trust/grammar";

/**
 * The identity checks every session open runs (design §5.2, §5.3, §2.4 VR-13), in the core engine's
 * `AccountOpen` order: the identity seed opens under the UVK; the served `identityPub` equals the
 * seed-derived key; a genesis is served; the genesis verifies against the seed-derived key, the session's
 * user, the PINNED card's instanceId and the served wrap's vaultId; this browser's own earlier record of the
 * identity key agrees. Then the personal wrap: in force only when it names the genesis vault and opens.
 *
 * Run at sign-in, after registration (on the server's echo of what this browser sent), and at every unlock.
 * Any failure is the identity security fault (`IDENTITY_MISMATCH` copy); every key is wiped on a refusal.
 */
export interface OpenedAccount {
  readonly userId: string;
  readonly uvk: Uint8Array;
  readonly identity: KeyPairBytes;
  readonly signing: KeyPairBytes;
  readonly genesis: VerifiedGenesis;
  /** Set only when the served personal wrap names the genesis vault AND opens: otherwise no personal vault is in force (an anomaly). */
  readonly personalVaultId: string | null;
  readonly personalVk: Uint8Array | null;
  /** The account ID: F3's short form over the seed-derived identity and ML-KEM keys. Public, readable after the wipe. */
  readonly accountId: string;
  /**
   * The account's ML-KEM-768 pair from its identity seed (spec 01 §5.6), kept from the unlock to open hybrid-sealed
   * grants. Every opening sets it; the decapsulation key lives in memory only and {@link wipeOpened} zero-fills it.
   * Optional in the type only for an account built without an opening (no grant opens with it).
   */
  readonly kem?: MlKemKeyPair;
}

export type AccountOpenResult = { readonly kind: "opened"; readonly account: OpenedAccount } | { readonly kind: "identity_fault"; readonly reason: string };

export const SEED_UNOPENABLE = "seed_unopenable";
/** The account key that was opened is all zeros: the wrap (or recovery copy) is damaged. */
export const UVK_DAMAGED = "uvk_damaged";
export const IDENTITY_PUB_MISMATCH = "identity_pub_mismatch";
export const NO_GENESIS = "no_genesis";
export const SELF_IDENTITY_MISMATCH = "self_identity_mismatch";

/** The account ID shown on a kit and in notices for an opened account: F3's short form (spec 01 §5, §5.6). */
export function accountId(opened: OpenedAccount): string {
  return opened.accountId;
}

const EMPTY_PQ_PLACE = Uint8Array.of(0, 0, 0);

/** F3's short form over [identityPub] and the account's ML-KEM key [ek], with the empty post-quantum place. */
export async function accountIdOfKeys(identityPub: Uint8Array, ek: Uint8Array): Promise<string> {
  const f3 = await IdentityF3.compute(identityPub, ek, EMPTY_PQ_PLACE);
  if (f3.kind !== "value") throw new CryptoError("account ID: the account's keys give no F3");
  return IdentityF3.shortForm(f3.f3);
}

/** The ML-KEM key of [seed] (the caller's to wipe); the decapsulation key is wiped at once. */
async function accountEkOfSeed(seed: Uint8Array): Promise<Uint8Array> {
  const pair = await AccountKem.fromIdentitySeed(seed);
  pair.privateKey.fill(0);
  return pair.publicKey;
}

/**
 * The account ID of the identity [seed] (the caller's to wipe): F3's short form over the seed's X25519 key and its
 * ML-KEM key. Used where a kit is handed on before the account is opened (a sign-up or kit recovery that cannot be told).
 */
export async function accountIdOfSeed(seed: Uint8Array): Promise<string> {
  const identity = boxKeypairFromSeed(seed);
  identity.privateKey.fill(0);
  return accountIdOfKeys(identity.publicKey, await accountEkOfSeed(seed));
}

export function wipeOpened(a: OpenedAccount): void {
  a.uvk.fill(0);
  a.identity.privateKey.fill(0);
  a.signing.privateKey.fill(0);
  a.personalVk?.fill(0);
  if (a.kem) a.kem.privateKey.fill(0);
}

/**
 * Opens [keys] with [uvk] (taken: wiped on every refusal, owned by the result on success).
 *
 * [operator]: the one check of the operator account (vault/operatorcheck.ts), required, read first, with nothing awaited
 * between it and the identity seed's open below: for the account it names, [uvk] is wiped, nothing is opened, and
 * {@link OperatorRefusedError} is thrown, before any other refusal. It is read again after each await of the opening (the
 * ML-KEM key's derivation; the account ID's, immediately before the personal vault's key is opened; the weighing), so
 * that no key of an account it names is opened after it names it, and none is handed on: every key opened is wiped first.
 */
export async function openAccount(userId: string, uvk: Uint8Array, keys: AccountKeysV2, pinnedInstanceId: string, knownIdentityPub: Uint8Array | null, operator: (userId: string) => boolean): Promise<AccountOpenResult> {
  if (operator(userId)) {
    uvk.fill(0);
    throw new OperatorRefusedError();
  }
  // Core Account.unlock / unlockFromUvk twin: an account key or a seed of zeros is damaged keys, refused as such on
  // every opening (password, copy, sign-in, recovery), never read as a lock.
  if (allZero(uvk)) return { kind: "identity_fault", reason: UVK_DAMAGED };
  // Every caller input is read here, once, before the first await: the checks after it read only these copies, so a
  // caller that changes its arrays or its keys object while the ML-KEM key is derived changes nothing.
  const known = knownIdentityPub === null ? null : copyOfBytes(knownIdentityPub);
  const servedIdentityPub = keys.identityPub;
  const genesisB64 = keys.genesis;
  const servedWrap = keys.personalWrap;
  const wrap = servedWrap ? { vaultId: servedWrap.vaultId, wrappedVk: servedWrap.wrappedVk } : null;
  if (knownIdentityPub !== null && known === null) {
    uvk.fill(0);
    return { kind: "identity_fault", reason: SELF_IDENTITY_MISMATCH };
  }
  let seed: Uint8Array;
  try {
    seed = openKey(uvk, fromB64(keys.encryptedIdentitySeed), adIdkey(userId), "the identity seed");
  } catch {
    uvk.fill(0);
    return { kind: "identity_fault", reason: SEED_UNOPENABLE };
  }
  let identity: KeyPairBytes | null = null;
  let signing: KeyPairBytes | null = null;
  let kem: MlKemKeyPair;
  try {
    identity = boxKeypairFromSeed(seed);
    signing = signKeypairFromSeed(seed);
    // Spec 01 §5.6: the account's ML-KEM pair comes from the opened seed on every path, before the genesis check. The
    // pair is kept: the decapsulation key opens hybrid-sealed grants for this session, in memory only.
    kem = await AccountKem.fromIdentitySeed(seed);
  } catch (e) {
    uvk.fill(0);
    identity?.privateKey.fill(0);
    signing?.privateKey.fill(0);
    throw e;
  } finally {
    seed.fill(0);
  }
  // Read again after the ML-KEM key's derivation, before the account is weighed: a card stored meanwhile (in this tab or
  // another) stops the opening here, every key of it wiped.
  if (operator(userId)) {
    uvk.fill(0);
    identity.privateKey.fill(0);
    signing.privateKey.fill(0);
    kem.privateKey.fill(0);
    throw new OperatorRefusedError();
  }
  let r: AccountOpenResult;
  try {
    r = await checkOpened(userId, uvk, identity, signing, kem.publicKey, servedIdentityPub, genesisB64, wrap, pinnedInstanceId, known, operator);
  } catch (e) {
    kem.privateKey.fill(0);
    throw e;
  }
  if (r.kind !== "opened") {
    kem.privateKey.fill(0);
    return r;
  }
  const account: OpenedAccount = { ...r.account, kem };
  // And once it is weighed: an account the stored card names by then is not handed on.
  if (operator(userId)) {
    wipeOpened(account);
    throw new OperatorRefusedError();
  }
  return { kind: "opened", account };
}

/**
 * The checks after the seed is open (graded by accountopen.test.ts on accountgenesis.json). [operator]: as
 * {@link openAccount}'s, required, read again after the account ID's derivation, immediately before the personal vault's
 * key is opened: for the account it names, every key here is wiped and {@link OperatorRefusedError} is thrown.
 */
export async function checkOpened(
  userId: string,
  uvk: Uint8Array,
  identity: KeyPairBytes,
  signing: KeyPairBytes,
  ek: Uint8Array,
  servedIdentityPub: string,
  genesisB64: string | null,
  wrap: { vaultId: string; wrappedVk: string } | null,
  pinnedInstanceId: string,
  knownIdentityPub: Uint8Array | null,
  operator: (userId: string) => boolean,
): Promise<AccountOpenResult> {
  let vk: Uint8Array | null = null;
  const wipe = (): void => {
    uvk.fill(0);
    identity.privateKey.fill(0);
    signing.privateKey.fill(0);
    vk?.fill(0);
  };
  const fault = (reason: string): AccountOpenResult => {
    wipe();
    return { kind: "identity_fault", reason };
  };
  // A throw anywhere in these checks (an engine fault in a hash or a signature check, a failed account ID, or keys
  // that give no F3) is a derivation fault like the ML-KEM one before it: every key is wiped and the opening rejects.
  try {
    const served = fromB64Exact(servedIdentityPub, 32);
    if (served === null || !ctEquals(served, identity.publicKey)) return fault(IDENTITY_PUB_MISMATCH);
    if (genesisB64 === null) return fault(NO_GENESIS);
    const frame = fromB64Canonical(genesisB64);
    if (frame === null) return fault("bad_frame");
    const v = verifyGenesis(frame, {
      signPub: signing.publicKey, identityPub: identity.publicKey, ekSha256: sha256Sync(ek), userId, instanceId: pinnedInstanceId,
      personalVaultId: wrap?.vaultId ?? null,
    });
    if (!v.ok) return fault(v.verdict);
    if (knownIdentityPub !== null && !ctEquals(knownIdentityPub, identity.publicKey)) return fault(SELF_IDENTITY_MISMATCH);
    // The personal vault's key is opened only after the account ID step.
    const id = await accountIdOfKeys(identity.publicKey, ek);
    // A card stored while the account ID was derived (in this tab or another): nothing more of that account is opened,
    // and every key is wiped on the way out (below).
    if (operator(userId)) throw new OperatorRefusedError();
    let wrapped: Uint8Array | null = null;
    if (wrap) wrapped = fromB64Canonical(wrap.wrappedVk);
    vk = wrap && wrapped ? personalWrapInForce(v.value, uvk, { vaultId: wrap.vaultId, wrappedVk: wrapped }) : null;
    return {
      kind: "opened",
      account: { userId, uvk, identity, signing, genesis: v.value, personalVaultId: vk ? v.value.fields.personalVaultId : null, personalVk: vk, accountId: id },
    };
  } catch (e) {
    wipe();
    throw e;
  }
}

/** The identity key as the self-identity record keeps it. */
export const identityPubB64 = (a: OpenedAccount): string => toB64(a.identity.publicKey);
