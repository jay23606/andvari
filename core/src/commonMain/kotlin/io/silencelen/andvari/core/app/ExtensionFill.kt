package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.content.FillSnapshotRead
import io.silencelen.andvari.core.app.content.FillSnapshotVault
import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.client.onboard.VaultKeyReader
import io.silencelen.andvari.core.client.passkey.PasskeyAuthenticator
import io.silencelen.andvari.core.client.passkey.PasskeyCreateOutcome
import io.silencelen.andvari.core.client.passkey.PasskeyCreateRequest
import io.silencelen.andvari.core.client.passkey.PasskeyGetOutcome
import io.silencelen.andvari.core.client.passkey.PasskeyGetRequest
import io.silencelen.andvari.core.client.passkey.PasskeyKeyRecord
import io.silencelen.andvari.core.client.passkey.PasskeyRequestFault
import io.silencelen.andvari.core.client.passkey.PublicKeyCredentialParam
import io.silencelen.andvari.core.client.passkey.isPlainSiteId
import io.silencelen.andvari.core.client.session.Clocks
import io.silencelen.andvari.core.client.session.KeyWrapOpen
import io.silencelen.andvari.core.client.session.PlatformKeyWrap
import io.silencelen.andvari.core.client.session.QuickUnlockRules
import io.silencelen.andvari.core.client.session.quickUnlockAad
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.ios.IosHostChoices
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlin.coroutines.cancellation.CancellationException

/** Which of quick unlock's gates refused a fill in an extension, before any prompt. */
enum class ExtensionGate {
    /** No record from the app is there, or one of a version or shape this build does not know. */
    NOTHING_TO_FILL,

    /** No strong biometric is enrolled and usable on this device. */
    NO_BIOMETRIC,

    /** The server's policy, as the app last read it, forbids keeping data on this device. */
    POLICY_FORBIDS,

    /** The server's policy was read too long ago to say it still permits (or was never read). */
    POLICY_STALE,

    /**
     * The periodic full password is due: the last full-password use is too old, the device restarted with no
     * server-attested time since, or the wall clock was set back.
     */
    PASSWORD_DUE,
}

/** Whether a fill can start in an extension, before any prompt. */
sealed class ExtensionAvailability {
    /** The gates hold: a fill may start for the account of [emailNorm]. */
    class Ready internal constructor(val emailNorm: String) : ExtensionAvailability()

    /** [gate] refused: nothing is prompted. */
    class Refused internal constructor(val gate: ExtensionGate) : ExtensionAvailability()
}

/** What an unlock for a fill in an extension came to. */
sealed class ExtensionUnlock {
    /** The fill snapshot is open: the fill answers. */
    data object Unlocked : ExtensionUnlock()

    /** [gate] refused before any prompt. */
    class Refused internal constructor(val gate: ExtensionGate) : ExtensionUnlock()

    /** The person cancelled the prompt. */
    data object Cancelled : ExtensionUnlock()

    /** The prompt refused (a lockout, a sensor failure): the app is the way in now. The key is kept. */
    data object UseApp : ExtensionUnlock()

    /** The platform key is gone or no longer opens the record. Nothing was destroyed here: the app decides. */
    data object KeyGone : ExtensionUnlock()

    /** The key was released, and no fill snapshot is there. */
    data object FillCopyAbsent : ExtensionUnlock()

    /** The key was released, and the fill snapshot did not open as the record's account at its origin. */
    data object FillCopyUnreadable : ExtensionUnlock()

    /** The fill was closed while the prompt was up: nothing of the release was kept. */
    data object Closed : ExtensionUnlock()
}

/** The kind of a [PasskeyMade], one value each, for a caller that switches on a value rather than a type. */
enum class PasskeyAnswer { MADE, EXCLUDED, NOT_SUPPORTED, NOT_KEPT, INVALID }

/**
 * How making a passkey in an extension ended ([ExtensionFill.makePasskey]). No answer carries the private key or any
 * words: a caller says each in its own wording.
 */
