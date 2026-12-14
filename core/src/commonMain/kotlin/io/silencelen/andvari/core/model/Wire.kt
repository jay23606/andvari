package io.silencelen.andvari.core.model

import io.silencelen.andvari.core.crypto.KdfParams
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

/**
 * spec 03 wire DTOs — shared by the ktor server and the Kotlin clients (the web
 * client implements the same JSON shapes independently in TypeScript).
 * All binary fields are base64url unpadded strings (spec 00).
 */

@Serializable
data class ApiError(val error: String, val message: String)

// ---- auth ----

@Serializable
data class PreloginRequest(val email: String)

/** [nonce] (b64, 32 bytes): what the signed sign-in signs into its proof (spec 03 §2.1). */
@Serializable
data class PreloginResponse(val kdfSalt: String, val kdfParams: KdfParams, val nonce: String? = null)

@Serializable
data class DeviceInfo(val platform: String, val name: String)

@Serializable
data class EscrowUpload(val sealed: String, val fingerprint: String)

/**
 * The usage ledger (spec 02 §8.2) — one AEAD blob per user, sealed under the personal-VK-derived
 * usageKey (spec 02 §8.2, the 0.25.0 re-bind — NOT the UVK) with AD `andvari/v1|usage|{userId}`.
 * Carries the client-side "when did I last use this login" map that feeds the vault-health
 * staleness ranking. Opaque to the server by construction.
 */
@Serializable
data class UsageUpload(val sealedUsage: String)

/** The stored ledger, or `sealedUsage = null` when this account has never written one. The
 *  `updatedAt` is the SERVER clock at the last write. NO client consumes it today (every reader —
 *  core UsageRecorderCore, web usage.ts, the extension — takes `sealedUsage` alone); it is
 *  RESERVED as the natural optimistic-concurrency token should the accepted two-device
 *  last-writer-wins race (spec 02 §8.2) ever be closed: PUT `{ sealedUsage, ifUpdatedAt }` → 409
 *  → re-merge. It is never a usage timestamp — those live inside the ciphertext. (Audit H116:
 *  this doc used to claim clients read it for staleness; none ever did.) */
@Serializable
data class UsageResponse(val sealedUsage: String? = null, val updatedAt: Long = 0)

@Serializable
data class PersonalVaultUpload(val vaultId: String, val wrappedVk: String, val metaBlob: String)

/**
 * The per-member self-service recovery block (design 2026-07-12 §F.2/§F.6). `recoveryWrappedUvk`
 * is the UVK sealed under the member's recovery-secret-derived wrap key (base64url [io.silencelen.andvari.core.crypto.Envelope]);
 * `recoveryAuthKey` is the HKDF-derived proof (base64url) the server one-way hashes into
 * `recoveryVerifier = crypto_pwhash_str(recoveryAuthKey)` — it never persists the raw value, exactly
 * as it treats `authKey`. Also carried by [RecoverySelfSetupRequest] (the migration/rotation path).
 */
@Serializable
data class MemberRecoveryBlock(
    val recoveryWrappedUvk: String,
    /** Left out of the body when unset (never sent as null): the server refuses a body that names it. */
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER) val recoveryAuthKey: String? = null,
    /** `b64_32`: the kit's public sign key (spec 01 §2.1), registered at enrolment. */
    val recoverySignPub: String? = null,
)

@Serializable
data class RegisterRequest(
    val inviteToken: String,
    val userId: String, // client-chosen UUID: keys are AD-bound to it (spec 02 §2), so the client must fix it at enrollment
    val email: String,
    val displayName: String,
    val kdfSalt: String,
    val kdfParams: KdfParams,
    /** Left out of the body when unset (never sent as null): the server refuses a body that names it. */
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER) val authKey: String? = null,
    val wrappedUvk: String,
    val identityPub: String,
    val encryptedIdentitySeed: String,
    // design §F.2/§F.4: escrow becomes NULLABLE — present iff the invite's escrowPolicy == "required".
    // Defaulted null so a `waived` register omits it and old payloads still parse (additive contract).
    // The server-side register gate (read from the invite row, never the client) enforces the polarity:
    // required ⇒ escrow mandatory + fingerprint-match; waived ⇒ escrow FORBIDDEN.
    val escrow: EscrowUpload? = null,
    // design §F.2/§F.4: MANDATORY for every NEW account (server rejects `recovery_required` if absent),
    // giving every member a self-service piece regardless of escrow policy. Nullable+defaulted only so
    // the wire parses old/rollback payloads; pre-memberRecovery clients are gated out by the version pin.
    val memberRecovery: MemberRecoveryBlock? = null,
    val personalVault: PersonalVaultUpload,
    val device: DeviceInfo,
    // Root cause A §4.1: new enrolments send the personal wrap with the register (additive; an old
    // server ignores it and the client migrates on the next sync, §8.5).
    val personalWrap: PersonalWrap? = null,
    /** `b64_32`: the public half of the password's sign key (spec 01 §2), checked locally before it is sent. */
    val authPub: String? = null,
)

