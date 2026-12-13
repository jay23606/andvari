/*
 * THE SEAM of the web and extension mirror of the hybrid seal's uses (shared-vault grants, recovery copies, contact
 * keys): the ONE file of these tests that names an API before it exists. The other files of this set use, besides this
 * file, only APIs that exist at the commit these tests were written against, and the seams the grant, recovery-copy and
 * hybrid-seal tests already have (`../crypto/pqseam.testkit`, `../crypto/grantvectors.testkit`,
 * `../crypto/recoverycopy.seam.testkit`).
 *
 * Every name marked PLACEHOLDER is a guess at an API the change adds or moves. Whoever builds it replaces the
 * RIGHT-HAND SIDE of a placeholder (or the module an import comes from) with the real call and changes nothing else, in
 * this file or any other. Each entry says what it must MEAN; a real API that cannot keep that meaning is a question for
 * a written security review, not an edit. Entries marked EXISTS TODAY name an API of the commit these tests were
 * written against; entries marked CONTACT KEYS name the API of the contact-keys change ("link again"), on which this
 * change builds.
 *
 * Rules for the mapping below (they are part of the tests):
 * - Each outcome comes from exactly ONE product type, reason or error. Nothing here catches `Error`, `CryptoError` or
 *   anything general besides the one named type: an unexpected throw must reach the test and fail it.
 * - Nothing here retries, re-shapes, trims or copies a key, a grant, a copy or a purpose before it reaches the product.
 * - Nothing here compares a key with an anchor, a fingerprint with a key, or a contact's keys with a mark: those checks
 *   are what the tests test.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */
import type { KeyValue } from "../api/devicesecret"; // EXISTS TODAY
// PLACEHOLDER: the web's ONE client cap of a grant's text, served (sync) and posted (add).
import { GRANT_SEALED_MAX_CHARS as PRODUCT_GRANT_CAP } from "../api/wire";
import { type KeyPairBytes } from "../crypto/provider"; // EXISTS TODAY
import { MlKemRefusedError } from "../crypto/mlkem"; // EXISTS TODAY
import { HybridKeyNotAnchoredError } from "../crypto/hybridseal"; // EXISTS TODAY
import { sealUvkV3 } from "../crypto/escrow"; // EXISTS TODAY (its signature moves: PLACEHOLDER below)
import { openVaultGrant, type OpenedGrant, signVaultGrant } from "../crypto/trust/grant"; // EXISTS TODAY (the reader's signature moves)
import type { VaultState } from "../crypto/trust/vaultlog"; // EXISTS TODAY
import * as Copy from "../ui/copy"; // EXISTS TODAY
import { logActionText } from "../ui/logactiontext"; // EXISTS TODAY
import { Account } from "./account"; // EXISTS TODAY
import { type ContactRecord, PQ_SIG_NONE } from "./accountdoc"; // CONTACT KEYS (PQ_SIG_NONE, the record's kemKey and pqSig)
import type { AccountStateWire } from "./accountdocstore"; // EXISTS TODAY
import { accountIdOfSeed } from "./accountopen"; // EXISTS TODAY
import type { ContactBook, ContactCurrency } from "./contactbook"; // EXISTS TODAY
import type { Adoption, AppendOutcome, LogWire, ResendOutcome } from "./logstore"; // EXISTS TODAY
import { SharedLogSession } from "./sharedlogs"; // EXISTS TODAY
import { LogActionError } from "./store"; // EXISTS TODAY

// ------------------------------------------------------------------ the people of these tests

/** One account as a browser holds it after an unlock: the identity seed's keys, the UVK and the account's ML-KEM pair. */
export interface Person {
  readonly userId: string;
  readonly seed: Uint8Array;
  readonly identity: KeyPairBytes;
  readonly signing: KeyPairBytes;
  readonly uvk: Uint8Array;
  /** The account's ML-KEM-768 pair from its identity seed (spec 01 section 5.6): `ek` 1,184 bytes, `dk` 2,400 bytes. */
  readonly kem: { readonly ek: Uint8Array; readonly dk: Uint8Array };
}

type SessionParts = ConstructorParameters<typeof SharedLogSession>[0];

