package io.silencelen.andvari.core.client.devicelink

import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.link.LinkAccount
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.onboard.KnownDevices
import io.silencelen.andvari.core.client.onboard.SessionSink
import io.silencelen.andvari.core.client.pin.InstanceTrust
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.HybridKeyNotAnchoredException
import io.silencelen.andvari.core.crypto.HybridRecipientKeyRefusedException
import io.silencelen.andvari.core.crypto.HybridSizes
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.crypto.MlKemRefusedException
import io.silencelen.andvari.core.trust.Checked
import io.silencelen.andvari.core.trust.ComparisonCode
import io.silencelen.andvari.core.trust.DeviceClaim
import io.silencelen.andvari.core.trust.DeviceLink
import io.silencelen.andvari.core.trust.DeviceLinkKeys
import io.silencelen.andvari.core.trust.DeviceLinkOuter

/*
 * THE DEVICE LINK'S HYBRID SEAL: THE TEST SEAM. The ONE file of core's tests that names the API the change adds (the
 * device link's `outer` sealed with the hybrid seal under purpose `device-link-outer`, the claim's `nKem`, and the claim MAC
 * and comparison code over it: spec 01 sections 6.7 to 6.9, spec 03 sections 16.1, 16.4 to 16.6).
 *
 * Every entry marked PLACEHOLDER is a guess at an API the change adds. Whoever builds it replaces the RIGHT-HAND SIDE of a
 * placeholder with the real call and changes nothing else, in this file or any other. Each entry says what it must MEAN; a
 * real API that cannot keep that meaning is a question for a written security review, not an edit.
 *
 * Rules for the mapping (they are part of the tests):
 * - Each verdict comes from exactly ONE product type or value. Never catch `CryptoException`, `Exception` or `Throwable`
 *   here: an unexpected exception must reach the test and fail it.
 * - No entry may compare an ML-KEM key with its anchor, compute an anchor from a key, retry, trim or re-shape a blob, a key
 *   or a claim before it reaches the product: those are what is tested, and they must be the product's.
 */

/** What the existing device's sealer of `outer` did. */
sealed interface OuterSeal {
    class Blob(val blob: ByteArray) : OuterSeal
    class Refused(val kind: OuterSealRefusal, val refusalType: String) : OuterSeal
}

enum class OuterSealRefusal {
    /** The shared ML-KEM code's one input refusal (a wrong length, a coefficient of 3,329 or more). */
    EK_INPUT,

    /** The key does not hash to the SHA-256 the claim's MAC covers, or there is no key: a security fault, no fall-back. */
    EK_NOT_ANCHORED,

    /** nPub is not a key a seal may go to (a wrong length, a point of small order, an all-zero shared secret). */
    RECIPIENT_KEY,

    /** A value the sealer refuses before any key is used, by its own argument check (the product's IllegalArgumentException). */
    BAD_VALUE,
}

/** What the new device's checks of a served `outer` said: [code] is "ok" or the verdict's code; [outer] is set only on "ok". */
class OuterVerdict(val code: String, val outer: DeviceLinkOuter?)

object HybridLinkTestSeam {

    // ---------------------------------------------------------------- the vector file

    /** PLACEHOLDER (the vector file): the path under spec/test-vectors/ of the oracle's hybrid device-link file. */
    const val VECTOR_FILE = "next/devicelink-hybrid.json"

    // ---------------------------------------------------------------- names on the wire (the spec's, not guesses)

    /** spec 03 section 16.4: the claim's member that holds the new device's ML-KEM key. */
    const val CLAIM_KEM_FIELD = "nKem"

    /** spec 01 section 6.7: the verdict for an `outer` in the form before the hybrid seal (id 0x01). */
    const val OLD_SEAL = "old_seal"

    // ---------------------------------------------------------------- sizes (exist today)

    /** EXISTS TODAY: the one client cap of a served `outer`, in unpadded base64url characters (2,851). */
    val OUTER_MAX_CHARS: Int get() = HybridSizes.OUTER_MAX_CHARS

    // ---------------------------------------------------------------- the engine