/** The signed sign-in (spec 03 §2.1) sends no [authKey]: it is null there, and the body is encoded without it. */
@Serializable
data class LoginRequest(
    val email: String,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER) val authKey: String? = null,
    val device: DeviceInfo,
    val totp: String? = null,
)

@Serializable
data class AccountKeys(
    val kdfSalt: String,
    val kdfParams: KdfParams,
    val wrappedUvk: String,
    val encryptedIdentitySeed: String,
    val identityPub: String,
    val escrowFingerprint: String,
    // F57: true when this account's escrow blob is sealed to a PRIOR org recovery key (a
    // re-ceremony happened) and must be re-sealed to the current key. `escrowFingerprint` is
    // the CURRENT org fingerprint (the re-seal target + pubkey-verification anchor). Additive,
    // defaulted false so older clients ignore it and a rollback server that omits it is safe.
    val escrowStale: Boolean = false,
    // design §F.2: true for an existing account with no member_recovery row — the migration nudge to
    // set up a self-service recovery piece over the in-memory UVK (setupMemberRecovery). Same additive
    // shape as escrowStale: defaulted false so older clients ignore it and a rollback server is safe.
    val recoverySetupNeeded: Boolean = false,
    // design §F.9: the durable, cross-device capture-confirmation flag. false ⇒ the registered piece was
    // never CAPTURED (interrupted reveal) or this is a migration account — a client MUST force
    // capture-and-confirm before granting vault access (POST /recovery/self/confirm, or a full
    // setupMemberRecovery, flips it true server-side). recoverySetupNeeded stays informational. Additive,
    // defaulted false so older clients ignore it and a rollback server that omits it is safe.
    val recoveryConfirmed: Boolean = false,
    // Escrow v2 migration (security review 2026-10, root cause A §8.4): true when this account's
    // escrow blob is a v1 (legacy) seal to the CURRENT org key, i.e. the client should re-seal v2
    // after the member confirms the org key from the sheet ("Confirm your household recovery key").
    // A server HINT only: a lie costs availability of the migration prompt, never a key (v1 stays
    // recoverable under the identity check, Q3). Additive, defaulted false for old servers/clients.
    val escrowNeedsV2: Boolean = false,
    // Security review 2026-10, root cause A §4.1: the personal vault's key wrapped under the UVK with
    // its own AD purpose (`Ad.vkPersonal`). The ONLY thing that decides which vault is "personal": the
    // server cannot mint or relabel it, only withhold it (fail closed, §4.3). Additive, null when the
    // account has not migrated yet (§8.5) or the server is older.
    val personalWrap: PersonalWrap? = null,
)

/**
 * Root cause A §4.1: `{vaultId, wrappedVk = Envelope(UVK, VK_personal, Ad.vkPersonal(vaultId, userId))}`.
 * Delivered in [AccountKeys], sent once in [RegisterRequest], replaced only by `PUT /account/personal-wrap`
 * (re-designation with a fresh password reauth).
 */
@Serializable
data class PersonalWrap(val vaultId: String, val wrappedVk: String)

/** `PUT /account/personal-wrap` (root cause A §4.3). A first set (migration §8.5) needs no proof; the client road
 *  that replaced an existing wrap on a proof is closed. [currentAuthKey] is never sent. */
@Serializable
data class PersonalWrapPut(val vaultId: String, val wrappedVk: String, @OptIn(ExperimentalSerializationApi::class) @EncodeDefault(EncodeDefault.Mode.NEVER) val currentAuthKey: String? = null)

/** `GET /account/state` (root cause A §4.2): one opaque UVK-sealed blob per user plus the server's
 *  compare-and-set counter. [seq] is a CAS token only; the authenticated seq lives inside the blob. */
@Serializable
data class AccountStateResponse(val sealedState: String? = null, val seq: Long = 0)

/** `PUT /account/state`: 409 `stale_state` unless [baseSeq] equals the server's current counter. */
@Serializable
data class AccountStatePut(val sealedState: String, val baseSeq: Long)

@Serializable
data class SessionResponse(
    val userId: String,
    val deviceId: String,
    val accessToken: String,
    val refreshToken: String,
    val accountKeys: AccountKeys,
    val isAdmin: Boolean,
    val mustChangePassword: Boolean = false,
    val totpEnrolled: Boolean = false,
    // Piece-binding (design 2026-07-13): the opaque id of the recovery piece THIS register committed,
    // presented by the enroll path's POST /recovery/self/confirm so the confirm attests the current
    // piece. Populated ONLY by register; login/refresh MUST leave it null. Additive + defaulted so a
    // fielded 0.15/0.16 client (ignoreUnknownKeys) and a rollback server both stay safe.
    val recoveryPieceId: String? = null,
    // design 2026-07-15 §2.6: instance totpRequired=true + user not yet enrolled ⇒ login succeeds
    // into a RESTRICTED session — every authenticated route except TOTP setup/confirm + logout
    // answers 403 totp_enrollment_required until enrollment completes. Additive + defaulted false
    // (old servers omit it; an old client that ignores it simply hits the 403s reactively).
    val mustEnrollTotp: Boolean = false,
)

