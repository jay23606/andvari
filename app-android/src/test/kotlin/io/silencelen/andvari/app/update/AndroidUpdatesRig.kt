package io.silencelen.andvari.app.update

import io.silencelen.andvari.app.update.AndroidUpdatesSeam.Answer
import io.silencelen.andvari.app.update.AndroidUpdatesSeam.State
import io.silencelen.andvari.core.client.UpdateVerify
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The lists of these tests, signed as the release signs them: a detached Ed25519 signature, base64url, over the exact
 * bytes of the list. The key pair is the one the desktop's own update tests sign with; core's verifier is handed its
 * public key as the pinned set. Nothing here decides anything: every answer the tests read comes from the product.
 */
internal object UpdateLists {
    val crypto = createCryptoProvider()

    /** The key the tests sign with. */
    val keys: KeyPairBytes = crypto.signKeypairFromSeed(ByteArray(32) { 7 })

    /** Another key: a list it signs is a forgery. */
    val forger: KeyPairBytes = crypto.signKeypairFromSeed(ByteArray(32) { 1 })

    /** The pinned set of these tests: the test key alone. */
    val pinned: List<String> = listOf(Bytes.toB64(keys.publicKey))

    /** The server this phone holds an account on, and its two list files. */
    const val SERVER = "https://vault.example"
    const val SERVER_LIST = "$SERVER/downloads/manifest.json"
    const val SERVER_SIG = "$SERVER_LIST.sig"

    /** GitHub's two files of the project's latest release, the desktop's default source. */
    const val GITHUB_LIST = "https://github.com/silencelen/andvari/releases/latest/download/manifest.json"
    const val GITHUB_SIG = "$GITHUB_LIST.sig"

    /** The project's releases page: where the notice points when the list's own address does not pass. */
    const val RELEASES_PAGE = "https://github.com/silencelen/andvari/releases/latest"

    /** The desktop's byte caps: the list, and its detached signature. */
    const val LIST_CAP = 256 * 1024
    const val SIG_CAP = 1024

    /** The desktop's freshness window, in days. */
    const val STALE_AFTER_DAYS = 45L

    const val INSTALLED = "1.0.0"
    const val NEWER = "1.0.1"

    /** A direct download on the publisher's own site. */
    const val APK = "https://andvaripass.com/downloads/andvari-1.0.1.apk"

    fun daysAgo(days: Long): String = Instant.now().minus(Duration.ofDays(days)).toString()

    /** The signed date of the lists that are fresh: a day ago. */
    val FRESH: String = daysAgo(1)

    /** A JSON string. */
    fun q(s: String): String = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    /** One platform's entry, as the signed list carries it. */
    fun entry(version: String, url: String = "", sha256: String = "aa"): String =
        "{\"version\":${q(version)},\"url\":${q(url)},\"sha256\":${q(sha256)}}"

    /**
     * A list in the shape the release publishes: its seq, its signed date (null: none), the desktop's entries and the
     * phone's (null: none). By default the other platforms carry the installed version.
     */
    fun list(
        seq: Long,
        android: String? = entry(NEWER),
        signedAt: String? = FRESH,
        windows: String? = entry(INSTALLED, "https://andvaripass.com/downloads/andvari.msi"),
        linux: String? = entry(INSTALLED, "https://andvaripass.com/downloads/andvari.deb"),
        linuxArch: String? = null,
    ): ByteArray {
        val parts = ArrayList<String>()
        parts += "\"seq\":$seq"
        signedAt?.let { parts += "\"signedAt\":${q(it)}" }
        windows?.let { parts += "\"windows\":$it" }
        linux?.let { parts += "\"linux\":$it" }
        linuxArch?.let { parts += "\"linuxArch\":$it" }
        android?.let { parts += "\"android\":$it" }
        return parts.joinToString(",", "{", "}").toByteArray()
    }

    /** The detached signature file of [raw] by [by]: base64url text, as the release writes it. */
    fun sign(raw: ByteArray, by: KeyPairBytes = keys): ByteArray = Bytes.toB64(crypto.signDetached(by.privateKey, raw)).toByteArray()

