package io.silencelen.andvari.core.ios

import io.silencelen.andvari.core.app.ExtensionAvailability
import io.silencelen.andvari.core.app.ExtensionFill
import io.silencelen.andvari.core.app.ExtensionGate
import io.silencelen.andvari.core.app.ExtensionUnlock
import io.silencelen.andvari.core.app.FillCard
import io.silencelen.andvari.core.app.FillCredential
import io.silencelen.andvari.core.app.FillLogin
import io.silencelen.andvari.core.app.FillPick
import io.silencelen.andvari.core.app.FillRelease
import io.silencelen.andvari.core.app.FillSite
import io.silencelen.andvari.core.app.PasskeyAnswer
import io.silencelen.andvari.core.app.PasskeyMade
import io.silencelen.andvari.core.app.SaveNotQueued
import io.silencelen.andvari.core.app.SaveQueued
import io.silencelen.andvari.core.client.passkey.PasskeyGetOutcome
import io.silencelen.andvari.core.client.session.IosClocks
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.iphone.IphonePasskeyIdentity
import io.silencelen.andvari.core.iphone.iphonePasskeyIdentity
import platform.Foundation.NSUserDefaults
import kotlin.coroutines.cancellation.CancellationException
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * A signed passkey sign-in for the system ([IosExtensionFill.signPasskey]): the credential id, the authenticator data,
 * the signature (ES256, DER) and the user handle, each as STANDARD base64 with padding.
 */
class IosPasskeyAssertion internal constructor(val credentialId: String, val authenticatorData: String, val signature: String, val userHandle: String)

/**
 * How making a passkey ended, for the system ([IosExtensionFill.makePasskey]): [answer] says which; for [PasskeyAnswer.MADE]
 * the credential id and the attestation object are set, each as STANDARD base64 with padding; for
 * [PasskeyAnswer.NOT_KEPT] [reason] is set. Never the private key.
 */
class IosPasskeyMade internal constructor(val answer: PasskeyAnswer, val reason: SaveNotQueued?, val credentialId: String?, val attestationObject: String?)

/**
 * The fill of the iPhone's AutoFill extension and the Safari extension's native handler, by the new path's rules: the
 * shared [ExtensionFill] over the record the app hands its extensions, the fill snapshot and the save queue in the App
 * Group, and the Face ID key wrap. It holds no token, takes no transport and sends nothing; it never writes the record,
 * never writes or deletes the fill snapshot, and never destroys a platform key (all of that is [ExtensionFill]'s). What it
 * writes to the App Group is new entries of the save queue, of the queue of uses and of the waiting passkeys, each sealed
 * to the account's published key.
 *
 * COMPILED, NEVER RUN: everything here compiles for both iPhone targets on Linux against Apple's interfaces; nothing of
 * it has been linked or run.
 */
class IosExtensionFill internal constructor(private val fill: ExtensionFill) {
    /** Whether a fill can start, and for whom, before any prompt ([ExtensionFill.availability]). */
    fun availability(): ExtensionAvailability = fill.availability()

    /** The gates, then the Face ID prompt over the record's key, then the fill snapshot opened in memory ([ExtensionFill.unlock]). */
    @Throws(CancellationException::class)
    suspend fun unlock(): ExtensionUnlock = fill.unlock()

    /**
     * As [unlock], for a release that names its login: the Face ID prompt names [name], cut to one short line, and a name
     * with nothing left to show is refused before any prompt ([ExtensionFill.unlockNaming]). [name] is passed as the
     * caller gave it; the caller checks it against the item once the fill is open.
     */
    @Throws(CancellationException::class)
    suspend fun unlockNaming(name: String): ExtensionUnlock = fill.unlockNaming(name)

    /**
     * As [unlock], before a passkey is made for the site id [rpId]: the Face ID prompt names the site, cut to one short
     * line, and a site id with nothing left to show is refused before any prompt ([ExtensionFill.unlockToMakePasskey]).
     */
    @Throws(CancellationException::class)
    suspend fun unlockToMakePasskey(rpId: String): ExtensionUnlock = fill.unlockToMakePasskey(rpId)

    /** The sentence to say for a refused [gate] ([IosExtensionWords]). */
    fun wordsForGate(gate: ExtensionGate): String = IosExtensionWords.of(gate)

    /** The sentence to say for an unlock's answer; null where it needs none ([IosExtensionWords]). */
    fun wordsForUnlock(unlock: ExtensionUnlock): String? = IosExtensionWords.of(unlock)

