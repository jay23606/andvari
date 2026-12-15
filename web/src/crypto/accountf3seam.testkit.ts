/*
 * THE TEST SEAM of the web vault's account ID and the operator's recovery anchor as F3, and of its version-3 genesis
 * (spec 01 §5.1, §5.4): the ONE file of these tests that
 * names an API before it exists (spec 01 §5 and §5.6: the account ID is the short form of F3, and the old
 * `SHA-256(identityPub)` form "is no longer computed for any account"; spec 04 §4 step 2: the anchor is a prefix of the
 * account's F3, made from the identity file's `identityPub` and the `kemKey` of the download's version-3 genesis, and
 * nothing accepts either form).
 *
 * Every entry marked PLACEHOLDER is a guess at a name the change adds or changes. Whoever builds it replaces the
 * RIGHT-HAND SIDE of a placeholder (or the module an import comes from) with the real call and changes nothing else, in
 * this file or any other. Each entry says what it must MEAN; a real API that cannot keep that meaning is a question for
 * a written security review, not an edit.
 *
 * Rules for this file (they are part of the tests):
 * - An entry hands a value over or makes one call. Nothing here decides an outcome a test asserts.
 * - Nothing here hashes, re-encodes, trims, copies or re-checks a key, a frame, an anchor or a field before it reaches
 *   the product.
 * - Nothing here catches an error: a refusal reaches the test as the product throws it.
 * - The lists below (the files allowed to do a thing) are closed. A file added to one is a change of the tests and needs
 *   a written security review like any assertion; renaming a listed file is an alignment.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */
import type { AccountKeysV2 } from "../api/wire";
import { Account } from "../vault/account";
import { accountId, type AccountOpenResult, openAccount, type OpenedAccount } from "../vault/accountopen";
import type { SessionKeys } from "../vault/sessionwrap";
import { type EscrowOpened, type EscrowVerdict, type IdentityCheck, openEscrow } from "./escrow";
import { IdentityF3 } from "./identityf3";
import { MlKemRefusedError } from "./mlkem";
import type { KeyPairBytes } from "./provider";
import { CryptoError } from "./sodium";
import type { Checked } from "./trust/checked";
// PLACEHOLDER G3 (module): the one maker of a genesis' kemKey.
import { type GenesisFields, kemKeyOf, signGenesis, type VerifiedGenesis, verifyGenesis } from "./trust/genesis";

// ------------------------------------------------------------------ test values (no placeholder)

/**
 * The parts of an operator's identity file (the recovery-copy download) that a test hands the opener: the account's
 * sealed identity seed and X25519 key as the download carries them, and the account's STORED genesis frame as
 * unpadded base64url, as the server keeps it and the download carries it in its `genesis` field, or null for a
 * download that carries none. A test value, not a product type: the seam makes the product's identity check from it.
 */
export interface IdentityFileParts {
  readonly encryptedIdentitySeedB64: string;
  readonly identityPubB64: string;
  readonly genesisB64: string | null;
}

/** What F3 came to, in the shape of the web's existing `IdentityF3.compute`. */
export type F3Outcome = { readonly kind: "value"; readonly f3: Uint8Array } | { readonly kind: "needs_newer_andvari" } | { readonly kind: "malformed" };

// ------------------------------------------------------------------ the operator's anchor (spec 04 §4 step 2)

/**
 * PLACEHOLDER E1: the identity check the opener is handed, made from the download's parts [parts], the account's stored
 * genesis included (null parts: no identity file at all). The anchor F3 is computed from the `kemKey` of that genesis,
 * read only when it is a version-3 genesis with `pqSig` `"none"`, validly signed by a key whose X25519 image is the
 * file's `identityPub`, and naming that same key as its `identityKey`; never from an ML-KEM key served beside it, and
 * never as the old `SHA-256(identityPub)` when the genesis gives none.
 */
export function identityCheckOf(parts: IdentityFileParts | null): IdentityCheck | null {
  return parts === null
    ? null
    : { encryptedIdentitySeedB64: parts.encryptedIdentitySeedB64, identityPubB64: parts.identityPubB64, genesisB64: parts.genesisB64 };
}

