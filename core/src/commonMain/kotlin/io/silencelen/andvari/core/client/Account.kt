package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.crypto.Ad
import kotlin.concurrent.Volatile
import io.silencelen.andvari.core.crypto.AuthProof
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoException
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.Escrow
import io.silencelen.andvari.core.crypto.GrantVerdict
import io.silencelen.andvari.core.crypto.Hkdf
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.crypto.Keys
import io.silencelen.andvari.core.crypto.UsageKey
import io.silencelen.andvari.core.crypto.MemberRecovery
import io.silencelen.andvari.core.crypto.SharedGrant
import io.silencelen.andvari.core.crypto.SignedStatement
import io.silencelen.andvari.core.crypto.Statement
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.client.items.ItemCounter
import io.silencelen.andvari.core.model.AccountKeys
import io.silencelen.andvari.core.model.CreateVaultRequest
import io.silencelen.andvari.core.model.DeviceInfo
import io.silencelen.andvari.core.model.EscrowUpload
import io.silencelen.andvari.core.model.ItemUpload
import io.silencelen.andvari.core.model.ItemVersion
import io.silencelen.andvari.core.model.MemberRecoveryBlock
import io.silencelen.andvari.core.model.PersonalVaultUpload
import io.silencelen.andvari.core.model.PersonalWrap
import io.silencelen.andvari.core.model.RecoveryCommitRequest
import io.silencelen.andvari.core.model.RecoverySelfSetupRequest
import io.silencelen.andvari.core.model.RecoveryVerifyResponse
import io.silencelen.andvari.core.model.RegisterRequest
import io.silencelen.andvari.core.model.WireGrant
import io.silencelen.andvari.core.model.WireItem
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.KeepGeneratedSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * Spec 02 §3 unknown-field contract: JSON keys this client version does not know MUST be
 * preserved on rewrite (forward compatibility within a formatVersion). Every level of the
 * item document carries a decode-computed [extras] overlay; this wrapper splits the JSON
 * object into typed fields (delegated to the plugin-generated serializer) plus the
 * remainder, and re-merges on encode. Typed fields always win over a same-named extras
 * entry, judged against the generated DESCRIPTOR's element names — never the emitted
 * object — so encodeDefaults can never let a stale extras copy shadow a defaulted field.
 * JSON-only by design: item documents are (de)serialized solely by [Account] (the durable
 * cache and offline queue store ciphertext envelopes, never decoded docs).
 */
@OptIn(ExperimentalSerializationApi::class)
internal abstract class ExtrasOverlaySerializer<T>(
    private val delegate: KSerializer<T>,
    private val extrasOf: (T) -> Map<String, JsonElement>,
    private val withExtras: (T, Map<String, JsonElement>) -> T,
    /** Keys never read from the JSON nor written to it: dropped on decode, left out on encode. */
    private val reserved: Set<String> = emptySet(),
    /** A value that is never encoded: its encode throws. */
    private val unwritable: (T) -> Boolean = { false },
) : KSerializer<T> {
    override val descriptor: SerialDescriptor get() = delegate.descriptor
    private val known = delegate.descriptor.elementNames.toSet()

    override fun deserialize(decoder: Decoder): T {
        val jd = decoder as? JsonDecoder ?: throw SerializationException("item documents are JSON-only")
        val obj = jd.decodeJsonElement().jsonObject
        // Delegate only the known keys (a strict Json instance would throw on unknowns).
        val typed = jd.json.decodeFromJsonElement(delegate, JsonObject(obj.filterKeys { it in known }))
        val rest = obj.filterKeys { it !in known && it !in reserved }
        return if (rest.isEmpty()) typed else withExtras(typed, rest)
    }

    override fun serialize(encoder: Encoder, value: T) {
        val je = encoder as? JsonEncoder ?: throw SerializationException("item documents are JSON-only")
        if (unwritable(value)) throw SerializationException("a closed item document is never written")
        val emitted = je.json.encodeToJsonElement(delegate, value).jsonObject
        val rest = extrasOf(value).filterKeys { it !in known && it !in reserved }
        je.encodeJsonElement(JsonObject(emitted + rest))
    }
}

/** Item plaintext document (spec 02 §3) — shared client model. The [extras] overlays are
 *  @Transient so the mechanism never leaks a literal "extras" key into the wire format;
 *  `copy()` carries them, which is what keeps edits and conflict materialization lossless. */
@OptIn(ExperimentalSerializationApi::class)
@kotlinx.serialization.Serializable(with = LoginDataSerializer::class)
@KeepGeneratedSerializer
data class LoginData(
    val username: String? = null,
    val password: String? = null,
    val uris: List<String> = emptyList(),
    val totp: String? = null,
    val passwordHistory: List<PasswordHistoryEntry> = emptyList(),
    // The passkey of this login (spec 02 §3.3, spec 08). APPENDED LAST WITH A NULL DEFAULT, the
    // `dupeAck` precedent on [ItemDoc], so every positional and copy() writer stays as it was.
    // Never written while null: a login without a passkey seals to the same bytes as before the
    // field existed, so the server sees no size change until a login gains one.
    @EncodeDefault(EncodeDefault.Mode.NEVER) val passkey: PasskeyRecord? = null,
    @kotlinx.serialization.Transient val extras: Map<String, JsonElement> = emptyMap(),
)

/**
 * A WebAuthn credential held by a login (`login.passkey`, spec 02 §3.3). Typed so that an edit
 * of the login carries it, and with its own [extras] so unknown keys inside it survive a rewrite.
 * Read only from a value whose keys have the right JSON types ([ItemDocShape.passkeyProblem]);
 * any other value is no passkey and is kept unread ([LoginDataSerializer]). Values are not judged
 * here, so an [alg] or a [privateKey] this client cannot use leaves the passkey unusable.
 * [toString] leaves [privateKey] out so the key never reaches a log.
 */
@OptIn(ExperimentalSerializationApi::class)
@kotlinx.serialization.Serializable(with = PasskeyRecordSerializer::class)
@KeepGeneratedSerializer
data class PasskeyRecord(
    /** 16 random bytes, base64url without padding. */
    val credentialId: String,
    /** The relying party id as given at creation; compared exactly at every use. */
    val rpId: String,
    /** The site's own name for itself: shown, never trusted. */
    val rpName: String? = null,
    /** The site's id for the account, base64url without padding. */
    val userHandle: String,
    val userName: String,
    val userDisplayName: String? = null,
    /** The COSE algorithm; -7 (ES256) is the only one this client creates or signs with. */
    val alg: Long,
    /** The P-256 private key as PKCS#8 DER, base64url without padding. */
    val privateKey: String,
    /** Epoch ms, client clock, advisory. */
    val createdAt: Long,
    @kotlinx.serialization.Transient val extras: Map<String, JsonElement> = emptyMap(),
) {
    // The unknown keys are printed by name only: a later writer may put key material in one.
    override fun toString(): String =
        "PasskeyRecord(credentialId=$credentialId, rpId=$rpId, rpName=$rpName, userHandle=$userHandle, " +
            "userName=$userName, userDisplayName=$userDisplayName, alg=$alg, createdAt=$createdAt, extras=${extras.keys})"
}

@OptIn(ExperimentalSerializationApi::class)
@kotlinx.serialization.Serializable(with = PasswordHistoryEntrySerializer::class)
@KeepGeneratedSerializer
data class PasswordHistoryEntry(
    val password: String,
    val retiredAt: Long,
    @kotlinx.serialization.Transient val extras: Map<String, JsonElement> = emptyMap(),
)

/** Card fields (spec 02 §3, formatVersion 2) — all ciphertext inside the item envelope;
 *  the server sees only the plaintext formatVersion integer. Canonical stored forms
 *  (adapters derive display/fill variants): number digits-only, expMonth "01".."12",
 *  expYear 4-digit, securityCode 3-4 digits (storing it is an explicit per-card choice),
 *  brand visa|mastercard|amex|discover derived from the IIN at every save — display-only,
 *  never authored, so it can't go stale. */
@OptIn(ExperimentalSerializationApi::class)
@kotlinx.serialization.Serializable(with = CardDataSerializer::class)
@KeepGeneratedSerializer
data class CardData(
    val cardholderName: String? = null,
    val number: String? = null,
    val expMonth: String? = null,
    val expYear: String? = null,
    val securityCode: String? = null,
    val brand: String? = null,
    // G3 billing postal (design 2026-07-23-card-autofill-gated §G3 [X3-N1]): a TYPED optional
    // field, serializer-safe cross-version (ExtrasOverlaySerializer round-trips it; a pre-G3
    // 0.19.x client sees it as an unknown key and preserves it — NO formatVersion bump).
    // Alphanumeric internationally, so stored VERBATIM (never digits-only). Appended LAST with a
    // null default so every existing positional/copy() card writer stays bit-identical.
    val postalCode: String? = null,
    @kotlinx.serialization.Transient val extras: Map<String, JsonElement> = emptyMap(),
)

/** Mirrors the plaintext attachment entry (spec 02 §3) — the SECRET half of attachmentIds. */
@OptIn(ExperimentalSerializationApi::class)
@kotlinx.serialization.Serializable(with = AttachmentRefSerializer::class)
@KeepGeneratedSerializer
data class AttachmentRef(
    val id: String,
    val name: String,
    val size: Long,
    val fileKey: String,
    @kotlinx.serialization.Transient val extras: Map<String, JsonElement> = emptyMap(),
)

/**
 * The last recorded HUMAN verdict on whether a login still works (spec 02 §3, 2026-08-22) —
 * the Kotlin sibling of web's `ItemCheck` in `web/src/api/types.ts`.
 *
 * Doc-level for the same reason `dupeAck` is: the verdict is about the ITEM, not the viewer, so
 * one household member's confirmation quiets it for everyone.
 *
 * **[result] is an OPEN vocabulary and must never become an enum.** `ok`/`bad`/`gone`/`blocked`
 * are what ships today; a value this client does not recognize means "checked, verdict unknown"
 * and must degrade to a neutral row, NEVER a failing one ([Staleness.isFailing] is the one place
 * that decides). A future client's verdict cannot be allowed to turn this one red.
 *
 * **Times are client clocks: ADVISORY ONLY, never a security input** (spec 02 §1). In a shared
 * vault an [at] can arrive from another member's skewed — or hostile — device, so readers clamp
 * it to "now" rather than trusting it (see [Staleness.stalenessRows]).
 */
@OptIn(ExperimentalSerializationApi::class)
@kotlinx.serialization.Serializable(with = ItemCheckSerializer::class)
@KeepGeneratedSerializer
data class ItemCheck(
    /** When this verdict was recorded (epoch ms, client clock — advisory). */
    val at: Long,
    /** Open vocabulary; unknown values render as "checked" with no verdict styling. */
    val result: String,
    /** The most recent [at] whose result was "ok", carried forward across later non-ok verdicts
     *  so "last worked in March, failed in August" survives without an array. */
    val okAt: Long? = null,
    /** Snooze horizon: do not resurface in the staleness list before this. */
    val until: Long? = null,
    @kotlinx.serialization.Transient val extras: Map<String, JsonElement> = emptyMap(),
)

@OptIn(ExperimentalSerializationApi::class)
@kotlinx.serialization.Serializable(with = ItemDocSerializer::class)
@KeepGeneratedSerializer
data class ItemDoc(
    val type: String, // "login" | "note" | "card" — chosen at creation, never changes
    val name: String,
    val notes: String? = null,
    val favorite: Boolean = false,
    val login: LoginData? = null,
    val card: CardData? = null,
    val attachments: List<AttachmentRef> = emptyList(),
    // dupeAck + check (2026-08-23): promoted from the extras overlay to typed fields so the
    // native clients can read and write them without hand-parsing JsonElement at every call
    // site. APPENDED LAST WITH NULL DEFAULTS — the `postalCode` precedent above — so every
    // existing positional and copy() writer stays bit-identical. Both are additive doc-level
    // keys within fv1/fv2: NO formatVersion bump, and a client that predates them preserves
    // them as unknown keys exactly as it did before they were typed.
    /** Duplicate-checker acknowledgment: the cluster signature the user marked "not duplicates
     *  — keep both". A cluster is dismissed only while EVERY member carries the signature of
     *  the cluster as currently constituted, so any membership change resurfaces it. */
    val dupeAck: String? = null,
    /** Login verification ledger — see [ItemCheck]. */
    val check: ItemCheck? = null,
    @kotlinx.serialization.Transient val extras: Map<String, JsonElement> = emptyMap(),
)

@OptIn(ExperimentalSerializationApi::class)
private object LoginDataOverlay : ExtrasOverlaySerializer<LoginData>(LoginData.generatedSerializer(), LoginData::extras, { v, e -> v.copy(extras = e) })

/**
 * The login's overlay plus the reading of `login.passkey` (spec 02 §3.3). A value there that is
 * not a well-typed record ([ItemDocShape.passkeyProblem]) is no passkey: the typed decoder never
 * sees it, so it can never throw on it, and it is kept in [LoginData.extras] under `passkey`.
 * JSON null is no passkey and is not kept. On encode a typed passkey wins and is written once;
 * with none, a kept value that is still no well-typed record is written back as it was read. No
 * other entry of [LoginData.extras] with a known name is ever written, and neither is a
 * well-typed record found there, so a removed passkey cannot come back from a stale copy.
 */
@OptIn(ExperimentalSerializationApi::class)
internal object LoginDataSerializer : KSerializer<LoginData> {
    private const val PASSKEY = "passkey"
    override val descriptor: SerialDescriptor get() = LoginDataOverlay.descriptor

    private fun isKeptValue(e: JsonElement?): Boolean =
        e != null && e !is JsonNull && ItemDocShape.passkeyProblem(e) != null

    override fun deserialize(decoder: Decoder): LoginData {
        val jd = decoder as? JsonDecoder ?: throw SerializationException("item documents are JSON-only")
        val obj = jd.decodeJsonElement().jsonObject
        val value = obj[PASSKEY]
        if (!isKeptValue(value)) return jd.json.decodeFromJsonElement(LoginDataOverlay, obj)
        val typed = jd.json.decodeFromJsonElement(LoginDataOverlay, JsonObject(obj - PASSKEY))
        return typed.copy(extras = typed.extras + (PASSKEY to value!!))
    }

    override fun serialize(encoder: Encoder, value: LoginData) {
        val je = encoder as? JsonEncoder ?: throw SerializationException("item documents are JSON-only")
        val emitted = je.json.encodeToJsonElement(LoginDataOverlay, value).jsonObject
        val kept = value.extras[PASSKEY]
        val out = if (value.passkey == null && isKeptValue(kept)) JsonObject(emitted + (PASSKEY to kept!!)) else emitted
        je.encodeJsonElement(out)
    }
}

@OptIn(ExperimentalSerializationApi::class)
internal object PasskeyRecordSerializer : ExtrasOverlaySerializer<PasskeyRecord>(PasskeyRecord.generatedSerializer(), PasskeyRecord::extras, { v, e -> v.copy(extras = e) })