@Serializable
data class RefreshRequest(val refreshToken: String)

@Serializable
data class TokenPair(val accessToken: String, val refreshToken: String)

@Serializable
data class PasswordChangeRequest(
    /** Ignored by the server since the signing sign-in (the proof is the `X-Andvari-Proof` header); a body that still carries it is refused `403 reauth_failed`. */
    val currentAuthKey: String? = null,
    val newAuthKey: String,
    val newKdfSalt: String,
    val newKdfParams: KdfParams,
    val newWrappedUvk: String,
)

// ---- per-member self-service recovery (design 2026-07-12 §F.3) ----
// Two-phase, verifier-gated, replay-bound; all endpoints are refused on the public break-glass
// origin and per-IP rate-limited (no per-account counter ⇒ no targeted attempt-lockout DoS).

/**
 * `POST /recovery/self/verify` request. The recovery secret is high-entropy and derivation is HKDF-
 * only (no server salt/params), so there is nothing to prelogin-fetch first. The server verifies
 * `recoveryAuthKey` against the stored `recoveryVerifier`. Anti-enumeration (§F.5): unknown email OR
 * a known email with no member_recovery row runs a fixed DUMMY_RECOVERY_VERIFIER and returns a
 * uniform 401 — timing/shape-identical across all three states.
 */
@Serializable
data class RecoveryVerifyRequest(val email: String, val recoveryAuthKey: String)

/**
 * `POST /recovery/self/verify` success response. `recoveryTicket` is single-use, short-TTL and
 * userId-bound (WsTicketStore pattern). `userId` is REQUIRED by the client to compute
 * `Ad.recovery(userId)` (to open recoveryWrappedUvk) and `Ad.idkey(userId)` (the identity-pubkey
 * hard-fail on the shared unlock tail) — the AEAD ADs bind it, so recovery cannot proceed without it.
 * `encryptedIdentitySeed` + `identityPub` feed that hard-fail so a substituted identity key is caught
 * BEFORE commit.
 */
@Serializable
data class RecoveryVerifyResponse(
    val userId: String,
    val recoveryTicket: String,
    val recoveryWrappedUvk: String,
    val encryptedIdentitySeed: String,
    val identityPub: String,
)

/**
 * `POST /recovery/self/commit` request. The ticket is validated (live, unconsumed, then consumed).
 * The reset overwrites verifier/wrappedUvk/kdf and revokes sessions but — unlike admin recovery —
 * does NOT set status='active' or mustChangePassword (the user just chose the new password);
 * `newKdfParams` must clear `requireKdfFloor`. The UVK is invariant (recover re-wraps the SAME UVK),
 * so the org-escrow + member-recovery blobs stay valid.
 */
@Serializable
data class RecoveryCommitRequest(
    val recoveryTicket: String,
    /** Left out of the body when unset (never sent as null): the server refuses a body that names it. */
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER) val newAuthKey: String? = null,
    val newKdfSalt: String,
    val newKdfParams: KdfParams,
    val newWrappedUvk: String,
    /** `b64_32`: the new public sign-in key, stored as the account's signing form. */
    val newAuthPub: String? = null,
)

/**
 * `PUT /recovery/self-setup` request (authenticated migration/rotation path). The server requires a
 * FRESH master-password reauth — it verifies the signed reauth proof (spec 03 §2.1) exactly like
 * changePassword — before storing `memberRecovery`. A quick-unlock/biometric session (no password in
 * hand) DEFERS the setup nudge to the next full-password unlock.
 */
@Serializable
data class RecoverySelfSetupRequest(
    /** Ignored by the server since the signing sign-in (the proof is the `X-Andvari-Proof` header); a body that still carries it is refused `403 reauth_failed`. */
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER) val currentAuthKey: String? = null,
    val memberRecovery: MemberRecoveryBlock,
)

/**
 * `PUT /recovery/self-setup` success response (design 2026-07-13 piece-binding). Carries the fresh,
 * opaque, server-minted `pieceId` of the piece this setup committed. The vault-entry capture gate
 * threads it into the subsequent `POST /recovery/self/confirm` so the confirm can only flip
 * `recoveryConfirmed` when it still names the CURRENT `member_recovery` row — closing the cross-device
 * setup/confirm race. `pieceId` is nullable: a pre-binding server answered this route with the text
 * `"ok"`, which [AndvariApi.recoverySelfSetup] tolerates as `pieceId = null` (legacy, unbound confirm).
 */