    /**
     * PLACEHOLDER (the engine): the device-link engine of both roles, as the product builds it, with [ephemeralKem] the maker
     * of the new device's fresh ML-KEM-768 pair for one link (`publicKey` the 1,184-byte nKem, `privateKey` the 2,400-byte
     * decapsulation key). The engine takes ownership of each pair it is handed and of every array [random] hands it: the
     * tests read those arrays afterwards to see that they were wiped. [ephemeral] makes the X25519 pair, as today.
     */
    fun engine(
        clientFor: (String) -> WireClient,
        trust: InstanceTrust,
        state: DeviceState,
        crypto: CryptoProvider,
        clock: () -> Long,
        account: () -> LinkAccount?,
        devices: KnownDevices,
        sink: SessionSink,
        discard: suspend (origin: String, accessToken: String) -> Unit,
        deviceName: String,
        platform: String,
        ephemeral: () -> KeyPairBytes,
        ephemeralKem: () -> KeyPairBytes,
        random: (Int) -> ByteArray,
    ): WireDeviceLinks = WireDeviceLinks(
        clientFor, trust, state, crypto, clock, account, devices, sink, discard, deviceName, platform,
        ephemeral = ephemeral, random = random, ephemeralKem = ephemeralKem, // PLACEHOLDER: the KEM pair maker's parameter
    )

    // ---------------------------------------------------------------- the shared verifiers

    /**
     * PLACEHOLDER (the claim as the existing device reads it): [nKem] is the claim's `nKem` text exactly as served, or null
     * where the served claim had none (a claim of a build before the hybrid seal). If the product's type cannot hold an absent
     * key, null maps to the product's own form of "absent" (an empty text), never to a key.
     */
    fun claim(nPub: String, nKem: String?, name: String, platform: String, commitN: String, mac: String): DeviceClaim =
        DeviceClaim(nPub, nKem ?: "", name, platform, commitN, mac)

    /** PLACEHOLDER (the existing device's check of a claim): "ok", or the verdict's code ("bad_claim", "bad_mac"). */
    fun verifyClaim(crypto: CryptoProvider, keys: DeviceLinkKeys, claim: DeviceClaim): String =
        when (val c = DeviceLink.verifyClaim(crypto, keys, claim)) {
            is Checked.Ok -> "ok"
            is Checked.Refused -> c.verdict.code
        }

    /** PLACEHOLDER (the verified claim's ML-KEM key): a copy of the 1,184 bytes the verified claim names; null when refused. */
    fun verifiedKem(crypto: CryptoProvider, keys: DeviceLinkKeys, claim: DeviceClaim): ByteArray? =
        (DeviceLink.verifyClaim(crypto, keys, claim) as? Checked.Ok)?.value?.nKem

    /**
     * PLACEHOLDER (the new device's claim MAC): over the claim text with the lowercase hex SHA-256 of the raw [nKem] after
     * nPub (spec 03 section 16.1). [nKem] is the claim's base64url text.
     */
    fun claimMac(crypto: CryptoProvider, keys: DeviceLinkKeys, nPub: String, nKem: String, name: String, platform: String, commitN: String): String =
        DeviceLink.claimMac(crypto, keys, nPub, nKem, name, platform, commitN)

    /** PLACEHOLDER (the comparison code): over linkId, nPub, the hex SHA-256 of the raw [nKem], and both nonces. */
    fun code(crypto: CryptoProvider, linkId: String, nPub: ByteArray, nKem: ByteArray, nonceN: ByteArray, nonceE: ByteArray): String =
        ComparisonCode.deviceLink(crypto, linkId, nPub, nKem, nonceN, nonceE)

    /**
     * PLACEHOLDER (the existing device's ONE sealer of `outer`): the hybrid seal under purpose `device-link-outer` to [nPub]
     * and [nKem], where [anchorEkSha256] is the SHA-256 of nKem that the verified claim's MAC covers, passed on unchanged as
     * the hybrid seal's anchor. It draws its own ephemeral secret and ML-KEM message.
     */
    fun sealOuter(crypto: CryptoProvider, nPub: ByteArray, nKem: ByteArray, anchorEkSha256: ByteArray, outer: DeviceLinkOuter): OuterSeal = try {
        OuterSeal.Blob(DeviceLink.sealOuter(crypto, nPub, nKem, anchorEkSha256, outer))
    } catch (e: MlKemRefusedException) { // exists today: the shared ML-KEM code's one refusal
        OuterSeal.Refused(OuterSealRefusal.EK_INPUT, e::class.simpleName ?: "?")
    } catch (e: HybridKeyNotAnchoredException) { // exists today
        OuterSeal.Refused(OuterSealRefusal.EK_NOT_ANCHORED, e::class.simpleName ?: "?")
    } catch (e: HybridRecipientKeyRefusedException) { // exists today
        OuterSeal.Refused(OuterSealRefusal.RECIPIENT_KEY, e::class.simpleName ?: "?")
    } catch (e: IllegalArgumentException) { // the sealer's own argument check, today's form
        OuterSeal.Refused(OuterSealRefusal.BAD_VALUE, e::class.simpleName ?: "?")
    }