/**
 * EXISTS TODAY (E2): the web's shared opener, with [anchor] the account ID prefix exactly as given (the shared opener
 * reads nothing a person typed: 32 to 64 lowercase hex, else `bad_anchor`), or null for the acknowledged unanchored
 * mode. Aligned here only if the change hands the genesis to the opener another way than inside the identity check.
 */
export function open(
  recoveryKeypair: KeyPairBytes,
  sealed: Uint8Array,
  expectedUserId: string,
  anchor: string | null,
  parts: IdentityFileParts | null,
  unanchoredAcknowledgment: string | null = null,
  recoveryKem: KeyPairBytes = { publicKey: new Uint8Array(0), privateKey: new Uint8Array(0) },
): Promise<EscrowOpened> {
  return openEscrow({ recoveryKeypair, recoveryKem, sealed, expectedUserId, expectedIdentityFpPrefix: anchor, identityCheck: identityCheckOf(parts), unanchoredAcknowledgment });
}

/**
 * PLACEHOLDER E3: the ONE verdict of an anchored open whose identity file gives no F3: no genesis, a version-2 genesis,
 * one that does not read, one of another purpose, one whose signature fails, one not signed by a key whose image is the
 * file's `identityPub`, one naming another identity key, a `kemKey` outside its grammar. Decided at the anchor step,
 * before the seal is opened. Today's guess is the anchor's own verdict; a verdict of its own is fine (then spec 04 and
 * both vector files name it too). Never `ok`.
 */
export const NO_F3_ANCHOR: EscrowVerdict = "identity_fp_mismatch";

/** PLACEHOLDER E4: the regenerated vector file of the old copy's layout (`member`, `identityCheck`, `open` rows). */
export const ESCROW_OLD_LAYOUT_VECTORS = "escrow-v2.json";

/** PLACEHOLDER E5: the regenerated vector file of the version-3 copy's layout (`accounts`, `identityFiles`, `open`, `assist`). */
export const ESCROW_V3_LAYOUT_VECTORS = "escrow-v3.json";

/** PLACEHOLDER E6: the key under which a regenerated file's identity file carries the account's genesis (base64url). */
export const VECTOR_GENESIS_KEY = "genesisB64";

/**
 * PLACEHOLDER F1: F3 from an identity key, the SHA-256 of an ML-KEM key (32 bytes, as a genesis' `kemKey` names it) and
 * the post-quantum signature place (spec 01 §5.6), with the verdicts of the existing `IdentityF3.compute`: a key or a
 * hash of the wrong length, or anything that is not a real Uint8Array, is `malformed`; a filled place is
 * `needs_newer_andvari`. Each input is copied once on entry (the web's `copyOfBytes`) and only the copies are read. The
 * anchor's F3 is made through this call; if the change makes it through another function, F1 names that function.
 */
export function f3FromEkHash(identityPub: Uint8Array, ekSha256: Uint8Array, place: Uint8Array): Promise<F3Outcome> {
  return IdentityF3.fromEkHash(identityPub, ekSha256, place);
}

/**
 * PLACEHOLDER S1: the product files that compute the anchor's F3 (the source guard holds each to "never from an ML-KEM
 * key in hand, never a digest of an identity key"). Today's guess: the opener's own module.
 */
export const ANCHOR_SOURCES: readonly string[] = ["web/src/crypto/escrow.ts"];

// ------------------------------------------------------------------ the account ID (spec 01 §5, §5.6)

/**
 * EXISTS TODAY (A2): the one open every unlock of the web funnels into (`openAccount`), with no earlier record of the
 * identity key. It reads a version-3 genesis only, and derives the account's ML-KEM key from the opened seed for the
 * genesis check. Aligned here if the change makes it asynchronous or adds a parameter; it never takes an ML-KEM key from
 * the caller.
 */