/**
 * PLACEHOLDER: the parts the session's shared-vault layer is built from, the account's ML-KEM pair among them, exactly
 * as the unlock hands them over. The layer seals grants to contacts and opens grants for this account with them.
 */
export function partsOf(p: Person): SessionParts {
  return { userId: p.userId, uvk: p.uvk, identity: p.identity, signing: p.signing, kem: { publicKey: p.kem.ek, privateKey: p.kem.dk } } as SessionParts;
}

/** EXISTS TODAY: the session's shared-vault layer over [wire] and this browser's [storage]. */
export function newSession(p: Person, wire: LogWire & AccountStateWire, storage: KeyValue, ring: ReturnType<Account["logKeyRing"]>, clock: () => number): SharedLogSession {
  return new SharedLogSession(partsOf(p), wire, storage, ring, clock);
}

/**
 * PLACEHOLDER: the Account the way the vault is entered after an unlock (its key ring takes the shared-vault keys),
 * holding the account's ML-KEM pair where the unlock puts it.
 */
export async function accountOf(p: Person, personalVaultId: string, personalVk: Uint8Array): Promise<Account> {
  const accountId = await accountIdOfSeed(p.seed);
  return Account.fromOpened(
    { userId: p.userId, uvk: p.uvk, identity: p.identity, signing: p.signing, genesis: null as never, personalVaultId, personalVk, accountId, kem: { publicKey: p.kem.ek, privateKey: p.kem.dk } } as Parameters<typeof Account.fromOpened>[0],
    null,
  );
}

// ------------------------------------------------------------------ contact records and this browser's marks

/** CONTACT KEYS: the value of a record's post-quantum signature place while none is in use. */
export const PQ_SIG_UNUSED: string = PQ_SIG_NONE;

/** CONTACT KEYS: a contact record of [of] that carries [kemKeyB64] (unpadded base64url of an ML-KEM key) and [pqSig]. */
export function keyedRecord(of: Person, identityPubB64: string, labelB64: string, kemKeyB64: string, pqSig: string, compared = true): ContactRecord {
  return { userId: of.userId, identityPub: identityPubB64, label: labelB64, method: "link", verifiedAt: 1, compared, madeOn: "ffffffff-ffff-4fff-8fff-ffffffffffff", extra: new Map(), kemKey: kemKeyB64, pqSig } as ContactRecord;
}

/** EXISTS TODAY: a contact record of [of] made before contacts carried an ML-KEM key. */
export function keylessRecord(of: Person, identityPubB64: string, labelB64: string, compared = true): ContactRecord {
  return { userId: of.userId, identityPub: identityPubB64, label: labelB64, method: "link", verifiedAt: 1, compared, madeOn: "ffffffff-ffff-4fff-8fff-ffffffffffff", extra: new Map() };
}

/** CONTACT KEYS: this browser marks [userId] under the identity key AND the ML-KEM key the person was shown. */
export function markWithKem(currency: ContactCurrency, userId: string, identityPubB64: string, kemKeyB64: string): boolean {
  return currency.mark(userId, identityPubB64, "confirmed", kemKeyB64);
}

/** EXISTS TODAY: a mark of the identity key alone, as a browser wrote it before contact keys were bound. */
export function markIdentityOnly(currency: ContactCurrency, userId: string, identityPubB64: string): boolean {
  return currency.mark(userId, identityPubB64, "confirmed");
}

export type Standing = "current" | "not_current" | "link_again" | "needs_newer";

/** CONTACT KEYS: how the book stands [userId] on this browser, or null when it holds no record for them. */
export function standingOf(book: ContactBook, userId: string): Standing | null {
  const e = book.list().find((x) => x.record.userId === userId) as unknown as { use?: Standing } | undefined;
  return e === undefined ? null : (e.use ?? null);
}

// ------------------------------------------------------------------ outcomes of an add, an adoption and a resend

/** PLACEHOLDER: the `not_allowed` reason of an add to a contact to link again, and of a key fault at the add. */
export const LINK_AGAIN = "link_again";

/** EXISTS TODAY: the `not_allowed` reason of an add to a contact that is not current here. */
export const NOT_CURRENT = "not_a_current_contact";