sealed class PasskeyMade(val answer: PasskeyAnswer) {
    /** Made and kept for the app: the new credential's id and the attestation object to answer the site with. */
    class Made internal constructor(credentialId: ByteArray, attestationObject: ByteArray) : PasskeyMade(PasskeyAnswer.MADE) {
        private val id = credentialId.copyOf()
        private val attestation = attestationObject.copyOf()

        val credentialId: ByteArray get() = id.copyOf()
        val attestationObject: ByteArray get() = attestation.copyOf()
    }

    /** The site named a passkey the open copy already holds for it: nothing was made. */
    data object Excluded : PasskeyMade(PasskeyAnswer.EXCLUDED)

    /** The site offers no algorithm this client makes (ES256): nothing was made. */
    data object NotSupported : PasskeyMade(PasskeyAnswer.NOT_SUPPORTED)

    /** A key was made but could not be kept for [reason]; it is gone, and the site gets no answer from it. */
    class NotKept internal constructor(val reason: SaveNotQueued) : PasskeyMade(PasskeyAnswer.NOT_KEPT)

    /** The request is malformed ([fault]): nothing was made. */
    class Invalid internal constructor(val fault: PasskeyRequestFault) : PasskeyMade(PasskeyAnswer.INVALID)
}

/** The credential type of every algorithm a site offers for a passkey. */
private const val PUBLIC_KEY = "public-key"

/** The longest credential id in bytes; a longer id can match no request. */
private const val LONGEST_CREDENTIAL_ID = 1023

/**
 * The fill of a process that is not the app: the iPhone's AutoFill extension, and the Safari extension's native handler.
 * It reads the record the app hands it ([FillUnlockRecord]), applies quick unlock's gates to it on its own clocks,
 * opens the record's sealed account key behind the platform's prompt, and opens the fill snapshot with that key alone.
 * It holds no token and takes no transport: it sends nothing.
 *
 * It never writes the record, never writes or deletes the fill snapshot, and never destroys a platform key: anything in
 * the shared storage can plant a record, and a planted one must not be able to end the person's quick unlock. What it
 * writes to the shared storage is new entries of three queues for the app, each sealed to the account's published key: a
 * login the system asked it to save ([queueSave]), a use of an item it filled ([queueUse]) and a passkey it made
 * ([makePasskey]).
 */