@Serializable
data class RecoverySelfSetupResponse(val pieceId: String? = null)

/**
 * `POST /recovery/self/confirm` request body (design 2026-07-13 piece-binding). OPTIONAL: fielded
 * pre-binding natives POST no body ⇒ the server treats it as `pieceId = null` (legacy, device-scoped
 * acceptance). A post-binding client sends the `pieceId` it revealed; a mismatch (a concurrent setup
 * rotated the piece away) is refused `409 recovery_piece_stale`. No key material rides this DTO.
 */
@Serializable
data class RecoverySelfConfirmRequest(val pieceId: String? = null)

// ---- sync ----

@Serializable
data class WireVault(
    val vaultId: String,
    val type: String,
    val rev: Long,
    val metaBlob: String,
    val createdAt: Long,
    // Vault lifecycle (spec 03 §11) — additive; 0.2.x/0.4.0 clients ignore unknown keys.
    // Present while an ownership-transfer offer is pending / after the last completed one.
    val pendingTransfer: PendingTransfer? = null,
    val lastTransfer: TransferRecord? = null,
    // Restore consumption marker (spec 03 §11 / #4): on a live vault that WAS restored,
    // the deleteId that was consumed + the restoreProof over it. A client re-receiving the
    // restored vault verifies restore(VK, vaultId, deleteId) == restoreProof and durably
    // marks the deleteId consumed, so a later replayed old tombstone bearing it is rejected
    // as stale even by a device offline across the whole delete→restore cycle.
    val restoreProof: String? = null,
    val deleteId: String? = null,
)

/**
 * A pending ownership-transfer offer riding the vault row (spec 03 §11). Placing it on
 * the vault means any cancel/expiry/re-designate clears every stale banner via ordinary
 * row re-delivery. `proof` is the VK-derived offer MAC — the target's 0.5.0 client
 * verifies it BEFORE rendering consent; the server only stores and relays it.
 */
@Serializable
data class PendingTransfer(
    val toUserId: String,
    val offerId: String,
    val proof: String,
    val expiresAt: Long,
    val seq: Long,
)

/**
 * The last completed transfer (spec 03 §11): every member verifies the seq-chained
 * acceptProof under its held VK. The accept-proof domain binds hexLower(sha256(utf8(the
 * new owner's wrappedVk))), which other members never receive — so the server relays that
 * hash here (`wrapHash`) as hashing an opaque ciphertext blob is ZK-safe. It stays
 * consistent with acceptProof because the self-heal re-mints both together.
 */
@Serializable
data class TransferRecord(
    val offerId: String,
    val newOwnerUserId: String,
    val acceptProof: String,
    val seq: Long,
    val wrapHash: String? = null,
)

@Serializable
data class WireGrant(
    val vaultId: String,
    val userId: String,
    val role: String,
    val wrappedVk: String,
    val rev: Long,
    // Exactly one of wrappedVk (owner/personal, under UVK) or sealedVk (member,
    // crypto_box_seal to the member identityPub) is set (spec 01 §6). Additive: old
    // clients ignore it (Json ignoreUnknownKeys), and member grants carry wrappedVk="".
    val sealedVk: String? = null,
    /**
     * Grant v2 (security review 2026-10, root cause A §1.5, branch A6): `crypto_box_seal(memberIdentityPub,
     * SignedStatement(vault-grant))`, the owner's joint-key signature over {from, to, toKey, vaultId, grantId,
     * issuedAt, vk}. Verified per §1.4 against the member's PIN for `from`; additive (an old client ignores it
     * and uses the dual-sent [sealedVk]).
     */
    val signedGrant: String? = null,
)

@Serializable
data class WireItem(
    val itemId: String,
    val vaultId: String,
    val rev: Long,
    val createdAt: Long,
    val updatedAt: Long,
    val deleted: Boolean,
    val conflict: Boolean,
    val formatVersion: Int,
    val attachmentIds: List<String>,
    val blob: String?,
)

@Serializable
data class SyncResponse(
    val rev: Long,
    val full: Boolean,
    val vaults: List<WireVault>,
    val grants: List<WireGrant>,
    val items: List<WireItem>,
    val removedGrants: List<String>,
    // Additive companion detail for removedGrants (spec 03 §4/§11). removedGrants stays
    // the sole purge trigger for fielded clients; 0.5.0 clients use this for the
    // proof-verified notice/holding-area flow. Never the trigger itself.
    val removedGrantsInfo: List<RemovedGrantInfo> = emptyList(),
)

/**
 * Why the caller lost a grant (spec 03 §11). `reason` derives from the caller's OWN
 * grant's revokedReason: 'removed' | 'left' | 'deleted'. Tombstone fields ride along only
 * for reason='deleted'; removeProof/removeNonce (and, v2, proofV/issuedAt — branch A7) for
 * reason='removed' or 'left' when the removing owner / leaving member supplied a proof. (restoreProof is NOT delivered here — a revoked grant is
 * never live at the same instant a restore populates restoreProof; the consumed-deleteId
 * marker rides WireVault.restoreProof/deleteId on the live restored vault instead — #4.)
 */