/** PLACEHOLDER: the adoption refusal of a grant row in the X25519-only form (`refused` with this reason). */
export const OLD_SEAL = "old_seal";

/** The reason of a refused adoption, or null for any other outcome. */
export function refusalOf(o: Adoption | null): string | null {
  return o !== null && o.kind === "refused" ? o.reason : null;
}

/**
 * PLACEHOLDER: the adoption outcome of a share whose sender is a contact to link again on this browser: no prompt, no
 * key, the vault's name not decrypted, waiting until the person connects again.
 */
export function isLinkAgainWait(o: Adoption | null): boolean {
  return o !== null && o.kind === "connect_first" && (o as unknown as { linkAgain?: boolean }).linkAgain === true;
}

/**
 * PLACEHOLDER: a held addition let go at a resend because the member's contact no longer stands as it did when the
 * addition was signed (a key changed, or the contact is to link again): never posted again.
 */
export function isLetGoForContact(o: ResendOutcome): boolean {
  return o.kind === "not_allowed" && o.reason === "contact_changed";
}

/**
 * PLACEHOLDER: a held addition let go at a resend because its grant is in the X25519-only form (made by an earlier
 * build): "not_made" when the server's own answer said it was not stored, "may_be_made" when an earlier try may have
 * reached the server; null for any other outcome.
 */
export function oldFormLetGo(o: ResendOutcome): "not_made" | "may_be_made" | null {
  if (o.kind !== "not_allowed") return null;
  if (o.reason === "old_form_not_made") return "not_made";
  if (o.reason === "old_form_may_be_made") return "may_be_made";
  return null;
}

/** PLACEHOLDER: the adoption outcome the product gives a grant row in the old form (what the prompts receive). */
export const oldSealOutcome = (vaultId: string): Adoption => ({ kind: "refused", vaultId, reason: OLD_SEAL }) as unknown as Adoption;

/** PLACEHOLDER: the adoption outcome the product gives a share whose sender is a contact to link again here. */
export const linkAgainWaitOutcome = (vaultId: string): Adoption => ({ kind: "connect_first", vaultId, serverName: null, linkAgain: true }) as unknown as Adoption;

/** EXISTS TODAY: the adoption outcome of a share from someone who is not a current contact here. */
export const connectFirstOutcome = (vaultId: string, serverName: string | null): Adoption => ({ kind: "connect_first", vaultId, serverName });

/** PLACEHOLDER: the resend outcome the product gives a held addition in the old form that it lets go. */
export const oldFormLetGoOutcome = (vaultId: string, made: "not_made" | "may_be_made"): ResendOutcome =>
  ({ kind: "not_allowed", vaultId, reason: made === "not_made" ? "old_form_not_made" : "old_form_may_be_made" }) as unknown as ResendOutcome;

/** EXISTS TODAY: an add's outcome is appended. */
export const appended = (o: AppendOutcome): boolean => o.kind === "appended";

// ------------------------------------------------------------------ the grant reader and the cap

/**
 * EXISTS TODAY: a vault grant's signed frame (the vault key in the clear inside), signed with the owner's joint key: what
 * a grant seals. The tests seal it in the X25519-only form themselves, as an earlier build did.
 */
export function signGrantFrame(signer: KeyPairBytes, fields: { from: string; to: string; toKey: string; vaultId: string; grantId: string; issuedAt: number; vk: Uint8Array }): Uint8Array {
  return signVaultGrant(signer, fields);
}

/** PLACEHOLDER: the web's one client cap of a grant's text (unpadded base64url characters). */
export const GRANT_SEALED_MAX_CHARS: number = PRODUCT_GRANT_CAP;

/** What the web's grant reader needs of this account: the identity key pair AND the account's ML-KEM pair. */
export interface GrantReader {
  readonly userId: string;
  readonly identityPub: Uint8Array;
  readonly identityPriv: Uint8Array;
  readonly ek: Uint8Array;
  readonly dk: Uint8Array;
}

export type GrantOpen = { readonly ok: true; readonly value: OpenedGrant } | { readonly ok: false; readonly verdict: string };