    /**
     * PLACEHOLDER (the new device's checks of `outer`, before any password prompt): with its X25519 pair ([nPub], [nSec]),
     * its ML-KEM pair ([nKem], [nDk]), the link's keys, the served approveMac and the origin it pinned. In order: bad_mac,
     * the id (old_seal, needs_newer_andvari), outer_unopenable, bad_outer, origin_mismatch.
     */
    fun openOuter(
        crypto: CryptoProvider, keys: DeviceLinkKeys, nPub: ByteArray, nSec: ByteArray, nKem: ByteArray, nDk: ByteArray,
        sealedOuter: ByteArray, approveMac: String, pinnedOrigin: String,
    ): OuterVerdict = when (val o = DeviceLink.openOuter(crypto, keys, nPub, nSec, nKem, nDk, sealedOuter, approveMac, pinnedOrigin)) {
        is Checked.Ok -> OuterVerdict("ok", o.value)
        is Checked.Refused -> OuterVerdict(o.verdict.code, null)
    }
}

/*
 * ADDENDUM (appended; nothing above changed). Entries read by the addendum's tests: the realigned graders of `devicelink.json`
 * (its claim and code rows now cover nKem), the old-form stop on the new device, and the existing device's end for a claim
 * the server stored before its update (no nKem). The rules at the top of this file hold here too. Each entry says what it
 * must MEAN, what it holds NOW (at the base the change starts from), and what it MUST BECOME.
 */
object HybridLinkAddendumSeam {

    // ---------------------------------------------------------------- devicelink.json, as the oracle writes it again

    /**
     * PLACEHOLDER (devicelink.json, the new device's ML-KEM seed). MEANING: the member of the file's `newDevice` section that
     * holds the 64-byte seed of the new device's ML-KEM-768 pair, as unpadded base64url; the product's key generation turns
     * it into the pair whose public half is the nKem every claim and code row of the file names. NOW: the file has no such
     * member. MUST BECOME: that member's name in the regenerated file.
     */
    const val NEW_DEVICE_KEM_SEED = "kemSeedB64"

    /**
     * PLACEHOLDER (devicelink.json, the new device's nKem). MEANING: the member of `newDevice` that holds nKem, the 1,184-byte
     * ML-KEM-768 key, as unpadded base64url. NOW: no such member. MUST BECOME: that member's name in the regenerated file.
     */
    const val NEW_DEVICE_KEM = "nKemB64"

    /**
     * PLACEHOLDER (devicelink.json, the key a MAC or code row covers). MEANING: the member of every `macs.claim` row and every
     * `code` row that holds nKemHash, the lowercase hex SHA-256 of the raw nKem that row's claim MAC or comparison code covers
     * (the name the hybrid device-link file already uses). NOW: no such member; the rows cover no nKem. MUST BECOME: that
     * member's name in the regenerated file.
     */
    const val KEM_HASH = "nKemHashHex"

    // ---------------------------------------------------------------- the engines' stops

    /**
     * NAME FIXED BY THE WRITTEN REVIEW (a stop of its own). MEANING: the new device's stop for an `outer` of the form before
     * the hybrid seal (id 0x01) under a right approveMac, whose code is [HybridLinkTestSeam.OLD_SEAL]; never folded into
     * NEEDS_NEWER_ANDVARI (which says the opposite) or OUTER_UNOPENABLE. NOW: no such stop (compile red). MUST BECOME: the
     * product's stop of that name.
     */
    val OLD_SEAL_STOP: DeviceLinkStop get() = DeviceLinkStop.OLD_SEAL

    /**
     * The existing device's end for a claim made before the update (its own stop, as the shared words give it its own line). MEANING: the stop the existing device ends
     * a link with when the served claim has no nKem (the member absent or null): a link request the server stored before its
     * own update, from a new device older than this change or from a current one whose claim reached a server not yet
     * updated. Its words tell the person to start a new link; nothing is posted, approved or sealed. It is NEVER
     * UNREACHABLE (that hides the cause as a network fault), BAD_CLAIM or BAD_MAC (those say the claim was tampered with),
     * CLAIM_CHANGED, CANCELLED, STALE, TOO_MANY or EXPIRED (whose words, that the link ran out of time, are untrue here). The
     * name is fixed; it does not exist today, so this line does not compile until the change adds it.
     */
    val CLAIM_FROM_BEFORE_THE_UPDATE: DeviceLinkStop get() = DeviceLinkStop.CLAIM_BEFORE_UPDATE
}