    /**
     * The sentence to say for how making a passkey ended ([IosExtensionWords]): one for an excluded, an unsupported and a
     * not kept answer (the same whatever kept it from being kept); null for a made passkey and for a malformed request.
     */
    fun wordsForPasskey(made: IosPasskeyMade): String? = IosExtensionWords.of(made.answer)

    /** The sentence to say for an availability; null while a fill may start ([IosExtensionWords]). */
    fun wordsForAvailability(availability: ExtensionAvailability): String? = IosExtensionWords.of(availability)

    /**
     * The logins, those for one of the request's [sites] first, each site with the kind the system gave it
     * ([ExtensionFill.loginsFor]): an App ID marks no login for this site. Empty while not open.
     */
    fun logins(sites: List<FillSite>): List<FillLogin> = fill.loginsFor(sites)

    /** Whether [itemId] is a login for one of the request's [sites] ([ExtensionFill.matchesFor]). False while not open. */
    fun matches(itemId: String, sites: List<FillSite>): Boolean = fill.matchesFor(itemId, sites)

    /**
     * What a tap on login [itemId] in the list of a request for [sites] leads to ([ExtensionFill.pick]): released on the
     * tap alone ([FillPick.ask] null), a confirm first, or nothing ([FillPick.offered] false). [oneTimeCode] for the list
     * of one-time codes.
     */
    fun pick(itemId: String, sites: List<FillSite>, oneTimeCode: Boolean): FillPick = fill.pick(itemId, sites, oneTimeCode)

    /**
     * The list's gated release ([ExtensionFill.release]): login [itemId]'s user name with its password, or with its
     * current one-time code when [oneTimeCode]; [confirmed] is whether the person said yes on the confirm. Null for
     * nothing released, a confirm with no yes included.
     */
    fun release(itemId: String, sites: List<FillSite>, oneTimeCode: Boolean, confirmed: Boolean): FillRelease? = fill.release(itemId, sites, oneTimeCode, confirmed)

    /**
     * Whether the suggestion the person chose above the keyboard ([identity], with its kind) may fill login [itemId]
     * without the list ([ExtensionFill.quickTypeFillable]). False while not open.
     */
    fun quickTypeFillable(itemId: String, identity: FillSite): Boolean = fill.quickTypeFillable(itemId, identity)

    /** The user name and password of login [itemId]; null while not open or when there is no such login. */
    fun credential(itemId: String): FillCredential? = fill.credential(itemId)

    /** The payment cards (names and masked lines only); empty while not open. */
    fun cards(): List<FillCard> = fill.cards()

    /** One stored field of card [itemId], or null while not open or when it has none. */
    fun cardField(itemId: String, field: String): String? = fill.cardField(itemId, field)

    /** The current one-time code of [itemId]; null while not open or when it has none. */
    fun oneTimeCode(itemId: String): String? = fill.oneTimeCode(itemId)

    /**
     * The passkeys for exactly the site id [rpId] ([ExtensionFill.passkeys]), each with its credential id and user handle
     * as STANDARD base64 with padding, as the system's list gets them; never a key. Empty while not open.
     */
    fun passkeys(rpId: String): List<IphonePasskeyIdentity> = fill.passkeys(rpId).mapNotNull { iphonePasskeyIdentity(it) }

    /**
     * Sign a passkey sign-in ([ExtensionFill.signPasskey]) with login [itemId]'s record [credentialId], for the request's
     * site id [rpId], its [clientDataHash] and its allow list [allowed] (empty: any). Every byte value, in and out, is
     * STANDARD base64 with padding, so no byte array crosses. [userVerified] is whether this extension's own prompt
     * verified the person for this request. Null for every refusal: not open, no such record, a value that does not
     * decode, a site id that is not exactly the record's, a record the allow list leaves out, or a hash that is not 32
     * bytes. Anything thrown while signing (the platform's signer included) is null too: a Kotlin exception that
     * reaches Swift ends the extension's process.
     */
    fun signPasskey(itemId: String, credentialId: String, rpId: String, clientDataHash: String, allowed: List<String>, userVerified: Boolean): IosPasskeyAssertion? = try {
        signed(itemId, credentialId, rpId, clientDataHash, allowed, userVerified)
    } catch (t: Throwable) {
        null
    }