/** PLACEHOLDER: the web's one grant reader with both key pairs. Its verdicts are the reader's own, `old_seal` among them. */
export async function openGrant(me: GrantReader, rowVaultId: string, sealed: Uint8Array, state: VaultState | null): Promise<GrantOpen> {
  const r = await openVaultGrant(
    { userId: me.userId, identityPub: me.identityPub, identityPriv: me.identityPriv, ek: me.ek, dk: me.dk } as Parameters<typeof openVaultGrant>[0],
    rowVaultId,
    sealed,
    state,
  );
  return r.ok ? { ok: true, value: r.value } : { ok: false, verdict: r.verdict };
}

// ------------------------------------------------------------------ the web's recovery-copy sealer

export interface CopyInputs {
  readonly recoveryPub: Uint8Array;
  readonly recoveryEk: Uint8Array;
  readonly verifiedRecoveryFp: string;
  readonly userId: string;
  readonly emailNorm: string;
  readonly identityPub: Uint8Array;
  readonly signer: KeyPairBytes;
  readonly uvk: Uint8Array;
  readonly issuedAt: number;
}

/** A copy sealed, or the sealer's refusal: NOT_COVERED (the fingerprint does not cover both keys), EK_INPUT (FIPS 203). */
export type CopySeal = { readonly kind: "sealed"; readonly blob: Uint8Array } | { readonly kind: "refused"; readonly refusal: "NOT_COVERED" | "EK_INPUT" };

/**
 * PLACEHOLDER: the web's ONE sealer of a recovery copy, the one every site calls (registration, the operator posture,
 * the re-seal after a signed rotation): the hybrid seal under `recovery-copy` to the recovery X25519 key and ML-KEM key
 * the verified fingerprint covers. PLACEHOLDER (refusal types): the "not covered" refusal is one product type (today's
 * guess: the hybrid seal's own anchor refusal), and the FIPS 203 refusal is the shared ML-KEM refusal.
 */
export async function sealCopy(i: CopyInputs): Promise<CopySeal> {
  try {
    const blob = await sealUvkV3({
      recoveryPub: i.recoveryPub, recoveryKem: i.recoveryEk, verifiedRecoveryFp: i.verifiedRecoveryFp, userId: i.userId, emailNorm: i.emailNorm,
      identityPub: i.identityPub, signer: i.signer, uvk: i.uvk, issuedAt: i.issuedAt,
    } as Parameters<typeof sealUvkV3>[0]);
    return { kind: "sealed", blob };
  } catch (e) {
    if (e instanceof HybridKeyNotAnchoredError) return { kind: "refused", refusal: "NOT_COVERED" };
    if (e instanceof MlKemRefusedError) return { kind: "refused", refusal: "EK_INPUT" };
    throw e;
  }
}

/** PLACEHOLDER: the name every site of the web calls to seal a recovery copy (the source guard reads the sites for it). */
export const COPY_SEALER_CALL = "sealUvkV3";

// ------------------------------------------------------------------ source paths (repository paths)

/** EXISTS TODAY: the web's grant module, its recovery-copy module and its recovery-answer module. */
export const GRANT_SOURCE = "web/src/crypto/trust/grant.ts";
export const COPY_SOURCE = "web/src/crypto/escrow.ts";
export const ANSWER_SOURCE = "web/src/crypto/trust/recovery.ts";
/** EXISTS TODAY: the hybrid seal's module and the X25519-only sealed box's two modules. */
export const HYBRID_SOURCE = "web/src/crypto/hybridseal.ts";
export const OLD_FORM_SOURCES: readonly string[] = ["web/src/crypto/sealed.ts", "web/src/crypto/provider.ts"];
/** EXISTS TODAY: the web files that seal a recovery copy. */
export const COPY_SEAL_SITES: readonly string[] = ["web/src/vault/registration.ts", "web/src/vault/settingsflow.ts", "web/src/vault/account.ts"];
/** EXISTS TODAY: the file whose add seals a grant and whose adoption opens one. */
export const GRANT_SITE = "web/src/vault/logstore.ts";

/**
 * PLACEHOLDER: how the web's product code names the account's ML-KEM PRIVATE key where the session holds it (property
 * paths and variable names). The secrets guard reads every product line naming one of these.
 */
export const KEM_PRIVATE_NAMES: readonly string[] = ["kem.privateKey", "kemKeys.privateKey", "kemPrivate"];