@Serializable
data class RemovedGrantInfo(
    val vaultId: String,
    val reason: String,
    val deletedAt: Long? = null,
    val purgeAt: Long? = null,
    val deleteId: String? = null,
    val deleteProof: String? = null,
    val removeProof: String? = null,
    val removeNonce: String? = null,
    /** Removal proofs v2 (security review 2026-10, root cause A §6.2; branch A7): `2` for a v2 remove or leave
     *  proof, absent for a v1 proof or none. Rides `removed` AND `left` rows. */
    val proofV: Int? = null,
    /** The acting client's wall clock (ms) bound into a v2 proof; checked against the device's own window. */
    val issuedAt: Long? = null,
)

// ---- shared vaults (spec 03 §10) ----

@Serializable
data class CreateVaultRequest(val vaultId: String, val metaBlob: String, val wrappedVk: String)

@Serializable
data class CreateVaultResponse(val rev: Long)

@Serializable
data class UserLookupRequest(val email: String)

@Serializable
data class UserLookupResponse(val userId: String, val displayName: String, val identityPub: String)

/**
 * `POST /vaults/{id}/members`. [signedGrant] is grant v2 (root cause A §1.5): an N owner client sends it and,
 * during the compatibility window, ALSO the v1 [sealedVk] so older member clients keep working. Both are sealed
 * to the identity key the owner PINNED for the member, never to a key fresh from `/users/lookup`.
 */
@Serializable
data class VaultMemberAdd(val userId: String, val role: String, val sealedVk: String, val signedGrant: String? = null)

/** `PUT /vaults/{id}/members/{userId}/grant` (root cause A §8.2 step 4): the owner re-issues a member's grant
 *  as v2 with the SAME vault key, so the member can confirm a key it held only from a v1 seal. Owner only. */
@Serializable
data class GrantReissueRequest(val signedGrant: String)

@Serializable
data class VaultMemberRole(val role: String)

@Serializable
data class VaultMemberSummary(
    val userId: String,
    val email: String,
    val displayName: String,
    val role: String,
    val identityPub: String,
    val addedAt: Long,
    // F22 rider (spec 03 §10): account status ('active'|'disabled') — additive; feeds the
    // transfer target picker and the disabled-member badge.
    val status: String? = null,
    /**
     * Root cause A §8.2 step 4 (branch A6): the member's active grant carries neither a v2 `signedGrant` nor a
     * self-wrap, so its devices hold the vault key only from a v1 seal. A server HINT for the owner's client
     * ("re-issue", or "verify <name> to secure their access"); it decides nothing.
     */
    val legacyGrant: Boolean? = null,
)

// ---- vault lifecycle (spec 03 §11) ----

@Serializable
data class VaultDeleteRequest(val deleteId: String, val proof: String)

@Serializable
data class VaultDeleteResponse(val rev: Long, val purgeAt: Long)

@Serializable
data class VaultRestoreRequest(val deleteId: String, val proof: String)

/** One in-grace deleted vault of the caller's (owner-only; ciphertext they already owned). */
@Serializable
data class DeletedVaultSummary(
    val vaultId: String,
    val metaBlob: String,
    val wrappedVk: String,
    val deletedAt: Long,
    val purgeAt: Long,
    val deleteId: String,
)

@Serializable
data class TransferOfferRequest(val toUserId: String, val offerId: String, val expiresAt: Long, val proof: String)

@Serializable
data class TransferOfferResponse(val rev: Long, val expiresAt: Long)

@Serializable
data class TransferAcceptRequest(val offerId: String, val wrappedVk: String, val proof: String)

/**
 * Member self-wrap (security review 2026-10, root cause A §3.2): `PUT /vaults/{id}/grant/self-wrap`.
 * [wrappedVk] = `Envelope(UVK, VK, Ad.vk(vaultId, userId))` built by the member's own client; the
 * server stores it on the caller's own active non-owner grant (≤ 1 KiB) and cannot open it.
 */
@Serializable
data class SelfWrapRequest(val wrappedVk: String)

@Serializable
data class VaultMetaUpdateRequest(val metaBlob: String, val baseVaultRev: Long? = null)

/** Optional removal-proof body for the existing member-remove route (spec 03 §10). */
@Serializable
data class VaultMemberRemoveRequest(
    val proof: String? = null,
    val nonce: String? = null,
    /** `2` for a v2 removal proof (root cause A §6.2, branch A7): `nonce` is then 16 bytes base64url and
     *  `issuedAt` is required. Absent: the v1 shape (`nonce` a UUID). */
    val proofV: Int? = null,
    val issuedAt: Long? = null,
)