    private fun signed(itemId: String, credentialId: String, rpId: String, clientDataHash: String, allowed: List<String>, userVerified: Boolean): IosPasskeyAssertion? {
        val id = standardBytes(credentialId)?.takeIf { it.isNotEmpty() } ?: return null
        val hash = standardBytes(clientDataHash) ?: return null
        val allow = allowed.map { standardBytes(it) ?: return null }
        val signed = fill.signPasskey(itemId, Bytes.toB64(id), rpId, hash, allow, userVerified) as? PasskeyGetOutcome.Signed ?: return null
        return IosPasskeyAssertion(standard(signed.credentialId), standard(signed.authenticatorData), standard(signed.signature), standard(signed.userHandle))
    }

    /**
     * Make a passkey for the site [rpId] and keep it, sealed, for the app ([ExtensionFill.makePasskey]); answer the site
     * only with a [PasskeyAnswer.MADE] answer, which comes once the passkey is written. Every byte value, in and out, is
     * STANDARD base64 with padding: the [userHandle], the [excluded] credential ids and the [clientDataHash]; a value that
     * does not decode is [PasskeyAnswer.INVALID]. [acceptsEs256] is whether the site offers ES256 (COSE -7), the one
     * algorithm this client makes: the list handed on is -7 alone when it does and empty when it does not, so the caller
     * builds no list of numbers. [userVerified] is whether this extension's own prompt verified the person for this
     * request; [site] is the page's address when the system gives one. Null while not open. Anything thrown is
     * [PasskeyAnswer.NOT_KEPT] with [SaveNotQueued.FAULT]: a Kotlin exception that reaches Swift ends the extension's
     * process.
     */
    fun makePasskey(
        rpId: String,
        rpName: String?,
        userHandle: String,
        userName: String,
        userDisplayName: String?,
        acceptsEs256: Boolean,
        excluded: List<String>,
        clientDataHash: String,
        userVerified: Boolean,
        site: String?,
    ): IosPasskeyMade? = try {
        made(rpId, rpName, userHandle, userName, userDisplayName, if (acceptsEs256) listOf(ES256) else emptyList(), excluded, clientDataHash, userVerified, site)
    } catch (t: Throwable) {
        IosPasskeyMade(PasskeyAnswer.NOT_KEPT, SaveNotQueued.FAULT, null, null)
    }

    private fun made(
        rpId: String,
        rpName: String?,
        userHandle: String,
        userName: String,
        userDisplayName: String?,
        algorithms: List<Long>,
        excluded: List<String>,
        clientDataHash: String,
        userVerified: Boolean,
        site: String?,
    ): IosPasskeyMade? {
        val invalid = IosPasskeyMade(PasskeyAnswer.INVALID, null, null, null)
        val handle = standardBytes(userHandle) ?: return invalid
        val hash = standardBytes(clientDataHash) ?: return invalid
        val exclude = excluded.map { standardBytes(it) ?: return invalid }
        val out = fill.makePasskey(rpId, rpName, handle, userName, userDisplayName, algorithms, exclude, hash, userVerified, site) ?: return null
        return when (out) {
            is PasskeyMade.Made -> IosPasskeyMade(PasskeyAnswer.MADE, null, standard(out.credentialId), standard(out.attestationObject))
            is PasskeyMade.NotKept -> IosPasskeyMade(PasskeyAnswer.NOT_KEPT, out.reason, null, null)
            else -> IosPasskeyMade(out.answer, null, null, null)
        }
    }

    /**
     * Queue a login the system asked this extension to save: sealed to the account's published key, an entry of its own,
     * for the app to show and import at its next unlock ([ExtensionFill.queueSave]). Needs no unlock and sends nothing.
     * [site] is the request's site with the kind the system gave it: one named only by an App ID is refused.
     */
    fun queueSave(site: FillSite, displayName: String?, username: String, password: String): SaveQueued = fill.queueSave(site, displayName, username, password, SOURCE)

    /**
     * As [queueSave], answering why nothing was queued ([ExtensionFill.queueSaveOrWhy]): null once queued, else the
     * reason, whose sentence is [IosExtensionWords.of]. A site the system named only by an App ID is refused
     * ([SaveNotQueued.APP_ID_NOT_A_SITE]); [displayName] is the request's display name.
     */
    fun queueSaveOrWhy(site: FillSite, displayName: String?, username: String, password: String): SaveNotQueued? =
        fill.queueSaveOrWhy(site, displayName, username, password, SOURCE)

    /**
     * Queue a use of [itemId], filled now, for the app to record at its next read of the queues ([ExtensionFill.queueUse]):
     * only while open and for an item the open copy holds. True once written. Never throws, and the fill never waits on
     * it or changes with it.
     */
    fun queueUse(itemId: String): Boolean = fill.queueUse(itemId)

    /** End the fill: the snapshot's items are let go, and an unlock whose prompt is up keeps nothing. Idempotent. */
    fun close() = fill.close()

