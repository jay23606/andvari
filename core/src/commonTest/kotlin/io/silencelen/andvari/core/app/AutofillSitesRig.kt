package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.content.ContentFillSnapshot
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.FakeVaultContent.Companion.PERSONAL_VAULT_ID
import io.silencelen.andvari.core.app.content.FillSnapshotItem
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.onboard.VaultKeySeal
import io.silencelen.andvari.core.client.session.KeyWrapPrepare
import io.silencelen.andvari.core.client.session.TestClocks
import io.silencelen.andvari.core.client.session.TestKeyWrap
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/**
 * The beds of this set (rig, NOT a seam; no placeholder here).
 *
 * [OpenFill]: the extensions' fill ([ExtensionFill]) over an account key sealed under a stand-in platform key and a fill
 * snapshot of the logins below, unlocked with one prompt, exactly as the extension holds it after Face ID. The same bed
 * the extension's own tests use, with these logins in the snapshot.
 *
 * [SaveBed]: the app's content over the extensions' save queue ([FakeVaultContent] with an [InMemorySaveQueue], the same
 * controller as the engine's), the key published, and an extension fill over that same queue, so a save the extension
 * queues is read and applied by the content's real rules.
 *
 * Every made-up value is short; the team id in an App ID is the obviously fake `ABCDE12345`.
 */
internal object AutofillSitesRig {
    const val USER = "ann@example.com"
    const val SEED = "MFRGGZA"

    /** The logins of the fill snapshot: (item id, name, addresses, password, has a one-time code). */
    class Login(val id: String, val name: String, val uris: List<String>, val password: String, val totp: Boolean = false)

    val ACME = Login("10000000-0000-4000-8000-000000000001", "Acme Bank", listOf("https://acme.bank/"), "pwacme", totp = true)
    val XAPP = Login("10000000-0000-4000-8000-000000000002", "X", listOf("https://x.app/"), "pwxapp")
    val ACMEDEV = Login("10000000-0000-4000-8000-000000000003", "Acme Dev", listOf("https://acme.dev/"), "pwdev")
    val EXAMPLE = Login("10000000-0000-4000-8000-000000000004", "Example", listOf("https://www.example.com/login"), "pwexam", totp = true)
    val SIBLING = Login("10000000-0000-4000-8000-000000000005", "Net A", listOf("https://a.example.net/"), "pwneta")
    val HTTP_ONLY = Login("10000000-0000-4000-8000-000000000006", "Router", listOf("http://router.example.org/"), "pwrtr")
    val IP = Login("10000000-0000-4000-8000-000000000007", "Camera", listOf("https://192.168.1.20/"), "pwcam")
    val TENANT = Login("10000000-0000-4000-8000-000000000008", "Alice Pages", listOf("https://alice.github.io/"), "pwali")
    val COUK = Login("10000000-0000-4000-8000-000000000009", "Shop UK", listOf("https://login.example.co.uk/"), "pwuk")
    val IPV6 = Login("10000000-0000-4000-8000-00000000000a", "Nas", listOf("https://[2001:db8::5]/"), "pwnas")
    val SHOPIFY = Login("10000000-0000-4000-8000-00000000000b", "My Shop", listOf("https://myshop.myshopify.com/"), "pwshp")
    val NETLIFY = Login("10000000-0000-4000-8000-00000000000c", "Site", listOf("https://x.netlify.app/"), "pwntl")

    val ALL = listOf(ACME, XAPP, ACMEDEV, EXAMPLE, SIBLING, HTTP_ONLY, IP, TENANT, COUK, IPV6, SHOPIFY, NETLIFY)

    private fun doc(l: Login) = ItemDoc(
        type = "login",
        name = l.name,
        login = LoginData(username = USER, password = l.password, uris = l.uris, totp = if (l.totp) SEED else null),
    )

    /** The App Group item the record the app hands its extensions lives in, in memory. */
    class RecordStore : FillUnlockStore {
        private var bytes: ByteArray? = null

        override fun write(bytes: ByteArray): Boolean {
            this.bytes = bytes.copyOf()
            return true
        }

        override fun read(): ByteArray? = bytes?.copyOf()

        override fun delete(): Boolean {
            bytes = null
            return true
        }
    }

    /** The extension's fill, unlocked, over a snapshot holding [logins]. */
    class OpenFill(logins: List<Login> = ALL) {
        private val crypto: CryptoProvider = createCryptoProvider()
        private val origin = "https://vault.example.com"
        private val userId = "0b0b0b0b-0000-4000-8000-000000000001"
        private val vaultId = "33333333-3333-4333-8333-333333333333"
        private val wrap = TestKeyWrap()
        private val clocks = TestClocks()
        private val record = RecordStore()
        private val fill = InMemoryFillSnapshots()
        private val queue = InMemorySaveQueue()
        private val uvk = ByteArray(32) { (it * 7 + 3).toByte() }
        private val slot = "andvari.ovh.test.qk"
        val ext: ExtensionFill

        init {
            val aad = "andvari/ovh|quick-unlock|$origin|$userId".encodeToByteArray()
            val prepared = assertIs<KeyWrapPrepare.Prepared>(runBlocking { wrap.prepare(slot, aad) }, "rig: the stand-in key is made")
            val sealed = assertNotNull(prepared.sealer.seal(uvk), "rig: the account key is sealed")
            wrap.prompts = 0
            val items = logins.map { FillSnapshotItem(it.id, vaultId, 1, 1, doc(it)) }
            fill.write(VaultKeySeal.seal(crypto, uvk, userId, ContentFillSnapshot.PURPOSE, ContentFillSnapshot(origin = origin, userId = userId, items = items, writtenAtMs = 1).encode()))
            record.write(
                FillUnlockRecord(
                    FillUnlockRecord.VERSION, FillUnlockRecord.KIND, origin, userId, USER, slot, Bytes.toB64(sealed),
                    clocks.wall, clocks.mono, clocks.wall - clocks.mono, clocks.boot, clocks.wall, true, clocks.wall,
                ).encode(),
            )
            ext = ExtensionFill(crypto, record, fill, queue, wrap, clocks)
            assertEquals(ExtensionUnlock.Unlocked, runBlocking { ext.unlock() }, "rig: the fill opens with one prompt")
            assertEquals(1, wrap.prompts, "rig: one prompt")
        }
    }

    /** The app's content over the save queue, with the key published, and the extension's fill over that same queue. */
    class SaveBed {
        val crypto: CryptoProvider = createCryptoProvider()
        val queue = InMemorySaveQueue()
        val content = FakeVaultContent(crypto, queue)
        private val clocks = TestClocks()

        /** The extension's fill over [queue]; a save needs no unlock, so its record and snapshot stay empty. */
        val ext = ExtensionFill(crypto, RecordStore(), InMemoryFillSnapshots(), queue, TestKeyWrap(), clocks)

        init {
            assertEquals(ActionResult.Ok, runBlocking { content.readSaveQueue() }, "rig: the key the extension seals to is published")
        }

        /** A personal login, saved before any capture below. */
        fun seed(name: String, uri: String, password: String): String = content.seedLogin(PERSONAL_VAULT_ID, name, USER, password, uri)

        /** The extension's clock at the content's now, and the content a minute later, so a capture is never from the future. */
        fun tick() {
            clocks.wall = content.nowMs
            content.nowMs += 60_000
        }

        fun read() = assertEquals(ActionResult.Ok, runBlocking { content.readSaveQueue() }, "the queue is read")
    }
}