/**
 * `POST /vaults/{id}/leave` body (root cause A §6.2, branch A7): the leaving member's v2 leave proof, so the
 * member's OTHER devices can tell their own leave from a server's forged `left`. Sent by every v2 client; the
 * server still accepts the empty body of older clients while the compatibility window is open.
 */
@Serializable
data class VaultLeaveRequest(
    val proofV: Int? = null,
    val proof: String? = null,
    val nonce: String? = null,
    val issuedAt: Long? = null,
)

@Serializable
data class ItemUpload(
    val formatVersion: Int,
    val attachmentIds: List<String> = emptyList(),
    val blob: String,
)

@Serializable
data class Mutation(
    val mutationId: String,
    val op: String, // put | delete
    val itemId: String,
    val vaultId: String,
    val baseItemRev: Long,
    val item: ItemUpload? = null,
)

@Serializable
data class PushRequest(val mutations: List<Mutation>)

/**
 * One per-mutation push verdict (spec 03 §5). `rejected` (audit 2026-09-13 H03) is the
 * server's answer to a structurally-unapplicable SINGLE mutation — today a put whose
 * `attachmentIds` no longer resolve (peer delete swept the rows, the 24 h orphan GC, a
 * history restore over a since-removed attachment) or over-quota. It used to be a thrown
 * 400 that rolled the WHOLE batch back and left the row at the head of every client's
 * durable queue forever (no client dequeues on a thrown push). A per-row status is what
 * lets the drain drop exactly that row and carry on to the pull. [reason] names the
 * refusal (`unknown_attachment` / `attachment_mismatch` / `item_attachment_quota`) so the
 * client can say WHY; [serverItem] carries the server's current row (a tombstone if a
 * peer deleted the item) purely as information for the client's reconcile. Fielded
 * pre-H03 clients treat any status they do not know as "definitive — dequeue", so the new
 * status is wire-safe for them too (that is why it is a status, not a new error).
 */
@Serializable
data class MutationResult(
    val mutationId: String,
    val status: String, // applied | conflict | duplicate | denied | rejected
    val newItemRev: Long? = null,
    val serverItem: WireItem? = null,
    /** `rejected` only: the server's refusal reason code (see spec 03 §5). */
    val reason: String? = null,
)

@Serializable
data class PushResponse(val rev: Long, val results: List<MutationResult>)

/**
 * One archived ciphertext version of an item (spec 02 §7 / feature: item history & restore). The
 * server keeps the last 10 per item and returns them newest-first from GET /items/{id}/versions.
 * `blob` is sealed under the vault VK with AD bound to (vaultId, itemId, formatVersion) — NOT rev —
 * so the client decrypts old versions with the key it already holds. No vault-identifying field:
 * the client supplies the vaultId (known from the live item) to decrypt.
 */
@Serializable
data class ItemVersion(
    val rev: Long,
    val blob: String,
    val formatVersion: Int,
    val archivedAt: Long,
)

@Serializable
data class ItemVersionsResponse(val itemId: String, val versions: List<ItemVersion>)

/**
 * Item undelete (feature): a tombstoned item the user can restore. A tombstone's blob is null, so
 * the name/preview lives in the item's last archived version (GET /items/{id}/versions). Restore
 * re-encrypts a chosen version and POSTs it to /items/{id}/restore (an ItemUpload body).
 */
@Serializable
data class DeletedItem(val itemId: String, val vaultId: String, val deletedAt: Long)

@Serializable
data class DeletedItemsResponse(val items: List<DeletedItem>)

@Serializable
data class ItemRestoreResponse(val rev: Long)

// ---- attachments (spec 02 §6) ----

/** Server bookkeeping for one encrypted attachment blob; filename + fileKey live inside item ciphertext. */
@Serializable
data class AttachmentMeta(
    val attachmentId: String,
    val itemId: String,
    val vaultId: String,
    val size: Long,
    val sha256: String,
    val createdAt: Long = 0,
)

// ---- server TOTP (spec 03 §2, break-glass hardening) ----

@Serializable
data class TotpSetupResponse(val secretBase32: String, val otpauthUri: String)

@Serializable
data class TotpCodeRequest(val code: String)

/** The optional POST /account/totp/setup body (spec 03 §2): `code` rotates an enrolled factor,
 *  a first enrollment proves the password by a signed reauth proof; `currentAuthKey` is never sent. */
@Serializable
data class TotpSetupRequest(val code: String? = null, @OptIn(ExperimentalSerializationApi::class) @EncodeDefault(EncodeDefault.Mode.NEVER) val currentAuthKey: String? = null)

@Serializable
data class TotpStatus(val enrolled: Boolean, val pendingSetup: Boolean)

// ---- account deletion (spec 03 §13; design docs/design/2026-11-10-account-deletion.md) ----