@OptIn(ExperimentalSerializationApi::class)
internal object PasswordHistoryEntrySerializer : ExtrasOverlaySerializer<PasswordHistoryEntry>(PasswordHistoryEntry.generatedSerializer(), PasswordHistoryEntry::extras, { v, e -> v.copy(extras = e) })

@OptIn(ExperimentalSerializationApi::class)
internal object CardDataSerializer : ExtrasOverlaySerializer<CardData>(CardData.generatedSerializer(), CardData::extras, { v, e -> v.copy(extras = e) })

@OptIn(ExperimentalSerializationApi::class)
internal object AttachmentRefSerializer : ExtrasOverlaySerializer<AttachmentRef>(AttachmentRef.generatedSerializer(), AttachmentRef::extras, { v, e -> v.copy(extras = e) })

@OptIn(ExperimentalSerializationApi::class)
internal object ItemCheckSerializer : ExtrasOverlaySerializer<ItemCheck>(ItemCheck.generatedSerializer(), ItemCheck::extras, { v, e -> v.copy(extras = e) })

@OptIn(ExperimentalSerializationApi::class)
/**
 * The item document: a plaintext never makes a document closed, so the closed form's key and the web editor's kept key
 * are dropped from every plaintext read ([ItemClosed.RESERVED]); a closed form is never written, and neither key is.
 */
internal object ItemDocSerializer : ExtrasOverlaySerializer<ItemDoc>(
    ItemDoc.generatedSerializer(), ItemDoc::extras, { v, e -> v.copy(extras = e) },
    reserved = ItemClosed.RESERVED, unwritable = { ItemClosed.isClosed(it) },
)

/**
 * The result of [Account.enroll]: the one-shot [RegisterRequest], the unlocked [Account], and the
 * SHOWN-ONCE [recoverySecret] — the raw 32 CSPRNG bytes of the member's self-service recovery piece
 * (design 2026-07-12 §F.6/§F.7). The UI displays [recoverySecret] once (via
 * [io.silencelen.andvari.core.crypto.MemberRecovery.displayForm]) for the member to save, gates
 * account use behind an un-skippable type-it-back confirm
 * ([io.silencelen.andvari.core.crypto.MemberRecovery.confirmMatches]), then DROPS it — it is never
 * persisted or logged. Destructures as `(request, account)` so existing call sites are unchanged;
 * the secret is [component3].
 */
class EnrollResult(val request: RegisterRequest, val account: Account, val recoverySecret: ByteArray) {
    operator fun component1(): RegisterRequest = request
    operator fun component2(): Account = account
    operator fun component3(): ByteArray = recoverySecret
}

/**
 * The result of [Account.setupMemberRecovery]: the [RecoverySelfSetupRequest] to PUT and the same
 * SHOWN-ONCE [recoverySecret] discipline as [EnrollResult] (design §F.6/§F.7).
 */
class SelfSetupResult(val request: RecoverySelfSetupRequest, val recoverySecret: ByteArray)

/**
 * Audit H67 (spec 01 §4, spec 02 §2): the server-supplied `wrappedUvk` is not a well-formed
 * envelope AT ALL — it is not valid base64url, or its public header says "too short" / an
 * envelope version or AEAD alg this build does not know. TWIN of web
 * `web/src/vault/account.ts` `VaultKeyDamagedError` and of the extension's `keys_damaged`
 * unlock code; the sentence lives once per canon ([HouseholdCopy.ACCOUNT_KEYS_DAMAGED]).
 *
 * WHY THIS IS A SEPARATE TYPE, at length, because the whole point is that it must never be
 * relabelled: only the AEAD tag failure at the end of an envelope open is genuinely
 * indistinguishable from a wrong master password — it is precisely what a wrong password
 * produces. The four structural refusals (undecodable base64url, too short,
 * unknown envelope version, unknown AEAD alg) are decided from the blob's PUBLIC header,
 * BEFORE the wrap key is used, so no password could ever have made them pass. Folding them
 * into "Wrong email or master password" (which every client did before this row) tells a
 * household member whose account row was corrupted by a partial DB restore — or who is on an
 * old build that a newer server just fed a v2 envelope — to reset a password that works, and
 * then to burn their recovery secret when the reset does not help. Deliberately NOT a
 * [CryptoException] (the [KdfPolicyViolationException] precedent, and web's
 * `IdentityMismatchError`): every unlock ladder maps a plain CryptoException to
 * "wrong master password", so being outside that type is what makes the collapse structurally
 * impossible rather than merely un-coded-for today.
 *
 * It is TERMINAL, not retryable: the same blob fails identically forever, so the copy must not
 * invite a retry — it points at the two things that can actually help (an admin, a backup).
 */
class VaultKeyDamagedException(message: String, cause: Throwable? = null) :
    Exception("account key material is unreadable: $message", cause)

/**
 * A grant row carries OUR UVK wrap (`wrappedVk`) for a vault, and it does not open: it fails a
 * structural check or its AEAD tag (security review 2026-10, root cause A §3.1; the spec 01 §4
 * classification extended to VK wraps). By the time a grant is applied the UVK has already
 * proven itself on the account-key blobs, so an AEAD failure here cannot mean "wrong password";
 * it is a damaged or substituted row, and the vault shows as "key unreadable — tell your admin".
 *
 * Deliberately NOT a [CryptoException], and deliberately terminal: the one thing the client must
 * not do is fall back to a `sealedVk` on the same row, because a seal is `crypto_box_seal` to our
 * PUBLIC key and the server can mint one around a key it chose. Web twin: `VaultGrantKeyUnreadableError`.
 */
class VaultGrantKeyUnreadableException(val vaultId: String, reason: String, cause: Throwable? = null) :
    Exception("vault key for $vaultId is unreadable ($reason)", cause)

/**
 * INV-WRITE-KEY (security review 2026-10, root cause A §5.1, §8.2; branch A6): this vault's key came ONLY from
 * a v1 `sealedVk`, which anyone holding our public key (the server included) can mint, and nobody has vouched
 * for it yet: no verified v2 grant, no pre-upgrade evidence, no human "Accept". It is readable, but nothing is
 * ever sealed under it. Deliberately NOT a [CryptoException]: the save ladders read a CryptoException as "wrong
 * master password" ([HouseholdCopy.forSaveError]); this one has its own copy.
 */
class VaultKeyNotVerifiedException(val vaultId: String) :
    Exception("the key for vault $vaultId is not verified yet (legacy grant): review the vault before writing to it")

/**
 * This [Account] was wiped ([Account.wipe]): the session that held it ended and its keys are zeros. Every
 * method that seals under a key, signs, or hands key material out throws this instead of running, so an
 * operation still in flight when the session ended can never produce a ciphertext, a wrap or a signature
 * from a zeroed key. Deliberately NOT a [CryptoException]: the save ladders read that as "wrong master
 * password", and nothing about the password is wrong.
 */
class AccountWipedException : io.silencelen.andvari.core.crypto.KeysGoneException("the session ended and this account's keys were wiped")

/**
 * An enrolment or re-seal on the older line for an invite that requires a recovery copy (or a re-seal of one): this
 * line seals no copy any more, since a copy is only ever the hybrid seal to both recovery keys. Refused before any key
 * is made or anything is sent; the invite is taken by the onboarding path instead.
 */
class RequiredInviteOldLineException : Exception("required_invite_old_line: this path seals no recovery copy")

/** §1.6: a v2 grant from a sender this account has not pinned (or whose pin is not current on this device). The
 *  vault is NOT adopted; [fromUserId] is unverified routing data naming whom to verify. */
data class PendingGrant(val vaultId: String, val fromUserId: String, val grantIdB64: String)

/**
 * An unlocked account — the Kotlin sibling of web/src/vault/account.ts. Holds the
 * in-memory UVK + personal vault key and performs item AEAD (AD-bound to
 * userId/vaultId/itemId, spec 02 §2). Nothing here is persisted in the clear.
 * Native clients (Android/desktop) and the JVM tests share this exact logic.
 */