    /** [base]'s two list files serving [raw] and [sig]. */
    fun serve(base: String, raw: ByteArray, sig: ByteArray): Map<String, Answer> =
        mapOf("$base/downloads/manifest.json" to Answer.Body(raw), "$base/downloads/manifest.json.sig" to Answer.Body(sig))

    /** GitHub's two files serving [raw] and [sig]. */
    fun github(raw: ByteArray, sig: ByteArray): Map<String, Answer> =
        mapOf(GITHUB_LIST to Answer.Body(raw), GITHUB_SIG to Answer.Body(sig))
}

/** A network of fixed answers: every file not named answers [Answer.Missing]; every request is recorded, in order. */
internal class Net(private val answers: Map<String, Answer>, private val events: MutableList<String>) {
    class Asked(val url: String, val cap: Int) {
        override fun toString(): String = "$url (cap $cap)"
    }

    val asked = CopyOnWriteArrayList<Asked>()

    /** The addresses asked, in order. */
    val urls: List<String> get() = asked.map { it.url }

    fun fetch(url: String, cap: Int): Answer {
        asked += Asked(url, cap)
        events += "ask $url"
        return when (val a = answers[url] ?: Answer.Missing) {
            is Answer.Body -> Answer.Body(a.bytes.copyOf())
            else -> a
        }
    }
}

/** The store of what a check keeps across starts: the rollback floor, and anything else, each write recorded. */
internal class Kept(start: Long, private val events: MutableList<String>) {
    var floor: Long = start
        private set

    /** Every write, in order. */
    val writes = CopyOnWriteArrayList<String>()

    fun keepFloor(seq: Long) {
        floor = seq
        writes += "floor $seq"
        events += "keep floor $seq"
    }

    fun keepOther(name: String, value: String) {
        writes += "$name $value"
        events += "keep $name"
    }
}

/** The browser: every address handed to it, in order. It opens whatever it is handed. */
internal class Browser(private val events: MutableList<String>) {
    val opened = CopyOnWriteArrayList<String>()

    fun open(address: String): Boolean {
        opened += address
        events += "open $address"
        return true
    }
}

/** One call of core's verifier: the bytes it was handed and its answer. */
internal class Verified(val raw: ByteArray, val signature: ByteArray, val yes: Boolean)

/**
 * One phone and its world: the server it is attached to ([attachedOrigin]; null for none), what the network answers,
 * the key set its build pins, the floor it kept, its version and its installer. Each check through it records every
 * request, every verify, every write to the store and every address opened, in one ordered list ([events]).
 */
internal class UpdateBed(
    val attachedOrigin: String? = UpdateLists.SERVER,
    answers: Map<String, Answer> = emptyMap(),
    val pinned: List<String> = UpdateLists.pinned,
    floor: Long = 0,
    val installedVersion: String = UpdateLists.INSTALLED,
    val isPlayInstall: Boolean = false,
) {
    val events = CopyOnWriteArrayList<String>()
    val net = Net(answers, events)
    val kept = Kept(floor, events)
    val browser = Browser(events)

    /** Every call of core's verifier, in order. */
    val verified = CopyOnWriteArrayList<Verified>()

    /** Core's verifier over [pinned], recording each call. */
    val verify: (ByteArray, ByteArray) -> Boolean = { raw, sig ->
        val yes = UpdateVerify.verify(UpdateLists.crypto, raw, sig, pinned)
        verified += Verified(raw.copyOf(), sig.copyOf(), yes)
        events += if (yes) "verify yes" else "verify no"
        yes
    }

    fun check(): State =
        AndroidUpdatesSeam.check(attachedOrigin, net::fetch, verify, pinned, kept, installedVersion, isPlayInstall)

    fun checkAsShipped(): State =
        AndroidUpdatesSeam.checkAsShipped(attachedOrigin, net::fetch, kept, installedVersion, isPlayInstall)

    fun afterOneCheck(): AndroidUpdatesSeam.Updates =
        AndroidUpdatesSeam.afterOneCheck(attachedOrigin, net::fetch, verify, pinned, kept, installedVersion, isPlayInstall, browser)
}