/**
 * One reason the server refuses to delete the caller's account (spec 03 §13). [kind]:
 *  - `shared_vault`: the caller owns [vaultId] and [others] other accounts still hold an active grant to it.
 *    Delete the vault or transfer its ownership (spec 03 §11), then retry.
 *  - `last_admin`: the caller is the instance's only active admin and [others] other accounts exist on it.
 * A client MUST treat a kind it does not know as a blocker it cannot explain: it shows it generically and never
 * offers to proceed past it.
 */
@Serializable
data class AccountDeleteBlocker(val kind: String, val vaultId: String? = null, val others: Int = 0)

/**
 * `GET /account/delete/preview`: what `POST /account/delete` would do right now. [deletedVaults] are deleted with the
 * account (its personal vault and every vault only it holds, a soft-deleted one included); [leftVaults] are other
 * people's vaults whose membership is dropped, as a leave would. [totpRequired]: the account has server TOTP enrolled,
 * so the deletion must carry the current code. A snapshot: the deletion re-checks everything inside its own tx.
 */
@Serializable
data class AccountDeletePreview(
    val blockers: List<AccountDeleteBlocker> = emptyList(),
    val deletedVaults: List<String> = emptyList(),
    val leftVaults: List<String> = emptyList(),
    val totpRequired: Boolean = false,
)

/**
 * `POST /account/delete`. [confirmEmail] is the address the human typed to confirm (compared trimmed and lowercased
 * with the account's), the fresh master-password proof is a signed reauth proof ([currentAuthKey] is never sent), [totp] the
 * current code when the account has server TOTP enrolled.
 */
@Serializable
data class AccountDeleteRequest(
    val confirmEmail: String,
    /** Ignored by the server since the signing sign-in (the proof is the `X-Andvari-Proof` header); a body that still carries it is refused `403 reauth_failed`. */
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER) val currentAuthKey: String? = null,
    val totp: String? = null,
)

@Serializable
data class AccountDeleteResponse(val deletedAt: Long)

/** The `409 account_delete_blocked` body: the house [ApiError] fields plus the blockers (additive, so a client that
 *  decodes only [ApiError] still reads the code). */
@Serializable
data class AccountDeleteBlockedError(val error: String, val message: String, val blockers: List<AccountDeleteBlocker>)

// ---- admin ----

@Serializable
data class AdminUserSummary(
    val userId: String,
    val email: String,
    val displayName: String,
    val isAdmin: Boolean,
    val status: String,
    val createdAt: Long,
    val deviceCount: Int,
    val escrowFingerprint: String?,
    // design §F.4 posture reconciliation: true iff the account holds a member_recovery row (its
    // self-service piece). Paired with escrowFingerprint (the admin backstop), it lets the Admin UI
    // distinguish "waived (intended)" from "no recovery / needs setup" and catch a policy flip.
    // Additive + defaulted so older clients ignore it and a rollback server that omits it is safe.
    val recoveryEnrolled: Boolean = false,
    // design §F.4 (2026-07-13): the invite's escrow posture persisted onto the user at register
    // ("required" | "waived"), so the Admin UI can tell an intended waiver (no backstop by design)
    // from a required-member whose escrow blob is missing (hostile policy flip / escrow deletion) —
    // recoveryEnrolled + escrowFingerprint alone cannot. Nullable: pre-v8 users have no stored
    // posture (⇒ "unknown", shown as legacy). Additive + defaulted (rollback-safe).
    val escrowPolicy: String? = null,
)

// design §F.2: escrowPolicy is the admin's per-invite recovery posture — "required" (default; org
// escrow backstop mandatory + fingerprint ceremony) or "waived" (per-member piece only, no admin
// backstop). Read SERVER-SIDE from the invite row at register, NEVER from the client body. Additive +
// defaulted so existing callers/rollback servers keep the safe "required" posture.
@Serializable
data class InviteRequest(
    val email: String,
    val isAdmin: Boolean = false,
    val ttlMinutes: Int? = null,
    val sendEmail: Boolean = false,
    val escrowPolicy: String = "required",
)

@Serializable
data class InviteResponse(val inviteToken: String, val email: String, val expiresAt: Long)

@Serializable
data class RecoveryUpload(
    val userId: String,
    val tempAuthKey: String,
    val tempWrappedUvk: String,
    val tempKdfSalt: String,
    val tempKdfParams: KdfParams,
)

/**
 * `GET /admin/users/{id}/escrow` (design §2.5): the sealed blob PLUS the account's identity file, which
 * the offline recovery CLI checks the escrowed key against (`--identity-file`). All server-supplied;
 * none of it is trusted without the out-of-band identity anchor. [legacySealed] is the previous blob
 * the server retains until a fleet drill passes on [sealed] (§8.4), null when there is none.
 */
@Serializable
data class AdminEscrowDownload(
    val userId: String,
    val sealed: String,
    val encryptedIdentitySeed: String,
    val identityPub: String,
    val legacySealed: String? = null,
    /** The account's stored genesis (`users.genesis`, base64url): the anchor's account ID comes from it (spec 04 §4 step 2). */
    val genesis: String? = null,
)