class Account private constructor(
    private val crypto: CryptoProvider,
    val userId: String,
    private val uvk: ByteArray,
    val identityPub: ByteArray,
    private val identityPriv: ByteArray,
    /**
     * The JOINT Ed25519 signing key (security review 2026-10, root cause A §1.1):
     * `crypto_sign_seed_keypair` over the same identity seed, so `ed25519PkToCurve25519(signPub) ==
     * identityPub` and no fingerprint changes. Derived at enrol/unlock from the UVK-sealed seed, held
     * in memory for the session exactly like [identityPriv], never persisted or sent anywhere.
     */
    val signPub: ByteArray,
    private val signSecret: ByteArray,
    personalVaultId: String,
    private val vaultKeys: MutableMap<String, ByteArray>,
    private val vaultRoles: MutableMap<String, String> = mutableMapOf(),
) {
    // ---- wipe (spec 01 §8: keys live in memory only, and they end with the session) ----

    /** Guards the key fields against [wipe]: whatever seals under them, signs with them or copies them out reads
     *  them under this lock, so nothing can run on a half-zeroed key. */
    private val keyLock = SynchronizedObject()

    @Volatile
    private var wiped = false

    /** Whether [wipe] has run: this account's keys are zeros and it seals nothing more. */
    val isWiped: Boolean get() = wiped

    /**
     * The refusal of a use that only READS a key (an open, a comparison, a hash of a held key): once
     * wiped, the key is zeros, and an open under it would fail as if the data were damaged or the password wrong, or a
     * hash of it would be taken for the key. It answers as the lock it is instead. Not under the lock: a wipe that lands
     * after this check is still met by the shared floor at the open itself.
     */
    private fun refuseIfWiped() {
        if (wiped) throw AccountWipedException()
    }

    /** Runs [block] with the keys held against [wipe], and refuses once they are wiped. Never nested. */
    private inline fun <T> withKeys(block: () -> T): T = synchronized(keyLock) {
        if (wiped) throw AccountWipedException()
        block()
    }

    /**
     * Zero every key this account holds: the UVK, the identity and signing secrets and the vault keys. The
     * session layer calls it when the session that held the account ends, once its transport has closed, and
     * on an unlock that built an account it never bound. Idempotent; never throws.
     *
     * After it, the methods that seal, sign or copy key material out throw [AccountWipedException]; one that was
     * already running finishes first, on whole keys. Every use that only reads a key refuses the same way:
     * an item, a grant row, a personal wrap, the account state, a vault's meta or name, the usage ledger, the
     * password proof against the UVK, and a held key's tag. The shared floor stays behind them for a wipe that lands
     * between the check and the open.
     */
    fun wipe() {
        synchronized(keyLock) {
            if (wiped) return
            wiped = true
            uvk.fill(0)
            identityPriv.fill(0)
            signSecret.fill(0)
            // Every writer of the map holds this lock too ([putVaultKey], [dropVaultKey]), so this sees every key, and
            // none lands after it.
            for (vk in vaultKeys.values) vk.fill(0)
        }
    }

    /** Hold [vk] as [vaultId]'s key, under the lock [wipe] takes: after a wipe nothing is held, and [vk] is zeroed. */
    private fun putVaultKey(vaultId: String, vk: ByteArray) {
        synchronized(keyLock) {
            if (wiped) {
                vk.fill(0)
                return
            }
            vaultKeys[vaultId] = vk
        }
    }

    /** Drop [vaultId]'s key, under the lock [wipe] takes. */
    private fun dropVaultKey(vaultId: String) {
        synchronized(keyLock) { vaultKeys.remove(vaultId) }
    }

    /**
     * The personal vault (security review 2026-10, root cause A §4): the vault named by
     * `AccountKeys.personalWrap`, which only this user's UVK can mint ([applyPersonalWrap]), or the
     * vault the human chose ([SyncEngine.designatePersonalVault]). Empty means "no personal vault": no
     * default save destination, no usage ledger. NEVER set from a server `type` label or `role`, and
     * never from an automatic pick: without a wrap the human chooses (review H-1).
     */
    var personalVaultId: String = personalVaultId
        private set

    /** Where [personalVaultId] came from (root cause A §4.3, §8.5). */
    enum class PersonalStatus {
        /** A served `personalWrap` opened under our UVK and names [personalVaultId]. */
        CONFIRMED,

        /**
         * ANOMALY (A5 review H-1): the server served no wrap, but this device had already seen one and kept
         * it (UVK-sealed, so caching it is safe). [personalVaultId] comes from that cached wrap; the
         * migration question is NOT re-asked and no label is consulted.
         */
        WITHHELD,

        /** No wrap served and none ever seen here: the human must choose. [personalVaultId] is empty. */
        ABSENT,

        /** A wrap was served and it does NOT open, and this device had none of its own: an anomaly.
         *  [personalVaultId] is empty, and only a re-designation (password reauth) can replace it. */
        UNREADABLE,

        /**
         * ANOMALY (A5 re-review L-1): a wrap was served and it does NOT open, but this device holds a cached wrap
         * that does. The cached wrap stays in force ([personalVaultId] comes from it); junk from the server
         * never discards a valid local copy. A re-designation (password reauth) repairs the server's copy.
         */
        UNREADABLE_CACHED,

        /**
         * A served wrap OPENS but names a different vault than the one this device cached (A5 re-review M-2,
         * L-2): a re-designation on another device, or the server replaying an older wrap. The device does NOT
         * switch: [personalVaultId] stays the cached vault until the human confirms the change
         * ([acceptPersonalChange]) or re-designates the current one. [pendingPersonalChange] holds the served wrap.
         */
        CHANGED,

        /**
         * A served wrap OPENS, but NOTHING on this device vouches for it (security review 2026-10, branch A9, M-2):
         * no cached wrap, and the account state carries no designation, or one for another vault
         * ([proposedAgainstDesignation]). The server keeps every wrap this account ever minted and chooses which to
         * serve, so on a fresh device a superseded wrap for a co-held vault would otherwise be adopted silently and
         * every default save would land where co-holders read it. Nothing is in force ([personalVaultId] is empty:
         * no default destination), [pendingPersonalChange] holds the served wrap, and only the human's confirmation
         * ([acceptPersonalChange], after its co-holders were shown) or a reauthed re-designation resolves it.
         */
        PROPOSED,
    }

    var personalStatus: PersonalStatus = PersonalStatus.ABSENT
        private set

    /** Vaults whose key opened from a UVK wrap of OURS (our own grant row's `wrappedVk`, or the
     *  personal wrap), never from a seal: the only vaults a personal wrap may be minted for (§4.3). */
    internal val uvkWrappedVaults: MutableSet<String> = mutableSetOf()

    /**
     * Vaults whose VK arrived by MEMBER grant (`sealedVk`) rather than wrapped under our own
     * UVK — see [keyArrivedByMemberGrant]. In-memory only, like the keys it annotates, and
     * rebuilt from the persisted grant rows on every hydrate (spec 03 §4 makes cold start
     * replay them anyway), so it cannot go stale across a restart.
     */
    private val memberGrantedVaults: MutableSet<String> = mutableSetOf()

    /**
     * Vaults whose grant row carried a seal that opened to a DIFFERENT key than the one we hold
     * from our own UVK wrap: the "vault key mismatch" anomaly (root cause A §3.1). The wrapped key
     * was kept and the seal refused; this records only that the server served a second key.
     * Rebuilt from the persisted rows on every hydrate, like [memberGrantedVaults].
     */
    private val vkMismatchVaults: MutableSet<String> = mutableSetOf()

    /** Vaults whose UVK wrap is present but does not open ("key unreadable — tell your admin"). */
    private val unreadableKeyVaults: MutableSet<String> = mutableSetOf()

    /** Where a held vault key came from (root cause A §3.1 precedence), recorded when it is adopted. */
    enum class KeySource {
        /** `AccountKeys.personalWrap`, under our UVK with the `vk-personal` AD (rule 1). */
        PERSONAL_WRAP,

        /** Our own UVK wrap on our grant row: owner wrap, transfer wrap, member self-wrap (rule 2). */
        UVK_WRAP,

        /** A v2 grant verified per §1.4 against our PIN for the sender it names (rule 3). */
        SIGNED_GRANT,

        /** A v1 `sealedVk` (rule 4): legacy-read-only until frozen or confirmed ([authorizeLegacyKey]). */
        LEGACY_SEAL,
    }

    private val keySources: MutableMap<String, KeySource> = mutableMapOf()

    /** For keys adopted from a verified v2 grant: the userId the VERIFIED statement names as sender. */
    private val signedGrantFrom: MutableMap<String, String> = mutableMapOf()

    /**
     * Per-vault held-key memory (security review 2026-10, root cause A, branch A7; closes A6 residual R15(g) on any
     * device that held the vault): vaultId → SHA-256 (hex) of the FIRST key this device adopted for that vault, by
     * any rule (personal-wrap installs aside). No step of root cause A re-keys a vault (design §8.7), so a shared
     * vault's key never legitimately changes; a later, different key is the vk_mismatch anomaly through
     * [vouchGate], exactly like a §8.2 vouch. The host persists it beside the vouches ([heldKeyTagsSnapshot],
     * [rememberHeldKey]) and it is dropped with the vault ([removeVault]). Unlike a vouch it vouches for nothing:
     * it never lifts a legacy key's read-only state and never makes a seal key acceptable on its own.
     */
    private val heldKeyTags: MutableMap<String, String> = mutableMapOf()

    /** Restore a persisted held-key tag (the host's durable record wins over an in-memory one). */
    fun rememberHeldKey(vaultId: String, tag: String) {
        if (Regex("^[0-9a-f]{64}$").matches(tag)) heldKeyTags[vaultId] = tag
    }

    /** The held-key tags to persist. */
    fun heldKeyTagsSnapshot(): Map<String, String> = heldKeyTags.toMap()

    /**
     * Record the tag of a key just adopted for [vaultId] from a TRUSTED source (A7 review LOW-1): our own UVK wrap, a
     * verified v2 grant, a vouched legacy key, or a vault this device created. An unvouched read-only v1 seal is
     * server-mintable and records nothing (its vouch, if the human or the freeze gives one, records it then). No-op
     * when a tag is recorded or the key contradicts the gate.
     */
    private fun recordHeldKey(vaultId: String, vk: ByteArray, source: KeySource) {
        val trusted = when (source) {
            KeySource.UVK_WRAP, KeySource.SIGNED_GRANT -> true
            KeySource.LEGACY_SEAL, KeySource.PERSONAL_WRAP -> false
        }
        if (!trusted || heldKeyTags.containsKey(vaultId) || vouchGate(vaultId, vk) == VouchGate.MISMATCH) return
        heldKeyTags[vaultId] = tagOf(vk)
    }

    private fun tagOf(vk: ByteArray): String {
        // Item 5: a held key's tag after a wipe is the tag of zeros, which the vouch gate would read as another key and
        // [authorizeLegacyKey] would persist as a vouch.
        refuseIfWiped()
        return Bytes.toHexLower(crypto.sha256(vk))
    }

    /** The result of [vouchGate]. */
    enum class VouchGate { NO_VOUCH, OK, MISMATCH }

    /**
     * THE vouch gate (A6 re-review: one rule, every key-source path). While this device holds a §8.2 vouch
     * for [vaultId], a [key] whose SHA-256 differs from the vouch tag is MISMATCH: it is never adopted writable,
     * never promoted, never self-wrapped, owner-wrapped, signed onward or transferred, and never offered for
     * "Accept anyway". The only path that still USES such a key is rule 2 (our own UVK wrap is canonical, A1), and
     * it is flagged vk_mismatch. Every key-source decision in this class routes through here.
     */
    fun vouchGate(vaultId: String, key: ByteArray?): VouchGate {
        // A7: the held-key tag is this device's memory of the vault's key; a key from a v1 seal is no longer vouched for.
        val h = heldKeyTags[vaultId] ?: return VouchGate.NO_VOUCH
        val t = key?.let { tagOf(it) } ?: return VouchGate.MISMATCH
        if (h != t) return VouchGate.MISMATCH
        return VouchGate.OK
    }

    /** True when the key HELD for [vaultId] contradicts this device's vouch for it. */
    fun heldKeyContradictsVouch(vaultId: String): Boolean =
        vaultKeys.containsKey(vaultId) && vouchGate(vaultId, vaultKeys[vaultId]) == VouchGate.MISMATCH

    /** SHA-256 (hex) of the held key for [vaultId]: what a host persists beside a §8.2 vouch. Null when not held. */
    fun legacyKeyTag(vaultId: String): String? = vaultKeys[vaultId]?.let { tagOf(it) }

    /** §1.6 pending invitations, by vaultId (rebuilt from the cached rows on every hydrate). */
    private val pendingGrants: LinkedHashMap<String, PendingGrant> = LinkedHashMap()

    /** §1.4 anomaly verdicts by vaultId (display only; nothing was adopted). */
    private val grantAnomalies: MutableMap<String, GrantVerdict> = mutableMapOf()

    companion object {
        /** The MAC in front of a local record ([sealLocalRecord]): HMAC-SHA-256. */
        const val LOCAL_RECORD_MAC_BYTES = 32

        /** Highest item formatVersion this client can decrypt (spec 02 §3 fail-closed). */
        const val ITEM_FORMAT_VERSION = 2

        /**
         * Lowest formatVersion a doc may seal at (spec 02 §3): card-bearing docs 2,
         * logins/notes 1. The floor is the one plaintext signal a zero-knowledge server
         * gets — it turns a pre-card client's rewrite (a plain decode silently drops the
         * unknown `card` key) into a server-refused fv downgrade instead of silent loss,
         * while fv1 docs stay fully readable on every fielded client.
         */
        fun docFloor(doc: ItemDoc): Int = if (doc.card != null || doc.type == "card") 2 else 1

        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        // platform must match the AndvariApi wire tag ("android" | "windows" | "linux") so
        // device rows and audit entries agree with the minVersion gate's view of the client.
        fun deviceInfo(name: String, platform: String = "android"): DeviceInfo = DeviceInfo(platform, name)

        /** 2^53 − 1 = JS Number.MAX_SAFE_INTEGER — the [parseMetaV] ceiling (see below). */
        const val METAV_MAX: Long = 9007199254740991L

        /**
         * spec 02 §4 metaV parse — the ONE rule every client applies ([SyncEngine.metaV],
         * [buildRenameMeta], and the web twins store.ts metaVOf + account.ts buildRenameMeta).
         * [content] is the RAW JSON *number* token; callers reject a string-typed primitive FIRST
         * ("2" is not a counter). It counts iff it parses to a finite, integral, non-negative Double
         * ≤ [METAV_MAX] → its Long value; else 0. This matches web MATHEMATICALLY: web reads the
         * JSON.parse'd number under Number.isSafeInteger, so `2.0`→2, `2e3`→2000, and a >2^63 literal
         * (e.g. 99999999999999999999, which overflows the safe-integer ceiling) → 0 on BOTH. Closes
         * the fleet fork where the old raw-token toLongOrNull read those three as 0 on Kotlin while
         * web read their numeric value — a divergence in exactly this adversarial anti-replay guard.
         */
        fun parseMetaV(content: String): Long {
            val d = content.toDoubleOrNull() ?: return 0L
            if (!d.isFinite() || d < 0.0 || d > METAV_MAX.toDouble() || d != kotlin.math.floor(d)) return 0L
            return d.toLong()
        }

        /**
         * Derive the legacy login authKey. No app sends it: only the command-line upgrade of a legacy account does (spec 03 §2.2).
         *
         * ZEROIZATION (audit H80, spec 01 §2 "MK never leaves the KDF step"): MK and the derived
         * authKey are dead the moment the base64 string exists, and are `fill(0)`-ed in a
         * `finally` — the same discipline the backup path already applies to MKx/exportKey
         * (spec 07 §2.3, [Backup]). Best-effort by nature (the JVM may have copied the arrays,
         * and the caller holds the encoded string), but it takes the MK — from which the login
         * credential AND the UVK wrap key re-derive — off the heap for a heap dump or swap page
         * instead of leaving it until GC. Every MK-derivation site in this class does the same:
         * [enroll], [unlock], [recover], and the identity seed in [unlockFromUvk].
         *
         * PRE-SESSION ONLY (security review 2026-10, branch A9, M-1): this is the sign-in derivation over the
         * prelogin values, where no session salt exists yet. It still applies the KDF floor/ceiling fence
         * ([KdfUpgrade.requireServerKdfParams], spec 05 T1) so no caller can derive under weakened params.
         * Every IN-SESSION password proof (a reauth, TOTP enrolment, the KDF re-key, a re-designation)
         * goes through [reauthAuthKey], which also refuses any salt but the session's; a tripwire test
         * (ApiReview2Test) fails the build when product code calls this one anywhere else.
         */
        fun deriveAuthKey(password: String, kdfSaltB64: String, params: KdfParams, crypto: CryptoProvider = createCryptoProvider()): String {
            KdfUpgrade.requireServerKdfParams(params)
            val mk = Keys.masterKey(crypto, password, Bytes.fromB64(kdfSaltB64), params)
            try {
                val authKey = Keys.authKey(crypto, mk)
                try {
                    return Bytes.toB64(authKey)
                } finally {
                    authKey.fill(0)
                }
            } finally {
                mk.fill(0)
            }
        }

        /**
         * Enrollment (design 2026-07-12 §F.4): generate all keys, ALWAYS mint the per-member
         * self-service recovery piece, CONDITIONALLY seal org escrow, and return the one-shot
         * register request plus the SHOWN-ONCE recovery secret.
         *
         * This line seals no recovery copy (spec 04 section 4): [recoveryPublicKey] and [recoveryFingerprint] must be
         * null (a `waived` invite); a non-null one is refused with [RequiredInviteOldLineException] before any key is
         * made. The member-recovery piece is MANDATORY regardless.
         *
         * Returns [EnrollResult] — `(request, account)` destructures as before; [EnrollResult.recoverySecret]
         * is the raw 32 bytes the UI must show ONCE and then drop.
         */
        fun enroll(
            inviteToken: String,
            email: String,
            displayName: String,
            password: String,
            params: KdfParams,
            recoveryPublicKey: ByteArray?,
            recoveryFingerprint: String?,
            deviceName: String,
            crypto: CryptoProvider = createCryptoProvider(),
            // Must match the AndvariApi wire tag ("android" | "windows" | "linux") — the [deviceInfo]
            // invariant — so the device row + audit entry agree with the X-Andvari-Client header this
            // session sends. Defaulted for source compat; desktop passes desktopPlatform(). Appended
            // LAST so every existing positional caller keeps compiling.
            platform: String = "android",
        ): EnrollResult {
            // The older line seals no recovery copy any more (spec 04 section 4): an invite that requires one is refused
            // here, before any key is made or anything is sent. The copy is made by the onboarding path, to both keys.
            if (recoveryPublicKey != null || recoveryFingerprint != null) throw RequiredInviteOldLineException()
            val userId = uuid(crypto)
            val personalVaultId = uuid(crypto)
            val kdfSalt = crypto.randomBytes(KdfParams.SALT_BYTES)
            // ZEROIZATION (audit H80; see [deriveAuthKey]): MK lives only long enough to split
            // into its two purposes (spec 01 §2 "MK never leaves the KDF step"); wrapKey, the sign
            // key's secret half and the raw identity seed die once the request carries their
            // encoded/sealed forms. The UVK and VK are NOT wiped — the returned [Account] owns them.
            val mk = Keys.masterKey(crypto, password, kdfSalt, params)
            val (wrapKey, authSign) = try {
                Keys.wrapKey(crypto, mk) to Keys.authSignKeypair(crypto, mk)
            } finally {
                mk.fill(0)
            }

            val uvk = crypto.randomBytes(32)
            val identitySeed = crypto.randomBytes(32)
            // The joint signing secret embeds the seed: if anything below throws before the Account
            // takes ownership of it, it is wiped with the seed.
            var signingForCleanup: ByteArray? = null
            try {
                // Spec 01 §2: the password's new sign key signs a fixed local message and is verified before the
                // register that stores its public half; a key that fails stops the enrolment with nothing sent.
                if (!AuthProof.selfCheck(crypto, authSign)) throw CryptoException("the password's sign key failed its self-check")
                val identity = crypto.boxKeypairFromSeed(identitySeed)
                val signing = crypto.signKeypairFromSeed(identitySeed)
                signingForCleanup = signing.privateKey
                val vk = crypto.randomBytes(32)

                // Per-member self-service recovery piece — MANDATORY for every new account (§F.4). The
                // 256-bit recoverySecret is GENERATED (never user input) and returned to be SHOWN ONCE.
                val recovery = MemberRecovery.generate(crypto, userId, uvk)
                // The kit's sign key passes the same self-check before its public half is registered.
                val recoverySignPub = MemberRecovery.checkedSignPubB64(crypto, recovery.recoverySecret) ?: run {
                    recovery.recoverySecret.fill(0)
                    throw CryptoException("the kit's sign key failed its self-check")
                }

                val req = RegisterRequest(
                    inviteToken = inviteToken,
                    userId = userId,
                    email = email,
                    displayName = displayName,
                    kdfSalt = Bytes.toB64(kdfSalt),
                    kdfParams = params,
                    wrappedUvk = Envelope.sealB64(crypto, wrapKey, uvk, Ad.uvk(userId)),
                    identityPub = Bytes.toB64(identity.publicKey),
                    encryptedIdentitySeed = Envelope.sealB64(crypto, uvk, identitySeed, Ad.idkey(userId)),
                    escrow = null,
                    memberRecovery = MemberRecoveryBlock(recovery.recoveryWrappedUvk, recoverySignPub = recoverySignPub),
                    personalVault = PersonalVaultUpload(
                        vaultId = personalVaultId,
                        wrappedVk = Envelope.sealB64(crypto, uvk, vk, Ad.vk(personalVaultId, userId)),
                        metaBlob = Envelope.sealB64(crypto, vk, """{"name":"Personal"}""".encodeToByteArray(), Ad.vaultMeta(personalVaultId)),
                    ),
                    device = DeviceInfo(platform, deviceName),
                    // Root cause A §4.1: "personal" is this UVK-authenticated wrap from day one.
                    personalWrap = PersonalWrap(personalVaultId, Envelope.sealB64(crypto, uvk, vk, Ad.vkPersonal(personalVaultId, userId))),
                    authPub = Bytes.toB64(authSign.publicKey),
                )
                val account = Account(
                    crypto, userId, uvk, identity.publicKey, identity.privateKey, signing.publicKey, signing.privateKey, personalVaultId,
                    mutableMapOf(personalVaultId to vk), mutableMapOf(personalVaultId to "owner"),
                )
                account.personalStatus = PersonalStatus.CONFIRMED
                account.personalWrap = req.personalWrap
                account.personalWrapMintedHere = true // A9 (M-2): the registering device designates it at its first sync
                account.uvkWrappedVaults.add(personalVaultId)
                account.sessionKdfSalt = req.kdfSalt // A6b review LOW-3
                signingForCleanup = null // owned by the returned Account now
                return EnrollResult(req, account, recovery.recoverySecret)
            } finally {
                signingForCleanup?.fill(0)
                wrapKey.fill(0)
                authSign.privateKey.fill(0)
                identitySeed.fill(0)
            }
        }

        /**
         * Self-service account recovery (design §F.3, client half of `POST /recovery/self/commit`).
         * Opens the SAME UVK from the recovery piece, routes it through the shared unlock tail so the
         * spec 01 §5 identity-pubkey HARD-FAIL fires (a server that substituted an identity key is
         * caught BEFORE commit), then derives fresh {kdfSalt, authKey, wrapKey} from [newPassword] and
         * re-wraps the UVK — producing the commit body. It MUST NOT regenerate UVK / identitySeed /
         * identityPub: the new `newWrappedUvk` wraps the invariant UVK, so both the org-escrow and
         * member-recovery blobs stay valid. A wrong secret / hostile blob fails closed (AEAD tag).
         */
        fun recover(
            recoverySecret: ByteArray,
            verifyResponse: RecoveryVerifyResponse,
            newPassword: String,
            newParams: KdfParams = KdfParams.DEFAULT,
            crypto: CryptoProvider = createCryptoProvider(),
        ): RecoveryCommitRequest {
            val userId = verifyResponse.userId
            // 1. Recover the SAME UVK (fail-closed: wrong secret / wrong-or-tampered blob → AEAD tag fail).
            val uvk = MemberRecovery.openUvk(crypto, recoverySecret, verifyResponse.recoveryWrappedUvk, userId)
            // Spec 01 §8 rule 4: a recovery copy that opens to a key of zeros recovers nothing. It fails closed as a copy
            // that does not open, here, before anything is opened or sealed under it.
            if (io.silencelen.andvari.core.crypto.KeyFloor.allZero(uvk)) throw CryptoException("the recovery copy opens to an all-zero key")

            // 2. Route through the SHARED unlock tail purely for its identity-pubkey hard-fail (§F.8):
            //    it opens encryptedIdentitySeed under the recovered UVK and refuses if the seed-derived
            //    pubkey ≠ verifyResponse.identityPub (possible server compromise). Only those two fields
            //    are consulted, so the other AccountKeys slots are unused placeholders here.
            unlockFromUvk(
                userId,
                uvk,
                AccountKeys(
                    kdfSalt = "",
                    kdfParams = newParams,
                    wrappedUvk = "",
                    encryptedIdentitySeed = verifyResponse.encryptedIdentitySeed,
                    identityPub = verifyResponse.identityPub,
                    escrowFingerprint = "",
                ),
                crypto,
            ).discardProbeSecrets() // A9: the probe is never a session; its identity and signing secrets die here

            // 3. Derive fresh password material and re-wrap the SAME UVK (invariant).
            //    ZEROIZATION (audit H80; see [deriveAuthKey]): the new MK dies after its purpose
            //    split, its two children once the commit body carries their encoded/sealed forms —
            //    and so does the recovered UVK: recover() returns a commit body, not a session (the
            //    commit revokes every session and the member signs in afresh), so no caller holds
            //    this copy. The throw-away Account the step-2 probe built shares the reference and
            //    is already unreachable.
            val newKdfSalt = crypto.randomBytes(KdfParams.SALT_BYTES)
            val newMk = Keys.masterKey(crypto, newPassword, newKdfSalt, newParams)
            val (newSign, newWrapKey) = try {
                Keys.authSignKeypair(crypto, newMk) to Keys.wrapKey(crypto, newMk)
            } finally {
                newMk.fill(0)
            }
            try {
                // Spec 01 §2: the new public sign key is checked before it is sent, as at registration.
                if (!AuthProof.selfCheck(crypto, newSign)) throw CryptoException("the password's sign key failed its self-check")
                return RecoveryCommitRequest(
                    recoveryTicket = verifyResponse.recoveryTicket,
                    newKdfSalt = Bytes.toB64(newKdfSalt),
                    newKdfParams = newParams,
                    newWrappedUvk = Envelope.sealB64(crypto, newWrapKey, uvk, Ad.uvk(userId)),
                    newAuthPub = Bytes.toB64(newSign.publicKey),
                )
            } finally {
                newSign.privateKey.fill(0)
                newWrapKey.fill(0)
                uvk.fill(0)
            }
        }

        /** Unlock a device holding only the password + the server's account keys. */
        /**
         * [selfIdentityPub] (design §2.4, the recovered-member backstop): the seed-derived identityPub
         * THIS device recorded the first time it unlocked this account ([SelfIdentityPin]). When given,
         * the shared tail hard-fails with the spec 01 §5 security-fault copy if the seed now derives a
         * different key — a forged recovery would have to change the identity seed, and every device
         * that knew the real one refuses it. Null = this device never unlocked the account before.
         */
        fun unlock(
            userId: String,
            password: String,
            keys: AccountKeys,
            crypto: CryptoProvider = createCryptoProvider(),
            selfIdentityPub: ByteArray? = null,
        ): Account {
            // ZEROIZATION (audit H80; see [deriveAuthKey]): after the wrappedUvk open the session
            // needs only the UVK — MK and wrapKey are wiped on the way out, success or failure.
            val mk = Keys.masterKey(crypto, password, Bytes.fromB64(keys.kdfSalt), keys.kdfParams)
            val wrapKey = try {
                Keys.wrapKey(crypto, mk)
            } finally {
                mk.fill(0)
            }
            // H67: STRUCTURE first, secret second. A blob that is not decodable base64url, or whose
            // public header is too short / carries an envelope version or alg this build does not
            // know, is refused BEFORE the wrap key is applied and surfaces as the distinct terminal
            // [VaultKeyDamagedException] — those refusals cannot possibly mean "wrong password"
            // (no password participates in them), and saying so sent members to reset a working
            // password. Only what remains — the AEAD tag failure, the one genuinely ambiguous
            // outcome — keeps the "wrong master password" relabel.
            val uvk = try {
                val envelope = try {
                    Bytes.fromB64(keys.wrappedUvk)
                } catch (e: CryptoException) {
                    throw VaultKeyDamagedException("wrappedUvk is not valid base64url", e)
                }
                Envelope.structuralRefusal(envelope)?.let { throw VaultKeyDamagedException("wrappedUvk: $it") }
                val opened = try {
                    Envelope.open(crypto, wrapKey, envelope, Ad.uvk(userId))
                } catch (e: CryptoException) {
                    throw CryptoException("wrong master password")
                }
                // Spec 01 §8 rule 4: no account key is all zeros. The password opened the wrap, so this is not a wrong
                // password: the account's keys are damaged, said here as that, never met later by the floor as "locked".
                if (io.silencelen.andvari.core.crypto.KeyFloor.allZero(opened)) throw VaultKeyDamagedException("wrappedUvk opens to an all-zero key")
                opened
            } finally {
                wrapKey.fill(0)
            }
            // Password path validates the password by the wrappedUvk open above; from here the
            // work is identical to the UVK (quick-unlock) path — one shared tail, no drift.
            // Review 3: until an account takes the UVK it is this call's, so a failure of the tail (the seed does
            // not open, an identity mismatch) zeroes it.
            return try {
                unlockFromUvk(userId, uvk, keys, crypto, selfIdentityPub)
            } catch (t: Throwable) {
                uvk.fill(0)
                throw t
            }
        }

        /**
         * Unlock from a platform-recovered UVK (quick unlock, spec 01 §8.1) — the shared tail
         * of [unlock] with the password/wrapKey/wrappedUvk stage removed (there is no password;
         * the caller hands over the UVK a hardware-backed Keystore just decrypted).
         *
         * VALIDATION BY CONSEQUENCE (design §1): a wrong/stale/foreign UVK is not checked
         * against anything server-sent — it simply fails the [encryptedIdentitySeed] AEAD open
         * inside the shared tail, surfacing as a plain [CryptoException] (NEVER softened to
         * "wrong master password"; there is no password to be wrong). The caller treats that as
         * an invalid quick-unlock secret → wipe the blob + fall back to the password prompt
         * (spec 01 §8.1 failure table), never as a soft/retriable error.
         *
         * The spec 01 §5 seed-derived identityPub substitution check runs here too — it is IN
         * the shared tail, so a quick unlock can NEVER skip it and let a hostile server slip in a
         * pubkey it controls; that hard-fail keeps its distinct identity-mismatch message.
         *
         * The returned [Account] keeps the passed [uvk] reference (see [enroll]/[unlock]: the
         * private ctor owns it). The caller must hand over a fresh array and not reuse/zero it; [wipe]
         * zeroes it with the rest of the account's keys. When this throws, no account took the array:
         * it is still the caller's, to zero.
         */
        fun unlockWithUvk(
            userId: String,
            uvk: ByteArray,
            keys: AccountKeys,
            crypto: CryptoProvider = createCryptoProvider(),
            selfIdentityPub: ByteArray? = null,
        ): Account {
            // Spec 01 §8 rule 4: a key of zeros from the platform is not this account's key. It is said as the invalid
            // quick-unlock secret it is (the caller wipes the blob and asks for the password), never met by the floor at
            // the seed's open as though the account were locked.
            if (io.silencelen.andvari.core.crypto.KeyFloor.allZero(uvk)) throw CryptoException("the quick-unlock key is an all-zero key")
            return unlockFromUvk(userId, uvk, keys, crypto, selfIdentityPub)
        }

        /**
         * Shared unlock tail (spec 01 §5) reached by BOTH [unlock] (after it recovers the UVK
         * from the password) and [unlockWithUvk] (given the UVK directly). Keeping it single-
         * sourced is the invariant that stops the quick-unlock path from ever diverging on the
         * pubkey-substitution hard-fail below.
         *
         * The identity keypair is DERIVED from the UVK-sealed seed — which the server cannot
         * forge. Fingerprints and sealed-grant opening must use this derived keypair, never a
         * server-sent value; a mismatching server identityPub is a pubkey-substitution attempt
         * (spec 01 §5) and unlock hard-fails with a DISTINCT message (not the wrong-password /
         * wrong-UVK CryptoException the AEAD open throws) so callers can tell a security fault
         * apart from a bad secret.
         *
         * R38 (H67's missing leg): `encryptedIdentitySeed` gets the SAME public-header gate as
         * `wrappedUvk` one line earlier. It is the sibling account-key blob in the same damaged
         * row — a partial DB restore or an old build fed a v2 envelope damages both — and without
         * the gate a structurally broken seed collapsed into "Wrong master password" on the
         * password path, which is exactly the sentence H67 exists to stop being said about a
         * damaged row. The old KDoc conceded the gap and justified it with "an honest server's
         * UVK always opens it": true, and beside the point, because a DIShonest or half-restored
         * server row is the trigger.
         *
         * Safe on the QUICK-UNLOCK path too, which is why the gate can live in the shared tail:
         * a wrong or stale UVK produces an AEAD TAG failure, never a base64/version/alg refusal
         * (those are decided from the public header before any key is used). So the "validation
         * by consequence" signal this path relies on — the UVK is not this account's — is
         * untouched: it still arrives as the plain [CryptoException] the callers wipe the
         * quick-unlock blob on. Only the four structural refusals, which no secret could ever
         * have made pass, are re-labelled as the damaged-keys terminal.
         */
        private fun unlockFromUvk(
            userId: String,
            uvk: ByteArray,
            keys: AccountKeys,
            crypto: CryptoProvider,
            selfIdentityPub: ByteArray? = null,
        ): Account {
            val seedEnvelope = try {
                Bytes.fromB64(keys.encryptedIdentitySeed)
            } catch (e: CryptoException) {
                throw VaultKeyDamagedException("encryptedIdentitySeed is not valid base64url", e)
            }
            Envelope.structuralRefusal(seedEnvelope)?.let { throw VaultKeyDamagedException("encryptedIdentitySeed: $it") }
            val identitySeed = Envelope.open(crypto, uvk, seedEnvelope, Ad.idkey(userId))
            // Spec 01 §8 rule 4: a seed of zeros would derive keys every signature under them is refused for, as though
            // the account were locked. The account's key opened it, so the account's keys are damaged: said here.
            if (io.silencelen.andvari.core.crypto.KeyFloor.allZero(identitySeed)) throw VaultKeyDamagedException("encryptedIdentitySeed opens to an all-zero seed")
            // ZEROIZATION (audit H80): the seed's only job is to derive the keypairs the Account
            // holds — it never needs to be resident after that (a compromise of the seed IS a
            // compromise of the identity key, so it gets the same care as the MK). Both the X25519
            // identity and the joint Ed25519 signing key (root cause A §1.1) come from it here.
            val identity: KeyPairBytes
            val signing: KeyPairBytes
            try {
                identity = crypto.boxKeypairFromSeed(identitySeed)
                signing = crypto.signKeypairFromSeed(identitySeed)
            } finally {
                identitySeed.fill(0)
            }
            // spec 01 §5 (web account.ts parity): a MALFORMED/undecodable server identityPub is itself
            // the tampering signal — decode defensively so garbage-where-the-key-belongs raises the
            // SAME "possible server compromise" CryptoException, never a generic base64 decode error.
            val serverIdentityPub = runCatching { Bytes.fromB64(keys.identityPub) }.getOrNull()
            if (serverIdentityPub == null || !identity.publicKey.contentEquals(serverIdentityPub)) {
                // The signing secret embeds the seed (libsodium's seed ‖ pk layout): never leave it
                // behind on the refusal path.
                signing.privateKey.fill(0)
                identity.privateKey.fill(0)
                throw CryptoException(IDENTITY_MISMATCH_MESSAGE)
            }
            // Design §2.4: this device's own record of the identity key wins over anything the server
            // can change. A recovery that swapped the identity seed (A-3 against a member whose admin
            // had no anchor) is refused here on every device that unlocked the account before.
            if (selfIdentityPub != null && !Bytes.ctEquals(identity.publicKey, selfIdentityPub)) {
                signing.privateKey.fill(0)
                identity.privateKey.fill(0)
                throw CryptoException(IDENTITY_MISMATCH_MESSAGE)
            }
            val account = Account(crypto, userId, uvk, identity.publicKey, identity.privateKey, signing.publicKey, signing.privateKey, "", mutableMapOf())
            // Root cause A §4.3: the personal vault comes from the UVK-authenticated wrap and nothing else.
            account.applyPersonalWrap(keys.personalWrap)
            account.sessionKdfSalt = keys.kdfSalt.ifEmpty { null } // A6b review LOW-3: the salt this session unlocked with
            return account
        }

        /** spec 01 §5 security-fault copy, shared by the server-identityPub check and the §2.4 backstop. */
        const val IDENTITY_MISMATCH_MESSAGE =
            "identity key mismatch — the server returned an identity public key that " +
                "your account's sealed seed does not derive; possible server compromise. Do not proceed."

        private fun nowMs(): Long = kotlinx.datetime.Clock.System.now().toEpochMilliseconds()

        private fun uuid(crypto: CryptoProvider): String =
            Bytes.uuidV4FromBytes(crypto.randomBytes(16)) // RFC 4122 v4 from 16 random bytes
    }

    /**
     * Sign [statement] with this account's joint key and return the v2 frame (spec 01 §5.1). A3 ships
     * it with NO product caller: escrow v2 and signed grants (later branches) seal the frame to the
     * recipient. Internal so only core can sign.
     */
    internal fun signStatement(statement: Statement): ByteArray = withKeys { sign(statement) }

    /** [signStatement]'s body, for a caller already inside [withKeys]. */
    private fun sign(statement: Statement): ByteArray =
        SignedStatement.build(crypto, KeyPairBytes(signPub, signSecret), statement)

    /**
     * Apply an incoming grant (spec 01 §6). The ROLE update is unconditional — a role
     * change re-delivers the grant with a bumped rev and must take effect even though the
     * VK is already held; the key itself is opened only when missing, by [openGrantVk]'s
     * canonical-key precedence (security review 2026-10, root cause A §3.1).
     *
     * Throws [VaultGrantKeyUnreadableException] when the row carries our UVK wrap and it does
     * not open: that vault stays keyless (no seal fallback) and [keyUnreadable] says so.
     */
    fun addGrant(grant: WireGrant) {
        // Item 5: under a wiped UVK and identity key no row opens, and the row would be marked unreadable or refused.
        refuseIfWiped()
        if (grant.role.isNotEmpty()) vaultRoles[grant.vaultId] = grant.role
        val held = vaultKeys[grant.vaultId]
        if (held != null) {
            // Already held: the row cannot change our key (the warm-session guard), but a
            // re-delivered row whose own UVK wrap now carries a DIFFERENT key is still worth surfacing.
            if (rowCarriesOtherKey(grant, held)) vkMismatchVaults.add(grant.vaultId)
            return
        }
        // A row gives a key only through this account's own UVK wrap. A v1 seal or a signed grant on the row is
        // ignored: not opened, not held, and no refusal (spec 01 §6.3: grants are opened by the vault log engine).
        val opened = try {
            openGrantVk(grant) ?: return
        } catch (e: VaultGrantKeyUnreadableException) {
            unreadableKeyVaults.add(grant.vaultId)
            throw e
        }
        val vk = opened.vk
        // The same 32-byte assertion [SharedGrant.open] makes on the sealed branch, on the
        // wrapped one (audit F32). Nothing downstream re-checks: a wrong-length VK went into
        // the key map and only surfaced at the next envelope operation, as an
        // IllegalArgumentException from a `require` deep in the crypto provider — which
        // SyncEngine's runCatching paths classify differently from a CryptoException, so the
        // same broken grant produced two different verdicts depending on which branch minted it.
        if (vk.size != 32) throw CryptoException("vault key for ${grant.vaultId} is not 32 bytes")
        recordHeldKey(grant.vaultId, vk, opened.source)
        putVaultKey(grant.vaultId, vk)
        keySources[grant.vaultId] = opened.source
        pendingGrants.remove(grant.vaultId)
        grantAnomalies.remove(grant.vaultId)
        unreadableKeyVaults.remove(grant.vaultId)
        if (opened.sealMismatch) vkMismatchVaults.add(grant.vaultId)
        opened.anomaly?.let { grantAnomalies[grant.vaultId] = it }
        if (opened.source == KeySource.UVK_WRAP && grant.userId == userId) uvkWrappedVaults.add(grant.vaultId)
        // Provenance of the KEY, recorded at the one moment it is knowable (audit H64), and NOT
        // re-stamped by a later re-delivery (the early return above). This bit is LOAD-BEARING
        // (A6b review MEDIUM-1): the host persists it, it joins the account state's add-only
        // `memberReceived`, and a vault it marks needs the explicit "its owner transferred it to me"
        // acknowledgement before this account may claim ownership. So it is set only from
        // AUTHENTICATED provenance (security review 2026-10, branch A9, L-2):
        // the row is not an owner row AND no UVK wrap of ours opened. Never from the row's SHAPE: a seal
        // or a grant field the server attaches (ignored above) or a relabelled role would otherwise become
        // durable evidence that makes the genuine creator answer a false acknowledgement forever. A vault
        // adopted through a grant on the vault log is marked by the account state's `memberReceived`.
        val ownUvkWrapOpened = opened.source == KeySource.PERSONAL_WRAP || (opened.source == KeySource.UVK_WRAP && grant.userId == userId)
        if (grant.role != "owner" && !ownUvkWrapOpened) {
            memberGrantedVaults.add(grant.vaultId)
        }
    }

    /** A key opened from this account's own wrap on a grant row, and whether it contradicts this device's memory of
     *  the vault's key ([sealMismatch], the vk_mismatch anomaly). */
    private class OpenedVk(
        val vk: ByteArray,
        val source: KeySource,
        val sealMismatch: Boolean,
        /** The anomaly recorded although the key was used (our own wrap of another key than the remembered one). */
        val anomaly: GrantVerdict? = null,
    )

    /**
     * Canonical-key precedence (security review 2026-10, root cause A §3.1). The VK comes from
     * the FIRST of these that the row carries:
     *
     *  1. the personal wrap (§4): applied at unlock by [applyPersonalWrap], so its key is already
     *     held when the grant row arrives and the row can only be compared against it (a different
     *     key is the [vkMismatch] anomaly);
     *  2. our own UVK wrap, `wrappedVk` = `Envelope(UVK, VK, Ad.vk(vaultId, userId))`: the owner
     *     wrap, the post-transfer new-owner wrap and the member self-wrap (§3.2);
     *  3. a v2 signed grant (§1.4): not yet built, the hook for the signed-grants branch;
     *  4. a v1 `sealedVk`, legacy only.
     *
     * A server-delivered seal is never preferred over a UVK wrap. When the wrap opens, a seal on
     * the same row is still opened, only to compare: the same key is silent, a different key is
     * reported as [OpenedVk.sealMismatch] (the wrapped key wins), and a seal that does not open
     * is ignored (an honest post-transfer row can retain a seal for an earlier identity).
     *
     * When the wrap is PRESENT but does not open, this throws [VaultGrantKeyUnreadableException]
     * and never tries the seal: a damaged or substituted wrap must not hand the decision to a
     * blob the server can mint.
     */
    private fun openGrantVk(grant: WireGrant): OpenedVk? {
        refuseIfWiped()
        if (grant.wrappedVk.isNotEmpty()) {
            val vk = try {
                val envelope = Bytes.fromB64(grant.wrappedVk)
                Envelope.structuralRefusal(envelope)?.let { throw VaultGrantKeyUnreadableException(grant.vaultId, it) }
                Envelope.open(crypto, uvk, envelope, Ad.vk(grant.vaultId, userId))
            } catch (e: VaultGrantKeyUnreadableException) {
                throw e
            } catch (e: Exception) {
                throw VaultGrantKeyUnreadableException(grant.vaultId, "wrap does not open", e)
            }
            // A wrap that OPENS under our UVK was minted by one of our own clients, so a wrong
            // length is a buggy writer, not a substitution: it keeps the audit F32 CryptoException
            // classification (still terminal, still no seal fallback).
            if (vk.size != 32) throw CryptoException("vault key for ${grant.vaultId} is not 32 bytes")
            // Spec 01, "Keys in memory and the lock", rule 4: a key of 32 zero bytes is no key. Refused where it is taken
            // out, with the same classification as a wrong length; held, every open under it would read as a lock.
            if (io.silencelen.andvari.core.crypto.KeyFloor.allZero(vk)) throw CryptoException("vault key for ${grant.vaultId} is all zeros")
            // Rule 2 is canonical (A1) and is USED even against this device's memory of the key, but flagged.
            val gateAnomaly = if (vouchGate(grant.vaultId, vk) == VouchGate.MISMATCH) GrantVerdict.VK_MISMATCH else null
            // A6 final review LOW-H: the gate's mismatch also lands in vkMismatchVaults (the "vault key mismatch" notice).
            return OpenedVk(vk, KeySource.UVK_WRAP, sealMismatch = gateAnomaly != null, anomaly = gateAnomaly)
        }
        // A v1 seal or a signed grant alone gives no key here, and is no refusal either.
        if (!grant.sealedVk.isNullOrEmpty() || !grant.signedGrant.isNullOrEmpty()) return null
        throw CryptoException("grant for ${grant.vaultId} carries no key")
    }

    /** A re-delivered row for a vault whose key we hold: does our own UVK wrap on it carry another key? */
    private fun rowCarriesOtherKey(grant: WireGrant, held: ByteArray): Boolean {
        refuseIfWiped()
        val fromWrap = if (grant.wrappedVk.isEmpty()) null else runCatching {
            Envelope.openB64(crypto, uvk, grant.wrappedVk, Ad.vk(grant.vaultId, userId))
        }.getOrNull()
        return fromWrap != null && !Bytes.ctEquals(fromWrap, held)
    }

    /** True when a grant row for this vault carried a seal whose key differs from the one we
     *  hold (the "vault key mismatch" anomaly, root cause A §3.1). Display only: the held key
     *  is already the canonical one. */
    fun vkMismatch(vaultId: String): Boolean = vaultId in vkMismatchVaults

    /** Vault ids currently flagged by [vkMismatch]. */
    fun vkMismatchVaultIds(): Set<String> = vkMismatchVaults.toSet()

    /** True when this vault's grant carries our UVK wrap and it does not open (no seal fallback). */
    fun keyUnreadable(vaultId: String): Boolean = vaultId in unreadableKeyVaults

    /** Vault ids currently flagged by [keyUnreadable]. */
    fun keyUnreadableVaultIds(): Set<String> = unreadableKeyVaults.toSet()

    /**
     * True when we hold this vault's key from a v1 seal and the row has no UVK wrap of ours yet:
     * a candidate for the member self-wrap of root cause A §3.2 ([buildSelfWrap]).
     *
     * NOT A TRUST SIGNAL. A v1 seal is server-mintable, so wrapping its key under our UVK would
     * launder a possibly server-chosen key into the canonical slot for every device. No caller
     * posts on this alone: [selfWrapAuthorized] (a verified v2 grant, or a v1 key this device
     * froze or the human confirmed) is the gate.
     */
    fun needsSelfWrap(grant: WireGrant): Boolean =
        vaultKeys.containsKey(grant.vaultId) && grant.wrappedVk.isEmpty() &&
            (!grant.sealedVk.isNullOrEmpty() || !grant.signedGrant.isNullOrEmpty()) &&
            grant.role != "owner" && grant.userId == userId

    /**
     * Root cause A §3.2 / §8.2, the ONLY gate on minting a member self-wrap: the held key came from a v2 grant
     * VERIFIED against our pin for its sender, or from a v1 seal this device vouched for (pre-upgrade evidence,
     * or the human's Accept, [authorizeLegacyKey]). A key only an unconfirmed v1 seal vouches for is never
     * wrapped: that auto-post was the A1 trust-laundering bug.
     */
    fun selfWrapAuthorized(vaultId: String): Boolean = vaultKeys.containsKey(vaultId) && !heldKeyContradictsVouch(vaultId) &&
        keySources[vaultId] == KeySource.SIGNED_GRANT

    /** Where this vault's held key came from (null when not held). */
    fun keySource(vaultId: String): KeySource? = if (vaultKeys.containsKey(vaultId)) keySources[vaultId] else null

    /** INV-WRITE-KEY: a key held from a v1 seal. Readable; never written under, never sealed or wrapped onward. */
    fun isLegacyReadOnly(vaultId: String): Boolean =
        vaultKeys.containsKey(vaultId) && keySources[vaultId] == KeySource.LEGACY_SEAL

    /** Vault ids [isLegacyReadOnly] answers true for. */
    fun legacyReadOnlyVaultIds(): Set<String> = vaultKeys.keys.filter { isLegacyReadOnly(it) }.toSet()

    /**
     * Inert: a key from a v1 seal is no longer vouched for by evidence or by an Accept. It stays read-only
     * ([isLegacyReadOnly]) until the vault is shared again, and this call changes nothing. Kept so that the
     * stored records of earlier builds still load.
     */
    @Suppress("UNUSED_PARAMETER")
    fun authorizeLegacyKey(vaultId: String, keyTag: String? = null, frozen: Boolean = false) = Unit

    /** The sender the VERIFIED v2 grant for [vaultId] names (null unless the key came from one). */
    fun signedGrantSender(vaultId: String): String? = if (keySources[vaultId] == KeySource.SIGNED_GRANT) signedGrantFrom[vaultId] else null

    /** §1.6 pending invitations (vaults NOT adopted). */
    fun pendingGrants(): List<PendingGrant> = pendingGrants.values.toList()

    /** §1.4 anomaly verdicts by vaultId (nothing adopted for these rows). */
    fun grantAnomalies(): Map<String, GrantVerdict> = grantAnomalies.toMap()

    /**
     * True when this vault's VK reached us through a member grant (`sealedVk`,
     * `crypto_box_seal` to our identity pubkey) rather than wrapped under our own UVK.
     *
     * WHY this distinction is security-relevant and not bookkeeping: a `sealedVk` is
     * ANONYMOUS — anybody holding our public identity key can mint one, and the VK inside it
     * is by construction a key at least one other person already has. A `wrappedVk` opens
     * only under our UVK with AD `andvari/v1|vk|{vaultId}|{userId}`, so it is unforgeable
     * evidence that this client itself sealed that key for itself (enrollment, shared-vault
     * creation, password change re-wrap, transfer accept). "Which vault is mine alone" must
     * rest on the second kind of evidence, never the first.
     *
     * Since the member self-wrap (root cause A §3.2) a member's row can carry a `wrappedVk` too,
     * so this also answers true for a row that carries any seal or whose role is not owner (see
     * [addGrant]). The name is kept because callers ask the same question: "is this a vault
     * somebody else can read?"
     */
    fun keyArrivedByMemberGrant(vaultId: String): Boolean = vaultId in memberGrantedVaults

    /**
     * Root cause A §4.3: adopt the personal vault from `AccountKeys.personalWrap`, the ONLY
     * authenticated statement of which vault is ours alone. `Envelope(UVK, VK, Ad.vkPersonal(vaultId,
     * userId))` opens only under this user's UVK and only for that purpose, so the server can neither
     * relabel nor forge it, only withhold it.
     *
     *  - null (absent): [PersonalStatus.ABSENT], no personal vault until the §8.5 migration resolves.
     *  - present and opens: [PersonalStatus.CONFIRMED]; its VK is held FIRST (precedence rule 1), so a
     *    grant row for the same vault can only be compared against it.
     *  - present and does not open: [PersonalStatus.UNREADABLE] (an anomaly), no personal vault, and no
     *    fallback to any label.
     *
     * Replaces the pre-A5 `setPersonalVault(label candidate)`, which trusted the server's `type` label
     * plus a provenance heuristic (audit H64) and could be fooled by a server that stripped a seal and
     * relabelled `role=owner`. A server `type` label or `role` never reaches this decision.
     */
    fun applyPersonalWrap(wrap: PersonalWrap?) {
        refuseIfWiped() // item 5: no personal-vault state is decided on a wiped account
        if (wrap == null) {
            if (personalStatus == PersonalStatus.ABSENT || personalStatus == PersonalStatus.UNREADABLE) {
                personalStatus = PersonalStatus.ABSENT
                personalVaultId = ""
            }
            return
        }
        // A11 (c19): a PROPOSAL stays a proposal on a second apply (a keys refresh, a second pass): only the human
        // resolves it ([acceptPersonalChange] after the co-holders were shown, or a reauthed re-designation). Before,
        // nothing was in force while PROPOSED, so a second apply fell through and installed the wrap as CONFIRMED.
        if (personalStatus == PersonalStatus.PROPOSED) return
        // A9 (M-2 review): "never switch silently" holds HERE, not only in the engine's call order. While a wrap is in
        // force on this device (served, cached or confirmed), a wrap for ANOTHER vault applied later (a keys refresh,
        // a second pass) is a notice (CHANGED), and one that does not open keeps the wrap in force (UNREADABLE_CACHED).
        val inForce = personalWrap
        if (inForce != null && personalVaultId.isNotEmpty()) {
            if (wrap.vaultId == inForce.vaultId) {
                if (openAndInstallPersonalWrap(wrap)) {
                    pendingPersonalChange = null
                    personalStatus = PersonalStatus.CONFIRMED
                } else personalStatus = PersonalStatus.UNREADABLE_CACHED
                return
            }
            val vk = openPersonalWrap(wrap)
            if (vk == null) {
                personalStatus = PersonalStatus.UNREADABLE_CACHED
                return
            }
            holdKeyFromPersonalWrap(wrap.vaultId, vk)
            pendingPersonalChange = wrap
            personalStatus = PersonalStatus.CHANGED
            return
        }
        pendingPersonalChange = null
        proposedAgainstDesignation = null
        if (openAndInstallPersonalWrap(wrap)) personalStatus = PersonalStatus.CONFIRMED
        else {
            personalStatus = PersonalStatus.UNREADABLE
            personalVaultId = ""
            personalWrap = null
        }
    }

    /**
     * The human's CONFIRMED designation (the migration choice, or a reauthed re-designation; A9): the wrap this client
     * just minted and the server accepted is in force now, whatever was before. The only path that replaces a wrap in
     * force without the CHANGED notice, because the human is the one who named the vault.
     */
    fun installDesignatedPersonalWrap(wrap: PersonalWrap) {
        refuseIfWiped() // item 5
        check(openAndInstallPersonalWrap(wrap)) { "the designated personal wrap does not open" }
        pendingPersonalChange = null
        proposedAgainstDesignation = null
        personalStatus = PersonalStatus.CONFIRMED
    }

    /**
     * A9 (M-2): the served wrap opened ([PersonalStatus.CONFIRMED]) but nothing on this device vouches for it: no
     * cached wrap, and the account state has no designation, or one for another vault ([designation]). It becomes a
     * PROPOSAL: nothing is in force ([personalVaultId] empty), [pendingPersonalChange] holds the served wrap, and
     * [acceptPersonalChange] (after the co-holders were shown) or a reauthed re-designation resolves it. False (nothing
     * changed) when the status is not CONFIRMED.
     */
    fun holdPersonalProposal(designation: String?): Boolean {
        val served = personalWrap ?: return false
        if (personalStatus != PersonalStatus.CONFIRMED) return false
        pendingPersonalChange = served
        proposedAgainstDesignation = designation
        personalWrap = null
        personalVaultId = ""
        personalStatus = PersonalStatus.PROPOSED
        return true
    }

    /** While [PersonalStatus.PROPOSED]: the account-state designation the served wrap contradicts (null = none). */
    var proposedAgainstDesignation: String? = null
        private set

    /**
     * While [PersonalStatus.PROPOSED]: describe the proposal against [designation], the account state as it stands
     * now. A proposal held at hydrate on a device's first sign-in was held before the account state was read (none
     * is cached yet), so it named no designation and was told as "the server says your personal vault is X" even
     * where the account's record names the same vault. This changes only what the proposal is compared against in
     * the notice: nothing is confirmed, and the served wrap still waits for the person (A9 review LOW-4).
     */
    fun describeProposalAgainst(designation: String?) {
        if (personalStatus == PersonalStatus.PROPOSED) proposedAgainstDesignation = designation
    }

    /** A9 (M-2): set by [enroll] on the registering device, which designates its minted wrap at its first sync. */
    internal var personalWrapMintedHere: Boolean = false

    /**
     * The wrap THIS DEVICE cached the last time it authenticated one (UVK-sealed), applied after the served
     * wrap was judged (A5 review H-1; A5 re-review L-1). Only while nothing usable was served:
     *  - ABSENT (none served): success is [PersonalStatus.WITHHELD]; a cached blob that does not open is
     *    [PersonalStatus.UNREADABLE];
     *  - UNREADABLE (junk served): success is [PersonalStatus.UNREADABLE_CACHED], the cached wrap in force;
     *    a cached blob that does not open changes nothing.
     * The migration question and every server label stay out of it.
     *
     * A11 (c00): when the account's designation ([designation], account state) names ANOTHER vault than the cached
     * wrap, the cached wrap is held as a PROPOSAL ([PersonalStatus.PROPOSED]: nothing in force, [pendingPersonalChange]
     * = the cached wrap, [proposedAgainstDesignation] = the designation), exactly like a served wrap the designation
     * does not name. Otherwise withholding or junk would put the cached wrap in force where serving it would not.
     */
    fun applyCachedPersonalWrap(wrap: PersonalWrap, designation: String? = null) {
        refuseIfWiped() // item 5
        if ((personalStatus == PersonalStatus.ABSENT || personalStatus == PersonalStatus.UNREADABLE) && designation != null && designation != wrap.vaultId) {
            val vk = openPersonalWrap(wrap)
            if (vk == null) {
                personalStatus = PersonalStatus.UNREADABLE
                personalVaultId = ""
                return
            }
            holdKeyFromPersonalWrap(wrap.vaultId, vk) // our own key (it opened under our UVK), held for reading only
            personalWrap = null
            personalVaultId = ""
            pendingPersonalChange = wrap
            proposedAgainstDesignation = designation
            personalStatus = PersonalStatus.PROPOSED
            return
        }
        when (personalStatus) {
            PersonalStatus.ABSENT ->
                if (openAndInstallPersonalWrap(wrap)) personalStatus = PersonalStatus.WITHHELD
                else {
                    personalStatus = PersonalStatus.UNREADABLE
                    personalVaultId = ""
                }
            PersonalStatus.UNREADABLE ->
                if (openAndInstallPersonalWrap(wrap)) personalStatus = PersonalStatus.UNREADABLE_CACHED
            else -> {}
        }
    }

    /**
     * A5 re-review M-2 / L-2: the served wrap opened ([PersonalStatus.CONFIRMED]) but this device's cached wrap
     * names a DIFFERENT vault. If the cached wrap opens, it stays in force and the served one waits in
     * [pendingPersonalChange] ([PersonalStatus.CHANGED]) until the human confirms. Returns false (nothing held)
     * when the status is not CONFIRMED, the vaults agree, or the cached blob does not open (then the served
     * wrap stands and the caller re-caches it).
     */
    fun holdPersonalChange(cached: PersonalWrap): Boolean {
        refuseIfWiped() // item 5
        val served = personalWrap ?: return false
        if (personalStatus != PersonalStatus.CONFIRMED || cached.vaultId == served.vaultId) return false
        if (!openAndInstallPersonalWrap(cached)) return false // openAndInstall mutates only on success
        pendingPersonalChange = served
        personalStatus = PersonalStatus.CHANGED
        return true
    }

    /** The human confirmed a [PersonalStatus.CHANGED] notice or a [PersonalStatus.PROPOSED] wrap (A9): the served
     *  wrap (already authenticated under our UVK) is now in force. Mints nothing. */
    fun acceptPersonalChange() {
        refuseIfWiped() // item 5
        val served = pendingPersonalChange ?: throw IllegalStateException("no personal-vault change is pending")
        check(personalStatus == PersonalStatus.CHANGED || personalStatus == PersonalStatus.PROPOSED) { "no personal-vault change is pending" }
        check(openAndInstallPersonalWrap(served)) { "the served personal wrap no longer opens" }
        pendingPersonalChange = null
        proposedAgainstDesignation = null
        personalStatus = PersonalStatus.CONFIRMED
    }

    /** The served wrap waiting for the human while [personalStatus] is [PersonalStatus.CHANGED]. */
    var pendingPersonalChange: PersonalWrap? = null
        private set

    /** The wrap that decided [personalVaultId] (served or cached), for the device's local cache. */
    var personalWrap: PersonalWrap? = null
        private set

    /** The VK a personal wrap opens to under our UVK with the `vk-personal` AD, or null. */
    private fun openPersonalWrap(wrap: PersonalWrap): ByteArray? {
        // Item 5: under a wiped UVK no wrap opens, and the personal vault would be marked UNREADABLE; refuse as the lock.
        refuseIfWiped()
        // A wipe on another thread after the check is met by the floor at the open: a lock, passed through.
        // A key of 32 zero bytes is no key (spec 01, "Keys in memory and the lock", rule 4): such a wrap does not open.
        return io.silencelen.andvari.core.crypto.orNullUnlessLocked { Envelope.openB64(crypto, uvk, wrap.wrappedVk, Ad.vkPersonal(wrap.vaultId, userId)) }
            ?.takeIf { it.size == 32 && !io.silencelen.andvari.core.crypto.KeyFloor.allZero(it) }
    }

    /** Hold a key a personal wrap (ours, UVK-authentic) opened to, WITHOUT making its vault the personal one. */
    private fun holdKeyFromPersonalWrap(vaultId: String, vk: ByteArray) {
        val held = vaultKeys[vaultId]
        if (held != null && !Bytes.ctEquals(held, vk)) vkMismatchVaults.add(vaultId)
        putVaultKey(vaultId, vk)
        keySources[vaultId] = KeySource.PERSONAL_WRAP
        unreadableKeyVaults.remove(vaultId)
        uvkWrappedVaults.add(vaultId)
    }

    private fun openAndInstallPersonalWrap(wrap: PersonalWrap): Boolean {
        val vk = openPersonalWrap(wrap) ?: return false
        holdKeyFromPersonalWrap(wrap.vaultId, vk)
        personalVaultId = wrap.vaultId
        personalWrap = wrap
        return true
    }

    /** True when this vault's key opened from a UVK wrap of ours (never a seal): a vault the
     *  re-designation may offer (§4.3, "offers only vaults whose VK opens under the user's UVK"). */
    fun keyFromOwnUvkWrap(vaultId: String): Boolean = vaultId in uvkWrappedVaults && vaultKeys.containsKey(vaultId)

    /** Vault ids [keyFromOwnUvkWrap] answers true for. */
    fun ownUvkWrappedVaultIds(): Set<String> = uvkWrappedVaults.filter { vaultKeys.containsKey(it) }.toSet()

    /**
     * Mint the personal wrap for [vaultId] (§4.1): its held VK under our UVK with `Ad.vkPersonal`,
     * round-trip verified. Refuses a vault whose key did not open from our own UVK wrap, so a key a
     * server-mintable seal delivered can never be laundered into "personal". Internal to the engine's module: the one
     * product caller is [SyncEngine], which refuses a vault received as a member before it asks.
     */
    internal fun buildPersonalWrap(vaultId: String): PersonalWrap = withKeys {
        if (!keyFromOwnUvkWrap(vaultId)) throw CryptoException("vault $vaultId is not wrapped under this account's key")
        val vk = vk(vaultId)
        val wrapped = Envelope.sealB64(crypto, uvk, vk, Ad.vkPersonal(vaultId, userId))
        // Compared with the key without an early exit, and the opened copy zeroed.
        val back = Envelope.openB64(crypto, uvk, wrapped, Ad.vkPersonal(vaultId, userId))
        val same = try { Bytes.ctEquals(back, vk) } finally { back.fill(0) }
        if (!same) {
            throw CryptoException("personal wrap failed round-trip verification")
        }
        PersonalWrap(vaultId, wrapped)
    }

    /** Seal an account-state document (root cause A §4.2) under the UVK, bound to this userId. */
    fun sealAccountState(doc: AccountStateDoc): String = withKeys {
        require(doc.userId == userId) { "account state belongs to another user" }
        Envelope.sealB64(crypto, uvk, AccountState.encode(doc).encodeToByteArray(), Ad.accountState(userId))
    }

    /**
     * Open an account-state blob. Throws [CryptoException] when it does not open under our UVK with this
     * user's AD (a substituted or injected blob) and [AccountStateException] when it opens but is not a
     * v1 document for this user.
     */
    fun openAccountState(sealed: String): AccountStateDoc {
        refuseIfWiped() // item 5: a lock, not a substituted blob
        val plain = Envelope.openB64(crypto, uvk, sealed, Ad.accountState(userId)).decodeToString()
        return AccountState.decode(userId, plain)
    }

    fun hasVault(vaultId: String): Boolean = vaultKeys.containsKey(vaultId)

    /**
     * The EFFECTIVE role for a vault we hold (null when unknown): the server-declared role, except that a vault
     * whose key is legacy-read-only ([isLegacyReadOnly], INV-WRITE-KEY) reads as `reader`, so every write path
     * that already refuses readers (save, conflict copy, health actions, autofill targets) refuses it too.
     */
    fun roleFor(vaultId: String): String? = if (isLegacyReadOnly(vaultId)) "reader" else vaultRoles[vaultId]

    /**
     * The role exactly as the server declared it. DISPLAY ONLY (security review 2026-10, root cause A, branch A6b):
     * it never unlocks an owner-only signing action; the host's owned-vaults record does.
     */
    fun serverRoleFor(vaultId: String): String? = vaultRoles[vaultId]

    /** A6b review LOW-3: the `kdfSalt` of the AccountKeys this session unlocked (or enrolled) with; null = unknown,
     *  and then no reauth passes on this session (fail closed; a re-lock after a password change resets it). */
    private var sessionKdfSalt: String? = null

    /**
     * A fresh master-password reauth checked ON THIS DEVICE (A6b, "You own <vault>?"): true only when [password]
     * derives a wrap key that opens [keys]`.wrappedUvk` to the UVK this session already holds. The server serves
     * [keys], but it cannot make a password it chose pass, because it would need a wrap of OUR UVK. MK and the wrap
     * key are wiped on the way out (audit H80).
     */
    /**
     * A6b carry-forward (A1b): true when [keys] carry the salt THIS session unlocked with. After an in-session password
     * change or KDF upgrade they do not, so [verifyPassword] fails closed; callers tell the human to lock and unlock
     * ([ReauthStaleSessionException]) instead of blaming the password.
     */
    fun sessionSaltCurrent(keys: AccountKeys): Boolean = sessionKdfSalt != null && keys.kdfSalt == sessionKdfSalt

    /**
     * THE in-session password proof (security review 2026-10, branch A9, M-1): the login authKey of [password] under
     * [keys], derived ONLY after (1) the unlock KDF floor/ceiling fence ([KdfPolicyViolationException]: weakened or
     * absurd params the server chose derive nothing) and (2) the check that [keys] carry the salt THIS session unlocked
     * with ([ReauthStaleSessionException]: a replayed older AccountKeys, or a password change / KDF upgrade since, never
     * gets a second hash of the master password under a salt the server picked). Every password-derived upload (a
     * reauth, TOTP enrolment, the KDF re-key's current proof, the personal-vault re-designation) goes through here; the
     * pre-session [deriveAuthKey] is for sign-in only. MK and the raw key are wiped on the way out (audit H80).
     */
    fun reauthAuthKey(password: String, keys: AccountKeys): String {
        // Item 5: the proof compares with the UVK this session holds; once wiped that is zeros and every password would
        // read as wrong. A lock is not a wrong password.
        refuseIfWiped()
        KdfUpgrade.requireServerKdfParams(keys.kdfParams)
        if (!sessionSaltCurrent(keys)) throw ReauthStaleSessionException()
        // A9 review LOW-1: the salt check above is only a pre-check. A quick-unlock session (the UVK came from the
        // platform) recorded whatever salt the server served at that moment, so the derivation is PROVED instead: the
        // same argon2 pass yields the wrap key, which must open the served wrappedUvk to the UVK this session holds.
        // A server-chosen salt or wrap, or a wrong password, derives nothing that leaves the device.
        return proveMasterPassword(password, keys) ?: throw ReauthFailedException()
    }

    /**
     * The in-session password SIGN key (spec 03 §2.1): the secret half of the password's auth sign key under [keys],
     * behind the same fences as [reauthAuthKey] (KDF floor/ceiling, this session's salt, the wrap opening to the UVK
     * this session holds). One argon2id pass; MK, the wrap key and the public half are wiped here. The caller signs
     * with the returned array and wipes it after use.
     */
    fun reauthSignSecret(password: String, keys: AccountKeys): ByteArray {
        refuseIfWiped()
        KdfUpgrade.requireServerKdfParams(keys.kdfParams)
        if (!sessionSaltCurrent(keys)) throw ReauthStaleSessionException()
        val mk = Keys.masterKey(crypto, password, Bytes.fromB64(keys.kdfSalt), keys.kdfParams)
        val wrapKey: ByteArray
        val sign: KeyPairBytes
        try {
            wrapKey = Keys.wrapKey(crypto, mk)
            sign = Keys.authSignKeypair(crypto, mk)
        } finally {
            mk.fill(0)
        }
        var proved = false
        try {
            val opened = try {
                Envelope.openB64(crypto, wrapKey, keys.wrappedUvk, Ad.uvk(userId))
            } catch (e: Exception) {
                throw ReauthFailedException()
            }
            try {
                if (!withKeys { Bytes.ctEquals(opened, uvk) }) throw ReauthFailedException()
            } finally {
                opened.fill(0)
            }
            proved = true
            return sign.privateKey
        } finally {
            wrapKey.fill(0)
            sign.publicKey.fill(0)
            if (!proved) sign.privateKey.fill(0)
        }
    }

    /**
     * ONE argon2id pass over [password] under [keys]' salt and params, split into the wrap key and the auth key; the
     * wrap key must open [keys]`.wrappedUvk` to the UVK this session already holds (the server cannot forge that
     * without the password), and only then is the base64 auth key returned. Null = wrong password, or keys that are not
     * this account's. MK, both derived keys and the opened copy are wiped on the way out (audit H80).
     */
    private fun proveMasterPassword(password: String, keys: AccountKeys): String? {
        val mk = Keys.masterKey(crypto, password, Bytes.fromB64(keys.kdfSalt), keys.kdfParams)
        val authKey: ByteArray
        val wrapKey: ByteArray
        try {
            authKey = Keys.authKey(crypto, mk)
            wrapKey = Keys.wrapKey(crypto, mk)
        } finally {
            mk.fill(0)
        }
        try {
            val opened = try {
                Envelope.openB64(crypto, wrapKey, keys.wrappedUvk, Ad.uvk(userId))
            } catch (e: Exception) {
                return null
            }
            try {
                // Compared under the key lock: a wipe during the slow derivation above answers
                // as the lock it is (AccountWipedException), never as a verdict on the password against a zeroed UVK.
                if (!withKeys { Bytes.ctEquals(opened, uvk) }) return null
            } finally {
                opened.fill(0)
            }
            return Bytes.toB64(authKey)
        } finally {
            authKey.fill(0)
            wrapKey.fill(0)
        }
    }

    /**
     * A9 (LOW): an [Account] built only as a PROBE (the recovery identity hard-fail, [recover]) is never a session.
     * Wipe the identity and signing secrets it derived; the UVK it shares with the caller is the caller's to wipe.
     */
    internal fun discardProbeSecrets() {
        identityPriv.fill(0)
        signSecret.fill(0)
    }

    fun verifyPassword(password: String, keys: AccountKeys): Boolean {
        refuseIfWiped() // item 5, as [reauthAuthKey]
        // A6b review LOW-3: the same KDF floor/ceiling fence unlock applies (throws KdfPolicyViolationException), and
        // only the salt THIS session unlocked with: a replayed older AccountKeys (before a password change) carries
        // another salt and a wrap of the same UVK under the OLD password, which must never pass for it.
        KdfUpgrade.requireServerKdfParams(keys.kdfParams)
        val salt = sessionKdfSalt ?: return false
        if (keys.kdfSalt != salt) return false
        return proveMasterPassword(password, keys) != null // A9 review: the one proof, shared with reauthAuthKey
    }

    /**
     * A7 review MEDIUM-1: forget this device's key memory for [vaultId] (the held-key tag). Only for a drop the USER
     * initiated on this device (their own leave or delete); a server-driven drop keeps it.
     */
    fun forgetKeyMemory(vaultId: String) {
        heldKeyTags.remove(vaultId)
    }

    /** Drop a vault's key + role (removedGrants purge) so later writes fail fast client-side. */
    fun removeVault(vaultId: String) {
        dropVaultKey(vaultId)
        vaultRoles.remove(vaultId)
        memberGrantedVaults.remove(vaultId) // provenance dies with the key it describes (H64)
        uvkWrappedVaults.remove(vaultId)
        vkMismatchVaults.remove(vaultId)
        unreadableKeyVaults.remove(vaultId)
        keySources.remove(vaultId)
        signedGrantFrom.remove(vaultId)
        // A7 review MEDIUM-1: the vouch and the held-key tag are NOT dropped here; see [forgetKeyMemory].
        pendingGrants.remove(vaultId)
        grantAnomalies.remove(vaultId)
    }

    // ---- shared vaults (spec 01 §6 / spec 03 §10) ----

    class NewSharedVault(val request: CreateVaultRequest, val vaultId: String)

    /** Create a shared vault locally: fresh VK, meta under VK, owner grant under OUR UVK. */
    fun buildCreateSharedVault(name: String): NewSharedVault = withKeys {
        val vaultId = uuid(crypto)
        val svk = crypto.randomBytes(32)
        val metaPlain = buildJsonObject { put("name", name) }.toString()
        val req = CreateVaultRequest(
            vaultId = vaultId,
            metaBlob = Envelope.sealB64(crypto, svk, metaPlain.encodeToByteArray(), Ad.vaultMeta(vaultId)),
            wrappedVk = Envelope.sealB64(crypto, uvk, svk, Ad.vk(vaultId, userId)),
        )
        vaultKeys[vaultId] = svk
        heldKeyTags[vaultId] = tagOf(svk) // A7: a fresh vault's key is this device's from the first moment
        vaultRoles[vaultId] = "owner"
        keySources[vaultId] = KeySource.UVK_WRAP
        uvkWrappedVaults.add(vaultId)
        NewSharedVault(req, vaultId)
    }

    /** Short identity fingerprint (32 hex / 128 bits, spec 01 §5) over the SEED-DERIVED pubkey —
     *  what a family member reads out when someone shares a vault with them. */
    fun identityFingerprintShort(): String = SharedGrant.shortFingerprint(crypto, identityPub)

    /** Full identity fingerprint (64 hex, spec 01 §5) over the SEED-DERIVED pubkey — printed on the
     *  per-member recovery sheet (spec 04 §6) beside the short form, as the CLI's recovery anchor. */
    fun identityFingerprintFull(): String = SharedGrant.fingerprint(crypto, identityPub)

    /** Decrypt a vault's display name from its metaBlob (null when the VK is missing). */
    fun decryptVaultName(vaultId: String, metaBlob: String): String? {
        refuseIfWiped()
        return metaName(vaultId, metaBlob)
    }

    /** [decryptVaultName]'s body, after the wipe check (item 5: outside the runCatching, so a lock is not "no name"). */
    private fun metaName(vaultId: String, metaBlob: String): String? = runCatching {
        val plain = Envelope.openB64(crypto, vk(vaultId), metaBlob, Ad.vaultMeta(vaultId)).decodeToString()
        // spec 02 §4: only a JSON string is a name (web/extension parity — ItemDocShape.vaultName).
        ItemDocShape.vaultName(Json.parseToJsonElement(plain))
    }.getOrNull()

    // ---- vault lifecycle (spec 03 §11) — narrow accessors, mirrors of web account.ts ----

    /**
     * The lifecycle key for a vault: `HKDF-SHA-256(VK, "andvari/v1|lifecycle")` — domain-
     * separated from the AEAD key. Callers mint/verify destructive-op proofs under it; the
     * VK itself never leaves this class (ZK: proofs are MACs the server can neither mint
     * nor open).
     */
    fun lifecycleKeyFor(vaultId: String): ByteArray =
        withKeys { io.silencelen.andvari.core.crypto.LifecycleProof.lifecycleKey(crypto, vk(vaultId)) }

    /**
     * Transfer accept (spec 03 §11): the new owner re-wraps the VK it ALREADY holds (via its
     * sealed member grant) under its OWN UVK — identical construction to vault creation
     * (`seal(UVK, VK, Ad.vk(vaultId, me))`). Round-trip-verified before returning, so a
     * garbage wrap that would lock the new owner out never gets posted.
     */
    fun buildOwnerWrap(vaultId: String): String {
        // A transfer accept must not launder a key only an unconfirmed v1 seal vouches for (root cause A §8.2).
        if (isLegacyReadOnly(vaultId) || heldKeyContradictsVouch(vaultId)) throw VaultKeyNotVerifiedException(vaultId)
        return roundTripWrap(vaultId, "owner wrap")
    }

    /**
     * Member self-wrap (security review 2026-10, root cause A §3.2): the VK this member already
     * holds, wrapped under its OWN UVK with the same construction as [buildOwnerWrap], round-trip
     * verified, for `PUT /vaults/{id}/grant/self-wrap`. Once it is on the row, every device of
     * this member takes the key from the wrap (precedence rule 2) and the seal stops being
     * load-bearing. Call it only for a key whose origin is authenticated (see [needsSelfWrap]).
     */
    fun buildSelfWrap(vaultId: String): String {
        if (!selfWrapAuthorized(vaultId)) throw VaultKeyNotVerifiedException(vaultId)
        return roundTripWrap(vaultId, "self wrap")
    }

    private fun roundTripWrap(vaultId: String, what: String): String = withKeys {
        val vk = vk(vaultId)
        val wrapped = Envelope.sealB64(crypto, uvk, vk, Ad.vk(vaultId, userId))
        // Compared with the key without an early exit, and the opened copy zeroed.
        val back = Envelope.openB64(crypto, uvk, wrapped, Ad.vk(vaultId, userId))
        val same = try { Bytes.ctEquals(back, vk) } finally { back.fill(0) }
        if (!same) {
            throw CryptoException("$what failed round-trip verification")
        }
        wrapped
    }

    /** The full vault-meta plaintext object (spec 02 §4) — `name`, the monotonic `metaV`
     *  counter, and any unknown fields a future client wrote. Throws if the VK is missing
     *  or the blob doesn't open. Callers that only need the name use [decryptVaultName]. */
    /**
     * The vault meta document. Security review 2026-10, branch A11 (q55): any holder of the VK authors this plaintext,
     * so anything but a JSON object (null, a string, an array, a number, not JSON at all) is refused with
     * [MalformedVaultMetaException]; a blob that does not open still throws as before.
     */
    fun decryptVaultMeta(vaultId: String, metaBlob: String): JsonObject {
        refuseIfWiped() // item 5
        val plain = Envelope.openB64(crypto, vk(vaultId), metaBlob, Ad.vaultMeta(vaultId)).decodeToString()
        return runCatching { Json.parseToJsonElement(plain) }.getOrNull() as? JsonObject
            ?: throw MalformedVaultMetaException(vaultId)
    }

    /**
     * Rename (spec 03 §11 / Q6): read-modify-write the metaBlob under the SAME VK/AD —
     * change ONLY `name`, PRESERVE every unknown field (spec 02 §4), and increment the
     * monotonic plaintext `metaV` counter (anti-replay). Returns the new metaBlob
     * (base64url). The name stays E2E ciphertext; the server only ever sees an opaque blob.
     */
    fun buildRenameMeta(vaultId: String, metaBlob: String, newName: String): String = withKeys {
        // INV-WRITE-KEY "whatever the path" (A9 LOW): a name is sealed under the VK like an item, so a legacy-read-only
        // key or one that contradicts this device's vouch is refused here too, through the same [canSealUnder].
        if (!canSealUnder(vaultId)) throw VaultKeyNotVerifiedException(vaultId)
        // A11 (q55): a co-member-authored non-object meta is replaced by a clean one (the new name, the counter
        // restarted from 0 like any junk metaV), never a crash.
        val meta = try {
            decryptVaultMeta(vaultId, metaBlob)
        } catch (_: MalformedVaultMetaException) {
            JsonObject(emptyMap())
        }
        // spec 02 §4: metaV via the SINGLE [parseMetaV] rule SyncEngine.metaV also applies, so
        // write and apply agree on every client (a string primitive is not a counter → 0).
        val metaV = (meta["metaV"] as? kotlinx.serialization.json.JsonPrimitive)
            ?.takeIf { !it.isString }?.let { parseMetaV(it.content) } ?: 0L
        val next = buildJsonObject {
            for ((k, v) in meta) if (k != "name" && k != "metaV") put(k, v)
            put("name", newName)
            put("metaV", metaV + 1)
        }
        Envelope.sealB64(crypto, vk(vaultId), next.toString().encodeToByteArray(), Ad.vaultMeta(vaultId))
    }

    /**
     * Decrypt a HELD (revoked) vault's name from its retained grant blob + metaBlob WITHOUT
     * re-admitting the key to the live key map — the holding area (spec 03 §11) lists
     * soft-hidden vaults after a restart, but a removed vault must never become writable
     * again through the display path. Null when the grant/blob doesn't open.
     */
    fun peekVaultName(grant: WireGrant, metaBlob: String): String? {
        refuseIfWiped()
        return peekName(grant, metaBlob)
    }

    /** [peekVaultName]'s body, after the wipe check (item 5). */
    private fun peekName(grant: WireGrant, metaBlob: String): String? = runCatching {
        // Same canonical-key precedence as [addGrant] (root cause A §3.1): our UVK wrap wins,
        // and a damaged wrap is null here, never a seal fallback.
        val heldVk = openGrantVk(grant)?.vk ?: return null
        val plain = Envelope.openB64(crypto, heldVk, metaBlob, Ad.vaultMeta(grant.vaultId)).decodeToString()
        ItemDocShape.vaultName(Json.parseToJsonElement(plain))
    }.getOrNull()

    private fun vk(vaultId: String): ByteArray =
        vaultKeys[vaultId] ?: throw CryptoException("no key for vault $vaultId")

    /**
     * Seal the usage ledger (spec 02 §8.2). Keyed by HKDF from the PERSONAL VAULT KEY, not the
     * UVK — see [UsageKey]: the browser extension's UVK is memory-only (breaker B1) and an
     * evicted MV3 worker restores a session with vault keys but no UVK, so a UVK-bound ledger
     * would be unwritable from the client that does most of the filling. Every unlocked client
     * holds the personal VK. The AD still binds the blob to this userId, so a hostile endpoint
     * cannot serve one member's ledger into another's slot.
     *
     * Throws when there is no personal vault key — callers treat that exactly like "no ledger".
     */
    fun sealUsage(plaintext: ByteArray): String =
        withKeys { Envelope.sealB64(crypto, UsageKey.usageKey(crypto, vk(personalVaultId)), plaintext, Ad.usage(userId)) }

    /** Open a ledger sealed by [sealUsage] — on this device or any other client. Throws on a
     *  wrong key or a substituted blob, which callers treat as "no ledger", never an empty one. */
    fun openUsage(sealedUsage: String): ByteArray {
        refuseIfWiped() // item 5: a lock, not "no ledger"
        return Envelope.openB64(crypto, UsageKey.usageKey(crypto, vk(personalVaultId)), sealedUsage, Ad.usage(userId))
    }

    /** itemId → highest formatVersion this session decrypted or sealed it at. Reseals take
     *  maxOf(docFloor, this): the server enforces per-item monotonic fv, so an edit must
     *  never re-seal below the version it arrived at. In-memory only by design — the durable
     *  cache stores envelopes, and hydrate decrypts every held envelope before any reseal. */
    private val itemFv = mutableMapOf<String, Int>()

    /** INV-WRITE-KEY as a question: may an item be sealed under [vaultId]'s held key at all? */
    fun canSealUnder(vaultId: String): Boolean = !isLegacyReadOnly(vaultId) && !heldKeyContradictsVouch(vaultId)

    /**
     * THE item seal (security review 2026-10, root cause A §5.1 INV-SEAL; branch A1b): item plaintext is sealed under
     * `VK_v` only for its provenance vault `v` ([SealProvenance]), and never under a key INV-WRITE-KEY refuses. The
     * formatVersion — also bound into the AD — is maxOf([docFloor], the fv this itemId was last decrypted/sealed at),
     * so callers never thread fv explicitly: new docs seal at their floor, existing items re-seal monotonically
     * ([decryptItem]/[decryptItemVersion] feed the per-item memory).
     */
    fun sealItem(provenance: SealProvenance, itemId: String, doc: ItemDoc, itemV: Long? = null): ItemUpload {
        val vaultId = provenance.vaultId
        // INV-WRITE-KEY (root cause A §5.1, A1b): never under a key only an unconfirmed v1 seal vouches for, and never
        // under a key that contradicts this device's vouch / held-key memory (vouchGate), on any path.
        if (!canSealUnder(vaultId)) throw VaultKeyNotVerifiedException(vaultId)
        return sealUnder(vaultId, itemId, doc, itemV)
    }

    /**
     * Test and fixture shim for [sealItem]: the plaintext's provenance is whatever the CALLER asserts [vaultId] is, so
     * product code never calls this (a source tripwire, `ItemSealRoutingTest`, fails the build if it does).
     */
    fun encryptItem(vaultId: String, itemId: String, doc: ItemDoc): ItemUpload = sealItem(SealProvenance.Chosen(vaultId), itemId, doc)

    /**
     * [itemV]: the counter the seal writes ([ItemCounter.next]), in place of any the document carries; null seals the
     * document as given.
     */
    private fun sealUnder(vaultId: String, itemId: String, doc: ItemDoc, itemV: Long?): ItemUpload = withKeys {
        val fv = maxOf(docFloor(doc), itemFv[itemId] ?: 1)
        itemFv[itemId] = fv
        val text = if (itemV == null) {
            json.encodeToString(ItemDoc.serializer(), doc)
        } else {
            ItemCounter.stamped(json.encodeToJsonElement(ItemDoc.serializer(), doc).jsonObject, itemV).toString()
        }
        val blob = Envelope.sealB64(crypto, vk(vaultId), text.encodeToByteArray(), Ad.item(vaultId, itemId, fv))
        ItemUpload(formatVersion = fv, attachmentIds = doc.attachments.map { it.id }, blob = blob)
    }

    /**
     * The counter ([ItemCounter]) the envelope [blob] of [itemId] in [vaultId] at [formatVersion] carries; null when it
     * does not open (a tombstone, a newer formatVersion, a key this account does not hold, no JSON). It reads only the
     * counter: no shape check, and the per-item formatVersion memory is left as it is.
     */
    fun itemCounterOf(vaultId: String, itemId: String, formatVersion: Int, blob: String?): Long? {
        if (wiped || blob == null || formatVersion > ITEM_FORMAT_VERSION) return null
        val plain = runCatching { Envelope.openB64(crypto, vk(vaultId), blob, Ad.item(vaultId, itemId, formatVersion)) }.getOrNull() ?: return null
        return try {
            runCatching { ItemCounter.of(json.parseToJsonElement(plain.decodeToString())) }.getOrNull()
        } finally {
            plain.fill(0)
        }
    }

    /** Random per-file key (spec 02 §6) — lives only inside item ciphertext. */
    fun newFileKey(): ByteArray = crypto.randomBytes(32)

    fun cryptoProvider(): CryptoProvider = crypto

    /**
     * Quick-unlock ENROLLMENT ONLY (spec 01 §8.1, design §1): returns a COPY of the UVK for a
     * platform's hardware-backed cipher to wrap (Android Keystore AES-GCM). Pass it STRAIGHT
     * into the cipher and DROP/zero the reference immediately (R1) — a COPY, so a caller that
     * forgets to zero cannot corrupt this session's live UVK.
     *
     * This is the ONE deliberate widening of the class's key encapsulation. The honest defense:
     * the UVK already lives in this process's heap for the whole unlocked session, so a same-
     * process accessor adds no new EXPOSURE CLASS (T5/R1 unchanged); the rejected alternative —
     * threading a `javax.crypto.Cipher` into commonMain to wrap the UVK internally — leaks a JVM
     * platform type into the multiplatform core for zero security delta. Do NOT reach for this
     * for anything other than quick-unlock enrollment.
     */
    fun uvkCopyForPlatformWrap(): ByteArray = withKeys { uvk.copyOf() }

    /**
     * Open a login an extension sealed to [identityPub] for this account to import (the iOS save queue,
     * `core.app.SaveQueue`). The plaintext is a proposal the person confirms, never a key: the caller checks its
     * magic and its account before showing it. A seal that does not open throws.
     */
    fun openQueuedSave(sealed: ByteArray): ByteArray = withKeys { crypto.sealOpen(identityPub, identityPriv, sealed) }

    /**
     * Seal [plain] for this app's own storage, for [purpose] (the list of automatic saves, kept moves, kept saves with
     * files; round-9 review 2). A sealed box to [identityPub], as the save queue's, and in front of it a MAC under a key
     * only this account holds: derived from its UVK for that purpose (HKDF-SHA-256, domain-separated). Every
     * co-member has the public key, so a sealed box alone could be forged by anyone who wrote into the container.
     */
    fun sealLocalRecord(purpose: String, plain: ByteArray): ByteArray = withKeys {
        val sealed = crypto.sealTo(identityPub, plain)
        val key = localRecordKey(purpose)
        try {
            crypto.hmacSha256(key, sealed) + sealed
        } finally {
            key.fill(0)
        }
    }

    /** What [sealLocalRecord] sealed for [purpose]; null for anything else: a MAC that does not hold, or no seal. */
    fun openLocalRecord(purpose: String, record: ByteArray): ByteArray? {
        if (record.size <= LOCAL_RECORD_MAC_BYTES) return null
        return withKeys {
            val sealed = record.copyOfRange(LOCAL_RECORD_MAC_BYTES, record.size)
            val key = localRecordKey(purpose)
            val genuine = try {
                Bytes.ctEquals(record.copyOfRange(0, LOCAL_RECORD_MAC_BYTES), crypto.hmacSha256(key, sealed))
            } finally {
                key.fill(0)
            }
            if (genuine) runCatching { crypto.sealOpen(identityPub, identityPriv, sealed) }.getOrNull() else null
        }
    }

    private fun localRecordKey(purpose: String): ByteArray =
        Hkdf.sha256(crypto, uvk, ByteArray(0), "andvari local record v1|$purpose".encodeToByteArray(), 32)

    fun decryptItem(item: WireItem): ItemDoc = decryptItemCounted(item).first

    /** [decryptItem], with the counter ([ItemCounter]) the sealed document carried, which the document no longer holds (0: none). */
    fun decryptItemCounted(item: WireItem): Pair<ItemDoc, Long> {
        // The suite's tripwire saw a sync overlay that outlived a lock (SessionControllerTest, an automatic
        // save the lock overtook) open an item under the wiped vault key; the floor refused it. Refuse it here, as a lock.
        if (wiped) throw AccountWipedException()
        val blob = item.blob ?: throw CryptoException("item has no blob (tombstone?)")
        // Fail closed on documents from a NEWER format: unknown-field preservation (spec 02
        // §3) is scoped WITHIN a formatVersion, and editing a v2 doc here would re-seal it
        // silently downgraded to v1. CryptoException rides the existing runCatching sync
        // paths ("undecryptable, retried on hydrate") — never a crash, envelope persists.
        if (item.formatVersion > ITEM_FORMAT_VERSION) throw CryptoException("item formatVersion ${item.formatVersion} is newer than this client supports")
        val plain = Envelope.openB64(crypto, vk(item.vaultId), blob, Ad.item(item.vaultId, item.itemId, item.formatVersion))
        // spec 02 §3.2 (security review 2026-10): the plaintext opened under the VK, but any writer
        // of a shared vault holds that VK — check its shape BEFORE anything reads it. A failure
        // rides the same runCatching paths as an undecryptable envelope: quarantined, never a crash.
        val tree = runCatching { json.parseToJsonElement(plain.decodeToString()) }
            .getOrElse { throw MalformedItemException("item document is not JSON") }
        ItemDocShape.problem(tree)?.let { throw MalformedItemException("item document is malformed: $it") }
        val doc = json.decodeFromJsonElement(ItemDoc.serializer(), tree)
        // Remember the fv monotonically (an OLDER archived version arriving via
        // decryptItemVersion must not lower it) so a later re-seal can't downgrade.
        itemFv[item.itemId] = maxOf(itemFv[item.itemId] ?: 1, item.formatVersion)
        // The counter is the seal's alone ([ItemCounter]): no caller holds it, so none can seal an old one again.
        return ItemCounter.without(doc) to ItemCounter.of(tree)
    }

    fun newItemId(): String = uuid(crypto)

    /**
     * Feature: item history — decrypt one archived [ItemVersion] under the vault VK. The item AD
     * binds (vaultId, itemId, formatVersion), NOT rev, so an old version opens with the CURRENT key
     * — no crypto change (until a VK rotation, which resets history; see the design doc). Reuses
     * [decryptItem] (same fail-closed-on-newer-formatVersion behavior). The caller supplies the
     * vaultId (the version DTO carries none) — the live item the history belongs to.
     */
    fun decryptItemVersion(vaultId: String, itemId: String, version: ItemVersion): ItemDoc =
        decryptItem(WireItem(itemId, vaultId, version.rev, 0, version.archivedAt, false, false, version.formatVersion, emptyList(), version.blob))

    /**
     * F57: build a fresh escrow blob re-sealing THIS account's UVK to the current org recovery
     * key after a re-ceremony (spec 04 §4). SECURITY: [verifiedFingerprint] MUST be the value the
     * user just confirmed against the NEW printed recovery sheet (short-form). We bind the
     * server-fetched [recoveryPubB64] to that fingerprint here and refuse to seal if they differ,
     * so a hostile server cannot redirect the UVK escrow to an attacker-held recovery key. The UVK
     * never leaves the client except sealed to the verified recovery public key (zero-knowledge).
     */
    fun resealEscrowFor(recoveryPubB64: String, verifiedFingerprint: String): EscrowUpload {
        // The older one-key re-seal is gone (spec 04 section 4): a recovery copy is only ever the hybrid seal to both
        // recovery keys, made where the account's recovery setting is kept. Refused before any key is touched.
        throw RequiredInviteOldLineException()
    }

    /**
     * Migration/rotation path (design §F.3, client half of `PUT /recovery/self-setup`): add or rotate
     * THIS account's per-member self-service recovery piece over the in-memory UVK. The body carries no
     * password proof: the commit is signed by the password's sign key ([reauthSignSecret]) in its proof
     * header, so the server can require a FRESH master-password reauth before storing the block — a
     * quick-unlock / biometric session with no password in hand must DEFER this and prompt for it.
     * The generated recoverySecret is SHOWN ONCE then dropped (returned in [SelfSetupResult]); the UVK
     * is invariant, so a pre-existing org-escrow blob stays valid alongside the new piece.
     */
    fun setupMemberRecovery(): SelfSetupResult = withKeys {
        val recovery = MemberRecovery.generate(crypto, userId, uvk)
        // The kit's sign key passes the same self-check as at enrolment before its public half is registered.
        val recoverySignPub = MemberRecovery.checkedSignPubB64(crypto, recovery.recoverySecret) ?: run {
            recovery.recoverySecret.fill(0)
            throw CryptoException("the kit's sign key failed its self-check")
        }
        val req = RecoverySelfSetupRequest(memberRecovery = MemberRecoveryBlock(recovery.recoveryWrappedUvk, recoverySignPub = recoverySignPub))
        SelfSetupResult(req, recovery.recoverySecret)
    }
}