export async function openWith(userId: string, uvk: Uint8Array, keys: AccountKeysV2, pinnedInstanceId: string): Promise<AccountOpenResult> {
  return openAccount(userId, uvk, keys, pinnedInstanceId, null, () => false);
}

/**
 * PLACEHOLDER A3: the account ID the web shows for an OPENED account: the one call the kit of an open session
 * (`KitCard`) and the session's own record (`LoginMeta.accountId`) make. The short form of F3 over the seed-derived
 * identity key and the seed-derived ML-KEM key; readable after the account's keys are wiped (it is public).
 */
export async function accountIdOfOpened(opened: OpenedAccount): Promise<string> {
  return accountId(opened);
}

/**
 * PLACEHOLDER N1: the call [accountIdOfOpened] makes, as the sites in [OPENED_ID_SITES] write it (the source guard
 * requires each of them to name it).
 */
export const ACCOUNT_ID_CALL = "accountId";

/**
 * PLACEHOLDER A4: the account ID the export file names (`identityFingerprint`, filled by the export panel) for the
 * session's [Account] made from [opened] and [wrap]. It must be the kit's account ID.
 */
export async function exportAccountId(opened: OpenedAccount, wrap: SessionKeys | null): Promise<string> {
  return Account.fromOpened(opened, wrap).accountId();
}

/**
 * EXISTS TODAY (A5): the account ID a registration or a kit recovery hands on with the kit to be shown when the server
 * stored it and this browser's check of the answer refused it, or the outcome cannot be told (`stored_unchecked`,
 * `unknown`). Aligned here if the field becomes a promise or is renamed.
 */
export async function storedKitAccountId(result: { readonly accountId: string }): Promise<string> {
  return result.accountId;
}

// ------------------------------------------------------------------ the version-3 genesis (spec 01 §5.1, §5.4)

/**
 * PLACEHOLDER G1: the fields of a version-3 genesis as the registration fills them: [kemKeyHex] is
 * `hexLower(SHA-256(ek))` of the account's ML-KEM-768 key. `pqSig` is the empty place (`"none"`), which this entry does not
 * name because no caller may choose another value; if the real type carries it, its default sets it, never a test.
 */
export function genesisFields(userId: string, identityKeyB64: string, kemKeyHex: string, instanceId: string, personalVaultId: string, createdAt: number): GenesisFields {
  return { userId, identityKey: identityKeyB64, kemKey: kemKeyHex, instanceId, personalVaultId, createdAt };
}

/** PLACEHOLDER G2: the `kemKey` text (64 lowercase hex) a verified genesis' fields carry. */
export function kemKeyOfFields(fields: GenesisFields): string {
  return fields.kemKey;
}

/**
 * PLACEHOLDER G3: the web's ONE way from an account's ML-KEM-768 encapsulation key to the genesis' `kemKey` text:
 * `hexLower(SHA-256(ek))`, refusing an [ek] that is not exactly 1,184 bytes or fails the FIPS 203 §7.2 check, so that no
 * genesis ever names a key no engine may encapsulate to. The registration makes its genesis' `kemKey` through this call
 * and no other (the source guard: [KEM_KEY_MAKER_CALL] in [REGISTRATION_SOURCE]).
 */
export function kemKeyForEk(ek: Uint8Array): Promise<string> {
  return Promise.resolve(kemKeyOf(ek));
}

/** PLACEHOLDER N2: [kemKeyForEk]'s call as the registration's source writes it. */
export const KEM_KEY_MAKER_CALL = "kemKeyOf";

/** What asking for the `kemKey` of an ek came to: the value, or the ONE refusal (its type's name and message). */
export type KemKeyOutcome = { readonly ok: true; readonly kemKey: string } | { readonly ok: false; readonly refusalType: string; readonly message: string };

/**
 * [kemKeyForEk]'s outcome. PLACEHOLDER R1: the product's ONE refusal of an ek that fails the FIPS 203 check, today's
 * guess the shared ML-KEM refusal `MlKemRefusedError`. If the change gives that refusal a type of its own, name it here;
 * never widen to `CryptoError` or `Error`: anything else must reach the test and fail it.
 */
