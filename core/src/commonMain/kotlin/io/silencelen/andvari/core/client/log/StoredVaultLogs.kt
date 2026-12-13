package io.silencelen.andvari.core.client.log

import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.net.ORIGIN_STOPPED
import io.silencelen.andvari.core.client.net.originStopped
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.state.AcceptedRecord
import io.silencelen.andvari.core.client.state.AccountMerge
import io.silencelen.andvari.core.client.state.AccountStateStore
import io.silencelen.andvari.core.client.state.VaultRecord
import io.silencelen.andvari.core.client.state.VaultRecordBatching
import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoException
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.HybridKeyNotAnchoredException
import io.silencelen.andvari.core.crypto.HybridRecipientKeyRefusedException
import io.silencelen.andvari.core.crypto.HybridSeal
import io.silencelen.andvari.core.crypto.HybridSizes
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.crypto.KeysGoneException
import io.silencelen.andvari.core.crypto.MlKem768
import io.silencelen.andvari.core.crypto.MlKemRefusedException
import io.silencelen.andvari.core.client.onboard.GuardedKey
import io.silencelen.andvari.core.client.onboard.GuardedKeyPair
import io.silencelen.andvari.core.model.wire.LogAppendRequest
import io.silencelen.andvari.core.model.wire.LogAppendResponse
import io.silencelen.andvari.core.model.wire.LogDeleted
import io.silencelen.andvari.core.model.wire.LogHead
import io.silencelen.andvari.core.model.wire.LogPage
import io.silencelen.andvari.core.model.wire.SyncGrant
import io.silencelen.andvari.core.model.wire.VaultMemberSummary
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.Checked
import io.silencelen.andvari.core.trust.Checkpoint
import io.silencelen.andvari.core.trust.GrantFields
import io.silencelen.andvari.core.trust.KnownHashes
import io.silencelen.andvari.core.trust.LogEntry
import io.silencelen.andvari.core.trust.TrustGrammar
import io.silencelen.andvari.core.trust.LogKind
import io.silencelen.andvari.core.trust.MemberRole
import io.silencelen.andvari.core.trust.SignedFrame
import io.silencelen.andvari.core.trust.VaultGrant
import io.silencelen.andvari.core.trust.VaultGrantVerdict
import io.silencelen.andvari.core.trust.VaultLog
import io.silencelen.andvari.core.trust.VaultLogVerdict
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import io.silencelen.andvari.core.trust.VaultState
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/** What the vault-log engine needs from the rest of the client (the sync engine and the contact book). */
interface VaultLogHost {
    /** This account's own grant row for [vaultId] from the last sync, or null. */
    fun grantRow(vaultId: String): SyncGrant?

    /** True when [userId] is a contact CURRENT on this device with exactly [identityPub] (design §6.9). */
    fun isCurrentContact(userId: String, identityPub: String): Boolean

    /**
     * The contact book's one shared reader: the pinned keys, the `compared` flag and this device's anchor of [userId],
     * or null when it is no contact here. A value for a contact that must be linked again holds no key and no anchor;
     * only [isCurrentContact] says the contact counts here.
     */
    fun currentContact(userId: String): CurrentContact?

    /** The label to show for a current contact (plain text), or null. */
    fun labelFor(userId: String, identityPub: String): String?

    /** Decrypt the vault's metadata name under [vk]; plain text, or null. Called only after (a)–(c) pass. */
    fun vaultName(vaultId: String, vk: ByteArray): String?

    /** The vault's encrypted metadata for a new vault ([vk], AD `andvari/v1|vaultmeta|…`). */
    fun sealMeta(vaultId: String, vk: ByteArray, name: String): String

    /** The name the server reports for the owner of an unconnected share, shown "as the server reports it". */
    fun serverOwnerName(vaultId: String): String?
}

/**
 * The vault-log engine (design §3): fetch and verify through the trust layer's [VaultLog], adoption by
 * [AdoptionRules], durable per-vault state in device state, the pending-append record, and the
 * account-state writer rules (vault records batched; `accepted` written at creation and on a verified
 * leave or remove of this account).
 *
 * Trust: a served head, `purged`, a grant row's role and the members list never become state; only
 * entries the shared verifier checked against the previous verified state move it. The account's vault record, the vault's
 * checkpoint from a device-link bundle and every hash this device has seen are passed to the verifier as known
 * hashes, so a different entry at one of those positions is a `fork`; the record and the checkpoint are lower
 * bounds too, so a served log that ends below either is withheld (design §3.9, §8.3).
 *
 * [bundleCheckpoint] answers the checkpoint a device-link bundle carried for a vault: the session layer wires it to
 * `BundleCheckpoints(state).get(origin, userId, vaultId)` (null on a device that was not linked).
 */