class ExtensionFill(
    private val crypto: CryptoProvider,
    private val record: FillUnlockStore,
    private val fill: FillSnapshotStore,
    private val saves: SaveQueueStore,
    private val wrap: PlatformKeyWrap,
    private val clocks: Clocks,
    private val uses: SaveQueueStore = SaveQueueStore.None,
    /** The passkeys this extension made, waiting for the app ([PasskeyQueue]): a store of their own, never [saves]. */
    private val passkeys: SaveQueueStore = SaveQueueStore.None,
) {
    private val lock = SynchronizedObject()

    /** The open fill snapshot, until [close]. Read and written under [lock]. */
    private var open: FillSnapshotVault? = null

    /** The origin and account of the record [open] was opened for, until [close]. Under [lock]. */
    private var openFor: Pair<String, String>? = null

    /** Bumped by every [unlock] and [close]: an unlock whose prompt outlived a later close keeps nothing. Under [lock]. */
    private var generation = 0

    /** The largest wall time this process has seen: the record's high water is raised by it, never lowered. Under [lock]. */
    private var highWater = 0L

    /**
     * The record as the shared storage holds it, or null: a store that fails, an unknown version or shape, or an origin or
     * account outside the grammar (which has no associated data, [quickUnlockAad]) is none.
     */
    private fun read(): FillUnlockRecord? =
        runCatching { record.read() }.getOrNull()?.let(FillUnlockRecord::decode)?.takeIf { quickUnlockAad(it.origin, it.userId) != null }

    /**
     * Quick unlock's gates over [r]'s inputs and this process's own clocks, as the app's keeper applies them: a strong
     * biometric; the policy, within its age, permits keeping data here; the last full-password use is fresh
     * ([QuickUnlockRules.isFreshPure]) with the high water at the largest of the record's, any wall time this process
     * saw, and now. Null when they hold.
     */
    private fun refusal(r: FillUnlockRecord): ExtensionGate? {
        if (!wrap.strongBiometric()) return ExtensionGate.NO_BIOMETRIC
        val now = clocks.wallMs()
        if (!r.offlineCacheAllowed) return ExtensionGate.POLICY_FORBIDS
        if (!QuickUnlockRules.policyPermits(r.offlineCacheAllowed, r.policyFetchedAtMs, now)) return ExtensionGate.POLICY_STALE
        val hw = synchronized(lock) { maxOf(highWater, r.highWaterWallMs, now).also { highWater = it } }
        val fresh = QuickUnlockRules.isFreshPure(
            QuickUnlockRules.FreshnessInputs(
                nowMs = now,
                elapsedNowMs = clocks.monotonicMs(),
                stampWallMs = r.stampWallMs,
                stampElapsedMs = r.stampMonotonicMs,
                stampBootRefMs = r.stampBootRefMs,
                highWaterWallMs = hw,
                // No server-attested time reaches an extension: across a restart it fails closed, as the app's keeper does.
                serverFloorMs = 0L,
                bootIdNow = clocks.bootId(),
                stampBootId = r.stampBootId,
            ),
        )
        return if (fresh) null else ExtensionGate.PASSWORD_DUE
    }

    /** Whether a fill can start, and for whom. No prompt. */
    fun availability(): ExtensionAvailability {
        val r = read() ?: return ExtensionAvailability.Refused(ExtensionGate.NOTHING_TO_FILL)
        refusal(r)?.let { return ExtensionAvailability.Refused(it) }
        return ExtensionAvailability.Ready(r.emailNorm)
    }

    /**
     * The gates, then the prompt over the record's sealed key (bound to the record's origin and account), then the fill
     * snapshot opened in memory with the released key alone. The released bytes are zeroed before this returns, on every
     * path; nothing is destroyed on any.
     */
    @Throws(CancellationException::class)
    suspend fun unlock(): ExtensionUnlock = unlocked(reason = null)

    /**
     * As [unlock], for a release that names its login: the prompt asks the person to confirm the use of [name]
     * ([PlatformKeyWrap.openToConfirm], with [IosHostChoices.namedUnlockReason]), so a prompt for one login on another
     * site can be refused. [name] comes from the caller: it is cut before it reaches the prompt
     * ([IosHostChoices.promptName]), and the caller checks it against the item once the fill is open. A name with nothing
     * left to show is refused before any prompt, as nothing to fill ([ExtensionGate.NOTHING_TO_FILL]).
     */
    @Throws(CancellationException::class)
    suspend fun unlockNaming(name: String): ExtensionUnlock {
        val reason = IosHostChoices.namedUnlockReason(name) ?: return ExtensionUnlock.Refused(ExtensionGate.NOTHING_TO_FILL)
        return unlocked(reason)
    }

    /**
     * As [unlockNaming], for the unlock before a passkey is made for the site id [rpId]: the prompt asks the person to
     * confirm making a passkey for that site ([IosHostChoices.makePasskeyReason]), the site id cut as a name is. A site
     * id with nothing left to show is refused before any prompt, as nothing to fill ([ExtensionGate.NOTHING_TO_FILL]).
     */
    @Throws(CancellationException::class)
    suspend fun unlockToMakePasskey(rpId: String): ExtensionUnlock {
        val reason = IosHostChoices.makePasskeyReason(rpId) ?: return ExtensionUnlock.Refused(ExtensionGate.NOTHING_TO_FILL)
        return unlocked(reason)
    }

    /** [unlock]'s body: the prompt is the plain unlock with no [reason], and a confirmation that says [reason] with one. */
    private suspend fun unlocked(reason: String?): ExtensionUnlock {
        close()
        val mine = synchronized(lock) { generation }
        val r = read() ?: return ExtensionUnlock.Refused(ExtensionGate.NOTHING_TO_FILL)
        val aad = quickUnlockAad(r.origin, r.userId) ?: return ExtensionUnlock.Refused(ExtensionGate.NOTHING_TO_FILL)
        refusal(r)?.let { return ExtensionUnlock.Refused(it) }
        val sealed = runCatching { Bytes.fromB64(r.sealed) }.getOrNull() ?: return ExtensionUnlock.KeyGone
        val opened = if (reason == null) wrap.open(r.slot, sealed, aad) else wrap.openToConfirm(r.slot, sealed, aad, reason)
        val secret = when (opened) {
            is KeyWrapOpen.Opened -> opened.secret
            KeyWrapOpen.Cancelled -> return if (current(mine)) ExtensionUnlock.Cancelled else ExtensionUnlock.Closed
            KeyWrapOpen.Refused -> return if (current(mine)) ExtensionUnlock.UseApp else ExtensionUnlock.Closed
            // Never destroyed here: a planted record must not be able to end the person's quick unlock.
            KeyWrapOpen.Invalidated -> return if (current(mine)) ExtensionUnlock.KeyGone else ExtensionUnlock.Closed
        }
        val reader = try {
            if (!current(mine)) return ExtensionUnlock.Closed
            VaultKeyReader(r.userId, secret)
        } catch (e: IllegalArgumentException) {
            return ExtensionUnlock.FillCopyUnreadable
        } finally {
            secret.fill(0)
        }
        try {
            val read = FillSnapshotVault.read(crypto, fill, r.origin, r.userId) { purpose, bytes -> reader.openUnderVaultKey(crypto, purpose, bytes) }
            return when (read) {
                is FillSnapshotRead.Opened -> synchronized(lock) {
                    if (generation != mine) {
                        read.vault.close()
                        ExtensionUnlock.Closed
                    } else {
                        open = read.vault
                        openFor = r.origin to r.userId
                        ExtensionUnlock.Unlocked
                    }
                }
                FillSnapshotRead.Absent -> ExtensionUnlock.FillCopyAbsent
                FillSnapshotRead.Unreadable -> ExtensionUnlock.FillCopyUnreadable
            }
        } finally {
            // The snapshot's items are in memory now: the key is not needed again.
            reader.wipe()
        }
    }

    private fun current(mine: Int): Boolean = synchronized(lock) { generation == mine }

    private fun vault(): FillSnapshotVault? = synchronized(lock) { open }

    /** The logins, those matching one of [hosts] first. Empty while not open. */
    fun logins(hosts: List<String>): List<FillLogin> = vault()?.logins(hosts).orEmpty()

    /** Whether [itemId] is a login for one of [identifiers]. False while not open. */
    fun matches(itemId: String, identifiers: List<String>): Boolean = vault()?.matches(itemId, identifiers) ?: false

    fun credential(itemId: String): FillCredential? = vault()?.credential(itemId)

    fun cards(): List<FillCard> = vault()?.cards().orEmpty()

    fun cardField(itemId: String, field: String): String? = vault()?.cardField(itemId, field)

    /** The current one-time code of [itemId] on this process's wall clock; null while not open or when it has none. */
    fun oneTimeCode(itemId: String): String? = vault()?.oneTimeCode(itemId, clocks.wallMs())

    // ---- a request's sites with their kind (the iPhone's AutoFill extension) ----

    /**
     * The logins, those for one of [sites] first. Each site keeps its kind, so an App ID ([FillSiteKind.APP]) marks no
     * login "for this site": it is never read as a web host. Empty while not open.
     */
    fun loginsFor(sites: List<FillSite>): List<FillLogin> = vault()?.loginsFor(sites).orEmpty()

    /** Whether [itemId] is a login for one of [sites]; an App ID matches nothing. False while not open. */
    fun matchesFor(itemId: String, sites: List<FillSite>): Boolean = vault()?.matchesFor(itemId, sites) ?: false

    /**
     * What a tap on login [itemId] in the list of a request for [sites] leads to ([FillPick]); [oneTimeCode] for the list
     * of one-time codes, where a login with no code is not offered. A login for one of the request's web sites is
     * released on the tap alone; every other login asks first, with a confirm drawn from keys of the shared copy: a login
     * of another site names the request's site and its own; a request with no web site (only App IDs, or none) names the
     * login's site alone; a login saved for no web site (an Android app's address only, or none) names the request's site
     * alone, or nothing. Core tells such a login by its addresses only. Not offered while not open, or for a row that is
     * not a login the open copy holds. The same answer stands for every section of the list and every search result.
     */
    fun pick(itemId: String, sites: List<FillSite>, oneTimeCode: Boolean): FillPick = vault()?.pick(itemId, sites, oneTimeCode) ?: FILL_NOT_OFFERED

    /**
     * The list's gated release for a tap on login [itemId] in a request for [sites]: its user name with its password, or
     * with its current one-time code when [oneTimeCode]. [confirmed] is whether the person said yes on the confirm: a
     * login that is not for one of the request's web sites ([pick] asks first) is released only with [confirmed] true,
     * so a declined or unanswered confirm releases nothing. Null for nothing released: not open, not a login the open
     * copy holds, no yes where one is needed, or no code.
     */
    fun release(itemId: String, sites: List<FillSite>, oneTimeCode: Boolean, confirmed: Boolean): FillRelease? {
        val v = vault() ?: return null
        val picked = v.pick(itemId, sites, oneTimeCode)
        if (!picked.offered || (picked.ask != null && !confirmed)) return null
        val credential = v.credential(itemId) ?: return null
        val secret = if (oneTimeCode) v.oneTimeCode(itemId, clocks.wallMs()) ?: return null else credential.password
        return FillRelease(credential.username, secret)
    }

    /**
     * Whether a suggestion the person chose above the keyboard ([identity]: the chosen identity's site, with its kind) may
     * fill login [itemId] without the list: only when it is one the suggestion store may hold for that login now. The
     * request names no page, so nothing is compared with a page; false sends the person to the list. False while not open.
     */
    fun quickTypeFillable(itemId: String, identity: FillSite): Boolean = vault()?.quickTypeFillable(itemId, identity) ?: false

    /**
     * The passkeys the open copy offers for exactly the site id [rpId], newest record first, one per credential id; they
     * name the item, the site, the user name, the credential id and the user handle, never the key. Empty while not open.
     */
    fun passkeys(rpId: String): List<PasskeyOffer> = vault()?.passkeys(rpId).orEmpty()

    /**
     * Sign a passkey sign-in with login [itemId]'s record [credentialId] (as [passkeys] names them), for the request's
     * site id [rpId], its [clientDataHash] and its allow list [allowed] (empty: any). Null while not open, or for no such
     * record or one that does not decode; [PasskeyGetOutcome.NotAllowed] when the record's site id is not exactly [rpId];
     * otherwise [PasskeyAuthenticator.get]'s answer, which refuses a record not in a non-empty allow list. The
     * user-verified flag is set from [userVerified] alone: the caller passes whether its own prompt verified the person
     * for this request. The key record made here is wiped before this returns, also when signing throws.
     */
    fun signPasskey(
        itemId: String,
        credentialId: String,
        rpId: String,
        clientDataHash: ByteArray,
        allowed: List<ByteArray>,
        userVerified: Boolean,
    ): PasskeyGetOutcome? {
        val chosen = vault()?.keyRecord(itemId, credentialId) ?: return null
        try {
            if (chosen.rpId != rpId) return PasskeyGetOutcome.NotAllowed
            return PasskeyAuthenticator.get(PasskeyGetRequest(rpId, allowed, clientDataHash, userVerified), chosen)
        } finally {
            chosen.wipe()
        }
    }

    /**
     * Make a passkey for the site [rpId] and keep it for the app, before the site is answered. Null while not open (as
     * [signPasskey]). The request is built from the parameters alone: the site's own name [rpName], [userHandle],
     * [userName], [userDisplayName], the COSE [algorithms] the site offers, its [excluded] credential ids, the 32-byte
     * [clientDataHash], and [userVerified], whether the caller's own prompt verified the person for this request. The
     * open copy's passkeys for exactly [rpId] are what the exclusion is checked against.
     *
     * Before anything is made, a site id the app's save step would refuse ([isPlainSiteId]) answers
     * [PasskeyMade.Invalid] with [PasskeyRequestFault.RP_ID_NOT_PLAIN], and an empty one [PasskeyRequestFault.RP_ID_EMPTY].
     * On a new key, in this order: the key becomes the vault's record ([PasskeyRecord], with the request's names and this
     * process's wall time), the record must read back as itself in the vault's format, it is sealed to the published key
     * of the open copy's own account, and it is added to the waiting passkeys ([PasskeyQueue.enqueueOrWhy], which never
     * replaces); only once that add said yes is the attestation handed out ([PasskeyMade.Made]). Any step before that
     * failing answers [PasskeyMade.NotKept] with its reason, and nothing is left behind; a throw is
     * [SaveNotQueued.FAULT]. Every copy of the private key held here is zeroed on every way out, the open copy's key
     * records included. [site] is the page's address when the caller has one. Sends nothing.
     */
    fun makePasskey(
        rpId: String,
        rpName: String?,
        userHandle: ByteArray,
        userName: String,
        userDisplayName: String?,
        algorithms: List<Long>,
        excluded: List<ByteArray>,
        clientDataHash: ByteArray,
        userVerified: Boolean,
        site: String?,
    ): PasskeyMade? {
        val (v, account) = synchronized(lock) { open to openFor }
        if (v == null || account == null) return null
        // The rule the app's save step applies, held before anything is made: an empty id keeps its own fault.
        if (rpId.isEmpty()) return PasskeyMade.Invalid(PasskeyRequestFault.RP_ID_EMPTY)
        if (!isPlainSiteId(rpId)) return PasskeyMade.Invalid(PasskeyRequestFault.RP_ID_NOT_PLAIN)
        var existing: List<PasskeyKeyRecord> = emptyList()
        var created: PasskeyCreateOutcome? = null
        try {
            existing = v.passkeys(rpId).mapNotNull { o ->
                Bytes.fromB64Canonical(o.credentialId)?.takeIf { it.size in 1..LONGEST_CREDENTIAL_ID }?.let { PasskeyKeyRecord(it, o.rpId, ByteArray(0), ByteArray(0), PasskeyAuthenticator.ALG_ES256) }
            }
            val request = PasskeyCreateRequest(
                rpId, rpName, userHandle, userName, userDisplayName,
                algorithms.map { PublicKeyCredentialParam(PUBLIC_KEY, it) }, excluded, clientDataHash, userVerified,
            )
            // Not backed up: the site is answered while the passkey waits on this device, before the server holds it.
            val outcome = PasskeyAuthenticator.create(crypto, request, existing, backedUp = false).also { created = it }
            return when (outcome) {
                is PasskeyCreateOutcome.Created -> kept(outcome, request, account, site)
                PasskeyCreateOutcome.Excluded -> PasskeyMade.Excluded
                PasskeyCreateOutcome.NotSupported -> PasskeyMade.NotSupported
                is PasskeyCreateOutcome.Invalid -> PasskeyMade.Invalid(outcome.fault)
            }
        } catch (e: Exception) {
            return PasskeyMade.NotKept(SaveNotQueued.FAULT)
        } finally {
            existing.forEach { it.wipe() }
            (created as? PasskeyCreateOutcome.Created)?.record?.wipe()
        }
    }

    /** [makePasskey]'s steps for a new key: the record, its read-back, the seal and the add, then the answer. */
    private fun kept(created: PasskeyCreateOutcome.Created, request: PasskeyCreateRequest, account: Pair<String, String>, site: String?): PasskeyMade {
        val made = created.record
        val id = made.credentialId
        val handle = made.userHandle
        val pkcs8 = made.privateKeyPkcs8()
        try {
            val record = PasskeyRecord(
                credentialId = Bytes.toB64(id), rpId = made.rpId, rpName = request.rpName, userHandle = Bytes.toB64(handle),
                userName = request.userName, userDisplayName = request.userDisplayName, alg = made.alg, privateKey = Bytes.toB64(pkcs8),
                createdAt = clocks.wallMs(),
            )
            if (!PasskeyQueue.readsBack(record, id, handle, pkcs8)) return PasskeyMade.NotKept(SaveNotQueued.FAULT)
            // Sealed only to the open copy's own account at its origin: the exclusion was checked against that copy.
            val published = saves.publication()
            val key = SaveQueue.decodePublication(published) ?: return PasskeyMade.NotKept(SaveNotQueued.NO_PUBLISHED_KEY)
            val here = UseQueue.canonical(account.first) ?: return PasskeyMade.NotKept(SaveNotQueued.NO_PUBLISHED_KEY)
            if (key.userId != account.second || UseQueue.canonical(key.origin) != here) return PasskeyMade.NotKept(SaveNotQueued.NO_PUBLISHED_KEY)
            PasskeyQueue.enqueueOrWhy(passkeys, published, crypto, record, site, record.createdAt)?.let { return PasskeyMade.NotKept(it) }
            return PasskeyMade.Made(id, created.attestationObject)
        } finally {
            pkcs8.fill(0)
            handle.fill(0)
        }
    }

    /**
     * Queue a login to save ([SaveQueue.enqueue]): sealed to the account's published key, an entry of its own, for the
     * app to apply at its next unlock. Needs no unlock and sends nothing; the queue's bounds hold.
     */
    fun queueSave(site: String, username: String, password: String, source: String): SaveQueued =
        runCatching { SaveQueue.enqueue(saves, crypto, site, username, password, clocks.wallMs(), source) }.getOrDefault(SaveQueued.REFUSED)

    /**
     * As [queueSave], answering why nothing was queued ([SaveQueue.enqueueOrWhy]): null once queued, else the reason; a
     * throw is [SaveNotQueued.FAULT].
     */
    fun queueSaveOrWhy(site: String, username: String, password: String, source: String): SaveNotQueued? =
        runCatching { SaveQueue.enqueueOrWhy(saves, crypto, site, username, password, clocks.wallMs(), source) }.getOrDefault(SaveNotQueued.FAULT)

    /**
     * [queueSave] for a save request whose site is [site], kind and value as the system gave them. A site the system
     * named only by an App ID is refused ([SaveQueued.REFUSED]) and nothing is queued: an App ID names an app, never a web
     * site, and every client would read it as one. [displayName] is the request's display name, which the system sets
     * for an App ID; nothing reads it yet.
     */
    @Suppress("UNUSED_PARAMETER")
    fun queueSave(site: FillSite, displayName: String?, username: String, password: String, source: String): SaveQueued {
        val web = site.web ?: return SaveQueued.REFUSED
        return queueSave(web, username, password, source)
    }

    /**
     * As [queueSave] with a typed [site], answering why nothing was queued: [SaveNotQueued.APP_ID_NOT_A_SITE] for a site
     * the system named only by an App ID (nothing is queued and nothing is written), otherwise [queueSaveOrWhy]'s answer
     * for the domain or web address. [displayName] as in [queueSave].
     */
    @Suppress("UNUSED_PARAMETER")
    fun queueSaveOrWhy(site: FillSite, displayName: String?, username: String, password: String, source: String): SaveNotQueued? {
        val web = site.web ?: return SaveNotQueued.APP_ID_NOT_A_SITE
        return queueSaveOrWhy(web, username, password, source)
    }

    /**
     * Queue a use of [itemId], filled now, for the app to record ([UseQueue.enqueue]): sealed to the account's published
     * key, an entry of its own. Only while the fill is open, only for an item the open copy holds, and only when the
     * published key is the open copy's account at its origin. True once written; false, with nothing written, otherwise,
     * a full queue and a store that fails included. Reads no entry, removes none, sends nothing, and never throws: the
     * fill never waits on it or changes with it.
     */
    fun queueUse(itemId: String): Boolean = runCatching {
        val (v, account) = synchronized(lock) { open to openFor }
        if (v == null || account == null || !v.holds(itemId)) return false
        val published = saves.publication()
        val key = SaveQueue.decodePublication(published) ?: return false
        val here = UseQueue.canonical(account.first) ?: return false
        if (key.userId != account.second || UseQueue.canonical(key.origin) != here) return false
        UseQueue.enqueue(uses, published, crypto, itemId, clocks.wallMs())
    }.getOrDefault(false)

    /** End the fill: the snapshot's items are let go, and an unlock whose prompt is up keeps nothing. Idempotent. */
    fun close() {
        val v = synchronized(lock) {
            generation++
            openFor = null
            open.also { open = null }
        }
        v?.close()
    }
}