export async function kemKeyOutcome(ek: Uint8Array): Promise<KemKeyOutcome> {
  try {
    return { ok: true, kemKey: await kemKeyForEk(ek) };
  } catch (e) {
    if (e instanceof MlKemRefusedError) return { ok: false, refusalType: e.constructor.name, message: e.message };
    throw e;
  }
}

/**
 * EXISTS TODAY (G4): the registration's one signer of the genesis (`signGenesis`). After the change it writes version 3
 * only. [SIGN_REFUSAL] (EXISTS, R2) is what it throws for fields outside the grammar: the builders' `CryptoError`.
 */
export function signGenesisFrame(signer: KeyPairBytes, fields: GenesisFields): Uint8Array {
  return signGenesis(signer, fields);
}

export const SIGN_REFUSAL = CryptoError;

/**
 * PLACEHOLDER G5: the genesis check every unlock makes (spec 01 §5.4), with the SHA-256 of the ML-KEM key the opened seed
 * derives ([ekSha256], 32 bytes) beside the seed-derived Ed25519 [signPub] and X25519 [identityPub]; `kemKey` is compared
 * with [ekSha256] in the same step as `identityKey` (`identity_mismatch`). Verdicts as `verifyGenesis` names them.
 */
export function verifyAtUnlock(
  frame: Uint8Array, signPub: Uint8Array, identityPub: Uint8Array, ekSha256: Uint8Array, userId: string, instanceId: string, personalVaultId: string | null,
): Checked<VerifiedGenesis, string> {
  return verifyGenesis(frame, { signPub, identityPub, ekSha256, userId, instanceId, personalVaultId });
}

/** The registration's source, which must make `kemKey` through [KEM_KEY_MAKER_CALL]. Renaming the file is an alignment. */
export const REGISTRATION_SOURCE = "web/src/vault/registration.ts";

/** EXISTS TODAY (N3, N4, N5): the genesis signer's and the genesis check's names, and the module that defines both. */
export const GENESIS_SIGN_CALL = "signGenesis";
export const GENESIS_CHECK_CALL = "verifyGenesis";
export const GENESIS_MODULE = "web/src/crypto/trust/genesis.ts";

/** EXISTS TODAY (N6): the shared derivation of the account's ML-KEM key from its identity seed, as the registration names it. */
export const ACCOUNT_KEM_NAME = "AccountKem";

/** Product files besides [GENESIS_MODULE] that may name the genesis signer: the registration only. Closed list. */
export const GENESIS_SIGN_SITES: readonly string[] = ["web/src/vault/registration.ts"];

/** Product files besides [GENESIS_MODULE] that may name the genesis check: the one open. Closed list. */
export const GENESIS_UNLOCK_CHECK_SITES: readonly string[] = ["web/src/vault/accountopen.ts"];

// ------------------------------------------------------------------ the closed lists of the source guard

/**
 * The product files (paths from the repository root) that show an OPENED account's ID: each names [ACCOUNT_ID_CALL].
 * Renaming a file is an alignment; adding or removing one needs a written security review.
 */
export const OPENED_ID_SITES: readonly string[] = ["web/src/ui/KitCard.tsx", "web/src/ui/opensession.ts"];

/**
 * The product files allowed to do what the old form did (a short form over a bare SHA-256, a digest whose argument
 * names an identity key), each with the reason it stays. Every other product file that does is a site the change
 * missed. Closed list; every listed file must still exist.
 */
export const OLD_FORM_SITES: ReadonlyMap<string, string> = new Map([
  [
    "web/src/vault/pinstore.ts",
    "the operator key's short form in the Trust Gate names the card's Ed25519 key through its X25519 image, not an account's F3 (spec 01 §5.6)",
  ],
  [
    "web/src/crypto/identityf3.ts",
    "F3's own construction hashes identityPub together with SHA-256(ek) and the place (spec 01 §5.6); graded by f3.json",
  ],
]);