class StoredVaultLogs(
    private val me: String,
    private val signer: GuardedKeyPair,
    private val boxKeys: GuardedKeyPair,
    private val kemKeys: GuardedKeyPair,
    private val uvk: GuardedKey,
    private val client: WireClient,
    private val crypto: CryptoProvider,
    private val state: DeviceState,
    private val account: AccountStateStore,
    private val host: VaultLogHost,
    private val clock: () -> Long,
    private val bundleCheckpoint: (vaultId: String) -> Checkpoint?,
) : VaultLogEngine {
    @Serializable
    /**
     * A signed frame held until the server's word settles it. [notStored]: written by earlier builds, which took a
     * "slow down" for "not stored"; it is still read from an old record and ignored (an
     * answer the server gives before it looks at the entry is no knowledge). [neverLeft]: no request of it has left this
     * device (it was never sent, or every send was stopped by the device's own guard): only such a change is known not
     * stored. An older record reads false.
     * [acked]: a send of it was answered `200` (the server's word that it took it) and the log as read does not hold it
     * yet. [namedSeq]/[namedHash]: the latest head a `409 log_head_moved` answer to it named, kept so that "not made" is
     * never said from a read that ends before it (a `200`'s head is [ackSeq]/[ackHash]). [heldAt]: the engine's clock when it was first held (an older
     * record is stamped the first time it is seen). [movesOwn]: signed by a move for its own run.
     */
    private data class Pending(
        val vaultId: String, val frame: String, val grant: String? = null, val wrappedVk: String? = null, val metaBlob: String? = null,
        val notStored: Boolean = false,
        val acked: Boolean = false,
        val namedSeq: Long? = null,
        val namedHash: String? = null,
        val heldAt: Long? = null,
        val movesOwn: Boolean = false,
        /** A deletion's read point ([LogAction.DeleteVault.itemsAtMost]): unsigned, sent beside the frame at every post. */
        val itemsAtMost: Long? = null,
        /**
         * How many sends of it were started, by any engine over this device's records. Each send writes the record "cannot
         * tell" with its own number before it leaves; a "slow down" makes it "known not stored" again only while the record
         * still carries that send's number (no send started after it) and every earlier send was answered so.
         */
        val sends: Long = 0,
        /**
         * The highest head a `200` answer to it named at or beyond its position ([acked]), in fields of its own: never
         * overwritten by a refusal's head ([namedSeq] is a `409`'s) nor taken away by a later answer naming a lower one. A
         * `200` naming a head below its position is no answer about it: it sets neither [acked] nor these. The server said it holds this frame at its position under that head, so a verified log
         * that does not hold the frame, with another entry at either position, contradicts the server's answer where the
         * head is at or beyond the frame ([contradiction]).
         */
        val ackSeq: Long? = null,
        val ackHash: String? = null,
        /**
         * An addition signed for a contact whose codes were not compared, at the person's word after the warning: sent again
         * only while that contact is current here with the same key ([letGoForContact]), compared or not. False for every
         * other record, an older one included: an addition is then sent again only while its contact is still compared.
         */
        val uncompared: Boolean = false,
        /**
         * The leave of a decline: the place of the `add` it declines, and [answeredAt], the decline record's own time, also
         * where its write was not answered (the latest decline of that add given on this device); kept with the leave, it
         * decides nothing now. When the leave is let go is the notes' to say below. Null for every other record, an older
         * one included.
         */
        val declines: Long? = null,
        val answeredAt: Long? = null,
        /**
         * This device's own notes that it took an accept of the same add after the decline: [acceptedHere] where the
         * accept's write was answered as stored, [acceptNotKnown] where its outcome is not known. Once either is set, no
         * decline is left as this device's answer: the leave is let go as soon as the account's record holds an accept of
         * that add, whichever device wrote it ([acceptedSince]); until then, with [acceptNotKnown], it is held, neither sent
         * nor dropped, and the person is asked again, also over a decline in the record, until they answer. Without either,
         * an accept on another device never lets the leave go. Never set from the server or
         * another device.
         */
        val acceptNotKnown: Boolean = false,
        val acceptedHere: Boolean = false,
        val neverLeft: Boolean = false,
        /**
         * An addition's member ML-KEM key anchor as this device held it when the grant was sealed (SHA-256 of the key, lower
         * hex). The held addition is sent again only while the contact still has a key and this device's anchor for it is
         * the same; a record without it (written before grants were sealed to that key) is let go. Null for every other
         * record.
         */
        val memberEkSha256: String? = null,
    )

    /**
     * A place in a vault's history whose signed entry left this device and was let go of before a read settled it
     * (withdrawn, given up, let go for its contact, refused, dropped by a move or at a freeze): the entry's [hash] and
     * [seq], and the heads an answer to it named. While one is kept for a vault, nothing is signed for that vault but a
     * leave from a frozen vault ([append]); it ends only at a read that verified the vault to its served head and shows the
     * place taken (by that entry or another), or free where no request of it ended after the read began ([releaseSent]).
     * The limit of the memories never touches it.
     */
    @Serializable
    private data class Sent(
        val hash: String, val seq: Long,
        val namedSeq: Long? = null, val namedHash: String? = null,
        val ackSeq: Long? = null, val ackHash: String? = null,
    )

    /**
     * A change this device let go of while it may already be stored (withdrawn while its outcome could not be told, or
     * given up after a day): its signed entry's [hash] and [seq], what it was, and the head an answer to it named. Kept
     * while its position is free in the log as verified here; ends when the log holds it (a finding "made after all"),
     * when another entry takes its position, or when the vault's list is full (the oldest go first). Nothing sealed.
     */
    @Serializable
    private data class Watch(
        val hash: String, val seq: Long, val kind: String, val names: String? = null, val signedAt: Long, val why: String,
        val namedSeq: Long? = null, val namedHash: String? = null, val since: Long, val told: Boolean = false,
        /** The head a `200` answer to it named ([Pending.ackSeq]), also one that arrived after it was let go of. */
        val ackSeq: Long? = null, val ackHash: String? = null,
        /** As [HeldChange.memberKey] and [HeldFinding.roleBefore], when it was let go of (null in an older record). */
        val memberKey: String? = null, val roleBefore: String? = null,
    )

    /** A [HeldFinding] at rest, until the layer says it was shown. */
    @Serializable
    private data class Found(
        val id: String, val kind: String, val names: String? = null, val what: String, val letGo: String? = null,
        val final: Boolean = false, val absentAtRead: Boolean = false, val code: String? = null, val signedAt: Long, val at: Long,
        val memberKey: String? = null, val roleBefore: String? = null,
    )

    /**
     * The account's marks of its requests and reads ([Marks]), kept for the account beside [writeLock]: every engine over
     * its records, one built at an unlock among them, sees a request of another that is still out.
     */
    private val marks = marksOf(me)

    /** Per frame hash, how many requests of it are out now; and the frames whose FIRST request is out. */
    private val requestsOut get() = marks.requestsOut
    private val firstOut get() = marks.firstOut

    /** Per vault, how many reads of its log reached the server and verified to the head it served ([refresh]). */
    private val completeReads = HashMap<String, Long>()

    /** Per vault, the count ([Marks.tick]) at which the fetch of the latest read counted in [completeReads] began. */
    private val completeReadStart = HashMap<String, Long>()

    /**
     * Per vault, the count ([Marks.tick]) at which the fetch began of the latest-begun read that the server answered with
     * a history below what this account verified (withheld) or with another entry at a place (a fork): such a read never
     * completes, and it ends the wait of an accept where no leave of this device may be stored ([acceptWaitsForRead]).
     */
    private val shortReadStart = HashMap<String, Long>()

    /**
     * The account's accept of the add at [add], first seen by this engine at the count [at] ([Marks.tick]); [here] when
     * this device gave it ([answerIncoming]), which reads the history itself.
     */
    private class AcceptSeen(val add: Long, val at: Long, val here: Boolean = false)

    /**
     * Per vault, the add whose accept, seen as given on another device, had its one forced read from the app's pass
     * ([readForAcceptSeenElsewhere]). Kept in memory: after a start none is held, so a start may make one more read.
     */
    private val sightRead = HashMap<String, Long>()

    /**
     * Per vault, when this engine first saw the account's accept of an add that this device has not adopted, whether the
     * accept was given here ([answerRules]) or on another device ([noteAcceptSeen]): only a completed read whose fetch
     * began after it takes the accept as a way back in ([acceptWaitsForRead]); a read already on its way does not. The
     * moment belongs to its add: one kept for an earlier add of the vault says nothing of a later one. Kept in memory:
     * after a start none is held, and the first look at a recorded accept notes it before any read of the new run begins.
     */
    private val acceptSeen = HashMap<String, AcceptSeen>()

    /** Per frame hash, the count ([Marks.tick]) at which its last request ended. */
    private val endedAt get() = marks.endedAt

    /**
     * The account's guard: the vault keys below were unwrapped from the account's keys, so they are read
     * and written under its guard and wiped with them, whoever wipes first.
     */
    private val guard = uvk.guard

    /** Where the mark that this account's records stand is kept ([LIVE_PART]). */
    private val liveKey = "ovh.log|$me|$LIVE_PART"

    /**
     * The mark this engine found (or wrote) when it began. Every record write checks that the records still carry it:
     * after [forgetAccount] they carry none (or a later engine's), and this engine writes nothing more. Null where the
     * store could not be read or written when the engine began: such an engine never takes a mark later (an account
     * forgotten meanwhile would get a new one), so it writes nothing and sends no write of the account's state.
     */
    private val liveToken: String? = try {
        synchronized(writeLock) { state.get(liveKey) ?: Bytes.toHexLower(crypto.randomBytes(16)).also { state.set(liveKey, it) } }
    } catch (e: Exception) {
        null
    }

    /**
     * Throws [LogStoreFaultException] where this engine could not establish its mark when it began, and
     * [AccountForgottenException] where the account's records were forgotten since (the mark is gone or another
     * engine's). Called under [writeLock].
     */
    private fun checkLiveLocked() {
        val mine = liveToken ?: throw LogStoreFaultException()
        if (state.get(liveKey) != mine) throw AccountForgottenException()
    }

    /** Before a write of the account's state on the server: nothing is sent for a forgotten account. */
    private fun checkLive() = synchronized(writeLock) { checkLiveLocked() }

    /** Every record this engine writes or removes, only while the account's records stand ([checkLiveLocked]). */
    private fun putRecord(key: String, value: String?) = synchronized(writeLock) {
        checkLiveLocked()
        state.set(key, value)
    }

    private val keys = HashMap<String, ByteArray>()

    /**
     * Per vault, the `seq` of the add for which the key in [keys] was adopted in this run (0: the genesis, for the
     * creator's own vault): a key held for an earlier add ends no wait of a later add's accept ([acceptWaitsForRead]).
     */
    private val keyAdds = HashMap<String, Long>()

    /** Keys held for copy-out after a verified leave or remove ([hold]); never used for a write. */
    private val heldKeys = HashMap<String, ByteArray>()

    /**
     * True until the account state has been read since the last sync round told this engine anything: the answer
     * another device of the account recorded (`accepted`, design §3.6, §5.4) lives there, and this device's copy of it
     * is only as new as its last read. [adoption] reads it at most once per sync round, and only when a vault's latest
     * `add` has no answer in the copy held. A round is the sync's own pass: its [refresh] calls (not forced) all come
     * before its adoptions (`SessionVaultKeys.served`), so however many vaults wait for an answer, the first adoption
     * that needs one reads and the rest of the round (the app's own pass included) uses that copy. A forced refresh (a
     * hint chased while the round applies its items, a post drained, a screen's own look) does not start a round.
     */
    private var accountStale = true

    /** The account state's counter the current sync round's answer carried ([accountStateServed]); null when none. */
    private var roundCounter: Long? = null

    override fun accountStateServed(counter: Long?) {
        roundCounter = counter
    }

    /**
     * Whether this round may find the account state changed (spec 03 §4 `accountStateSeq`): always without a counter or
     * without one held here; with both, unless they are equal. A counter below the one held (a lie, or a server rolled
     * back) or far above it is read, never skipped.
     */
    private fun stateMayHaveMoved(): Boolean {
        val served = roundCounter ?: return true
        val held = account.heldCounter() ?: return true
        return served != held
    }

    /** This device's last self-wrap post for a vault: the grant row's rev when the server answered it, null when it did not, and when. */
    private class WrapPost(val rev: Long?, val at: Long)

    /** Per vault, the last self-wrap post this session made ([ensureSelfWrap]). */
    private val wrapPosts = HashMap<String, WrapPost>()

    init {
        guard.whenWiped { clearKeys() }
    }

    /**
     * [vk] held as [vaultId]'s adopted key, adopted for the add at [add] ([keyAdds]; none: not known), under the guard;
     * once the account is wiped it is zeroed and refused.
     */
    private fun putKey(vaultId: String, vk: ByteArray, add: Long?) {
        try {
            guard.use {
                keys.put(vaultId, vk)?.fill(0)
                if (add == null) keyAdds.remove(vaultId) else keyAdds[vaultId] = add
            }
        } catch (e: KeysGoneException) {
            vk.fill(0)
            throw e
        }
    }

    /** Where this device keeps, per vault, the add whose key it adopted here ([ADOPTED_PART]). */
    private val adoptedKey = "ovh.log|$me|$ADOPTED_PART"

    /**
     * Per vault, the `seq` of the add whose key this device adopted, in any run (0: the genesis, for the creator's own
     * vault): this device's own word, never the server's.
     * None where nothing is stored, and none where the record cannot be read (an earlier build kept none): nothing throws.
     */
    private fun adoptedHere(): Map<String, Long> = try {
        state.get(adoptedKey)?.let { WireJson.json.decodeFromString(MapSerializer(String.serializer(), Long.serializer()), it) } ?: emptyMap()
    } catch (e: Exception) {
        emptyMap()
    }

    /** Records [addSeq] as the add of [vaultId] adopted here; null takes the vault's record out. */
    private fun noteAdoptedHere(vaultId: String, addSeq: Long?) = synchronized(writeLock) {
        checkLiveLocked()
        val before = adoptedHere()
        val after = if (addSeq == null) before - vaultId else before + (vaultId to addSeq)
        if (after != before || (after.isEmpty() && state.get(adoptedKey) != null)) {
            state.set(adoptedKey, if (after.isEmpty()) null else WireJson.json.encodeToString(MapSerializer(String.serializer(), Long.serializer()), after))
        }
    }

    private fun k(vaultId: String, part: String) = recordKey(me, vaultId, part)

    private fun loadState(vaultId: String): VaultState? = state.get(k(vaultId, STATE_PART))?.let(VaultState::decode)?.takeIf { it.vaultId == vaultId }

    private fun loadHashes(vaultId: String): MutableMap<Long, String> = loadHashesOrNull(vaultId) ?: error("unreadable hashes")

    /** Every hash this device verified for [vaultId]: empty when none is stored, null when one is stored and cannot be read. */
    private fun loadHashesOrNull(vaultId: String): MutableMap<Long, String>? {
        val text = state.get(k(vaultId, "hashes")) ?: return HashMap()
        return runCatching { WireJson.json.decodeFromString(MapSerializer(Long.serializer(), String.serializer()), text) }.getOrNull()?.toMutableMap()
    }

    /**
     * True when every trust record this engine keeps for [vaultId] can be read (design §4.4 "A trust record that cannot
     * be read is not an empty one"): the verified hashes, the status flag, the pending record, the account's own copy
     * (its vault record is the log's lower bound) and the device-link bundle's checkpoint. When one cannot, the vault is
     * [VaultLogStatus.Failed] with [RECORD_UNREADABLE]: nothing is fetched, verified, signed or written for it, so no such
     * record is rebuilt from what the server serves. A stored state that does not decode is NOT such a record: the log is
     * replayed from the genesis against the held hashes and the lower bounds (an older state version decodes to null).
     */
    private fun readable(vaultId: String): Boolean = try {
        state.get(k(vaultId, "flag"))
        loadState(vaultId)
        val pending = state.get(k(vaultId, "pending"))
        val sent = state.get(k(vaultId, SENT_PART))
        bundleCheckpoint(vaultId)
        loadHashesOrNull(vaultId) != null && account.localReadable() && (pending == null || decodePending(pending) != null) &&
            (sent == null || decodeSent(sent) != null)
    } catch (e: Exception) {
        // A lock is not an unreadable record: it is said as itself.
        if (e is KeysGoneException) throw e
        false
    }

    private fun decodePending(text: String): Pending? = runCatching { WireJson.json.decodeFromString(Pending.serializer(), text) }.getOrNull()

    private fun decodeSent(text: String): List<Sent>? = runCatching { WireJson.json.decodeFromString(ListSerializer(Sent.serializer()), text) }.getOrNull()

    /** The open places of [vaultId] ([Sent]); a record that cannot be read makes the vault unreadable ([readable]). */
    private fun loadSent(vaultId: String): List<Sent> = state.get(k(vaultId, SENT_PART))?.let { decodeSent(it) ?: error("unreadable sent places") } ?: emptyList()

    /** The record and the account's list of vaults with open places, in one step under [writeLock] (as [savePending]). */
    private fun saveSent(vaultId: String, list: List<Sent>) = synchronized(writeLock) {
        putRecord(k(vaultId, SENT_PART), if (list.isEmpty()) null else WireJson.json.encodeToString(ListSerializer(Sent.serializer()), list))
        val ids = sentIds().toMutableSet()
        if (list.isEmpty()) ids -= vaultId else ids += vaultId
        putRecord(sentIndexKey, ids.sorted().joinToString(",").ifEmpty { null })
    }

    private val sentIndexKey = "ovh.log|$me|sent-index"

    private fun sentIds(): List<String> = state.get(sentIndexKey)?.split(',')?.filter { it.isNotEmpty() } ?: emptyList()

    /**
     * [p]'s place kept open, in the same step as it is let go of: written before the record of [p] is dropped, so that no
     * stop between the two leaves the place free. A place already kept takes the higher heads named.
     */
    private fun keepPlace(p: Pending) {
        val seq = entryOf(p.frame)?.seq ?: return
        val hash = frameHash(p.frame)
        // Read, changed and saved in one step: a release of another place at the same moment is not undone.
        synchronized(writeLock) {
            val list = loadSent(p.vaultId).toMutableList()
            val i = list.indexOfFirst { it.hash == hash }
            val s = Sent(hash, seq, p.namedSeq, p.namedHash, p.ackSeq, p.ackHash)
            if (i < 0) list += s else list[i] = list[i].merged(s.namedSeq, s.namedHash, s.ackSeq, s.ackHash)
            saveSent(p.vaultId, list)
        }
    }

    /** [p] let go of: its place kept open where a request of it may have left this device ([Pending.neverLeft]). */
    private fun letGo(p: Pending) {
        if (!p.neverLeft) keepPlace(p)
        savePending(null, p.vaultId)
    }

    private fun Sent.merged(named: Long?, namedH: String?, ack: Long?, ackH: String?): Sent {
        var s = this
        if (named != null && (s.namedSeq == null || named > s.namedSeq)) s = s.copy(namedSeq = named, namedHash = namedH)
        if (ack != null && (s.ackSeq == null || ack > s.ackSeq)) s = s.copy(ackSeq = ack, ackHash = ackH)
        return s
    }

    /** A head an answer named for an entry already let go of: kept with its open place. */
    private fun noteSent(vaultId: String, hash: String, named: Long?, namedH: String?, ack: Long?, ackH: String?) {
        synchronized(writeLock) {
            val list = loadSent(vaultId)
            if (list.none { it.hash == hash }) return
            saveSent(vaultId, list.map { if (it.hash == hash) it.merged(named, namedH, ack, ackH) else it })
        }
    }

    /**
     * Whether a place of [vaultId] is open: a [Sent] kept for it, or a withdrawal not told yet that an earlier build
     * remembered without one. Nothing is signed for the vault then but a leave from a frozen vault ([append]).
     */
    private fun placeOpen(vaultId: String): Boolean = loadSent(vaultId).isNotEmpty() || untoldWithdrawal(vaultId)

    /**
     * At a read of [vaultId] that reached the server and verified to its served head ([hashes]), whose fetch began at
     * [readStart]: an open place ends where the log holds its entry or another entry at its place, or where the place is
     * free, no `200` named it, the read reaches every head a `409` named, and no request of its entry is out or ended
     * after the read began. A `200` that the log contradicts freezes the vault, and the place stays.
     */
    private fun releaseSent(vaultId: String, hashes: Map<Long, String>, readStart: Long) {
        // One step under [writeLock]: a place kept by another thread meanwhile is never written away by this release.
        synchronized(writeLock) {
            val list = loadSent(vaultId)
            if (list.isEmpty()) return
            val known = hashes.values.toHashSet()
            val keep = list.filter { e ->
                val contradicted = contradiction(e.seq, e.hash, e.ackSeq, e.ackHash, hashes)
                if (contradicted != null) freeze(vaultId, contradicted, e.hash)
                val quiet = (requestsOut[e.hash] ?: 0) == 0 && (endedAt[e.hash] ?: -1L) < readStart
                val settled = e.hash in known || hashes[e.seq] != null || (quiet && e.ackSeq == null && readReachesNamed(e.namedSeq, e.namedHash, hashes))
                contradicted != null || !settled
            }
            if (keep.size != list.size) saveSent(vaultId, keep)
        }
    }

    private fun saveVerified(s: VaultState, hashes: Map<Long, String>) {
        putRecord(k(s.vaultId, STATE_PART), s.encode())
        putRecord(k(s.vaultId, "hashes"), WireJson.json.encodeToString(MapSerializer(Long.serializer(), String.serializer()), hashes))
    }

    /**
     * Saves what a read verified ([s], [hashes]) unless the state stored by now is further on. Two reads of one vault can be
     * under way at once, and a server can make the older one complete last by holding its answer back: a verified head
     * below the stored one is never saved, so a save never goes back and never drops the hash of an entry this device
     * verified (the leave a server would then hide). The stored head is read again under [writeLock], with the save.
     * First, the stored hashes are held against this read's at every position both hold: where one differs, the two reads
     * were served two histories, so nothing is saved and the vault is frozen at the lowest such position, as for a fork a
     * read finds, whichever head is higher. A stored hash record that cannot be read is not written over.
     * False where nothing was saved.
     */
    private fun saveRead(s: VaultState, hashes: Map<Long, String>): Boolean = synchronized(writeLock) {
        val held = loadHashesOrNull(s.vaultId) ?: return@synchronized false
        val parted = held.filter { (seq, hash) -> hashes[seq].let { it != null && it != hash } }.keys.minOrNull()
        if (parted != null) {
            setFlag(s.vaultId, "frozen:$parted")
            return@synchronized false
        }
        val stored = loadState(s.vaultId)
        if (stored != null && stored.head.seq > s.head.seq) return@synchronized false
        // A hash stored for a position this read does not hold (a read that began from fewer) is kept: with one genesis,
        // the two maps agree wherever both hold one (checked above), so what is saved only grows.
        val kept = if (stored != null && stored.genesisHash == s.genesisHash) held.filterKeys { it !in hashes } else emptyMap()
        saveVerified(s, if (kept.isEmpty()) hashes else hashes + kept)
        true
    }

    /**
     * The verified state of [vaultId] and its hashes (null when the stored hashes cannot be read), read together under
     * [writeLock], so that a save of both by another read ([saveVerified]) is never seen half done: a state from after it
     * with hashes from before it would make this read save those older hashes over the newer ones. The lock is not held
     * past this look.
     */
    private fun lookAt(vaultId: String): Pair<VaultState?, MutableMap<Long, String>?> =
        synchronized(writeLock) { loadState(vaultId) to loadHashesOrNull(vaultId) }

    /** Status flags: "", "failed:<verdict>", "frozen:<seq>", "withheld:<seq>", "purged:<at>". Frozen is sticky. */
    private fun flag(vaultId: String): String = state.get(k(vaultId, "flag")) ?: ""
    private fun setFlag(vaultId: String, f: String) { if (!flag(vaultId).startsWith("frozen:")) putRecord(k(vaultId, "flag"), f.ifEmpty { null }) }

    override fun status(vaultId: String): VaultLogStatus {
        if (!readable(vaultId)) return VaultLogStatus.Failed(vaultId, null, RECORD_UNREADABLE)
        val s = loadState(vaultId) ?: return flag(vaultId).let { f ->
            if (f.startsWith("failed:")) VaultLogStatus.Failed(vaultId, null, f.removePrefix("failed:")) else VaultLogStatus.Unknown(vaultId)
        }
        val v = view(s)
        val f = flag(vaultId)
        return when {
            f.startsWith("frozen:") -> VaultLogStatus.Frozen(vaultId, v, f.removePrefix("frozen:").toLongOrNull() ?: s.head.seq)
            f.startsWith("failed:") -> VaultLogStatus.Failed(vaultId, v, f.removePrefix("failed:"))
            f.startsWith("withheld:") -> VaultLogStatus.Withheld(vaultId, v, f.removePrefix("withheld:").toLongOrNull())
            f.startsWith("purged:") -> VaultLogStatus.Purged(vaultId, v, f.removePrefix("purged:").toLongOrNull() ?: 0)
            me !in s.members -> VaultLogStatus.Removed(vaultId, v, state.get(k(vaultId, "removedBy")) == "owner")
            else -> VaultLogStatus.Verified(vaultId, v, state.get(k(vaultId, "hint")) != null)
        }
    }

    private fun view(s: VaultState) = VerifiedVaultState(
        s.vaultId, s.head.seq, s.head.hash, s.at, s.genesisHash, s.owner, s.ownerKey, s.vkCommit,
        s.members.mapValues { (id, m) -> LogMember(id, m.key, m.role.literal, m.addSeq) },
        s.pending?.let { PendingOffer(it.offerId, it.to, it.toKey, it.expiresAt) }, s.deleteId,
    )

    override suspend fun refresh(vaultId: String, servedSeq: Long?, servedHash: String?, force: Boolean): VaultLogStatus {
        // A stopped origin is not dialed (design §4.4); an unreadable record is not rebuilt from what is served.
        if (client.stopped || !readable(vaultId)) return status(vaultId)
        // Only a sync's own pass opens a new read of the account state, once for the whole round: a forced re-read of one
        // log (a hint chased, a post drained, a screen's own look) is not a sync round.
        // With the sync answer's counter, a round in which it stands where this device last saw it reads nothing (spec 03 §4).
        if (!force) accountStale = stateMayHaveMoved()
        // The verified state and its hashes as one look ([lookAt]): another read saving the two meanwhile is seen whole or not at all.
        val look = lookAt(vaultId)
        var s = look.first
        val checkpoint = bundleCheckpoint(vaultId)
        // A checkpoint above the verified head is a lower bound the served log must still reach: no shortcut then.
        val belowCheckpoint = s != null && checkpoint != null && checkpoint.seq > s.head.seq
        // The account's vault record is a lower bound too (design §3.6 (e), §3.9): a record above the verified head, read
        // from the account's state after this device's last fetch, is one the served log must still reach. No shortcut then.
        val belowRecord = s != null && account.local().vaults[vaultId]?.let { it.genesisHash == s.genesisHash && it.seq > s.head.seq } == true
        // The served head is the verified head: nothing to fetch, unless the vault is withheld or failed, which ends only
        // when a fetch reaches the verified head again (design §3.9: re-checked at every sync while in either state).
        val stuck = flag(vaultId).let { it.startsWith("withheld:") || it.startsWith("failed:") }
        // A place whose entry left this device and was let go of, still open (a withdrawal not told among them): its log is
        // read at every look until a read frees it, so the person is told what the read found. So is the log of a vault
        // whose accept waits for a read ([acceptWaitsForRead]): the look's read settles it with no new answer.
        if (!force && !belowCheckpoint && !belowRecord && !stuck && s != null && servedSeq == s.head.seq && servedHash == s.head.hash && !placeOpen(vaultId) &&
            !acceptWaitsForRead(vaultId, account.local().accepted[vaultId])) {
            // Design §5.4: the batching interval limits the rate and cancels nothing; a deferred head is written now.
            if (guard.locked { keys.containsKey(vaultId) } || account.local().vaults[vaultId] != null) writeVaultRecord(s)
            ensureSelfWrap(s)
            resolveHint(vaultId)
            return status(vaultId)
        }
        val hashes = look.second ?: error("unreadable hashes")
        val record = account.local().vaults[vaultId]
        val known = HashMap(hashes)
        if (record != null && s != null && record.genesisHash != s.genesisHash) { setFlag(vaultId, "frozen:0"); return status(vaultId) }
        record?.let { r -> if (r.seq !in known) known[r.seq] = r.hash }
        checkpoint?.let { c ->
            // Two heads this account's own devices verified name different entries at one position: a fork.
            val held = known[c.seq]
            if (held != null && held != c.hash) { setFlag(vaultId, "frozen:${c.seq}"); return status(vaultId) }
            known[c.seq] = c.hash
        }
        // An accept of an add not adopted here that this engine has not seen yet is noted before the read takes its count:
        // this read, begun after the first sight, counts for it ([acceptWaitsForRead]).
        noteAcceptSeen(vaultId, account.local().accepted[vaultId])
        // Fetch every page after the verified head. The read begins here: a request that ends after this frees no place.
        val readStart = synchronized(writeLock) { ++marks.tick }
        var fetched = fetchFrom(vaultId, s?.head?.seq) ?: return status(vaultId)
        val servedAtHeld = known[fetched.second.head.seq]
        val besideHead = s != null && fetched.second.head.seq <= s.head.seq && servedAtHeld != null && servedAtHeld != fetched.second.head.hash
        // The first entry served after the verified head does not chain onto it: the served chain parted from this
        // device's at or before its head (a server put back from a backup, and written to since).
        val head = s?.head
        val departed = head != null && fetched.first.firstOrNull()?.let { VaultLog.parse(crypto, it).valueOrNull()?.entry }
            ?.let { it.seq == head.seq + 1 && it.prev != head.hash } == true
        val reread = besideHead || departed
        if (reread) {
            // The server names another entry at a position this device verified, or a chain that left it: replay from the
            // genesis with every held hash, so two validly signed entries at one position come out as `fork`. A read that
            // gets no answer leaves the log failed: it is not verified at the head this device holds.
            fetched = fetchFrom(vaultId, null) ?: run {
                setFlag(vaultId, "failed:${VaultLogVerdict.BAD_PREV.code}")
                return status(vaultId)
            }
            s = null
        }
        val frames = fetched.first
        val page = fetched.second
        lastServed[vaultId] = page.head
        readThisRun += vaultId
        // The server named another history than the one this device verified, and the read from the genesis served no
        // entry at all: a history kept from the device. Withheld, its verified state and
        // hashes as they were, until a read verifies a history that fits.
        if (reread && frames.isEmpty()) {
            setFlag(vaultId, "withheld:${page.head.seq}")
            return status(vaultId)
        }
        val heldSeq = maxOf(s?.head?.seq ?: -1, known.keys.maxOrNull() ?: -1)
        // Verify the new entries in one replay (one step per entry, design §3.9), split only after an entry that takes this
        // account out of the vault: its decline record needs the verified state right after it, not the state at the end.
        val removedBefore = s != null && me !in s.members
        // The last exit of this account that this read verified: a removal by the owner, or the person's own leave.
        var lastExit: LogEntry? = null
        var from = 0
        while (from < frames.size) {
            val end = cutAfterOwnExit(frames, from)
            val chunk = frames.subList(from, end)
            val before = s
            val r = VaultLog.replay(crypto, vaultId, chunk, before, KnownHashes { known[it] })
            // The accepted frames sit at consecutive positions after the state they were replayed from.
            val first = (before?.head?.seq ?: -1L) + 1
            for (i in 0 until r.accepted) {
                val hash = SignedFrame.hash(crypto, chunk[i])
                hashes[first + i] = hash
                known[first + i] = hash
            }
            s = r.state
            val verdict = r.verdict
            if (verdict != null) {
                val at = (s?.head?.seq ?: -1L) + 1
                // The held change is let go first: a stop after it leaves the vault unfrozen
                // with nothing held, and the next read finds the parting again.
                if (verdict == VaultLogVerdict.FORK) dropHeldPastFork(vaultId, at)
                if (verdict == VaultLogVerdict.FORK) takeBackMadePastFork(vaultId, at)
                // A history that does not verify saves nothing below what is stored by now; a fork is saved as it is read.
                s?.let { if (verdict == VaultLogVerdict.FORK) saveVerified(it, hashes) else saveRead(it, hashes) }
                setFlag(vaultId, if (verdict == VaultLogVerdict.FORK) "frozen:$at" else "failed:${verdict.code}")
                if (verdict == VaultLogVerdict.FORK) shortReadStart[vaultId] = maxOf(readStart, shortReadStart[vaultId] ?: readStart)
                return status(vaultId)
            }
            // Every frame of the chunk verified, so its last entry (when it is this account's exit) is a verified one.
            val last = VaultLog.parse(crypto, chunk.last())
            if (last is Checked.Ok && isOwnExit(last.value.entry)) {
                lastExit = last.value.entry
                onVerifiedEntry(vaultId, last.value.entry, s!!)
            }
            from = end
        }
        val verified = s ?: return status(vaultId)
        if (verified.head.seq < heldSeq || page.head.seq < verified.head.seq) {
            // The flag first: a stop before the state is written leaves the vault withheld,
            // so no held change is told stored from hashes the server no longer serves.
            setFlag(vaultId, "withheld:${page.head.seq}")
            saveRead(verified, hashes)
            shortReadStart[vaultId] = maxOf(readStart, shortReadStart[vaultId] ?: readStart)
            return status(vaultId)
        }
        // Another read of the vault completed first and saved more: this one is not saved and not counted as a completed
        // read, and its caller gets what is stored.
        if (!saveRead(verified, hashes)) return status(vaultId)
        // A read that reached the server and verified to the head it served: what this device let go of is looked for.
        completeReads[vaultId] = (completeReads[vaultId] ?: 0) + 1
        // A read that began earlier and completes later never moves the newest completed read start backwards: a read begun
        // after an accept was first seen, and completed meanwhile, keeps counting.
        completeReadStart[vaultId] = maxOf(readStart, completeReadStart[vaultId] ?: readStart)
        checkWatches(vaultId, hashes, readStart)
        releaseSent(vaultId, hashes, readStart)
        checkHeld(vaultId, hashes)
        val purged = page.purged
        setFlag(vaultId, if (purged != null && verified.isDeleted && page.head.seq == verified.head.seq) "purged:${purged.purgedAt}" else "")
        noteGrace(verified, page.head, page.deleted, replace = true)
        // The add a held key was adopted for: this device's own stored record of it (kept across a restart), else this run's
        // note. Where this account is a member again under a later add than that one, the key answers an add the log no
        // longer holds for it: one read that shows a removal and a later add leaves the device as two reads would. This goes
        // by the add, never by an exit in this read, since a read from the genesis replays exits the key already outlived.
        val heldFor = adoptedHere()[vaultId] ?: guard.locked { keyAdds[vaultId] }
        val current = adoptedAdd(verified)
        val addedAgain = me in verified.members && heldFor != null && current != null && heldFor != current
        // The key leaves the adopted set (no write under it), and is held for copy-out of the holding area (spec 02 §10.6).
        if ((!removedBefore && me !in verified.members) || addedAgain) {
            guard.locked { keyAdds.remove(vaultId); keys.remove(vaultId) }?.let { hold(verified, it) }
        }
        // The owner's removal of this account, read and verified as its last exit, takes this device's record of the add it
        // adopted; so does a later add of this account than the one adopted. The person's own leave keeps the record, so a
        // read of the log again from its genesis replays that leave as the same leave.
        if ((me !in verified.members && lastExit is LogEntry.Remove) || addedAgain) noteAdoptedHere(vaultId, null)
        // Design §3.6 (e): a record is written when this device adopts the vault or records the person's
        // answer, never because the server listed a log; once it exists it follows the verified head (batched).
        if (guard.locked { keys.containsKey(vaultId) } || account.local().vaults[vaultId] != null) writeVaultRecord(verified)
        if (flag(vaultId).isEmpty()) ensureSelfWrap(verified)
        resolveHint(vaultId)
        return status(vaultId)
    }

    /**
     * Design §3.6 "After adoption": the account's other devices adopt through this device's self-wrap. A post that did
     * not land (no answer, a refusal, an answer the server did not act on) would leave them without the vault until this
     * device next adopted it from the grant, which it never does while it holds the key. So while this device holds the
     * key of a vault it is a member (not the owner) of, and its own grant row as last synced carries no wrap, it posts
     * the wrap again. A post the server answered is not repeated while the row keeps that rev (the row it answered for
     * is still the one served), so a server that keeps serving the row without a wrap gets one post per change of the
     * row; an unanswered or refused post is tried again at a sync at least [WRAP_RETRY_MS] later, never at every sync.
     * The wrap is sealed under the account's guard; the key itself never leaves it.
     */
    private suspend fun ensureSelfWrap(s: VaultState) {
        if (s.owner == me || me !in s.members || s.isDeleted) return
        val row = host.grantRow(s.vaultId) ?: return
        if (row.userId != me || row.wrappedVk.isNotEmpty()) return
        val now = clock()
        val last = wrapPosts[s.vaultId]
        if (last != null && (last.rev == row.rev || (last.rev == null && now >= last.at && now - last.at < WRAP_RETRY_MS))) return
        val wrapped = guard.use { keys[s.vaultId]?.let { vk -> uvk.use { Envelope.sealB64(crypto, it, vk, Ad.vkShared(s.vaultId, me, s.genesisHash)) } } } ?: return
        wrapPosts[s.vaultId] = WrapPost(if (postWrapped(s.vaultId, wrapped)) row.rev else null, now)
    }

    /**
     * The account's copy of the person's answer to [vaultId]'s latest `add` ([latestAdd]), read from the server first when
     * the copy held has none and a sync came since the last read ([accountStale]): the answer may have been given on
     * another device of the account (design §3.6 "so the account's other devices do not ask again"). Served state is
     * merged, never adopted ([AccountStateStore.read]), so the server alone can only withhold an answer, never forge one.
     */
    private suspend fun answeredDoc(latestAdd: Long?, vaultId: String): io.silencelen.andvari.core.client.state.AccountDocument {
        val held = account.local()
        if (latestAdd == null || held.accepted[vaultId]?.addSeq == latestAdd) return held
        if (!accountStale || client.stopped || !account.localReadable()) return held
        accountStale = false
        account.read()
        return account.local()
    }

    /**
     * Design §5.4: a vault-record head the 10-minute batching deferred is written at the first sync, unlock or lock after
     * the interval, whether or not another entry arrives. The sync path does it in [refresh]; the session calls this at
     * unlock and at lock. Sends nothing under a stopped origin, and nothing for a vault whose records cannot be read.
     */
    suspend fun flushVaultRecords() {
        if (client.stopped || !account.localReadable()) return
        for (id in (account.local().vaults.keys + guard.locked { keys.keys.toList() }).sorted()) {
            if (!readable(id)) continue
            loadState(id)?.let { writeVaultRecord(it) }
        }
    }

    /** The unresolved item hint (FC-10) as `seq:hash`, cleared once the verified log holds that hash at that position (design §3.9). */
    private fun resolveHint(vaultId: String) {
        val text = state.get(k(vaultId, "hint")) ?: return
        // A mark written before the hint carried its position ("1") names nothing to wait for: the next verify clears it.
        val seq = text.substringBefore(':').toLongOrNull()
        if (seq != null && loadHashes(vaultId)[seq] != text.substringAfter(':')) return
        putRecord(k(vaultId, "hint"), null)
        putRecord(k(vaultId, "hintChase"), null)
    }

    /**
     * Remembers an unresolved hint: the latest one named. Any writer can put any head on an item, so no hint is kept
     * beyond the next one that resolves (a resolved chase clears the mark, as does a sync that verifies the latest).
     */
    private fun markHint(vaultId: String, seq: Long, hash: String) = putRecord(k(vaultId, "hint"), "$seq:$hash")

    /** Every page after [after] (null: from the genesis) up to the served head, or null when unreachable. */
    private suspend fun fetchFrom(vaultId: String, after: Long?): Pair<List<ByteArray>, LogPage>? {
        val frames = ArrayList<ByteArray>()
        var cursor = after
        var pages = 0
        while (true) {
            val r = client.call(WireRoute.LOG_FETCH, mapOf("vaultId" to vaultId), cursor?.let { "after=$it" },
                decode = { WireJson.json.decodeFromString(LogPage.serializer(), it) })
            val page = (r as? WireResult.Ok)?.value ?: return null
            for (e in page.entries) frames += runCatching { Bytes.fromB64(e) }.getOrElse { ByteArray(0) }
            val last = cursor?.let { it + page.entries.size } ?: (page.entries.size - 1L)
            if (page.entries.isEmpty() || last >= page.head.seq || ++pages > MAX_PAGES) return frames to page
            cursor = last
        }
    }

    /**
     * The writer rule of design §5.4: a verified leave or remove of this account declines its current add. The
     * decline goes through the merge's own pick, so a record for a HIGHER `addSeq` (a later re-add this account
     * answered) is never rolled back by replaying an older leave; for the same `addSeq` the decline wins.
     */
    /** A `leave` by this account or a `remove` of it: the entries [onVerifiedEntry] acts on. */
    private fun isOwnExit(entry: LogEntry): Boolean =
        (entry is LogEntry.Leave && entry.actor == me) || (entry is LogEntry.Remove && entry.member == me)

    /**
     * The end (exclusive) of the replay chunk starting at [from]: just after the first frame that parses as this
     * account's exit, or the end of [frames]. The parse only places the cut; the replay alone decides what verified.
     */
    private fun cutAfterOwnExit(frames: List<ByteArray>, from: Int): Int {
        for (i in from until frames.size) {
            val p = VaultLog.parse(crypto, frames[i])
            if (p is Checked.Ok && isOwnExit(p.value.entry)) return i + 1
        }
        return frames.size
    }

    private suspend fun onVerifiedEntry(vaultId: String, entry: LogEntry, after: VaultState) {
        if (!isOwnExit(entry)) return
        val addSeq = AdoptionRules.latestAddSeq(after, me) ?: 0L
        val held = account.local().accepted[vaultId]
        // The leave of this device's own decline, after which this device itself took an accept of the same add that the
        // record holds: the record keeps the accept. Only this device's own notes tell it:
        // two devices' clocks are never compared for it. The kept copy's line is that of a person's own leave: this device
        // cannot always tell whether the leave reached the server before or after the accept, so nothing in this version
        // produces the line of a decline that reached the server after the accept ([declinedAfterAccept]).
        val mine = pendingRecord(vaultId)?.takeIf { it.declines != null && entryOf(it.frame) == entry && (it.acceptedHere || it.acceptNotKnown) }
        if (entry is LogEntry.Leave && mine != null && held != null && held.decision == AcceptedRecord.ACCEPT && held.addSeq == addSeq) {
            putRecord(k(vaultId, "removedBy"), "self")
            return
        }
        // A leave that declines an add which followed this account's removal by the owner (no accept of that add is held)
        // ends the wait that removal began: the owner's removal stays the reason, however the two were read. This device's
        // own stored record of the add it adopted counts as an accept of that add: a leave made on another device that read
        // it first has written a decline of the add into the account's record by then, and the leave is still the person's
        // own. The record outlives the leave, so a replay of the leave tells the same; it is taken out when a read shows the
        // owner's removal of this account or a later add of it, so a later removal brings the owner's mark back.
        val acceptedThisAdd = (held != null && held.decision == AcceptedRecord.ACCEPT && held.addSeq == addSeq) || adoptedHere()[vaultId] == addSeq
        val endsRemovalsWait = entry is LogEntry.Leave && !acceptedThisAdd && state.get(k(vaultId, "removedBy")) == "owner"
        putRecord(k(vaultId, "removedBy"), if (entry is LogEntry.Remove || endsRemovalsWait) "owner" else "self")
        if (held != null && held.addSeq > addSeq) return
        checkLive()
        account.update { doc ->
            val decline = AcceptedRecord(vaultId, after.owner, addSeq, clock(), AcceptedRecord.DECLINE)
            val cur = doc.accepted[vaultId]
            val pick = if (cur == null) decline else AccountMerge.pickAccepted(cur, decline)
            if (pick == cur || (cur != null && cur.addSeq == addSeq && cur.decision == AcceptedRecord.DECLINE)) doc
            else doc.copy(accepted = doc.accepted + (vaultId to pick))
        }
    }

    private suspend fun writeVaultRecord(s: VaultState) {
        // The record follows only a log this device verified to the head the server serves (design §3.6 (e)): nothing is
        // written while the log is withheld, frozen or failed, not at an adoption and not at the flush of an unlock.
        val log = status(s.vaultId)
        if (log is VaultLogStatus.Withheld || log is VaultLogStatus.Frozen || log is VaultLogStatus.Failed) return
        val candidate = VaultRecord(s.vaultId, s.genesisHash, s.head.seq, s.head.hash)
        val existing = account.local().vaults[s.vaultId]
        val last = state.get(k(s.vaultId, "recordAt"))?.toLongOrNull()
        val now = clock()
        if (!VaultRecordBatching.due(existing, candidate, last, now)) return
        checkLive()
        account.update { doc ->
            val cur = doc.vaults[s.vaultId]
            if (cur != null && (cur.genesisHash != candidate.genesisHash || cur.seq >= candidate.seq)) doc
            // The new head keeps what the held record carries beside it, as the document given to this update holds it
            // (not as an earlier read saw it): its `parted` mark, which a device that lost it would open, and the fields
            // this build does not know.
            else doc.copy(vaults = doc.vaults + (s.vaultId to candidate.copy(extra = cur?.extra ?: emptyMap(), parted = cur?.parted)))
        }
        putRecord(k(s.vaultId, "recordAt"), now.toString())
    }

    override suspend fun adoption(vaultId: String): Adoption = adoptionRules(vaultId).also { noteVerdict(vaultId, it) }

    override suspend fun readForAcceptSeenElsewhere(vaultId: String): Boolean {
        if (client.stopped || !readable(vaultId) || !account.localReadable()) return false
        val accepted = account.local().accepted[vaultId] ?: return false
        if (!acceptWaitsForRead(vaultId, accepted)) return false
        // Only an accept seen as given elsewhere: one given here read the history when it was given.
        val seen = acceptSeen[vaultId]?.takeIf { it.add == accepted.addSeq && !it.here } ?: return false
        if (sightRead[vaultId] == seen.add) return false
        // Noted before the read, so a read that fails, ends short or finds nothing new is not made again for this sight.
        sightRead[vaultId] = seen.add
        refresh(vaultId, null, null, force = true)
        return true
    }

    /**
     * The vaults whose latest verdict this engine handed out ([adoption], [answerIncoming]) is [Adoption.AskAccept], each
     * with the place in the vault's log of the `add` that verdict asked about: an invitation its person can answer on this
     * device. It counts only while that add is this account's latest add in the verified log ([answerable]), so an
     * invitation shown for an earlier add closes nothing for a later one. Kept in memory: after a restart none is open
     * until adoption runs.
     */
    private val asking = HashMap<String, Long>()

    /**
     * A verdict that asks remembers its add; any other verdict ends the invitation. Only an adoption ends a remembered
     * refusal ([answerRefused]): a verdict that does not ask (a grant left out of one answer, or one that does not verify)
     * leaves it, so a server cannot close the copy again by answering differently for one sync.
     */
    private fun noteVerdict(vaultId: String, verdict: Adoption) {
        when (verdict) {
            is Adoption.AskAccept -> asking[vaultId] = verdict.addSeq
            is Adoption.Adopted -> {
                asking -= vaultId
                answerRefused -= vaultId
            }
            else -> asking -= vaultId
        }
    }

    /**
     * The vaults whose invitation of the given `add` no longer closes the kept copy ([answerable]), in this run of the
     * program: an answer to it whose write the server refused to record (refused, or it kept meeting newer writes); every decline of it given on this
     * device, whatever the server answered, did not answer or stored, also one that threw; and every accept of it whose
     * write's outcome this device cannot tell (no answer, an answer that does not say, or a read before it that failed) and which did not
     * take the vault back. Such an invitation may stay to be answered again, but a server
     * cannot hold the copy closed until its day. Remembered for that one add, whatever the verdicts after it, until the
     * vault is adopted; a later add is asked afresh. Kept in memory, as the verdict is:
     * after a restart the copy closes again until such an answer is given again. An accept that throws on this device
     * (its own store) is not remembered: the copy stays closed, and a decline opens it.
     */
    private val answerRefused = HashMap<String, Long>()

    /**
     * Whether this device holds an invitation to [vaultId] that its person can answer now: the latest verdict asked about
     * the latest add of this account in [s], and the account's copy of the answers (as this device holds it, read only)
     * records none for that add. An answer given on another device since then ends it, and so does an answer to that add
     * whose write the server refused, a decline of it given on this device, or an accept of it whose outcome this device
     * cannot tell ([answerRefused]).
     */
    private fun answerable(vaultId: String, s: VaultState): Boolean {
        val add = AdoptionRules.latestAddSeq(s, me) ?: return false
        if (asking[vaultId] != add) return false
        if (answerRefused[vaultId] == add) return false
        val answered = try { account.local().accepted[vaultId] } catch (e: Exception) { if (e is KeysGoneException) throw e; null }
        return answered == null || answered.addSeq != add
    }

    private suspend fun adoptionRules(vaultId: String): Adoption {
        val s = loadState(vaultId) ?: return Adoption.Refused(vaultId, AdoptionRefusal.LOG_NOT_VERIFIED)
        val log = status(vaultId)
        if (log is VaultLogStatus.Failed) return Adoption.Refused(vaultId, AdoptionRefusal.LOG_NOT_VERIFIED)
        val hashes = loadHashes(vaultId)
        val served = (0..s.head.seq).map { hashes[it] ?: "" }
        // The answer may have been given on another device of this account: read before deciding (design §3.6).
        val doc = answeredDoc(AdoptionRules.latestAddSeq(s, me), vaultId)
        val row = host.grantRow(vaultId)
        val record = doc.vaults[vaultId]
        val accepted = doc.accepted[vaultId]
        // An accept taken here, or after this device's own decline whose leave may be stored, is not a way back in before a
        // read of the history completed after it: the log may already hold a leave (for this
        // device's own). Whether the accept holds is not known until then, whatever the key's source.
        if (acceptWaitsForRead(vaultId, accepted)) return Adoption.AcceptWaits(vaultId)
        val wrap = row?.wrappedVk?.takeIf { it.isNotEmpty() }
        // A record ahead of, or beside, the served chain gives the key read-only (design §3.6 (e)): the log's own status,
        // withheld or frozen, is what keeps every write out.
        val w = uvk.use { AdoptionRules.checkWrap(crypto, me, it, s, served, wrap, record, accepted, log) }
        if (w is AdoptCheck.Adopt) return adopted(s, w.vk, w.source)
        val refuse = { failed: Set<AdoptCondition> -> refusal(vaultId, failed, s, served, record, log) }
        // Through a grant from a current contact.
        val sealed = row?.signedGrant ?: return refuse((w as AdoptCheck.Refuse).failed)
        // Served text longer than the largest grant a seal can make is refused before it is decoded or any key is used.
        if (sealed.length > HybridSizes.GRANT_SEALED_MAX_CHARS) return Adoption.Refused(vaultId, AdoptionRefusal.GRANT_REFUSED)
        // Served text: one that is not base64url is a refused grant, never an exception.
        val sealedBytes = try {
            Bytes.fromB64(sealed)
        } catch (e: CryptoException) {
            return Adoption.Refused(vaultId, AdoptionRefusal.GRANT_REFUSED)
        }
        // A platform with no ML-KEM engine cannot open the seal: the refused grant, as an engine fault is, nothing kept.
        val read = try {
            boxKeys.use { box ->
                kemKeys.use { kem -> VaultGrant.open(crypto, me, box.publicKey, box.privateKey, kem.publicKey, kem.privateKey, vaultId, sealedBytes, s) }
            }
        } catch (e: CryptoException) {
            return Adoption.Refused(vaultId, AdoptionRefusal.GRANT_REFUSED)
        }
        val opened = when (val g = read) {
            is Checked.Ok -> g.value
            is Checked.Refused -> return Adoption.Refused(
                vaultId,
                if (g.verdict == VaultGrantVerdict.OLD_SEAL) AdoptionRefusal.OLD_SEAL else AdoptionRefusal.GRANT_REFUSED,
            )
        }
        try {
            val actor = opened.add.actor
            val current = host.isCurrentContact(actor, opened.add.ownerKey)
            if (!current) return Adoption.ConnectFirst(vaultId, host.serverOwnerName(vaultId))
            val c = AdoptionRules.checkGrant(crypto, me, s, served, opened, true, record, accepted, log)
            if (c is AdoptCheck.Adopt) {
                // The key is a copy held across the post (a wait): zeroed when the post fails or a lock cancels it;
                // otherwise [adopted] takes it.
                try {
                    postSelfWrap(vaultId, s, c.vk, row?.rev ?: -1L)
                } catch (t: Throwable) {
                    c.vk.fill(0)
                    throw t
                }
                return adopted(s, c.vk, c.source)
            }
            val failed = (c as AdoptCheck.Refuse).failed
            if (failed == setOf(AdoptCondition.SOURCE) && opened.add.seq == AdoptionRules.latestAddSeq(s, me)) {
                // While an accept given here after this device's own decline is not known to be stored, the person is asked
                // again even over a decline in the record: the next answer ends the hold of the leave.
                if (accepted != null && accepted.addSeq == opened.add.seq && accepted.decision == AcceptedRecord.DECLINE && !acceptNotKnownHeld(vaultId, opened.add.seq)) return Adoption.Declined(vaultId)
                val vk = opened.vk
                val name = try { host.vaultName(vaultId, vk) } finally { vk.fill(0) } ?: ""
                // Whether codes were compared is this device's record of the sender, as the owner's side reads it for an add.
                val compared = host.currentContact(actor)?.let { it.identityPub == opened.add.ownerKey && it.compared } == true
                return Adoption.AskAccept(vaultId, actor, host.labelFor(actor, opened.add.ownerKey) ?: "", name, opened.add.seq, compared)
            }
            return refuse(failed)
        } finally {
            opened.wipe()
        }
    }

    override fun reopenAdopted(vaultId: String): Adoption {
        // Reads only: no fetch, no self-wrap post, no vault record. A record that cannot be read reopens nothing.
        if (!readable(vaultId)) return Adoption.Refused(vaultId, AdoptionRefusal.LOG_NOT_VERIFIED)
        val s = loadState(vaultId) ?: return Adoption.Refused(vaultId, AdoptionRefusal.LOG_NOT_VERIFIED)
        val log = status(vaultId)
        if (log is VaultLogStatus.Failed) return Adoption.Refused(vaultId, AdoptionRefusal.LOG_NOT_VERIFIED)
        val doc = account.local()
        // An accept that still waits for a read of the history ([acceptWaitsForRead]) is not a way in at an unlock either:
        // a wrap in the server's grant row is no read, and a key put in memory here would end the wait with none.
        if (acceptWaitsForRead(vaultId, doc.accepted[vaultId])) return Adoption.AcceptWaits(vaultId)
        val wrap = host.grantRow(vaultId)?.wrappedVk?.takeIf { it.isNotEmpty() } ?: return Adoption.Refused(vaultId, AdoptionRefusal.NO_KEY)
        val hashes = loadHashes(vaultId)
        val served = (0..s.head.seq).map { hashes[it] ?: "" }
        val record = doc.vaults[vaultId]
        return when (val w = uvk.use { AdoptionRules.checkWrap(crypto, me, it, s, served, wrap, record, doc.accepted[vaultId], log) }) {
            is AdoptCheck.Adopt -> {
                putKey(vaultId, w.vk, adoptedAdd(s))
                Adoption.Adopted(vaultId, w.source)
            }
            is AdoptCheck.Refuse -> refusal(vaultId, w.failed, s, served, record, log)
        }
    }

    /** The first failing condition, by the design's order; a failing (e) says how it failed ([AdoptionRules.recordRefusal]). */
    private fun refusal(vaultId: String, failed: Set<AdoptCondition>, s: VaultState, served: List<String>, record: VaultRecord?, log: VaultLogStatus): Adoption =
        Adoption.Refused(vaultId, when {
            AdoptCondition.LOG in failed -> AdoptionRefusal.LOG_NOT_VERIFIED
            AdoptCondition.MEMBER in failed -> AdoptionRefusal.NOT_A_MEMBER
            AdoptCondition.COMMIT in failed -> AdoptionRefusal.KEY_COMMIT_MISMATCH
            AdoptCondition.RECORD in failed -> AdoptionRules.recordRefusal(s, served, record, log)
            else -> AdoptionRefusal.NO_KEY
        })

    /** The add of [s] that a key adopted over it answers: this account's latest add, or the genesis for the creator never added. */
    private fun adoptedAdd(s: VaultState): Long? = s.latestAdd(me)?.seq ?: 0L.takeIf { s.creator == me }

    private suspend fun adopted(s: VaultState, vk: ByteArray, source: KeySource): Adoption {
        val add = adoptedAdd(s)
        // After the self-wrap's post (a wait): a lock in it keeps nothing, and the key is zeroed.
        putKey(s.vaultId, vk, add)
        // This device's own record of the add it adopted: an accept of that add is taken at a later start with no read.
        // The creator, while never added, answers the genesis (addSeq 0).
        add?.let { noteAdoptedHere(s.vaultId, it) }
        // Adopting writes the account's vault record (design §3.6 (e)); a no-op when it is already current.
        writeVaultRecord(s)
        return Adoption.Adopted(s.vaultId, source)
    }

    /** After adopting from a grant, post the genesis-bound self-wrap so the account's other devices adopt through it (design §3.6). */
    private suspend fun postSelfWrap(vaultId: String, s: VaultState, vk: ByteArray, rowRev: Long) {
        if (s.owner == me) return
        val at = clock()
        val ok = postWrapped(vaultId, uvk.use { Envelope.sealB64(crypto, it, vk, Ad.vkShared(vaultId, me, s.genesisHash)) })
        wrapPosts[vaultId] = WrapPost(if (ok) rowRev else null, at)
    }

    /**
     * `PUT /vaults/{id}/grant/self-wrap` with [wrapped]: true when the server answered it. The answer decides nothing about
     * the vault (a later sync shows what is stored); it only spaces out [ensureSelfWrap]'s posts.
     */
    private suspend fun postWrapped(vaultId: String, wrapped: String): Boolean {
        val body = WireJson.json.encodeToString(io.silencelen.andvari.core.model.wire.SelfWrapPut.serializer(), io.silencelen.andvari.core.model.wire.SelfWrapPut(wrapped))
        return client.call(WireRoute.VAULT_SELF_WRAP, mapOf("vaultId" to vaultId), bodyJson = body, decode = { it }) is WireResult.Ok
    }

    override suspend fun answerIncoming(ask: Adoption.AskAccept, accept: Boolean): Adoption {
        // A decline opens the kept copy for the add it answers, whatever the server makes of its writes.
        // Remembered before the answer is written, so that it holds also when this device's store throws while the answer
        // is read or written.
        if (!accept) answerRefused[ask.vaultId] = ask.addSeq
        return answerRules(ask, accept).also { noteVerdict(ask.vaultId, it) }
    }

    private suspend fun answerRules(ask: Adoption.AskAccept, accept: Boolean): Adoption {
        // Re-derive the prompt from this device's own verified state; the handed-back object only names the vault.
        val fresh = adoption(ask.vaultId)
        // A prompt shown before this device's record of the sender changed its compared state answers nothing.
        if (fresh !is Adoption.AskAccept || fresh.addSeq != ask.addSeq || fresh.owner != ask.owner || fresh.compared != ask.compared) return fresh
        val decision = if (accept) AcceptedRecord.ACCEPT else AcceptedRecord.DECLINE
        // The answer supersedes any record held for the vault (design §5.4): stamped after it.
        checkLive()
        // A decline takes this device's record of an adoption of the vault: a later accept waits for its read.
        if (!accept) noteAdoptedHere(fresh.vaultId, null)
        // The answer's own time as written, also when the write is not answered.
        var answerAt: Long? = null
        val written = account.update { doc ->
            val at = AccountMerge.supersedingAt(clock(), doc.accepted[fresh.vaultId]?.at)
            answerAt = at
            doc.copy(accepted = doc.accepted + (fresh.vaultId to AcceptedRecord(fresh.vaultId, fresh.owner, fresh.addSeq, at, decision)))
        }
        // Known not recorded (the server refused the write, or it kept meeting newer writes): nothing was decided, and the
        // question stands as it was asked; no leave is signed for a decline that was not recorded. Before, the answer
        // went on as recorded. A write whose outcome is not known goes on below (it may be stored); a decline, whatever
        // its outcome, is already remembered ([answerIncoming]), and an accept whose outcome is not known is remembered
        // below. The kept copy of the vault no longer stays closed for this invitation ([answerRefused]).
        if (written is io.silencelen.andvari.core.client.state.AccountStateWrite.Refused || written is io.silencelen.andvari.core.client.state.AccountStateWrite.Contended) {
            answerRefused[fresh.vaultId] = fresh.addSeq
            return fresh
        }
        // A write whose outcome is not known (no answer to it; also a read before it that failed) cannot be told either way:
        // a result of its own, never "recorded" and never "not recorded".
        val unknown = written is io.silencelen.andvari.core.client.state.AccountStateWrite.Unknown
        // Recording the answer writes the vault record too, so a re-add of the same vault is checked against this genesis.
        loadState(ask.vaultId)?.let { writeVaultRecord(it) }
        if (!accept) {
            // This unlock's leave for the decline: [leaveAgainForDeclines] signs no second one.
            declineLeftHere += ask.vaultId
            // The decline record's own time; where the write did not get as far as the record, the time it would have had.
            val own = answerAt ?: AccountMerge.supersedingAt(clock(), account.local().accepted[fresh.vaultId]?.at)
            // A decline given again while this add's decline leave is held keeps that leave, to be sent byte for byte, with
            // this decline's time and no longer held for an accept ([Pending.acceptNotKnown]).
            keepDecline(fresh.vaultId, fresh.addSeq) { it.copy(answeredAt = own, acceptNotKnown = false, acceptedHere = false) }
            val left = append(ask.vaultId, LogAction.Leave, null, declines = fresh.addSeq, declinedAt = own)
            // A leave the log holds takes this account out of the vault whatever the record says: declined.
            if (unknown && left !is AppendOutcome.Appended) return Adoption.AnswerNotKnown(ask.vaultId, accepted = false, adopted = false)
            return Adoption.Declined(ask.vaultId)
        }
        // The decline's leave of this add notes that this device took an accept after it. One whose write's outcome is not
        // known holds the leave until the account's record holds an accept of the add: neither sent nor dropped.
        if (unknown) keepDecline(fresh.vaultId, fresh.addSeq) { it.copy(acceptNotKnown = true) }
        else keepDecline(fresh.vaultId, fresh.addSeq) { it.copy(acceptedHere = true) }
        // A held leave of this decline that has left the device may be stored, whatever the server answered it (a "slow
        // down" included): the log is read before the accept is taken as a way back in. So is
        // one let go of with its place kept open (refused after the server looked, given up), and so may be the leave of a
        // decline given on another device of the account that this device has not read yet: every accept reads the log
        // once. The accept is taken only where that read completes: one that gets no answer, fails, or is skipped because
        // the origin is stopped leaves it not adopted ([acceptWaitsForRead]) until a later read completes.
        acceptSeen[ask.vaultId] = AcceptSeen(fresh.addSeq, synchronized(writeLock) { marks.tick }, here = true)
        if (!client.stopped) refresh(ask.vaultId, null, null, force = true)
        // An accept whose outcome this device cannot tell opens the kept copy for this add as a decline does:
        // remembered before the adoption below, whose verdict ends it if it takes the vault back.
        if (unknown) answerRefused[fresh.vaultId] = fresh.addSeq
        val after = adoption(ask.vaultId)
        if (unknown) return Adoption.AnswerNotKnown(ask.vaultId, accepted = true, adopted = after is Adoption.Adopted)
        return after
    }

    /**
     * Whether this device's leave of a decline of the add at [add] of [vaultId] may be stored: held after a request of it
     * left the device, or let go of with its place kept open.
     */
    private fun declineLeaveOut(vaultId: String, add: Long): Boolean =
        pendingRecord(vaultId)?.let { it.declines == add && !it.neverLeft } == true || placeOpen(vaultId)

    /**
     * Notes now, as the count stands ([Marks.tick], not moved), the first sight of [accepted], the account's answer for
     * [vaultId], where it accepts an add that this device has not adopted and none is noted for that add yet
     * ([acceptSeen]): an earlier add's moment is replaced. Not adopted: no record of this device's own that names that very
     * add ([adoptedHere]), and no key adopted in this run for that add ([keyAdds]) unless this device's leave of a decline
     * of that add may be stored ([declineLeaveOut]). True when it noted one: the accept then waits for a read begun after.
     * A record of the noted add that is no accept ends the noted moment, so that an accept of that add seen after the
     * decline is a first sight of its own and waits for a read begun after it.
     */
    private fun noteAcceptSeen(vaultId: String, accepted: AcceptedRecord?): Boolean {
        if (accepted == null) return false
        if (accepted.decision != AcceptedRecord.ACCEPT) {
            if (acceptSeen[vaultId]?.add == accepted.addSeq) acceptSeen.remove(vaultId)
            return false
        }
        if (acceptSeen[vaultId]?.add == accepted.addSeq) return false
        if (adoptedHere()[vaultId] == accepted.addSeq) return false
        if (!declineLeaveOut(vaultId, accepted.addSeq) && guard.locked { keys.containsKey(vaultId) && keyAdds[vaultId] == accepted.addSeq }) return false
        acceptSeen[vaultId] = AcceptSeen(accepted.addSeq, synchronized(writeLock) { marks.tick })
        return true
    }

    /**
     * Whether [accepted], the account's answer for [vaultId], accepts an add that this device has not adopted, given here
     * or on another device, and no read of the history whose fetch began after this engine first saw that accept
     * completed ([acceptSeen]), or, where this device's leave of a decline of that add may be stored ([declineLeaveOut]),
     * none that says anything of the leave ([readSettlesLeave]). A read already on its way at the first sight says nothing
     * of what came before the accept: this device's own leave, or the add itself. Not adopted is as [noteAcceptSeen] tells
     * it; the server's grant row decides nothing here: a server put back from a backup has lost its wrap, and a server can
     * put an old one of the account's own there. The look that first sees the accept never ends its wait: it notes the
     * moment and waits. Where no such leave may be stored, a read begun after the moment that the server answered below
     * the account's record or with a fork counts as that read ([shortReadStart]).
     */
    private fun acceptWaitsForRead(vaultId: String, accepted: AcceptedRecord?): Boolean {
        // A decline of the noted add ends its moment ([noteAcceptSeen]) at a look as at a read's begin.
        if (accepted == null || accepted.decision != AcceptedRecord.ACCEPT) return noteAcceptSeen(vaultId, accepted)
        val from = acceptSeen[vaultId]?.takeIf { it.add == accepted.addSeq }?.at ?: return noteAcceptSeen(vaultId, accepted)
        val leaveOut = declineLeaveOut(vaultId, accepted.addSeq)
        // Such a read never completes. Where no leave of this device may be stored, the vault is taken with its key, and
        // its own state, withheld or frozen, keeps every write out.
        if (!leaveOut && shortReadStart[vaultId]?.let { it > from } == true) return false
        val start = completeReadStart[vaultId] ?: return true
        if (start <= from) return true
        return leaveOut && !readSettlesLeave(vaultId)
    }

    /**
     * Whether the latest read of [vaultId] that completed says what became of this device's leaves that may be stored (the
     * held leave of a decline, and every place kept open): no request of one is out, its last request ended before that
     * read's fetch began, and the read reaches every head a `409` named for it. A read that began while a request was out,
     * or that ends short of such a head, may not show a leave the server stores or serves later.
     */
    private fun readSettlesLeave(vaultId: String): Boolean {
        val start = completeReadStart[vaultId] ?: return false
        val hashes = loadHashes(vaultId)
        val held = pendingRecord(vaultId)?.takeIf { it.declines != null && !it.neverLeft }
        val leaves = listOfNotNull(held?.let { Triple(frameHash(it.frame), it.namedSeq, it.namedHash) }) + loadSent(vaultId).map { Triple(it.hash, it.namedSeq, it.namedHash) }
        return leaves.all { (hash, namedSeq, namedHash) ->
            (requestsOut[hash] ?: 0) == 0 &&
                (endedAt[hash] ?: -1L) < start &&
                readReachesNamed(namedSeq, namedHash, hashes)
        }
    }

    /** The held leave of a decline of the add at [add] of [vaultId] ([Pending.declines]), changed by [change]; none, nothing. */
    private fun keepDecline(vaultId: String, add: Long, change: (Pending) -> Pending) {
        val held = pendingRecord(vaultId)?.takeIf { it.declines == add } ?: return
        keepIfHeld(held, change)
    }

    /**
     * Whether this device holds the leave of a decline of the add at [add] of [vaultId] after which it took an accept whose
     * outcome is not known ([Pending.acceptNotKnown]): the person is then asked again, whatever the record says.
     */
    private fun acceptNotKnownHeld(vaultId: String, add: Long): Boolean =
        pendingRecord(vaultId)?.let { it.declines == add && it.acceptNotKnown } == true

    /** Vaults this engine signed a declined share's leave for (the answer's own, or [leaveAgainForDeclines]'s). */
    private val declineLeftHere = HashSet<String>()

    override suspend fun leaveAgainForDeclines(): List<LeftAgain> {
        val declined = account.local().accepted.values.filter { it.decision == AcceptedRecord.DECLINE }.sortedBy { it.vaultId }
        val out = ArrayList<LeftAgain>()
        for (rec in declined) {
            val v = rec.vaultId
            if (v in declineLeftHere || !mayLeaveAgain(v, rec.addSeq)) continue
            // Read afresh before signing: the owner may have removed this account, or added it again, meanwhile.
            if (refresh(v, null, null, force = true) !is VaultLogStatus.Verified || !mayLeaveAgain(v, rec.addSeq)) continue
            declineLeftHere += v
            out += LeftAgain(v, append(v, LogAction.Leave))
        }
        return out
    }

    /**
     * Whether a declined share's leave is owed for [vaultId]: its records read, nothing held for it, and its verified log
     * lists this account as a member through the declined `add` at [addSeq] (not a later one), in a vault not deleted.
     */
    private fun mayLeaveAgain(vaultId: String, addSeq: Long): Boolean {
        if (!readable(vaultId) || pendingRecord(vaultId) != null) return false
        if (status(vaultId) !is VaultLogStatus.Verified) return false
        val s = loadState(vaultId) ?: return false
        return !s.isDeleted && me in s.members && AdoptionRules.latestAddSeq(s, me) == addSeq
    }

    /**
     * An item names a log head: a hint, never a verdict (FS-R4). A hint that names more than this device verified is
     * chased with one full refetch. Any writer can put any head on an item, so a chase that found the hint unresolved
     * is remembered per vault with the verified head it ran at: until [HINT_BACKOFF_MS] has passed or the verified
     * head has moved, further hints are not chased again and the vault stays "may be incomplete".
     */
    override suspend fun noteItemHead(vaultId: String, seq: Long, hash: String): VaultLogStatus {
        if (client.stopped || !readable(vaultId)) return status(vaultId)
        val s = loadState(vaultId)
        if (s != null) {
            val hashes = loadHashes(vaultId)
            val mentionsMore = seq > s.head.seq || (hashes[seq] != null && hashes[seq] != hash)
            if (!mentionsMore) {
                // This item names nothing new; a hint another item left is resolved once the verified log holds it (H3).
                resolveHint(vaultId)
                return status(vaultId)
            }
        }
        val headBefore = s?.head?.seq ?: -1L
        val nowMs = clock()
        if (chaseBackedOff(vaultId, headBefore, nowMs)) {
            if (s != null) markHint(vaultId, seq, hash)
            return status(vaultId)
        }
        val after = refresh(vaultId, null, null, force = true)
        val now = loadState(vaultId)
        val resolved = now != null && now.head.seq >= seq && loadHashes(vaultId)[seq] == hash
        if (now != null && !resolved) markHint(vaultId, seq, hash)
        if (resolved) putRecord(k(vaultId, "hint"), null)
        // Remember an unresolved chase at the head it ran at; a resolved one clears the back-off.
        putRecord(k(vaultId, "hintChase"), if (resolved) null else "${now?.head?.seq ?: -1L}:$nowMs")
        return if (resolved) after else status(vaultId)
    }

    /** True when an unresolved chase ran at verified head [headSeq] less than [HINT_BACKOFF_MS] before [nowMs]. */
    private fun chaseBackedOff(vaultId: String, headSeq: Long, nowMs: Long): Boolean {
        val text = state.get(k(vaultId, "hintChase")) ?: return false
        val at = text.substringAfter(':').toLongOrNull() ?: return false
        val chasedHead = text.substringBefore(':').toLongOrNull() ?: return false
        return chasedHead == headSeq && nowMs >= at && nowMs - at < HINT_BACKOFF_MS
    }

    /**
     * This device's own verified state of [vaultId]'s log, for a caller in the engine that signs after it (account
     * deletion's leaves, design §3.11). Null when none is stored, or when any trust record for the vault cannot be read
     * (design §4.4 "A trust record that cannot be read is not an empty one"): then the caller treats the served head as
     * one this device has not verified. Internal, so a host can never hand the signer a made-up state.
     */
    internal fun verifiedState(vaultId: String): VaultState? = try {
        if (readable(vaultId)) loadState(vaultId) else null
    } catch (e: Exception) {
        if (e is KeysGoneException) throw e
        null
    }

    override fun writeAllowed(vaultId: String): Boolean = status(vaultId).let { it is VaultLogStatus.Verified && me in loadState(vaultId)!!.members } && guard.locked { keys.containsKey(vaultId) }

    override fun declinedAfterAccept(vaultId: String): Boolean = state.get(k(vaultId, "removedBy")) == DECLINED_AFTER_ACCEPT

    override fun copyOutAllowed(vaultId: String): Boolean = guard.locked { keys.containsKey(vaultId) } || heldKey(vaultId) != null

    /**
     * The adopted key, or a held key of a vault whose verified log does not name this account a member ([heldKeyUntil]).
     * A held key of a vault that names it a member again leaves the adoption rules to run (the add is to be answered) and
     * never makes the vault one this account may use.
     */
    override fun adoptionSettled(vaultId: String): Boolean =
        guard.locked { keys.containsKey(vaultId) } || (heldKeyUntil(vaultId) != null && heldKey(vaultId) != null)

    /**
     * The end of the holding period of the key held for [vaultId] ([hold]: [HOLDING_MS] after this device verified the
     * leave or remove), or null: no record, a time that does not read, the period over, or this account a member again.
     * Reads only; [heldKey] wipes a record whose time is over. Whether the sealed key still opens is [withKey]'s answer.
     */
    private fun heldKeyUntil(vaultId: String): Long? {
        val text = try { state.get(k(vaultId, "held")) } catch (e: Exception) { null } ?: return null
        val until = text.substringBefore(':').toLongOrNull() ?: return null
        if (clock() >= until) return null
        val s = try { loadState(vaultId) } catch (e: Exception) { null } ?: return null
        return if (me in s.members) null else until
    }

    /**
     * The same reading as [heldKey], where it refuses the held key: a held record whose time reads and is not over, the
     * verified state names this account a member again, and this device holds an invitation its person can answer now
     * ([answerable]). Added again in any other state (the grant refused, connect first, a
     * decline recorded or given on this device, an accept given here whose outcome is not known, an answer given on
     * another device, another refusal), the copy stays an ordinary kept copy. Once
     * the vault's own key is adopted it is false through [answerable]: every adoption either notes its verdict (which
     * ends [asking]) or, for a key from a self-wrap, needs the account's recorded acceptance of the latest add (which
     * ends [answerable]). Reads only, wipes nothing.
     */
    override fun heldWhileMemberAgain(vaultId: String): Boolean {
        val text = try { state.get(k(vaultId, "held")) } catch (e: Exception) { null } ?: return false
        val until = text.substringBefore(':').toLongOrNull() ?: return false
        if (clock() >= until) return false
        val s = try { loadState(vaultId) } catch (e: Exception) { null } ?: return false
        return me in s.members && answerable(vaultId, s)
    }

    /**
     * The adopted key, or, for a vault this account left or was removed from (verified in its log), the key it held then,
     * for copying items out of the holding area until [HOLDING_MS] after the verification (spec 02 §10.6). A held key is
     * never one [writeAllowed] accepts: no write is sealed under it.
     */
    override fun <T> withKey(vaultId: String, block: (ByteArray) -> T): T? = guard.use {
        val vk = keys[vaultId] ?: heldKey(vaultId)
        if (vk == null) null else io.silencelen.andvari.core.client.onboard.KeyEscape.refuse(block(vk), vk)
    }

    /** The server's `deleted`, kept with the `deleteId` of the verified `delete` it was served beside. Display only. */
    @Serializable
    private data class Grace(val deleteId: String, val deletedAt: Long, val purgeAt: Long)

    private fun graceRecord(vaultId: String): Grace? = state.get(k(vaultId, GRACE_PART))
        ?.let { runCatching { WireJson.json.decodeFromString(Grace.serializer(), it) }.getOrNull() }
        ?.takeIf { it.deletedAt >= 0 && it.purgeAt >= it.deletedAt }

    /**
     * Keeps the server's [served] `deleted` beside [verified]'s standing `delete`, only when [head] (the answer's head)
     * is the verified head itself; drops any kept value once the verified state has no standing `delete`. [replace]
     * false keeps a value already kept for that `delete` (the append's answer yields to the refetch that followed it).
     * Nothing in this engine reads the record back except [serverGraceEnd]: no decision depends on it.
     */
    private fun noteGrace(verified: VaultState, head: LogHead, served: LogDeleted?, replace: Boolean) {
        val key = k(verified.vaultId, GRACE_PART)
        val deleteId = verified.deleteId
        if (deleteId == null) {
            if (state.get(key) != null) putRecord(key, null)
            return
        }
        if (served == null || head.seq != verified.head.seq || head.hash != verified.head.hash) return
        if (!replace && graceRecord(verified.vaultId)?.deleteId == deleteId) return
        putRecord(key, WireJson.json.encodeToString(Grace.serializer(), Grace(deleteId, served.deletedAt, served.purgeAt)))
    }

    /** The head the last fetch in [refresh] was served, by vault: only for [serverGrants]'s "verified to the served head". */
    private val lastServed = HashMap<String, LogHead>()

    /**
     * The vaults whose log this engine has read from the server in this run (a read whose fetches were answered): only for them is a held change settled from the device's own record ([settledHereNow]). Kept
     * in memory, so an engine started again, or built for another sign-in, another account or a moved server, has read none.
     */
    private val readThisRun = HashSet<String>()

    /** The verified status after a forced fetch, when the verified head is the head that fetch was served; else null. */
    private suspend fun verifiedToServedHead(vaultId: String): VaultLogStatus.Verified? {
        lastServed.remove(vaultId)
        val st = refresh(vaultId, null, null, force = true) as? VaultLogStatus.Verified ?: return null
        val served = lastServed[vaultId] ?: return null
        return st.takeIf { served.seq == it.state.headSeq && served.hash == it.state.headHash }
    }

    override suspend fun serverGrants(vaultId: String): ServerGrants {
        fun unknown(reason: String) = ServerGrants.Unknown(vaultId, reason)
        if (client.stopped) return unknown(ORIGIN_STOPPED)
        // Design §3.11: the log first, so a `remove` or `leave` the server stored is
        // verified before an absence from the list could be read as "no grant".
        val before = verifiedToServedHead(vaultId) ?: return unknown(ServerGrants.LOG_NOT_VERIFIED)
        if (before.state.deletedId != null) return unknown(ServerGrants.VAULT_DELETED)
        val r = client.call(WireRoute.VAULT_MEMBERS, mapOf("vaultId" to vaultId),
            decode = { WireJson.json.decodeFromString(ListSerializer(VaultMemberSummary.serializer()), it) })
        val rows = (r as? WireResult.Ok)?.value ?: return unknown(ServerGrants.LIST_UNREADABLE)
        // And the log again: a list read across a move of the head may predate an entry this device has not verified.
        val after = verifiedToServedHead(vaultId) ?: return unknown(ServerGrants.LOG_NOT_VERIFIED)
        if (after.state.headSeq != before.state.headSeq || after.state.headHash != before.state.headHash) return unknown(ServerGrants.LOG_MOVED)
        val listed = rows.mapTo(HashSet()) { it.userId }
        val members = after.state.members.keys
        return ServerGrants.Read(vaultId, after.state.headSeq, after.state.headHash,
            members.filterTo(LinkedHashSet()) { it in listed }, members.filterNotTo(LinkedHashSet()) { it in listed })
    }

    override fun serverGraceEnd(vaultId: String): LogDeleted? = try {
        val g = graceRecord(vaultId)
        val deleteId = loadState(vaultId)?.deleteId
        if (g != null && deleteId != null && g.deleteId == deleteId) LogDeleted(g.deletedAt, g.purgeAt) else null
    } catch (e: Exception) {
        null
    }

    /**
     * Keeps [vk] for copy-out after a verified leave or remove of this account: in memory, and sealed under the UVK in
     * device state with the time the holding period ends, so it survives a lock or a restart for that period.
     */
    private fun hold(s: VaultState, vk: ByteArray) {
        val until = clock() + HOLDING_MS
        // [vk] is zeroed on every exit but the one that hands it to [heldKeys]: a
        // lock, and a write between the seal and the map entry that throws, too.
        var kept = false
        try {
            val sealed = uvk.use { Envelope.sealB64(crypto, it, vk, Ad.vkShared(s.vaultId, me, s.genesisHash)) }
            putRecord(k(s.vaultId, "held"), "$until:$sealed")
            guard.use { heldKeys.put(s.vaultId, vk)?.fill(0) }
            kept = true
        } finally {
            if (!kept) vk.fill(0)
        }
    }

    /**
     * The key held for copy-out of [vaultId], or null: none held, the holding period over (the record is then wiped), this
     * account a member again with an invitation it can answer now ([answerable]: the vault adopts afresh), or a record
     * that cannot be read or opened (nothing is offered). A member again with no invitation to answer here keeps the
     * held key for copying out; [adoptionSettled] keeps it from ever making the vault one this account may use.
     */
    private fun heldKey(vaultId: String): ByteArray? {
        val text = try { state.get(k(vaultId, "held")) } catch (e: Exception) { null }
        if (text == null) {
            guard.locked { heldKeys.remove(vaultId) }?.fill(0)
            return null
        }
        val until = text.substringBefore(':').toLongOrNull()
        if (until == null || clock() >= until) {
            dropHeld(vaultId)
            return null
        }
        val s = try { loadState(vaultId) } catch (e: Exception) { null } ?: return null
        if (me in s.members && answerable(vaultId, s)) return null
        // Under the account's guard: a wiped account throws here (a lock is not "no held key"), and the key opened is
        // held only while the account is not wiped.
        return uvk.use { u ->
            heldKeys[vaultId] ?: run {
                val vk = try {
                    Envelope.openB64(crypto, u, text.substringAfter(':'), Ad.vkShared(vaultId, me, s.genesisHash))
                } catch (e: Exception) {
                    if (e is KeysGoneException) throw e
                    null
                }
                if (vk != null) heldKeys[vaultId] = vk
                vk
            }
        }
    }

    /**
     * Wipes every vault key this engine holds in memory: the adopted ones and those held for copy-out. The session keeper
     * calls it at lock, after [flushVaultRecords]. Afterwards no key is offered until the next session adopts again (a key
     * held for copy-out reopens from its sealed record under the next session's UVK).
     */
    fun wipeKeys() {
        try {
            guard.use { clearKeys() }
        } catch (e: KeysGoneException) {
            // The account was wiped first: its wipe cleared these under the same guard.
        }
    }

    private fun clearKeys() {
        for (vk in keys.values) vk.fill(0)
        keys.clear()
        keyAdds.clear()
        for (vk in heldKeys.values) vk.fill(0)
        heldKeys.clear()
    }

    private fun dropHeld(vaultId: String) {
        guard.locked { heldKeys.remove(vaultId) }?.fill(0)
        // A store that cannot be written keeps the record; it is past its time and offers nothing.
        try { putRecord(k(vaultId, "held"), null) } catch (e: Exception) {}
    }

    override suspend fun append(vaultId: String?, action: LogAction): AppendOutcome = append(vaultId, action, null)

    override suspend fun append(vaultId: String?, action: LogAction, expectHead: Checkpoint?): AppendOutcome = append(vaultId, action, expectHead, declines = null, declinedAt = null)

    /**
     * [append]; [declines] and [declinedAt] are set for the leave of a decline only: the place of the `add` it declines and
     * the decline record's own time ([Pending.declines], [Pending.answeredAt]).
     */
    private suspend fun append(vaultId: String?, action: LogAction, expectHead: Checkpoint?, declines: Long?, declinedAt: Long?): AppendOutcome {
        // Nothing is signed for a server this device may not talk to (design §4.4): a signed entry is material for it.
        if (client.stopped) return AppendOutcome.NotAllowed(ORIGIN_STOPPED)
        // A new vault has no head to have checked.
        if (action is LogAction.Create) return if (expectHead == null) create(action) else AppendOutcome.NotAllowed(BAD_EXPECT_HEAD)
        val id = vaultId ?: return AppendOutcome.NotAllowed("no_vault")
        if (!readable(id)) return AppendOutcome.NotAllowed(RECORD_UNREADABLE)
        // Design §3.7 (hostile-server finding H8): while a frame is pending for this vault the device signs nothing else
        // for it. The pending frame is re-posted byte for byte first; acknowledged (or answered by another entry this
        // device verified at its position), the action goes on from the new head; still unanswered, it is refused. Nothing
        // is queued behind a pending frame, and the pending record is never overwritten. This re-post is the general one: a
        // held change of a day is given up after a read instead, and a held deletion is never sent here (the person's waits
        // for their word, a move's is the move's), so the vault takes nothing new while one waits. An addition whose contact
        // is gone, has another key or is no longer compared is let go of unsent ([letGoForContact]), and so is a decline's leave
        // that an accept of the same add answered since ([acceptedSince]); the action goes on.
        // A vault this engine has not read in this run is read first: the held change is settled on what that read shows.
        if (pendingRecord(id) != null && id !in readThisRun && !client.stopped) refresh(id, null, null, force = true)
        pendingRecord(id)?.let { h ->
            val held = stamped(h)
            when {
                // Settled by what a read verified since (a deletion stored outside the move, say): nothing is sent.
                settledLocally(held) != null -> {}
                dueToGiveUp(held) -> giveUp(held)
                kindOf(entryOf(held.frame)) == HeldKind.DELETE -> return AppendOutcome.NotAllowed(APPEND_PENDING)
                else -> resendOne(held)
            }
            if (pendingRecord(id) != null) return AppendOutcome.NotAllowed(APPEND_PENDING)
        }
        // A user id of all zeros is never an account: no action that names one is ever built, whatever the verified log
        // says about it (a server can register such an account and have it added).
        val named = when (action) {
            is LogAction.Add -> action.contactUserId
            is LogAction.Role -> action.member
            is LogAction.Remove -> action.member
            is LogAction.Offer -> action.to
            else -> null
        }
        if (io.silencelen.andvari.core.client.UserIds.isNil(named)) return AppendOutcome.NotAllowed(NIL_USER_ID)
        // The vault's own state first: no verified state, another head than the caller checked, or a vault that takes
        // nothing but a leave (frozen, withheld, failed).
        fun refusedByState(): AppendOutcome? {
            val s = loadState(id) ?: return AppendOutcome.NotAllowed("log_not_verified")
            if (expectHead != null && (expectHead.seq != s.head.seq || expectHead.hash != s.head.hash)) return AppendOutcome.NotAllowed(LOG_MOVED_ON)
            if (status(id) !is VaultLogStatus.Verified && action !is LogAction.Leave) return AppendOutcome.VaultReadOnly
            return null
        }
        refusedByState()?.let { return it }
        // The rule of a sent place: an entry this device signed and let go of before a read
        // settled it may be stored at the place a new entry would take. The vault is read first, also where this opening
        // read it before (the read that counts is one made after that entry's last request ended), and the state is judged
        // again on what that read left. Nothing is signed while the place stays open, so the device never hands the server
        // two entries for one place. The one exception is a leave from a frozen vault: it grants nobody anything, the entry
        // the server could keep in its place is one this device already handed out, and a frozen vault's read never frees a
        // place. It reads nothing first.
        if (placeOpen(id) && !(action is LogAction.Leave && status(id) is VaultLogStatus.Frozen)) {
            refresh(id, null, null, force = true)
            refusedByState()?.let { return it }
            if (placeOpen(id) && !(action is LogAction.Leave && status(id) is VaultLogStatus.Frozen)) return AppendOutcome.NotAllowed(PLACE_OPEN)
        }
        val s = loadState(id) ?: return AppendOutcome.NotAllowed("log_not_verified")
        // The head the caller checked is the head signed over, or nothing is signed: from here to the signature there is no
        // wait, so the state compared is the state the entry (and an add's grant) is built and signed on.
        val pos = VaultLog.position(s, clock())
        var grant: String? = null
        var wrappedVk: String? = null
        var uncompared = false
        var memberEkSha256: String? = null
        val entry: LogEntry = when (action) {
            is LogAction.Add -> {
                val current = host.currentContact(action.contactUserId) ?: return AppendOutcome.NotAllowed("not_a_current_contact")
                // A contact whose record holds no ML-KEM key this device anchored must be connected again first: asked before
                // the current-contact gate, which counts such a contact as not current. A contact whose record names a key this
                // build cannot check is answered next, also before that gate: nothing is signed, sealed or held for it.
                val memberEk = current.ek
                if (memberEk == null && !current.needsNewer) return AppendOutcome.NotAllowed(LINK_AGAIN)
                if (current.needsNewer || memberEk == null) return AppendOutcome.NotAllowed(NEEDS_NEWER)
                if (!host.isCurrentContact(action.contactUserId, current.identityPub)) return AppendOutcome.NotAllowed("not_a_current_contact")
                val anchor = current.anchorEkSha256
                val key = current.identityPub
                val compared = current.compared
                if (!compared && !action.releaseUncompared) return AppendOutcome.NotAllowed("not_compared")
                uncompared = !compared
                val role = MemberRole.fromLiteral(action.role) ?: return AppendOutcome.NotAllowed("bad_role")
                val grantId = Bytes.toB64(crypto.randomBytes(16))
                // The vault key and the signing key under the account's guard: the pending post above was a wait.
                val frame = guard.use {
                    keys[id]?.let { vk ->
                        val fields = GrantFields(me, action.contactUserId, key, id, grantId, pos.at, vk)
                        try {
                            signer.use { s -> VaultGrant.sign(crypto, s, fields) }
                        } finally {
                            fields.wipe()
                        }
                    }
                } ?: return AppendOutcome.NotAllowed("no_key")
                // The signed frame holds the vault key in the clear: zeroed once sealed, or once the seal refused. A key the
                // seal refuses (not covered by this device's anchor, refused by the FIPS 203 checks, or one no seal may go
                // to) means the contact must be connected again; nothing is signed into the log or held. A fault of this
                // device's ML-KEM engine is not about the contact's keys: the generic failure, with nothing signed or held.
                val sealedGrant = try {
                    Bytes.toB64(VaultGrant.seal(crypto, Bytes.fromB64(key), memberEk, anchor, frame))
                } catch (e: HybridKeyNotAnchoredException) {
                    return AppendOutcome.NotAllowed(LINK_AGAIN)
                } catch (e: MlKemRefusedException) {
                    // The seal checks the key before the engine is called, and the engine's own faults become this same
                    // refusal: a key the FIPS 203 checks refuse is the contact's; a key that passes them was refused by the
                    // engine (it failed, or answered out of form).
                    return AppendOutcome.NotAllowed(if (MlKem768.ekPasses(memberEk)) SEAL_FAILED else LINK_AGAIN)
                } catch (e: HybridRecipientKeyRefusedException) {
                    return AppendOutcome.NotAllowed(LINK_AGAIN)
                } catch (e: CryptoException) {
                    // A platform with no ML-KEM engine, or another fault of this device's crypto during the seal.
                    return AppendOutcome.NotAllowed(SEAL_FAILED)
                } finally {
                    frame.fill(0)
                }
                // Longer than the largest grant a seal makes is a fault here: nothing is sent.
                if (sealedGrant.length > HybridSizes.GRANT_SEALED_MAX_CHARS) return AppendOutcome.NotAllowed("grant_too_long")
                grant = sealedGrant
                memberEkSha256 = anchor?.let { Bytes.toHexLower(it) }
                LogEntry.Add(id, pos.seq, pos.prev, me, pos.at, action.contactUserId, key, role, grantId)
            }
            is LogAction.Role -> LogEntry.Role(id, pos.seq, pos.prev, me, pos.at, action.member, MemberRole.fromLiteral(action.role) ?: return AppendOutcome.NotAllowed("bad_role"))
            is LogAction.Remove -> LogEntry.Remove(id, pos.seq, pos.prev, me, pos.at, action.member)
            LogAction.Leave -> LogEntry.Leave(id, pos.seq, pos.prev, me, pos.at)
            is LogAction.Offer -> {
                val to = s.members[action.to] ?: return AppendOutcome.NotAllowed("not_a_member")
                if (action.expiresInMs <= 0 || action.expiresInMs > VaultLog.MAX_OFFER_WINDOW_MS - 10 * 60 * 1000) return AppendOutcome.NotAllowed("bad_expiry")
                LogEntry.Offer(id, pos.seq, pos.prev, me, pos.at, action.to, to.key, Bytes.toB64(crypto.randomBytes(16)), pos.at + action.expiresInMs)
            }
            LogAction.Cancel -> LogEntry.Cancel(id, pos.seq, pos.prev, me, pos.at, s.pending?.offerId ?: return AppendOutcome.NotAllowed("no_offer"))
            LogAction.Accept -> {
                val p = s.pending ?: return AppendOutcome.NotAllowed("no_offer")
                val ad = Ad.vkShared(id, me, s.genesisHash)
                // The vault key and the UVK under the account's guard: the pending post above was a wait.
                val w = guard.use { keys[id]?.let { vk -> uvk.use { u -> Envelope.sealB64(crypto, u, vk, ad) } } } ?: return AppendOutcome.NotAllowed("no_key")
                // Round trip: the wrap must open to the committed key before it is posted (spec 03 §10.2).
                val back = uvk.use { u -> runCatching { Envelope.openB64(crypto, u, w, ad) }.getOrNull() }
                if (back == null || !VaultLog.keyMatches(crypto, s, back)) {
                    back?.fill(0)
                    return AppendOutcome.NotAllowed("wrap_round_trip")
                }
                back.fill(0)
                wrappedVk = w
                LogEntry.Accept(id, pos.seq, pos.prev, me, pos.at, p.offerId)
            }
            LogAction.Delete, is LogAction.DeleteVault -> LogEntry.Delete(id, pos.seq, pos.prev, me, pos.at, Bytes.toB64(crypto.randomBytes(16)))
            LogAction.Restore -> LogEntry.Restore(id, pos.seq, pos.prev, me, pos.at, s.deleteId ?: return AppendOutcome.NotAllowed("not_deleted"))
            is LogAction.Create -> error("unreachable")
        }
        val signed = when (val c = signer.use { VaultLog.signChecked(crypto, it, s, entry) }) {
            is Checked.Ok -> c.value
            is Checked.Refused -> return AppendOutcome.NotAllowed(c.verdict.code)
        }
        val movesOwn = (action is LogAction.Add && action.movesOwn) || (action is LogAction.DeleteVault && action.movesOwn)
        val itemsAtMost = (action as? LogAction.DeleteVault)?.itemsAtMost
        return post(Pending(id, Bytes.toB64(signed.frame), grant, wrappedVk, null, movesOwn = movesOwn, itemsAtMost = itemsAtMost, uncompared = uncompared, declines = declines, answeredAt = declinedAt, memberEkSha256 = memberEkSha256))
    }

    private suspend fun create(action: LogAction.Create): AppendOutcome {
        action.vaultId?.let { id -> resumeCreate(id)?.let { return it } }
        val vaultId = action.vaultId ?: Bytes.uuidV4FromBytes(crypto.randomBytes(16))
        val vk = crypto.randomBytes(32)
        val entry = LogEntry.Genesis(vaultId, me, clock(), Bytes.toB64(boxKeys.publicKey), VaultLog.vkCommit(crypto, vk, vaultId))
        val signed = when (val c = try { signer.use { VaultLog.signChecked(crypto, it, null, entry) } } catch (e: KeysGoneException) { vk.fill(0); throw e }) {
            is Checked.Ok -> c.value
            is Checked.Refused -> { vk.fill(0); return AppendOutcome.NotAllowed(c.verdict.code) }
        }
        val genesisHash = signed.step.hash
        val wrapped = try {
            uvk.use { Envelope.sealB64(crypto, it, vk, Ad.vkShared(vaultId, me, genesisHash)) }
        } catch (e: KeysGoneException) {
            vk.fill(0)
            throw e
        }
        val meta = host.sealMeta(vaultId, vk, action.vaultName)
        putKey(vaultId, vk, 0L)
        // The writer rule of design §5.4: the creator's accepted record answers the genesis (addSeq 0).
        checkLive()
        // The key is this device's own from the genesis: its record names the genesis as the add adopted here.
        noteAdoptedHere(vaultId, 0L)
        account.update { doc -> doc.copy(accepted = doc.accepted + (vaultId to AcceptedRecord(vaultId, me, 0, clock(), AcceptedRecord.ACCEPT))) }
        return post(Pending(vaultId, Bytes.toB64(signed.frame), null, wrapped, meta))
    }

    /**
     * A create for a caller-supplied [vaultId] (a resumable restore, spec 07 §3): the answer when this device already
     * holds something for that id, or null when a new genesis may be signed for it. A held genesis of this account is
     * re-posted byte for byte (never re-signed: two genesis frames for one vault would be a fork); a verified log this
     * account created answers as appended; anything else this device holds for that id refuses.
     */
    private suspend fun resumeCreate(vaultId: String): AppendOutcome? {
        if (!TrustGrammar.isUuid(vaultId)) return AppendOutcome.NotAllowed(BAD_VAULT_ID)
        if (!readable(vaultId)) return AppendOutcome.NotAllowed(RECORD_UNREADABLE)
        pendingRecord(vaultId)?.let { held ->
            val entry = VaultLog.parse(crypto, Bytes.fromB64(held.frame)).valueOrNull()?.entry
            return if (entry is LogEntry.Genesis && entry.actor == me) post(held) else AppendOutcome.NotAllowed(VAULT_ID_TAKEN)
        }
        // The rule of a sent place for a vault's first entry: one that left this device and was
        // let go of may be stored, so the id is read first. A verified history that begins with that very entry is made;
        // anything else (another first entry, an empty history, one that cannot be read or verified) leaves the place open,
        // and no second first entry is signed for the id. A history that shows nothing never frees it: a device cannot
        // verify that a vault does not exist, so the id is spent, and the caller makes its vault under a new one.
        loadSent(vaultId).firstOrNull { it.seq == 0L }?.let { sent ->
            if (!client.stopped) refresh(vaultId, null, null, force = true)
            val made = loadState(vaultId)?.takeIf { it.genesisHash == sent.hash } ?: return AppendOutcome.NotAllowed(PLACE_OPEN)
            if (made.head.seq == 0L) writeVaultRecord(made)
            return AppendOutcome.Appended(view(made))
        }
        val s = loadState(vaultId)
        if (s != null) return if (s.creator == me) AppendOutcome.Appended(view(s)) else AppendOutcome.NotAllowed(VAULT_ID_TAKEN)
        // A failed or withheld log with no verified state is not a free id either.
        if (flag(vaultId).isNotEmpty()) return AppendOutcome.NotAllowed(VAULT_ID_TAKEN)
        return null
    }

    /**
     * The record and the account's list of held changes, in one step under [writeLock]: a save for another vault on
     * another thread never reads the list between this read and this write, so neither save drops the other's vault from
     * it. [putRecord] takes the same lock again inside, which it may: the lock is re-entrant, as at [saveRead].
     */
    private fun savePending(p: Pending?, vaultId: String) = synchronized(writeLock) {
        putRecord(k(vaultId, "pending"), p?.let { WireJson.json.encodeToString(Pending.serializer(), it) })
        val ids = pendingIds().toMutableSet()
        if (p != null) ids += vaultId else ids -= vaultId
        putRecord(indexKey, ids.sorted().joinToString(",").ifEmpty { null })
    }

    private val indexKey = "ovh.log|$me|pending-index"

    private fun pendingIds(): List<String> = state.get(indexKey)?.split(',')?.filter { it.isNotEmpty() } ?: emptyList()

    private fun pendingRecord(vaultId: String): Pending? = state.get(k(vaultId, "pending"))?.let(::decodePending)

    private suspend fun post(p: Pending): AppendOutcome = postTracked(p).first

    /**
     * [post], and whether it was this post that dropped the held record (so that only the hand that dropped it says why).
     * Every write of the record after the request (and inside [settle]) is made only while the held record is still this
     * frame: an answer that arrives for a change withdrawn meanwhile does not bring it back, and a record signed later for
     * the vault is never dropped or changed by an older post.
     */
    private suspend fun postTracked(p: Pending): Pair<AppendOutcome, Boolean> {
        // Never replace a pending frame with another one (design §3.7): two signed entries for one position are a fork.
        val held = pendingRecord(p.vaultId)
        if (held != null && held.frame != p.frame) return AppendOutcome.NotAllowed(APPEND_PENDING) to false
        // Every road that sends a held change again comes here: an addition goes out again only to the contact it was
        // signed for, compared with what the device holds now, with no wait between that comparison and the send.
        if (held != null) letGoForContact(held)?.let { return it to true }
        // A decline's leave that an accept of the same add has answered since is let go of unsent, and nothing is said of
        // it: the person's last answer counts.
        if (held != null && acceptedSince(held)) {
            letGo(held)
            return AppendOutcome.NotAllowed(ACCEPTED_SINCE) to false
        }
        // While an accept of the same add given here is not known to be stored, a decline's leave is held: nothing is sent,
        // and it stays. A read that finds an accept of the add lets it go above; otherwise the
        // person's next answer decides.
        if (held != null && held.declines != null && held.acceptNotKnown) return AppendOutcome.Pending to false
        val first = held == null
        // A new record has not left the device yet; a held one keeps what it says.
        val record = held?.let { if (it.heldAt == null) it.copy(heldAt = clock()) else it } ?: p.copy(heldAt = clock(), neverLeft = true)
        savePending(record, p.vaultId)
        // Built from the account's keys, maybe before a wait (the account-state write of a create): never sent once the
        // keys are wiped. The pending record stays and is re-posted, byte for byte, after the next unlock.
        guard.check()
        // From here the send may leave: the record at rest says it left before it does, so that another engine over the
        // same records (built after a lock and an unlock while this request is out) never reads it as known not stored.
        val send = record.sends + 1
        val leftBefore = !record.neverLeft
        savePending(record.copy(notStored = false, neverLeft = false, sends = send), p.vaultId)
        val body = WireJson.json.encodeToString(LogAppendRequest.serializer(), LogAppendRequest(p.frame, p.grant, p.wrappedVk, p.metaBlob, p.itemsAtMost))
        val hash = frameHash(p.frame)
        synchronized(writeLock) {
            requestsOut[hash] = (requestsOut[hash] ?: 0) + 1
            if (first) firstOut += hash
        }
        val r = try {
            client.call(WireRoute.LOG_APPEND, mapOf("vaultId" to p.vaultId), bodyJson = body,
                decode = { WireJson.json.decodeFromString(LogAppendResponse.serializer(), it) })
        } finally {
            synchronized(writeLock) {
                val n = (requestsOut[hash] ?: 1) - 1
                if (n <= 0) requestsOut.remove(hash) else requestsOut[hash] = n
                if (first) firstOut -= hash
                endedAt[hash] = ++marks.tick
            }
        }
        var dropped = false
        // A send whose outcome is not known: the frame may be stored from now on. Kept, and sent again.
        fun unknown(): AppendOutcome = AppendOutcome.Pending
        // A refusal of the entry. The server's own answer called it stored: kept and sent again as it is, nothing said
        // ([AppendOutcome.Pending]). A first send: dropped, [refused] (the caller gets the refusal and its reason). A later
        // send: an earlier one may be stored, so it is given up with the refusal's reason and remembered, so the next
        // verified read settles it ([AppendOutcome.Pending] with the record dropped; the general re-send says
        // [HeldResend.GivenUp]). Either way its place stays open until a read, unless the refusal depends on the bytes
        // alone ([BYTES_ONLY]): the same bytes sent before were refused the same way.
        fun refusedForEntry(code: String, refused: AppendOutcome): AppendOutcome {
            val cur = pendingRecord(p.vaultId)?.takeIf { it.frame == p.frame } ?: return refused
            val knowledge = code in BYTES_ONLY
            return when {
                cur.acked -> AppendOutcome.Pending
                first -> {
                    if (!knowledge) keepPlace(cur)
                    savePending(null, p.vaultId)
                    dropped = true
                    refused
                }
                else -> {
                    if (!knowledge) keepPlace(cur)
                    savePending(null, p.vaultId)
                    dropped = true
                    remember(cur, LetGo.GIVEN_UP, told = true)
                    addFinding(cur, FoundKind.GIVEN_UP, code = code)
                    AppendOutcome.Pending
                }
            }
        }
        val outcome = when (r) {
            is WireResult.Ok -> {
                // The server's word that it took the frame, and the head it named: "stored" still needs the log. A change let
                // go of meanwhile keeps that head in its memory.
                // An answer whose head is below the frame's position cannot be about this frame (a replayed answer, say): it
                // marks nothing as stored by the server's word and names no head for it. The head named at or beyond it is
                // never taken away by a later answer: the highest stays.
                val head = r.value.head
                val about = entryOf(p.frame)?.seq?.let { head.seq >= it } ?: false
                if (about) {
                    if (stillHeld(p)) keepIfHeld(p) { if (it.ackSeq != null && it.ackSeq >= head.seq) it.copy(acked = true) else it.copy(acked = true, ackSeq = head.seq, ackHash = head.hash) }
                    else {
                        noteAck(p.vaultId, hash, head.seq, head.hash)
                        noteSent(p.vaultId, hash, null, null, head.seq, head.hash)
                    }
                }
                settle(p, acknowledged = about, answer = r.value.takeIf { about }) { dropped = true } ?: if (about) unknown() else AppendOutcome.HeadMoved
            }
            is WireResult.NoAnswer -> unknown()
            // The guard's own stop (status 0): nothing left this device, and the record stands as it was.
            is WireResult.Refused -> if (r.originStopped) {
                keepIfHeld(p) { if (it.sends == send) it.copy(neverLeft = !leftBefore) else it }
                AppendOutcome.Pending
            // A refusal about the session (it has ended), or another answer the server gives before it looks at the entry
            // (a "slow down" too, which it draws before it looks for a frame it already holds, and an `origin_stopped` a
            // server sends): no knowledge of the entry. Kept, and sent again.
            } else if (r.status == 401 || r.code == WireErrors.RATE_LIMITED || r.code == io.silencelen.andvari.core.client.net.ORIGIN_STOPPED || r.code in BEFORE_LOOK) {
                // A "slow down" hands its wait out: the caller may wait it and ask again, which sends the same bytes again.
                if (r.code == WireErrors.RATE_LIMITED) AppendOutcome.Pending(r.retryAfterSeconds) else unknown()
            } else when (r.code) {
                WireErrors.LOG_HEAD_MOVED -> {
                    // The head the refusal named: a read that ends before it says nothing of this frame.
                    if (r.error.seq != null && r.error.hash != null) {
                        if (stillHeld(p)) keepIfHeld(p) { it.copy(namedSeq = r.error.seq, namedHash = r.error.hash) }
                        else {
                            noteSent(p.vaultId, hash, r.error.seq, r.error.hash, null, null)
                            noteNamed(p.vaultId, hash, r.error.seq, r.error.hash)
                        }
                    }
                    settle(p, acknowledged = false) { dropped = true } ?: AppendOutcome.HeadMoved
                }
                WireErrors.AT_AHEAD -> refusedForEntry(r.code, AppendOutcome.ClockAhead)
                // A deletion refused because the vault's items moved after its read point: dropped, with its own code, so the
                // caller reads again and may sign afresh; its place stays open until that read (an earlier request of the
                // same bytes may be on its way).
                WireErrors.VAULT_ITEMS_MOVED -> {
                    pendingRecord(p.vaultId)?.takeIf { it.frame == p.frame }?.let { cur ->
                        letGo(cur)
                        dropped = true
                    }
                    AppendOutcome.Refused(r.code)
                }
                else -> if (r.status in 400..499) refusedForEntry(r.code, AppendOutcome.Refused(r.code)) else unknown()
            }
        }
        return outcome to dropped
    }

    /**
     * A held addition about to be sent again ([held] is the record at rest): the key in its signed entry is compared with
     * the device's current contact for that member. Where the contact is gone, has another key, or is no longer compared
     * (one released uncompared at the person's word needs only the same key), it is not sent: the record is dropped here,
     * remembered where an earlier send may have stored it (a later read that finds it says "made after all"), and a
     * [FoundKind.CONTACT_CHANGED] finding says so ([HeldFinding.final] where it was known not stored). So is one whose
     * contact no longer has an ML-KEM key, or whose key this device now anchors differently from the one the grant was
     * sealed to ([Pending.memberEkSha256], compared in constant time). A held addition whose grant is in the older form,
     * or whose record carries no anchor (written before grants were sealed to that key), is let go the same way under a
     * [FoundKind.OLD_FORM] finding: sending it again would post a grant no member opens. Null where it may be sent.
     */
    private fun letGoForContact(held: Pending): AppendOutcome? {
        val e = entryOf(held.frame) as? LogEntry.Add ?: return null
        if (!heldGrantIsHybrid(held)) return letGo(held, FoundKind.OLD_FORM, OLD_FORM)
        val current = host.currentContact(e.member)?.takeIf { host.isCurrentContact(e.member, it.identityPub) }
        if (current != null && current.identityPub == e.memberKey && (current.compared || held.uncompared) && sameAnchor(held, current)) return null
        return letGo(held, FoundKind.CONTACT_CHANGED, CONTACT_CHANGED)
    }

    /** True when [held] carries an anchor and a grant whose first byte is the hybrid seal's id. */
    private fun heldGrantIsHybrid(held: Pending): Boolean {
        if (held.memberEkSha256 == null) return false
        val grant = held.grant ?: return false
        val first = try { Bytes.fromB64(grant).firstOrNull() } catch (e: CryptoException) { null } ?: return false
        return first.toInt() and 0xff == HybridSeal.ID
    }

    /** True when [current] still has an ML-KEM key and this device's anchor for it is the one [held] was sealed under. */
    private fun sameAnchor(held: Pending, current: CurrentContact): Boolean {
        if (current.ek == null) return false
        val now = current.anchorEkSha256 ?: return false
        val then = held.memberEkSha256?.let { Bytes.fromHexLower(it) } ?: return false
        return Bytes.ctEquals(now, then)
    }

    private fun letGo(held: Pending, kind: FoundKind, code: String): AppendOutcome {
        val knownNotStored = held.neverLeft && (requestsOut[frameHash(held.frame)] ?: 0) == 0
        if (!knownNotStored) keepPlace(held)
        savePending(null, held.vaultId)
        if (!knownNotStored) remember(held, LetGo.CONTACT_CHANGED, told = true)
        addFinding(held, kind, final = knownNotStored)
        return AppendOutcome.NotAllowed(code)
    }

    /**
     * Whether [held] is a decline's leave ([Pending.declines]) after which this device itself took an accept of the same
     * add (its own notes, [Pending.acceptedHere] or [Pending.acceptNotKnown]), and the account's record, as this device
     * holds it, now says accept for that add, whichever device wrote it and whatever its stamp: no decline is left as
     * this device's answer. Without such a note, an accept given on another device never lets the leave go: across two
     * devices a decline wins. A leave the person asks for is no decline's, so an accept
     * never shields one.
     */
    private fun acceptedSince(held: Pending): Boolean {
        val add = held.declines ?: return false
        if (!held.acceptedHere && !held.acceptNotKnown) return false
        val answer = account.local().accepted[held.vaultId] ?: return false
        return answer.decision == AcceptedRecord.ACCEPT && answer.addSeq == add
    }

    private fun frameHash(frame: String): String = Bytes.toHexLower(crypto.sha256(Bytes.fromB64(frame)))

    private fun entryOf(frame: String): LogEntry? = VaultLog.parse(crypto, Bytes.fromB64(frame)).valueOrNull()?.entry

    /** True while [p]'s frame is the one held for its vault. */
    private fun stillHeld(p: Pending): Boolean = pendingRecord(p.vaultId)?.frame == p.frame

    /**
     * Changes the held record only while it is still [p]'s frame (read afresh, so nothing a concurrent post wrote is lost).
     * The read and the save are one step under [writeLock]: no other write of the record falls between them.
     */
    private fun keepIfHeld(p: Pending, change: (Pending) -> Pending) {
        synchronized(writeLock) {
            val h = pendingRecord(p.vaultId)?.takeIf { it.frame == p.frame } ?: return
            val n = change(h)
            if (n != h) savePending(n, p.vaultId)
        }
    }

    /** [p], stamped with the engine's clock where it is a record from before [Pending.heldAt]: its day counts from now. */
    private fun stamped(p: Pending): Pending {
        if (p.heldAt != null) return p
        val s = p.copy(heldAt = clock())
        keepIfHeld(p) { if (it.heldAt == null) it.copy(heldAt = s.heldAt) else it }
        return pendingRecord(p.vaultId)?.takeIf { it.frame == p.frame } ?: s
    }

    private fun kindOf(e: LogEntry?): HeldKind = when (e) {
        is LogEntry.Genesis -> HeldKind.CREATE
        is LogEntry.Add -> HeldKind.ADD
        is LogEntry.Role -> HeldKind.ROLE
        is LogEntry.Remove -> HeldKind.REMOVE
        is LogEntry.Leave -> HeldKind.LEAVE
        is LogEntry.Offer -> HeldKind.OFFER
        is LogEntry.Cancel -> HeldKind.CANCEL
        is LogEntry.Accept -> HeldKind.ACCEPT
        is LogEntry.Delete -> HeldKind.DELETE
        is LogEntry.Restore -> HeldKind.RESTORE
        null -> HeldKind.OTHER
    }

    private fun namesOf(e: LogEntry?): String? = when (e) {
        is LogEntry.Add -> e.member
        is LogEntry.Role -> e.member
        is LogEntry.Remove -> e.member
        is LogEntry.Offer -> e.to
        else -> null
    }

    private fun describe(p: Pending): HeldChange {
        val e = entryOf(p.frame)
        val kind = kindOf(e)
        val hash = frameHash(p.frame)
        val out = (requestsOut[hash] ?: 0) > 0
        val known = when {
            // "Not stored" only of a change no request of which ever left this device.
            p.neverLeft && !out -> HeldKnown.NOT_STORED
            p.acked -> HeldKnown.STORED_BY_SERVERS_WORD
            else -> HeldKnown.CANNOT_TELL
        }
        val role = when (e) {
            is LogEntry.Add -> e.role.literal
            is LogEntry.Role -> e.role.literal
            else -> null
        }
        return HeldChange(
            p.vaultId, kind, namesOf(e), role, p.heldAt ?: clock(), known, out,
            // The server's own answer called it stored: it is made, and withdrawing could not undo it.
            withdrawable = kind in REGRETTABLE && !p.movesOwn && hash !in firstOut && !p.acked,
            waitsForWord = kind == HeldKind.DELETE && !p.movesOwn,
            movesOwn = p.movesOwn,
            hash = hash,
            memberKey = keyNamed(p.vaultId, e),
        )
    }

    /**
     * [HeldChange.memberKey]: the key an addition or an ownership offer names, as signed; for a removal or a change of role,
     * the member's key in the log as verified here (null where it does not list them).
     */
    private fun keyNamed(vaultId: String, e: LogEntry?): String? = when (e) {
        is LogEntry.Add -> e.memberKey
        is LogEntry.Offer -> e.toKey
        is LogEntry.Remove -> loadState(vaultId)?.members?.get(e.member)?.key
        is LogEntry.Role -> loadState(vaultId)?.members?.get(e.member)?.key
        else -> null
    }

    /** For a change of role: the role its member holds in the log as verified here (the one an undo goes back to). */
    private fun roleBeforeOf(vaultId: String, e: LogEntry?): String? =
        (e as? LogEntry.Role)?.let { loadState(vaultId)?.members?.get(it.member)?.role?.literal }

    /** The hash of the signed entry held for [vaultId] as it is at rest, settled against nothing (for tests). */
    internal fun heldEntryHash(vaultId: String): String? = pendingRecord(vaultId)?.frame?.let(::frameHash)

    /** A change of who may read the vault, or of the vault itself, held a day: not sent again (a move's deletion is the move's). */
    private fun dueToGiveUp(p: Pending): Boolean {
        val kind = kindOf(entryOf(p.frame))
        if (kind !in REGRETTABLE || (kind == HeldKind.DELETE && p.movesOwn)) return false
        // The server's own answer called it stored: never given up as "cannot tell"; it is sent as it is until the log shows it.
        if (p.acked) return false
        return clock() - (p.heldAt ?: clock()) >= GIVE_UP_MS
    }

    override fun heldChanges(): List<HeldChange> = pendingIds().mapNotNull { heldChange(it) }

    override fun heldChange(vaultId: String): HeldChange? {
        if (!readable(vaultId)) return null
        val p = pendingRecord(vaultId)?.let(::stamped) ?: return null
        // Settled first against what this device already verified (a sync's read, say), with nothing sent: a change the
        // log holds, or whose place was taken, is no longer reported as waiting.
        if (settledOrLetGo(p) != null) return null
        return describe(p)
    }

    override suspend fun lookHeld(vaultId: String): HeldLook {
        if (!readable(vaultId)) return HeldLook.Unreadable(vaultId)
        val looked = pendingRecord(vaultId) ?: return HeldLook.NothingHeld(vaultId)
        val before = completeReads[vaultId] ?: 0
        // The log is read; nothing is sent, and no other vault's change is touched.
        if (!client.stopped) refresh(vaultId, null, null, force = true)
        val p = pendingRecord(vaultId)?.let(::stamped)
            ?: return if (droppedByFreeze(vaultId, looked.frame)) HeldLook.Frozen(vaultId) else HeldLook.NothingHeld(vaultId)
        val here = settledLocally(p)
        return when {
            here == null || waitsInWithheld(p, here) -> HeldLook.StillHeld(describe(p), readReached = (completeReads[vaultId] ?: 0) > before)
            here is HeldRepost.Stored -> HeldLook.Made(vaultId, here.state)
            here is HeldRepost.Refused -> HeldLook.Frozen(vaultId)
            else -> HeldLook.PlaceTaken(vaultId)
        }
    }

    override fun withdrawHeld(vaultId: String): Boolean {
        if (!readable(vaultId)) return false
        val held = pendingRecord(vaultId) ?: return false
        // Only a change that never left this device: nothing of it can be stored.
        if (!held.neverLeft || (requestsOut[frameHash(held.frame)] ?: 0) > 0) return false
        savePending(null, vaultId)
        return true
    }

    override suspend fun withdraw(vaultId: String, expectHash: String): HeldWithdrawal {
        if (!readable(vaultId)) return HeldWithdrawal.Kept(vaultId, HeldWithdrawal.RECORD_UNREADABLE)
        var held = pendingRecord(vaultId)?.let(::stamped) ?: return HeldWithdrawal.Kept(vaultId, HeldWithdrawal.NOTHING_HELD)
        // Only the change the caller named: another one held now is not touched (no wait between this and the drop below).
        if (frameHash(held.frame) != expectHash) return HeldWithdrawal.Kept(vaultId, HeldWithdrawal.NOT_THIS_CHANGE)
        // A vault this engine has not read in this run is read first, and the withdrawal acts on what that read shows.
        if (vaultId !in readThisRun && !client.stopped) {
            refresh(vaultId, null, null, force = true)
            held = pendingRecord(vaultId)?.let(::stamped) ?: return HeldWithdrawal.Kept(vaultId, HeldWithdrawal.NOTHING_HELD)
            if (frameHash(held.frame) != expectHash) return HeldWithdrawal.Kept(vaultId, HeldWithdrawal.NOT_THIS_CHANGE)
        }
        // Settled first against what this device verified: a change the log already holds (or whose place was taken) is
        // not withdrawn; what was found is a finding.
        if (settledOrLetGo(held) != null) return HeldWithdrawal.Kept(vaultId, HeldWithdrawal.NOTHING_HELD)
        val change = describe(held)
        if (frameHash(held.frame) in firstOut) return HeldWithdrawal.Kept(vaultId, HeldWithdrawal.FIRST_REQUEST_OUT)
        if (held.acked && change.kind in REGRETTABLE && !held.movesOwn) return HeldWithdrawal.Kept(vaultId, HeldWithdrawal.STORED_BY_SERVERS_WORD)
        if (!change.withdrawable) return HeldWithdrawal.Kept(vaultId, HeldWithdrawal.NOT_WITHDRAWABLE)
        // Decided on the record as it is now, not on what a screen drew: no wait between this read and the drop. A change
        // that left the device keeps its place open.
        if (change.known != HeldKnown.NOT_STORED) keepPlace(held)
        savePending(null, vaultId)
        if (change.known == HeldKnown.NOT_STORED) return HeldWithdrawal.Withdrawn(change, HeldKnown.NOT_STORED)
        remember(held, LetGo.WITHDRAWN, told = false)
        // The log is read now where it can be; what the read finds is kept for the layer ([checkWatches]). The withdrawal
        // has taken effect: a lock that cuts off this read does not make it answer otherwise (the next read looks).
        if (!client.stopped) {
            try {
                refresh(vaultId, null, null, force = true)
            } catch (e: KeysGoneException) {
                // Locked during the read: what it would have found is found by the next read of the vault.
            }
        }
        return HeldWithdrawal.Withdrawn(change, change.known)
    }

    override fun dropHalfMade(vaultId: String): HeldWithdrawal {
        if (!readable(vaultId)) return HeldWithdrawal.Kept(vaultId, HeldWithdrawal.RECORD_UNREADABLE)
        val held = pendingRecord(vaultId)?.let(::stamped) ?: return HeldWithdrawal.Kept(vaultId, HeldWithdrawal.NOTHING_HELD)
        // Settled already by what this device verified: nothing is held to drop (a finding says what was found).
        if (settledOrLetGo(held) != null) return HeldWithdrawal.Kept(vaultId, HeldWithdrawal.NOTHING_HELD)
        val change = describe(held)
        if (change.kind != HeldKind.DELETE) return HeldWithdrawal.Kept(vaultId, HeldWithdrawal.NOT_A_DELETION)
        if (frameHash(held.frame) in firstOut) return HeldWithdrawal.Kept(vaultId, HeldWithdrawal.FIRST_REQUEST_OUT)
        // Decided on the record as it is now: no wait between this read and the drop. Nothing is sent or read; a deletion
        // that left the device keeps its place open.
        if (change.known != HeldKnown.NOT_STORED) keepPlace(held)
        savePending(null, vaultId)
        if (change.known == HeldKnown.NOT_STORED) return HeldWithdrawal.Withdrawn(change, HeldKnown.NOT_STORED)
        // Remembered as a kind of its own, with no "not made" line: only a log that holds it after all is told.
        remember(held, LetGo.HALF_MADE, told = true)
        return HeldWithdrawal.Withdrawn(change, change.known)
    }

    // ---- what this device let go of, and what the person must be told ----

    private val watchIndexKey = "ovh.log|$me|found-index"

    private fun loadWatches(vaultId: String): MutableList<Watch> = state.get(k(vaultId, "watch"))
        ?.let { runCatching { WireJson.json.decodeFromString(ListSerializer(Watch.serializer()), it) }.getOrNull() }?.toMutableList() ?: ArrayList()

    private fun saveWatches(vaultId: String, list: List<Watch>) {
        putRecord(k(vaultId, "watch"), if (list.isEmpty()) null else WireJson.json.encodeToString(ListSerializer(Watch.serializer()), list))
    }

    private fun loadFound(vaultId: String): MutableList<Found> = state.get(k(vaultId, "found"))
        ?.let { runCatching { WireJson.json.decodeFromString(ListSerializer(Found.serializer()), it) }.getOrNull() }?.toMutableList() ?: ArrayList()

    private fun foundIds(): List<String> = state.get(watchIndexKey)?.split(',')?.filter { it.isNotEmpty() } ?: emptyList()

    /** The record and the account's list of vaults with findings, in one step under [writeLock] (as [savePending]). */
    private fun saveFound(vaultId: String, list: List<Found>) = synchronized(writeLock) {
        putRecord(k(vaultId, "found"), if (list.isEmpty()) null else WireJson.json.encodeToString(ListSerializer(Found.serializer()), list))
        val ids = foundIds().toMutableSet()
        if (list.isEmpty()) ids -= vaultId else ids += vaultId
        putRecord(watchIndexKey, ids.sorted().joinToString(",").ifEmpty { null })
    }

    private fun untoldWithdrawal(vaultId: String): Boolean = try {
        loadWatches(vaultId).any { it.why == LetGo.WITHDRAWN.name && !it.told }
    } catch (e: Exception) {
        if (e is KeysGoneException) throw e
        false
    }

    /** [p] remembered by its entry's hash and position. A memory of the same frame already kept (a withdrawal's) is never overwritten. */
    private fun remember(p: Pending, why: LetGo, told: Boolean) {
        val e = entryOf(p.frame) ?: return
        val hash = frameHash(p.frame)
        // Read, changed and saved in one step under [writeLock], as every change of the memories: none undoes another.
        synchronized(writeLock) {
            val list = loadWatches(p.vaultId)
            if (list.any { it.hash == hash }) return
            list += Watch(hash, e.seq, kindOf(e).name, namesOf(e), e.at, why.name, p.namedSeq, p.namedHash, clock(), told, p.ackSeq, p.ackHash,
                keyNamed(p.vaultId, e), roleBeforeOf(p.vaultId, e))
            // Bounded: withdrawals already told "not made" go first, then changes given up (or dropped by a move), then
            // withdrawals not told yet, each oldest first. The cost: past the bound, the oldest of those is never told if the
            // server makes it after all.
            while (list.size > MAX_WATCHES) list.remove(list.minWith(compareBy<Watch>({ evictionRank(it) }, { it.since })))
            saveWatches(p.vaultId, list)
        }
    }

    private fun evictionRank(w: Watch): Int = when {
        w.why == LetGo.WITHDRAWN.name && w.told -> 0
        w.why != LetGo.WITHDRAWN.name -> 1
        else -> 2
    }

    private fun addFinding(vaultId: String, hash: String, kind: String, names: String?, signedAt: Long, what: FoundKind,
                           letGo: LetGo? = null, final: Boolean = false, absentAtRead: Boolean = false, code: String? = null,
                           memberKey: String? = null, roleBefore: String? = null) {
        val id = findingId(what, vaultId, hash)
        // Read, changed and saved in one step under [writeLock], as every change of the findings: none undoes another.
        synchronized(writeLock) {
            val list = loadFound(vaultId)
            if (list.any { it.id == id }) return
            // The server's code is its own text: kept at rest only as a code this client knows, else as "other".
            val kept = code?.let { if (it in KNOWN_REFUSALS) it else OTHER_REFUSAL }
            list += Found(id, kind, names, what.name, letGo?.name, final, absentAtRead, kept, signedAt, clock(), memberKey, roleBefore)
            // Bounded, oldest first; a change found made (after all, or a deletion that waited) goes only when nothing else is left.
            while (list.size > MAX_FINDINGS) list.remove(list.minWith(compareBy<Found>({ it.what == FoundKind.MADE_AFTER_ALL.name || it.what == FoundKind.MADE.name }, { it.at })))
            saveFound(vaultId, list)
        }
    }

    private fun addFinding(p: Pending, what: FoundKind, letGo: LetGo? = null, final: Boolean = false, absentAtRead: Boolean = false, code: String? = null) {
        val e = entryOf(p.frame)
        addFinding(p.vaultId, frameHash(p.frame), kindOf(e).name, namesOf(e), e?.at ?: 0, what, letGo, final, absentAtRead, code,
            keyNamed(p.vaultId, e), roleBeforeOf(p.vaultId, e))
    }

    /**
     * "Absent" may be said from a read only where no answer named a head, or where the read reached the named head with the
     * same hash (CL, second point): a read that ends before a head the server named says nothing of the frame.
     */
    private fun readReachesNamed(namedSeq: Long?, namedHash: String?, hashes: Map<Long, String>): Boolean =
        namedSeq == null || (namedHash != null && hashes[namedSeq] == namedHash)

    /**
     * Where a `200` answer named a frame at [seq] (hash [hash]) stored under a head [ackSeq]/[ackHash] at or beyond it:
     * the position at which the verified log ([hashes]) contradicts that answer (another entry at the frame's own position,
     * or another hash at the named head), or null: no such answer, the log holds the frame (made, whatever else the answer
     * said), or nothing read there yet (short of those positions nothing is said). An answer naming a head below the frame
     * cannot be this frame's (a replayed answer, say): it is no answer about it and is never kept ([Pending.ackSeq]).
     */
    private fun contradiction(seq: Long?, hash: String, ackSeq: Long?, ackHash: String?, hashes: Map<Long, String>): Long? {
        if (ackSeq == null || seq == null || ackSeq < seq || hash in hashes.values) return null
        hashes[seq]?.let { if (it != hash) return seq }
        if (ackHash != null) hashes[ackSeq]?.let { if (it != ackHash) return ackSeq }
        return null
    }

    /** The server's answer and its log cannot both be true: the vault is frozen as for any fork (sticky). */
    private fun freeze(vaultId: String, at: Long, hash: String) = synchronized(writeLock) {
        setFlag(vaultId, "frozen:$at")
        // The freeze rule says nothing of the change: a "its place was taken" kept for it is taken back.
        val list = loadFound(vaultId)
        if (list.removeAll { it.id == findingId(FoundKind.PLACE_TAKEN, vaultId, hash) }) saveFound(vaultId, list)
    }

    private fun findingId(what: FoundKind, vaultId: String, hash: String) = "${what.name.lowercase()}:$vaultId:$hash"

    /** A `200` that arrived for [hash] after it was let go of: its head goes into the memory. */
    private fun noteAck(vaultId: String, hash: String, seq: Long, headHash: String) {
        synchronized(writeLock) {
            val list = loadWatches(vaultId)
            if (list.none { it.hash == hash }) return
            saveWatches(vaultId, list.map { if (it.hash == hash && (it.ackSeq == null || it.ackSeq < seq)) it.copy(ackSeq = seq, ackHash = headHash) else it })
        }
    }

    /** A head a `409` named for [hash] after it was let go of: it goes into the memory, as into its open place ([noteSent]). */
    private fun noteNamed(vaultId: String, hash: String, seq: Long, headHash: String) {
        synchronized(writeLock) {
            val list = loadWatches(vaultId)
            if (list.none { it.hash == hash }) return
            saveWatches(vaultId, list.map { if (it.hash == hash && (it.namedSeq == null || it.namedSeq < seq)) it.copy(namedSeq = seq, namedHash = headHash) else it })
        }
    }

    /** The memory of [hash] ends with nothing said (the vault was frozen over it). */
    private fun forgetWatch(vaultId: String, hash: String) = synchronized(writeLock) {
        val list = loadWatches(vaultId)
        if (list.any { it.hash == hash }) saveWatches(vaultId, list.filter { it.hash != hash })
    }

    /**
     * At a read of [vaultId]'s log that reached the server and verified to its served head ([hashes]): each memory is
     * looked for. Held: "made after all", kept as a finding, the memory ends. Another entry at its position: the memory
     * ends (a withdrawal not yet told is told "not made", for good). Its position free: a withdrawal not yet told is told
     * "not made" as the log shows it, once, and stays remembered, unless an answer named a head this read does not reach
     * or a request of that very frame is out from this engine now (its answer may still store it).
     */
    private fun checkWatches(vaultId: String, hashes: Map<Long, String>, readStart: Long) =
        synchronized(writeLock) { checkWatchesLocked(vaultId, hashes, readStart) }

    /** [checkWatches], under [writeLock]: the memories read here are saved before any other change of them. */
    private fun checkWatchesLocked(vaultId: String, hashes: Map<Long, String>, readStart: Long) {
        val list = try { loadWatches(vaultId) } catch (e: Exception) { if (e is KeysGoneException) throw e; return }
        if (list.isEmpty()) return
        val known = hashes.values.toHashSet()
        val keep = ArrayList<Watch>()
        var changed = false
        for (w in list) {
            val withdrawn = w.why == LetGo.WITHDRAWN.name
            val contradicted = contradiction(w.seq, w.hash, w.ackSeq, w.ackHash, hashes)
            if (contradicted != null) freeze(vaultId, contradicted, w.hash)
            when {
                w.hash in known -> {
                    addFinding(vaultId, w.hash, w.kind, w.names, w.signedAt, FoundKind.MADE_AFTER_ALL, letGo = LetGo.valueOf(w.why),
                        memberKey = w.memberKey, roleBefore = w.roleBefore)
                    changed = true
                }
                // The server's answer named it there and the log says otherwise: frozen, and nothing is said of it.
                contradicted != null -> changed = true
                hashes[w.seq] != null -> {
                    if (withdrawn && !w.told) addFinding(vaultId, w.hash, w.kind, w.names, w.signedAt, FoundKind.NOT_MADE, final = true,
                        memberKey = w.memberKey, roleBefore = w.roleBefore)
                    changed = true
                }
                // "Not made" never where a 200 named it (the server said it holds it), nor from a read that began before a
                // request of it ended.
                withdrawn && !w.told && w.ackSeq == null && readReachesNamed(w.namedSeq, w.namedHash, hashes) && (requestsOut[w.hash] ?: 0) == 0 &&
                    (endedAt[w.hash] ?: -1L) < readStart -> {
                    addFinding(vaultId, w.hash, w.kind, w.names, w.signedAt, FoundKind.NOT_MADE, final = false,
                        memberKey = w.memberKey, roleBefore = w.roleBefore)
                    keep += w.copy(told = true)
                    changed = true
                }
                else -> keep += w
            }
        }
        if (changed) saveWatches(vaultId, keep)
    }

    /**
     * At the same read: the held change is looked at for a contradiction only, as the memories are. A `200` named it stored
     * at or beyond its position and the log holds another entry there: the vault freezes at this read, the record is dropped,
     * a "place taken" kept for it is taken back, and nothing is said of it. Whether it is stored, or its place was taken,
     * stays with the roads that settle a held change. A road whose own read dropped its frame here answers frozen
     * ([frozenAtRead]).
     */
    private fun checkHeld(vaultId: String, hashes: Map<Long, String>) {
        val p = pendingRecord(vaultId) ?: return
        val hash = frameHash(p.frame)
        val at = contradiction(entryOf(p.frame)?.seq, hash, p.ackSeq, p.ackHash, hashes)
        if (at == null) {
            // A held leave of this account that this read verified in the log: it took the account out, and nothing more is
            // said of a leave, so its record goes now and no later sending meets it.
            if (hash in hashes.values && entryOf(p.frame) is LogEntry.Leave && !flag(vaultId).startsWith("frozen:")) savePending(null, vaultId)
            return
        }
        freeze(vaultId, at, hash)
        letGo(p)
        forgetWatch(vaultId, hash)
        frozenAtRead[vaultId] = hash
    }

    /**
     * At a read that froze [vaultId] at [at] over another chain: a change held at or after that place names an entry of
     * the chain the served one left, so the served chain does not hold it. It is dropped as at a freeze over a held change
     * ([checkHeld]), also where this device had verified it before the server was put back (the hashes kept from that chain do not make it made): nothing is said of it, and the roads that settle a held change
     * answer frozen ([frozenAtRead]).
     */
    private fun dropHeldPastFork(vaultId: String, at: Long) {
        val p = pendingRecord(vaultId) ?: return
        val hash = frameHash(p.frame)
        val seq = entryOf(p.frame)?.seq ?: return
        if (seq < at) return
        letGo(p)
        forgetWatch(vaultId, hash)
        frozenAtRead[vaultId] = hash
    }

    /**
     * At a read that froze [vaultId] at [at] over another chain: a "made" finding kept for a change at or past that place
     * is taken back, as a "place taken" one is at a freeze ([freeze]). The hashes this device
     * kept at or past that place, not yet overwritten, are the chain's the served one left: nothing found there was made.
     */
    private fun takeBackMadePastFork(vaultId: String, at: Long) {
        val lost = loadHashes(vaultId).filterKeys { it >= at }.values
        val ids = lost.flatMap { listOf(findingId(FoundKind.MADE, vaultId, it), findingId(FoundKind.MADE_AFTER_ALL, vaultId, it)) }.toHashSet()
        synchronized(writeLock) {
            val list = loadFound(vaultId)
            if (list.removeAll { it.id in ids }) saveFound(vaultId, list)
        }
    }

    /** By vault: the hash of the held frame a read dropped because the vault froze over it ([checkHeld]). */
    private val frozenAtRead = HashMap<String, String>()

    private fun droppedByFreeze(vaultId: String, frame: String): Boolean = frozenAtRead[vaultId] == frameHash(frame)

    override fun heldFindings(): List<HeldFinding> = foundIds().flatMap { vaultId ->
        loadFound(vaultId).map {
            HeldFinding(it.id, vaultId, runCatching { HeldKind.valueOf(it.kind) }.getOrDefault(HeldKind.OTHER), it.names,
                FoundKind.valueOf(it.what), it.letGo?.let(LetGo::valueOf), it.final, it.absentAtRead, it.code, it.signedAt, it.at,
                it.memberKey, it.roleBefore)
        }
    }

    override fun findingShown(id: String) {
        for (vaultId in foundIds()) {
            synchronized(writeLock) {
                val list = loadFound(vaultId)
                if (list.removeAll { it.id == id }) saveFound(vaultId, list)
            }
        }
    }

    /**
     * A held change of a day, not sent again: the log is read first. Held there: stored. Its place taken: dropped, never to
     * be made. Otherwise given up: dropped, and remembered where it may have reached the server. Like a send, it acts only
     * while the held record is still [p]'s frame after the read (a change withdrawn or signed meanwhile is never dropped,
     * and a withdrawal's memory is never overwritten), and never while a request of that frame is out.
     */
    private suspend fun giveUp(p: Pending): HeldResend {
        val before = completeReads[p.vaultId] ?: 0
        if (!client.stopped) refresh(p.vaultId, null, null, force = true)
        val cur = pendingRecord(p.vaultId)?.takeIf { it.frame == p.frame }
            ?: return if (droppedByFreeze(p.vaultId, p.frame)) HeldResend.Frozen(p.vaultId) else HeldResend.NotHeld(p.vaultId)
        val hash = frameHash(cur.frame)
        val hashes = loadHashes(p.vaultId)
        val seq = entryOf(cur.frame)?.seq
        val contradicted = contradiction(seq, hash, cur.ackSeq, cur.ackHash, hashes)
        if (contradicted != null) freeze(p.vaultId, contradicted, hash)
        if (hash in hashes.values) {
            savePending(null, p.vaultId)
            if (personsDeletion(cur)) addFinding(cur, FoundKind.MADE)
            val s = loadState(p.vaultId) ?: return HeldResend.Waiting(p.vaultId)
            return HeldResend.Stored(p.vaultId, view(s))
        }
        if (contradicted != null) {
            letGo(cur)
            return HeldResend.Frozen(p.vaultId)
        }
        if (seq != null && hashes[seq] != null) {
            savePending(null, p.vaultId)
            addFinding(cur, FoundKind.PLACE_TAKEN)
            return HeldResend.PlaceTaken(p.vaultId)
        }
        if ((requestsOut[hash] ?: 0) > 0) return HeldResend.Waiting(p.vaultId)
        // A try answered during the read with the server's word that it stored it: kept, and sent as it is.
        if (cur.acked) return HeldResend.Waiting(p.vaultId)
        val reached = (completeReads[p.vaultId] ?: 0) > before
        // Its place stays open always: the next change reads first.
        keepPlace(cur)
        savePending(null, p.vaultId)
        val notStored = cur.neverLeft
        if (!notStored) remember(cur, LetGo.GIVEN_UP, told = true)
        addFinding(cur, FoundKind.GIVEN_UP, final = notStored, absentAtRead = !notStored && reached && readReachesNamed(cur.namedSeq, cur.namedHash, hashes))
        return HeldResend.GivenUp(p.vaultId)
    }

    /** One held change sent again by the general re-send; a drop it made is kept as a finding. */
    private suspend fun resendOne(p: Pending): HeldResend {
        val (r, dropped) = postTracked(p)
        if (r is AppendOutcome.Appended) return HeldResend.Stored(p.vaultId, r.state)
        if (stillHeld(p)) return HeldResend.Waiting(p.vaultId)
        if (!dropped) return HeldResend.NotHeld(p.vaultId)
        return when (r) {
            AppendOutcome.HeadMoved -> { addFinding(p, FoundKind.PLACE_TAKEN); HeldResend.PlaceTaken(p.vaultId) }
            AppendOutcome.VaultReadOnly -> HeldResend.Frozen(p.vaultId)
            // Refused for the entry while its outcome could not be told: given up, with its reason, and remembered.
            AppendOutcome.Pending -> HeldResend.GivenUp(p.vaultId)
            // An addition whose contact changed: let go of unsent (its finding says so).
            is AppendOutcome.NotAllowed -> if (r.reason == CONTACT_CHANGED) HeldResend.ContactChanged(p.vaultId) else HeldResend.NotHeld(p.vaultId)
            AppendOutcome.ClockAhead -> { addFinding(p, FoundKind.REFUSED, code = WireErrors.AT_AHEAD); HeldResend.Refused(p.vaultId, WireErrors.AT_AHEAD) }
            is AppendOutcome.Refused -> { addFinding(p, FoundKind.REFUSED, code = r.code); HeldResend.Refused(p.vaultId, r.code) }
            else -> HeldResend.NotHeld(p.vaultId)
        }
    }

    override suspend fun resendHeld(): List<HeldResend> {
        if (client.stopped) return emptyList()
        val out = ArrayList<HeldResend>()
        for (id in pendingIds()) {
            if (!readable(id)) continue
            // A vault this engine has not read in this run is read first: what is held is settled on what that read shows.
            if (id !in readThisRun && pendingRecord(id) != null) refresh(id, null, null, force = true)
            val p = pendingRecord(id)?.let(::stamped) ?: continue
            val kind = kindOf(entryOf(p.frame))
            val here = settledLocally(p)
            out += when {
                here is HeldRepost.Stored -> HeldResend.Stored(id, here.state)
                here is HeldRepost.Refused -> HeldResend.Frozen(id)
                waitsInWithheld(p, here) -> HeldResend.Waiting(id)
                here != null -> HeldResend.PlaceTaken(id)
                kind == HeldKind.DELETE && p.movesOwn -> HeldResend.MovesOwn(id)
                dueToGiveUp(p) -> giveUp(p)
                kind == HeldKind.DELETE -> HeldResend.WaitsForWord(id)
                else -> resendOne(p)
            }
        }
        return out
    }

    /**
     * After an acknowledgement or a `log_head_moved`: refetch and look for OUR frame in the verified log.
     * - Stored: the pending record goes and the state includes it.
     * - Acknowledged but not visible yet (the refetch failed): the record stays and is re-posted byte for
     *   byte later; the server answers a byte-identical frame `200` (spec 03 §10.3).
     * - Head moved: the frame is discarded only once this device has VERIFIED another entry at its
     *   position (null: the caller may sign afresh at the new head); otherwise the record stays.
     * - Contradicted: a `200` named this frame stored under a head at or beyond its position (now or earlier), and the
     *   verified log, which does not hold the frame, holds another entry there or another hash at the head it named: the
     *   vault is frozen, the frame is dropped and nothing is said of it ([AppendOutcome.VaultReadOnly]). Short of those
     *   positions nothing is said yet.
     */
    private suspend fun settle(p: Pending, acknowledged: Boolean, answer: LogAppendResponse? = null, onDrop: () -> Unit = {}): AppendOutcome? {
        val frame = Bytes.fromB64(p.frame)
        val frameHash = Bytes.toHexLower(crypto.sha256(frame))
        refresh(p.vaultId, null, null, force = true)
        // That read froze the vault over this very frame and dropped it: frozen, and nothing is said of it.
        if (!stillHeld(p) && droppedByFreeze(p.vaultId, p.frame)) { onDrop(); return AppendOutcome.VaultReadOnly }
        // The read was a wait: only a record that is still this frame is dropped (a change withdrawn meanwhile stays gone,
        // and its memory tells the person; a change signed meanwhile is never dropped by this one's outcome).
        fun drop() { if (stillHeld(p)) { savePending(null, p.vaultId); onDrop() } }
        val hashes = loadHashes(p.vaultId)
        val seqOf = VaultLog.parse(crypto, frame).valueOrNull()?.entry?.seq
        // The head a 200 named (this answer's, or an earlier one's kept with the record or its memory): another entry at
        // either position is a contradiction between the server's answer and its log.
        val kept = pendingRecord(p.vaultId)?.takeIf { it.frame == p.frame } ?: p
        // The highest head named at or beyond the frame: the one kept, or this answer's where it is higher.
        val fromAnswer = answer?.head?.takeIf { kept.ackSeq == null || it.seq > kept.ackSeq }
        val ackSeq = fromAnswer?.seq ?: kept.ackSeq
        val ackHash = fromAnswer?.hash ?: kept.ackHash
        val contradicted = contradiction(seqOf, frameHash, ackSeq, ackHash, hashes)
        if (contradicted != null) freeze(p.vaultId, contradicted, frameHash)
        if (frameHash in hashes.values) {
            drop()
            val s = loadState(p.vaultId) ?: return AppendOutcome.Pending
            // The append's own `deleted` (the answer to the `delete` itself), when the refetch did not carry one.
            answer?.let { noteGrace(s, it.head, it.deleted, replace = false) }
            if (s.creator == me && s.head.seq == 0L) writeVaultRecord(s)
            return AppendOutcome.Appended(view(s))
        }
        if (contradicted != null) {
            // Frozen; nothing is said of the change, and it is neither kept nor remembered; its place stays open.
            pendingRecord(p.vaultId)?.takeIf { it.frame == p.frame }?.let { keepPlace(it) }
            drop()
            forgetWatch(p.vaultId, frameHash)
            return AppendOutcome.VaultReadOnly
        }
        if (acknowledged) return AppendOutcome.Pending
        val seq = seqOf ?: return AppendOutcome.Pending
        if (hashes[seq] == null) return AppendOutcome.Pending
        drop()
        return null
    }

    override suspend fun repostHeld(vaultId: String, expectHash: String): HeldRepost {
        // A record that cannot be read says nothing either way; it is not rebuilt, and nothing is sent for it.
        if (!readable(vaultId)) return HeldRepost.Waiting
        // This is the call of its own (the person's word, or a move's own road): it sends a held deletion too, and it does
        // not give a change up after a day; the general re-send ([resendHeld]) does neither.
        val held = pendingRecord(vaultId)?.let(::stamped) ?: return HeldRepost.NothingHeld
        // Only the change the caller named: another one held now is never sent by this call.
        if (frameHash(held.frame) != expectHash) return HeldRepost.NotThisChange
        // A vault this engine has not read in this run is read first, and the change is settled on what that read shows;
        // where the read cannot be made, it waits, and nothing is sent or written for it.
        if (vaultId !in readThisRun) {
            if (client.stopped) return HeldRepost.Waiting
            refresh(vaultId, null, null, force = true)
            if (vaultId !in readThisRun) return HeldRepost.Waiting
            val now = pendingRecord(vaultId)
                ?: return if (droppedByFreeze(vaultId, held.frame)) HeldRepost.Refused(VAULT_FROZEN) else HeldRepost.NothingHeld
            if (now.frame != held.frame) return HeldRepost.NotThisChange
        }
        settledHere(held)?.let { return it }
        if (client.stopped) return HeldRepost.Waiting
        // The held frame only: [post] signs nothing, and checks the keys are still there before it sends.
        val (r, dropped) = postTracked(held)
        if (r is AppendOutcome.Appended) return HeldRepost.Stored(r.state)
        if (stillHeld(held)) return HeldRepost.Waiting
        // Withdrawn while it was out: not this call's to say anything of.
        if (!dropped) return HeldRepost.NothingHeld
        return when (r) {
            AppendOutcome.HeadMoved -> HeldRepost.Dropped
            AppendOutcome.VaultReadOnly -> HeldRepost.Refused(VAULT_FROZEN)
            // Refused for the entry while its outcome could not be told: given up and remembered; the GIVEN_UP finding (with
            // the refusal's code) says it, never "refused, not made" (a later read may show it made).
            AppendOutcome.Pending -> HeldRepost.RefusedCannotTell(
                loadFound(vaultId).firstOrNull { it.id == findingId(FoundKind.GIVEN_UP, vaultId, frameHash(held.frame)) }?.code ?: OTHER_REFUSAL)
            AppendOutcome.ClockAhead -> HeldRepost.Refused(WireErrors.AT_AHEAD)
            is AppendOutcome.Refused -> HeldRepost.Refused(r.code, r.retryAfterSeconds)
            else -> HeldRepost.Waiting
        }
    }

    override suspend fun retryPending() {
        resendHeld()
    }

    /** [settledLocallyNow], and the vault record of a genesis it found stored. */
    private suspend fun settledLocally(p: Pending): HeldRepost? = settledLocallyNow(p).also { genesisRecord(p.vaultId, it) }

    /**
     * [settledHereNow] for the general roads (every road but the person's own "delete it now"): a held change whose place
     * was taken is kept as a [FoundKind.PLACE_TAKEN] finding, and the person's own deletion of a vault found stored as a
     * [FoundKind.MADE] one (the vault was deleted; it can be restored while its grace lasts).
     */
    private fun settledLocallyNow(p: Pending): HeldRepost? = settledHereNow(p).also {
        if (it == HeldRepost.Dropped) addFinding(p, FoundKind.PLACE_TAKEN)
        if (it is HeldRepost.Stored && personsDeletion(p)) addFinding(p, FoundKind.MADE)
    }

    private fun personsDeletion(p: Pending): Boolean = !p.movesOwn && kindOf(entryOf(p.frame)) == HeldKind.DELETE

    /**
     * [here] is [settledHereNow]'s answer for a change that waits, in a withheld vault or in one this engine has not read
     * yet: still held, told nothing, sent nothing.
     */
    private fun waitsInWithheld(p: Pending, here: HeldRepost?): Boolean = here == HeldRepost.Waiting && stillHeld(p)

    /** [settledLocallyNow], with null for a change that still waits ([waitsInWithheld]). */
    private fun settledOrLetGo(p: Pending): HeldRepost? = settledLocallyNow(p)?.takeUnless { waitsInWithheld(p, it) }

    /** [settledHereNow], and the vault record of a genesis it found stored. */
    private suspend fun settledHere(p: Pending): HeldRepost? = settledHereNow(p).also { genesisRecord(p.vaultId, it) }

    private suspend fun genesisRecord(vaultId: String, r: HeldRepost?) {
        if (r !is HeldRepost.Stored) return
        val s = loadState(vaultId) ?: return
        if (s.creator == me && s.head.seq == 0L) writeVaultRecord(s)
    }

    /**
     * [p] settled by what this device already verified (a sync read the log since), with nothing sent: the log holds it
     * (stored), or another entry holds its position (dropped, never to be stored). Null when neither: it still waits.
     */
    private fun settledHereNow(p: Pending): HeldRepost? {
        // Nothing is settled from the device's own record before this engine has read the vault:
        // the server may have lost what this device verified. The change waits.
        if (p.vaultId !in readThisRun) return HeldRepost.Waiting
        val hashes = loadHashes(p.vaultId)
        val hash = frameHash(p.frame)
        val seq = entryOf(p.frame)?.seq
        // A 200 named it, and the log holds another entry at its position or another hash at the named head: frozen.
        val contradicted = contradiction(seq, hash, p.ackSeq, p.ackHash, hashes)
        if (contradicted != null) freeze(p.vaultId, contradicted, hash)
        if (hash in hashes.values) {
            // A frozen or withheld vault's hashes may hold entries the server no longer serves: they never tell a change
            // stored there. Frozen: a change at or past the place of the freeze is let go,
            // with nothing said. Withheld: it waits, unsent, until a read verifies the vault again. Failed (a read refused
            // an entry for something other than a parting): it waits in the same way.
            val f = flag(p.vaultId)
            if (f.startsWith("frozen:") && (seq == null || seq >= (f.removePrefix("frozen:").toLongOrNull() ?: 0L))) {
                letGo(p)
                forgetWatch(p.vaultId, hash)
                frozenAtRead[p.vaultId] = hash
                return HeldRepost.Refused(VAULT_FROZEN)
            }
            if (f.startsWith("withheld:") || f.startsWith("failed:")) return HeldRepost.Waiting
            savePending(null, p.vaultId)
            val s = loadState(p.vaultId) ?: return HeldRepost.Waiting
            return HeldRepost.Stored(view(s))
        }
        if (contradicted != null) {
            letGo(p)
            return HeldRepost.Refused(VAULT_FROZEN)
        }
        if (seq != null && hashes[seq] != null) {
            savePending(null, p.vaultId)
            return HeldRepost.Dropped
        }
        return null
    }

    companion object {
        /** How long an unanswered or refused self-wrap post waits before [ensureSelfWrap] tries it again. */
        const val WRAP_RETRY_MS: Long = 60_000

        const val MAX_PAGES = 1000

        /** How long a held change of [REGRETTABLE] kind is sent again before it is given up (by the engine's clock). */
        const val GIVE_UP_MS: Long = 24L * 60 * 60 * 1000

        /**
         * The memories of let-go changes kept per vault ([remember]). Past it, withdrawals already told "not made" go first,
         * then changes given up or dropped by a move, then withdrawals not told yet, each oldest first. The cost: a person
         * who lets go of more than this many changes to one vault while nothing reaches it is not told if the server makes
         * the one that went after all.
         */
        const val MAX_WATCHES = 16

        /**
         * The findings kept per vault until shown; the oldest go first, but a change found made ([FoundKind.MADE_AFTER_ALL],
         * [FoundKind.MADE]) only when every finding left is one. The cost: past it, the oldest notice is lost unshown.
         */
        const val MAX_FINDINGS = 32

        /** [HeldFinding.code] for a refusal code this client does not know (the server's own text is never kept). */
        const val OTHER_REFUSAL = "other"

        /**
         * [AppendOutcome.NotAllowed] of a held addition's re-send: the contact it names is gone, has another key or is no
         * longer compared, so it was let go of unsent ([FoundKind.CONTACT_CHANGED]).
         */
        const val CONTACT_CHANGED = "contact_changed"

        /** [AppendOutcome.NotAllowed] of a held addition whose grant is in the older form, let go of unsent ([FoundKind.OLD_FORM]). */
        const val OLD_FORM = "old_form"

        /**
         * [AppendOutcome.NotAllowed] of an addition to a contact whose record holds no ML-KEM key this device anchored, or one
         * the seal refuses: the contact must be connected again first. Nothing is signed, sent or held.
         */
        const val LINK_AGAIN = "link_again"

        /**
         * [AppendOutcome.NotAllowed] of an addition to a contact whose record names a key this build cannot check: andvari
         * must be updated first. Nothing is signed, sent or held.
         */
        const val NEEDS_NEWER = "needs_newer"

        /**
         * [AppendOutcome.NotAllowed] of an addition whose seal failed for a cause that is not the contact's keys (this
         * device's ML-KEM engine failed, or the platform has none): the generic failure. Nothing is signed, sent or held.
         */
        const val SEAL_FAILED = "seal_failed"

        /** [AppendOutcome.NotAllowed] of a decline's leave let go of unsent: an accept of the same add was taken since. */
        private const val ACCEPTED_SINCE = "accepted_since"

        /**
         * The `removedBy` record of a vault this account left by a decline's leave stored after its accept
         * ([declinedAfterAccept]). Nothing in this version writes it.
         */
        private const val DECLINED_AFTER_ACCEPT = "self-after-accept"

        /** The refusal codes of a log append this client knows ([HeldFinding.code]); any other is kept as [OTHER_REFUSAL]. */
        private val KNOWN_REFUSALS = setOf(
            WireErrors.AT_AHEAD, WireErrors.BAD_AFTER, WireErrors.BAD_EXPIRY, WireErrors.BAD_FRAME, WireErrors.BAD_GRANT,
            WireErrors.BAD_META_BLOB, WireErrors.BAD_REQUEST, WireErrors.BAD_SIGNATURE, WireErrors.BAD_SIGNER,
            WireErrors.BAD_STATEMENT, WireErrors.BAD_WRAPPED_VK, WireErrors.MEMBER_LIMIT, WireErrors.NO_GRANT,
            WireErrors.NON_CANONICAL, WireErrors.NOT_CONNECTED, WireErrors.NOT_SHARED_VAULT, WireErrors.NOT_VAULT_OWNER,
            WireErrors.OFFER_EXPIRED, WireErrors.OWNER_WRAP_IMMUTABLE, WireErrors.PRECONDITION, WireErrors.STALE_META,
            WireErrors.VAULT_DELETED, WireErrors.VAULT_ID_TAKEN, WireErrors.WRONG_VAULT, WireErrors.RATE_LIMITED,
            WireErrors.VAULT_ITEMS_MOVED, WireErrors.LOG_HEAD_MOVED,
        )

        /** The kinds a person could come to regret: shown as waiting, withdrawable, given up after a day. */
        private val REGRETTABLE = setOf(HeldKind.ADD, HeldKind.REMOVE, HeldKind.ROLE, HeldKind.OFFER, HeldKind.DELETE)

        /**
         * The log engine of [account]'s session, with its keys taken from the opened account itself, so a host never holds
         * them as values (its signing and identity keys and its UVK stay inside the engine, and [account]'s wipe wipes
         * them here too). The same engine as the constructor's.
         */
        fun forAccount(
            account: io.silencelen.andvari.core.client.onboard.OpenedAccount,
            client: WireClient,
            crypto: CryptoProvider,
            state: DeviceState,
            store: AccountStateStore,
            host: VaultLogHost,
            clock: () -> Long,
            bundleCheckpoint: (vaultId: String) -> Checkpoint?,
        ): StoredVaultLogs = StoredVaultLogs(account.userId, account.signing, account.identity, account.kem, account.uvk, client, crypto, state, store, host, clock, bundleCheckpoint)

        /**
         * Removes everything this engine keeps for account [userId] in [state] (every `ovh.log|<userId>|…` record: verified
         * states and hashes, held changes, memories and findings, and their indexes), for an account's deletion on this
         * device. Nothing is dialed. True when all of it is gone; false when the store cannot list its keys (the indexed
         * held changes and findings and the mark that the records stand are removed then, and the rest stays) or a removal
         * failed.
         *
         * From this call on, no engine that was over these records before it writes or removes anything of the account, nor
         * sends a write it had not sent yet: a request already out when the account is forgotten writes nothing when its
         * answer comes (it ends in [AccountForgottenException], a [KeysGoneException]). An engine made after it (the account
         * signed in again) starts afresh and is not touched by the older one.
         */
        fun forgetAccount(state: DeviceState, userId: String): Boolean = synchronized(writeLock) {
            val prefix = "ovh.log|$userId|"
            var all = true
            val keys = try { state.keys() } catch (e: Exception) { null }
            val doomed = if (keys != null) {
                keys.filter { it.startsWith(prefix) }
            } else {
                all = false
                // A vault listed in an index (a held change, a finding, an open place) also loses its verified state, so
                // that an engine of a later sign-in has no head to sign over before it reads the vault again.
                val listed = listOf("pending-index", "found-index", "sent-index").flatMap { idx ->
                    (try { state.get(prefix + idx) } catch (e: Exception) { null })?.split(',')?.filter { it.isNotEmpty() } ?: emptyList()
                }.distinct()
                listed.flatMap { v -> listOf("pending", "watch", "found", SENT_PART, STATE_PART, "hashes").map { recordKey(userId, v, it) } } +
                    listOf(prefix + "pending-index", prefix + "found-index", prefix + "sent-index", prefix + LIVE_PART, prefix + ADOPTED_PART)
            }
            for (key in doomed) {
                try { state.set(key, null) } catch (e: Exception) { all = false }
            }
            all
        }

        /**
         * One lock for every record write of every engine and for [forgetAccount], so that the check that the account's
         * records stand ([LIVE_PART]) and the write after it are one step against a forgetting on another thread.
         */
        private val writeLock = SynchronizedObject()

        /**
         * What tells a read from a request still on its way, for one account: per frame hash
         * the requests of it out now and the frames whose first request is out, and a count that orders the start of each
         * read's fetch ([refresh]) and the end of each request ([endedAt]): a read frees a place only where no request of
         * its entry is out, or ended after the read began. Written under [writeLock]. In memory: after a start, the first
         * read of the new run counts.
         */
        private class Marks {
            val requestsOut = HashMap<String, Int>()
            val firstOut = HashSet<String>()
            val endedAt = HashMap<String, Long>()
            var tick = 0L
        }

        /** [Marks] by the account's user id. */
        private val accountMarks = HashMap<String, Marks>()

        private fun marksOf(userId: String): Marks = synchronized(writeLock) { accountMarks.getOrPut(userId) { Marks() } }

        /**
         * [recordKey]-style part (account-wide, `ovh.log|<userId>|live`) holding a random token, written by the first engine
         * over the account's records and read by every later one. Its absence, or another token, means the records were
         * forgotten since this engine began: it writes nothing more ([AccountForgottenException]).
         */
        internal const val LIVE_PART = "live"

        /**
         * [recordKey]-style part (account-wide, `ovh.log|<userId>|adopted`): per vault, the `seq` of the add whose key this
         * device adopted ([adoptedHere]). It goes with a decline, a verified removal, a later add once read, a sign-out
         * ([dropAdoptions]) and "Forget this server" ([forgetAccount]); it outlives a verified leave, so that a replay of the
         * leave tells the same leave.
         */
        internal const val ADOPTED_PART = "adopted"

        /**
         * The person's own end of [userId] on this device (a sign-out, an account's deletion): this device's record of the
         * adds it adopted goes, while the verified states stay; an accept after the next sign-in waits for a read of the
         * history. A store that cannot be written throws.
         */
        fun dropAdoptions(state: DeviceState, userId: String) = synchronized(writeLock) {
            state.set("ovh.log|$userId|$ADOPTED_PART", null)
        }

        /** The one spelling of the key of every per-vault record this engine keeps for account [me] (`k`, [storedHead]). */
        internal fun recordKey(me: String, vaultId: String, part: String): String = "ovh.log|$me|$vaultId|$part"

        /** [recordKey]'s part for the verified state. */
        internal const val STATE_PART = "state"

        /** [recordKey]'s part for the server's `deleted` ([serverGraceEnd]); not a trust record. */
        internal const val GRACE_PART = "grace"

        /**
         * The head this device verified for [vaultId]'s log as [me], read from [state] where this engine keeps it (same key
         * and codec), when that log's genesis is [genesisHash]; null when none is stored, it does not decode, it is another
         * log, or the store cannot be read (the caller then keeps its own lower value: never raised from an unread record).
         */
        internal fun storedHead(state: DeviceState, me: String, vaultId: String, genesisHash: String): Checkpoint? = try {
            state.get(recordKey(me, vaultId, STATE_PART))?.let(VaultState::decode)
                ?.takeIf { it.vaultId == vaultId && it.genesisHash == genesisHash }
                ?.let { Checkpoint(it.head.seq, it.head.hash) }
        } catch (e: Exception) {
            null
        }

        /**
         * [AppendOutcome.NotAllowed]'s reason while a frame this device signed for the vault is still unanswered after its
         * re-post (design §3.7): the app says the last change to this vault has not reached the server yet.
         */
        const val APPEND_PENDING = "append_pending"

        /**
         * [AppendOutcome.NotAllowed]'s reason while a place of the vault whose entry left this device and was let go of
         * (withdrawn, given up, let go for its contact, refused, dropped by a move) is still open after the read the new
         * change makes first: it is not known yet whether that entry was made. Nothing was signed or sent for the new change.
         */
        const val PLACE_OPEN = "place_open"

        /** [recordKey]'s part for a vault's open places ([Sent]). */
        internal const val SENT_PART = "sent"

        /**
         * Refusals of a log append that depend on the request's bytes alone (spec 03 §10.3 steps 3 and 4, and the body
         * caps): the same bytes sent before were refused the same way, so the entry was never stored. Every other answer
         * but `200` to an entry that left the device leaves its place open until a read.
         */
        private val BYTES_ONLY = setOf(
            WireErrors.BAD_FRAME, WireErrors.NON_CANONICAL, WireErrors.BAD_STATEMENT, WireErrors.WRONG_VAULT, WireErrors.BAD_REQUEST,
            WireErrors.BAD_GRANT, WireErrors.BAD_WRAPPED_VK, WireErrors.BAD_META_BLOB, WireErrors.BAD_SIGNER, WireErrors.BAD_SIGNATURE,
        )

        /**
         * Answers the server gives before it looks at the entry (spec 03 §10.3 step 1, the session, and §0.1): no
         * knowledge of it. The entry is kept and sent again, as for no answer.
         */
        private val BEFORE_LOOK = setOf(WireErrors.UPGRADE_REQUIRED, WireErrors.TOTP_ENROLLMENT_REQUIRED, WireErrors.NOT_FOUND)

        /**
         * [AppendOutcome.NotAllowed]'s reason for an append with an expected head that is not the verified head the engine
         * would sign over: the log moved on since the caller checked it. Nothing was signed; the caller reads again.
         */
        const val LOG_MOVED_ON = "log_moved_on"

        /** [AppendOutcome.NotAllowed]'s reason for an action that names the all-zero user id ([io.silencelen.andvari.core.client.UserIds.NIL]): nothing was built. */
        const val NIL_USER_ID = "nil_user_id"

        /** [AppendOutcome.NotAllowed]'s reason when an expected head is given for a [LogAction.Create]: a new vault has none. */
        const val BAD_EXPECT_HEAD = "bad_expect_head"

        /** [AppendOutcome.NotAllowed]'s reason from an engine that cannot compare an expected head: nothing was signed. */
        const val EXPECT_HEAD_UNSUPPORTED = "expect_head_unsupported"

        /** [VaultLogStatus.Failed]'s reason when a trust record this engine keeps for the vault cannot be read (design §4.4). */
        const val RECORD_UNREADABLE = "record_unreadable"

        /**
         * [HeldRepost.Refused]'s code where the server's own `200` named the held change at its position and the verified
         * log holds another entry there (or another hash at the head it named): the vault is frozen and the change is
         * dropped, with nothing said of it ([HeldResend.Frozen] on the general re-send).
         */
        const val VAULT_FROZEN = "vault_frozen"

        /** [LogAction.Create] with a vault id that is not a lowercase uuid. */
        const val BAD_VAULT_ID = "bad_vault_id"

        /** [LogAction.Create] with a vault id this device holds for a vault this account did not create (or cannot judge). */
        const val VAULT_ID_TAKEN = "vault_id_taken"

        /** How long an unresolved item-head chase holds off the next one while the verified head stays put. */
        const val HINT_BACKOFF_MS: Long = 10L * 60 * 1000

        /** How long a departed vault's key stays offered for copy-out: the holding area's 30 days (spec 02 §10.6). */
        const val HOLDING_MS: Long = 30L * 24 * 60 * 60 * 1000
    }
}

/**
 * The account's vault-log records were forgotten on this device ([StoredVaultLogs.forgetAccount]) while this engine was
 * at work: nothing more of the account is written, removed or sent by it. A [KeysGoneException], so every caller that
 * stops quietly at a lock stops so here too; the account is gone from this device.
 */
class AccountForgottenException : KeysGoneException("this account was forgotten on this device: nothing more of it is written")

/**
 * This device's records could not be read or written when the vault-log engine began, so it could not tell later whether
 * the account's records still stand: it writes nothing of the account and sends no write of its state. The store's
 * fault, never said as the account forgotten nor as a lock; a new engine (the next unlock) tries again.
 */
class LogStoreFaultException : IllegalStateException("this device's records could not be read when the vault-log engine began: nothing is written")