/** One account the offline fleet drill proved recoverable: [sealedSha256] = hex SHA-256 of the drilled blob bytes. */
@Serializable
data class EscrowDrillPass(val userId: String, val sealedSha256: String)

/** `POST /admin/escrow/drill` — the drill receipt the recovery CLI's `verify` prints (§8.4 drill hook). */
@Serializable
data class EscrowDrillReceipt(val passed: List<EscrowDrillPass>)

/** Which accounts had their retained legacy blob dropped, and which kept it (current blob not the drilled one). */
@Serializable
data class EscrowDrillResult(val dropped: List<String>, val kept: List<String>)

@Serializable
data class AdminDeviceSummary(
    val deviceId: String,
    val platform: String,
    val name: String,
    val clientVersion: String?,
    val createdAt: Long,
    val lastSeenAt: Long?,
    val revokedAt: Long?,
)

@Serializable
data class AdminStatus(
    val serverVersion: String,
    val serverTime: Long,
    val escrowConfigured: Boolean,
    val recoveryFingerprint: String,
    val breakGlassConfigured: Boolean,
    val lastPublicRequestAt: Long? = null,
    val userCount: Int,
    val itemCount: Int,
    val attachmentCount: Int,
    val attachmentBytes: Long,
    val dbBytes: Long,
    val totpEnrolledCount: Int,
    val downloadsManifest: Boolean,
    // cut 4: whether email-invite is fully configured (SMTP + a canonical private base URL that
    // round-trips the enroll-link codec). Drives the Admin "email this invite" checkbox (disabled
    // when false). Default false so older clients/servers deserialize cleanly.
    val emailConfigured: Boolean = false,
)

@Serializable
data class AuditEvent(
    val id: Long,
    val at: Long,
    val type: String,
    val userId: String?,
    val deviceId: String?,
    val ip: String?,
    val meta: String?,
)

@Serializable
data class ClientPolicy(
    val minVersion: Map<String, String> = emptyMap(),
    val kdfParams: KdfParams = KdfParams(),
    val autoLockSeconds: Int = 300,
    val clipboardClearSeconds: Int = 30,
    // THE durable-cache wire field (design 2026-07-15 §2.1, binding): the owner-decision term
    // "durableCacheAllowed" IS this field — no parallel field exists anywhere. Clients treat it
    // tighten-only: false ⇒ prohibition + wipe of the declaring origin's own namespace; true is
    // necessary but never sufficient (per-device consent still gates web/desktop persistence).
    val offlineCacheAllowed: Boolean = true,
    val sessionAccessTtlSeconds: Long = 3600,
    val sessionRefreshTtlDays: Long = 30,
    val recoveryFingerprint: String = "",
    val serverTime: Long = 0,
    // Attachment quotas (spec 02 §6) — plaintext byte limits, enforced server-side on ciphertext with overhead allowance.
    val attachmentMaxBytes: Long = 25L * 1024 * 1024,
    val itemAttachmentsMaxBytes: Long = 100L * 1024 * 1024,
    val userAttachmentsMaxBytes: Long = 1024L * 1024 * 1024,
    // ---- multi-tenant / endpoint-agnostic pivot (design 2026-07-15 §2.1/§2.2) ----
    // All additive + defaulted (the AdminStatus.emailConfigured precedent): an old server that omits
    // them and an old client that ignores them both degrade to today's behavior. Mirrors:
    // web/src/api/types.ts ClientPolicy, extension/src/api.ts ClientPolicyResponse.
    // §2.1 enum: "closed" | "invite-only" | "landing" | "open". Absent (old server) OR unknown value
    // (newer server) ⇒ clients treat as "invite-only": plain invite-gated enroll, never open-register
    // UI, no stranger nudge. Register success stays server-enforced (invite-ROW gate) either way.
    val signupMode: String = "invite-only",
    // §2.6: per-instance login-factor stance. A UI pre-prompt HINT only — the reactive server errors
    // (totp_required / public_login_requires_totp) stay authoritative and win over any declared value;
    // never gates a client-side protection (§2.3 trust table).
    val totpRequired: Boolean = false,
    // Decorative label — NEVER rendered as a verified identity, never shown in the trust gate (§2.3).
    val instanceName: String? = null,
    // Server-claimed own origin — a proxy-misconfig diagnostic and the server-side invite-minting
    // source only; never a client trust anchor (§2.3).
    val canonicalOrigin: String? = null,
    // Rendered as a raw https URL only (§2.3 R8 rule) — never as trusted branding.
    val selfHostDocsUrl: String? = null,
)

/** Single-use WS auth ticket (spec 03 §6): minted over authenticated REST, ~30 s TTL. */
@Serializable
data class WsTicketResponse(val ticket: String, val expiresInSeconds: Long)