// ------------------------------------------------------------------ the words

/**
 * PLACEHOLDER: the web's approved lines for this change, by the key the approved-lines record gives each, mapped to the
 * name of the string the web exports from `ui/copy.ts`. Their words are pinned byte for byte by the web's approved-words
 * fixture (below), which the existing approved-words test reads; these tests match by key and never copy the words.
 */
export const WORD_NAMES = {
  /** The contact's detail when it is to link again ({0}: the contact's name). */
  linkAgainDetail: "CONTACT_LINK_AGAIN_DETAIL",
  /** The chip beside a contact to link again. */
  linkAgainChip: "CONTACT_LINK_AGAIN_CHIP",
  /** The contact's detail when it uses something this build cannot check. */
  needsNewerDetail: "CONTACT_NEEDS_NEWER_DETAIL",
  /** The chip beside such a contact. */
  needsNewerChip: "CONTACT_NEEDS_NEWER_CHIP",
  /** Why a contact to link again cannot be picked to share with or add. */
  pickLinkAgain: "PICK_LINK_AGAIN",
  /** A share offered by a contact to link again, the sender named ({0}). */
  shareFromLinkAgain: "SHARE_FROM_LINK_AGAIN",
  /** The same, when the sender cannot be named. */
  shareFromLinkAgainUnnamed: "SHARE_FROM_LINK_AGAIN_UNNAMED",
  /** A shared vault whose grant is in the old form. */
  shareOldForm: "SHARE_OLD_FORM",
  /** Its short form. */
  shareOldFormShort: "SHARE_OLD_FORM_SHORT",
  /** A held addition in the old form let go, known not made ({0}: the vault's name). */
  heldOldFormNotMade: "HELD_OLD_FORM_NOT_MADE",
  /** The same, when an earlier try may have reached the server ({0}: the vault's name). */
  heldOldFormMayBeMade: "HELD_OLD_FORM_MAY_BE_MADE",
} as const;

export type WordKey = keyof typeof WORD_NAMES;

/** How many `{0}` slots each approved line has (the approved record's own placeholders). */
export const WORD_SLOTS: Readonly<Record<WordKey, number>> = {
  linkAgainDetail: 1, linkAgainChip: 0, needsNewerDetail: 0, needsNewerChip: 0, pickLinkAgain: 0, shareFromLinkAgain: 1,
  shareFromLinkAgainUnnamed: 0, shareOldForm: 0, shareOldFormShort: 0, heldOldFormNotMade: 1, heldOldFormMayBeMade: 1,
};

/** PLACEHOLDER: the web's approved-words fixture beside `ui/copy.ts` (name TAB words, one line each). */
export const APPROVED_WORDS_FIXTURE = "proposed-words-4.test.tsv";

/** EXISTS TODAY: every string `ui/copy.ts` exports, by name. */
export const copyStrings = (): Record<string, unknown> => Copy as unknown as Record<string, unknown>;

/** EXISTS TODAY: what the person reads when an add was not made for [reason]. */
export function textOfRefusedAdd(reason: string): string {
  return logActionText(new LogActionError({ kind: "not_allowed", reason }));
}

/** PLACEHOLDER: the line the shared-vault prompts show for an adoption outcome ([short]: the short form), or null. */
export function adoptionLine(o: Adoption, senderName: string | null, short: boolean): string | null {
  const f = (Copy as unknown as { adoptionText(o: Adoption, senderName: string | null, short: boolean): string | null }).adoptionText;
  return f(o, senderName, short);
}

/** PLACEHOLDER: the notice of a held change that did not happen at a resend, with the vault's name as shown. */
export function resendLine(o: ResendOutcome, vaultName: string): string | null {
  const f = (Copy as unknown as { resendText(o: ResendOutcome, vaultName: string): string | null }).resendText;
  return f(o, vaultName);
}

/** PLACEHOLDER: the detail and the chip the web shows beside a contact of [standing] named [name] (null where none). */
export function contactLines(standing: Standing, name: string): { readonly detail: string | null; readonly chip: string | null } {
  const f = (Copy as unknown as { contactStandingText(standing: Standing, name: string): { detail: string | null; chip: string | null } }).contactStandingText;
  return f(standing, name);
}