    companion object {
        /** What a queued save names as where it was caught, as the extensions have always named it. */
        private const val SOURCE = "autofill"

        /** The COSE id of ES256, the one passkey algorithm this client makes. */
        private const val ES256 = -7L

        @OptIn(ExperimentalEncodingApi::class)
        private fun standard(bytes: ByteArray): String = Base64.Default.encode(bytes)

        /** STANDARD padded base64 to bytes; null for anything that does not decode. */
        @OptIn(ExperimentalEncodingApi::class)
        private fun standardBytes(text: String): ByteArray? = try {
            Base64.Default.decode(text)
        } catch (e: IllegalArgumentException) {
            null
        }

        /**
         * The entry of an extension's process over the shipping layout ([IosAppLayout.shipping]), or null where the
         * layout has no group folder (the App Group is not provisioned) or anything fails. It builds no engine, opens no
         * database, takes no transport and reads no token.
         */
        fun shipping(): IosExtensionFill? = runCatching { over(IosAppLayout.shipping()) }.getOrNull()

        /**
         * The origin of the server the app uses, as the app published it in its App Group's suite ([GroupServerShare]);
         * null with no group, when none is published, or on any fault. For the Safari extension's native handler.
         */
        fun appServer(): String? = serverOver { IosAppLayout.shipping() }

        /**
         * Whether andvari is the enabled AutoFill provider, as the app last wrote it into its App Group's suite; false with
         * no group, when never written, or on any fault.
         */
        fun providerEnabled(): Boolean = providerFlagOver { IosAppLayout.shipping() }

        /**
         * The folder of the save queue the app reads ([IosAppLayout.saveQueueDir]: its published key `key.json` and the
         * entries `q-<id>.json`), as a path; null with no group folder or on any fault. The folder may not exist yet.
         */
        fun savesFolder(): String? = savesFolderOver { IosAppLayout.shipping() }

        internal fun serverOver(layout: () -> IosAppLayout): String? = runCatching { serverIn(layout()) }.getOrNull()

        internal fun providerFlagOver(layout: () -> IosAppLayout): Boolean = runCatching { providerFlagIn(layout()) }.getOrDefault(false)

        internal fun savesFolderOver(layout: () -> IosAppLayout): String? = runCatching { savesFolderIn(layout()) }.getOrNull()

        internal fun serverIn(layout: IosAppLayout): String? {
            val suite = layout.groupSuite ?: return null
            return UserDefaultsPrefs(suite).getString(IosAppLayout.SERVER_KEY)
        }

        internal fun providerFlagIn(layout: IosAppLayout): Boolean {
            val suite = layout.groupSuite ?: return false
            return NSUserDefaults(suiteName = suite).boolForKey(IosAppLayout.PROVIDER_FLAG_KEY)
        }

        internal fun savesFolderIn(layout: IosAppLayout): String? = layout.saveQueueDir

        /**
         * The entry over [layout]'s group folder: the record, the fill snapshot, the save queue and the queue of uses with
         * the protection classes the app gives them, the extensions' Face ID key wrap ([IosAppSeam.extensionFaceIdKeyWrap])
         * with the app's words, and one crypto provider shared by the wrap and the fill. Null with no group folder or on a
         * fault.
         */
        internal fun over(layout: IosAppLayout): IosExtensionFill? {
            val record = layout.fillUnlockPath ?: return null
            val snapshot = layout.fillSnapshotPath ?: return null
            val saves = layout.saveQueueDir ?: return null
            val uses = layout.useQueueDir ?: return null
            val passkeys = layout.passkeyQueueDir ?: return null
            return runCatching { built(layout, record, snapshot, saves, uses, passkeys) }.getOrNull()
        }

        private fun built(layout: IosAppLayout, record: String, snapshot: String, saves: String, uses: String, passkeys: String): IosExtensionFill {
            val crypto = createCryptoProvider()
            return IosExtensionFill(
                ExtensionFill(
                    crypto = crypto,
                    record = FileFillUnlock(record, FileClasses.OPEN_OR_NEW),
                    fill = FileFillSnapshots(snapshot, FileClasses.OPEN_OR_NEW),
                    saves = FileSaveQueue(saves),
                    wrap = IosAppSeam.extensionFaceIdKeyWrap(layout, crypto, IosHostChoices::faceIdWords),
                    clocks = IosClocks,
                    uses = FileSaveQueue(uses),
                    passkeys = FileSaveQueue(passkeys, keepsAll = true, inBackup = true),
                ),
            )
        }
    }
}
