package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.engine.FillUnlockRig
import io.silencelen.andvari.core.client.session.TestClocks
import io.silencelen.andvari.core.client.session.TestKeyWrap
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.ios.IosExtensionWords
import io.silencelen.andvari.core.iphone.IphoneSentences
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Why a login an extension captured was not queued: every road through [SaveQueue.enqueueOrWhy] names its reason
 * ([SaveNotQueued]), the answers of [SaveQueue.enqueue] and [ExtensionFill.queueSave] stay what they were, a refusal
 * writes nothing, and each reason has a key of its own for the iPhone's AutoFill part to say.
 */
class SaveQueueSaysWhyTest {
    private val crypto = createCryptoProvider()
    private val identity = crypto.boxKeypairFromSeed(ByteArray(32) { 5 }).publicKey

    /** A crypto provider whose seal always fails. */
    private val sealFails = object : CryptoProvider by crypto {
        override fun sealTo(recipientPublicKey: ByteArray, plaintext: ByteArray): ByteArray = throw IllegalStateException("seal")
    }

    /** One road through the queue: what the capture is, how the store stands, and what it answers. */
    private class Road(
        val why: String,
        val reason: SaveNotQueued,
        val today: SaveQueued,
        val site: String = SITE,
        val username: String = "ana",
        val word: String = "pw",
        val keyed: Boolean = true,
        val ownWaiting: Int = 0,
        val writes: Boolean = true,
        val sealing: Boolean = true,
        val mint: (() -> String)? = null,
    )

    /** Three bytes a character, so every field within its bound still makes an entry over [SaveQueue.MAX_ENTRY_BYTES]. */
    private val wide = "€"
    private val wideUser = wide.repeat(SaveQueue.MAX_FIELD_CHARS)
    private val wideSite = "https://" + wide.repeat(SaveQueue.MAX_SITE_CHARS - 8)

    private val roads = listOf(
        Road("no published key", SaveNotQueued.NO_PUBLISHED_KEY, SaveQueued.NO_ACCOUNT, keyed = false),
        Road("an empty password", SaveNotQueued.NOT_TAKEN, SaveQueued.REFUSED, word = ""),
        Road("a field too long", SaveNotQueued.NOT_TAKEN, SaveQueued.REFUSED, username = "a".repeat(SaveQueue.MAX_FIELD_CHARS + 1)),
        Road("a site too long", SaveNotQueued.NOT_TAKEN, SaveQueued.REFUSED, site = "https://" + "a".repeat(SaveQueue.MAX_SITE_CHARS)),
        Road("an entry over the size bound", SaveNotQueued.NOT_TAKEN, SaveQueued.REFUSED, site = wideSite, username = wideUser, word = wideUser),
        Road("the account's own entries at the bound", SaveNotQueued.QUEUE_FULL, SaveQueued.REFUSED, ownWaiting = SaveQueue.MAX_ENTRIES),
        Road("a store whose every write fails", SaveNotQueued.FAULT, SaveQueued.REFUSED, writes = false),
        Road("a minted id that is not valid", SaveNotQueued.FAULT, SaveQueued.REFUSED, mint = { "not valid!" }),
        Road("a seal that fails", SaveNotQueued.FAULT, SaveQueued.REFUSED, sealing = false),
    )

    private fun publication(user: String): ByteArray =
        Json.encodeToString(SaveKeyPublication.serializer(), SaveKeyPublication(origin = ORIGIN, userId = user, identityPub = Bytes.toB64(identity)))
            .encodeToByteArray()

    /** The store as a road finds it: [held] is what it holds, [store] is what the queue is given. */
    private inner class Bed(road: Road) {
        val held = InMemorySaveQueue()
        val store: SaveQueueStore
        val crypto: CryptoProvider = if (road.sealing) this@SaveQueueSaysWhyTest.crypto else sealFails

        init {
            if (road.keyed) held.publish(publication(USER))
            repeat(road.ownWaiting) {
                assertEquals(SaveQueued.QUEUED, SaveQueue.enqueue(held, this@SaveQueueSaysWhyTest.crypto, SITE, "ana", "pw", NOW, "safari"), road.why)
            }
            store = if (road.writes) held else object : SaveQueueStore by held {
                override fun add(id: String, bytes: ByteArray): Boolean = false
            }
        }

        /** What the store holds, by value. */
        fun snapshot(): Pair<String?, Map<String, String>> = held.key?.decodeToString() to held.map.mapValues { it.value.decodeToString() }

        fun extension(): ExtensionFill = ExtensionFill(crypto, FillUnlockRig.WatchedStore(), InMemoryFillSnapshots(), store, TestKeyWrap(), TestClocks())
    }

    private fun Road.whyNot(bed: Bed): SaveNotQueued? =
        if (mint == null) SaveQueue.enqueueOrWhy(bed.store, bed.crypto, site, username, word, NOW, "autofill")
        else SaveQueue.enqueueOrWhy(bed.store, bed.crypto, site, username, word, NOW, "autofill", mint)

    private fun Road.answer(bed: Bed): SaveQueued =
        if (mint == null) SaveQueue.enqueue(bed.store, bed.crypto, site, username, word, NOW, "autofill")
        else SaveQueue.enqueue(bed.store, bed.crypto, site, username, word, NOW, "autofill", mint)

    @Test fun eachRoadSaysWhyNothingWasQueuedAndWritesNothingSaysWhy() {
        assertTrue(wideUser.length <= SaveQueue.MAX_FIELD_CHARS && wideSite.length <= SaveQueue.MAX_SITE_CHARS, "the wide fields are within their bounds")
        for (road in roads) {
            val bed = Bed(road)
            val before = bed.snapshot()
            assertEquals(road.reason, road.whyNot(bed), road.why)
            assertEquals(before, bed.snapshot(), "${road.why}: the store holds what it held")
        }
    }

    @Test fun theOldAnswersStayOnEveryRoadSaysWhy() {
        for (road in roads) {
            val bed = Bed(road)
            val before = bed.snapshot()
            assertEquals(road.today, road.answer(bed), road.why)
            assertEquals(before, bed.snapshot(), "${road.why}: the store holds what it held")
        }
    }

    @Test fun theExtensionsTwinSaysWhyAndItsOldAnswerStaysSaysWhy() {
        for (road in roads.filter { it.mint == null }) {
            val bed = Bed(road)
            val before = bed.snapshot()
            val ext = bed.extension()
            assertEquals(road.reason, ext.queueSaveOrWhy(road.site, road.username, road.word, "autofill"), road.why)
            assertEquals(road.today, ext.queueSave(road.site, road.username, road.word, "autofill"), road.why)
            assertEquals(before, bed.snapshot(), "${road.why}: the store holds what it held")
        }
    }

    @Test fun aThrowInsideIsAFaultSaysWhy() {
        val held = InMemorySaveQueue()
        held.publish(publication(USER))
        val throwing = object : SaveQueueStore by held {
            override fun entries(): Map<String, ByteArray> = throw IllegalStateException("store")
        }
        val ext = ExtensionFill(crypto, FillUnlockRig.WatchedStore(), InMemoryFillSnapshots(), throwing, TestKeyWrap(), TestClocks())
        assertEquals(SaveNotQueued.FAULT, ext.queueSaveOrWhy(SITE, "ana", "pw", "autofill"))
        assertEquals(SaveQueued.REFUSED, ext.queueSave(SITE, "ana", "pw", "autofill"))
        assertFails { SaveQueue.enqueue(throwing, crypto, SITE, "ana", "pw", NOW, "autofill") }
        assertTrue(held.map.isEmpty(), "nothing was written")
    }

    @Test fun aQueuedLoginSaysNothingAndAddsOneEntrySaysWhy() {
        val held = InMemorySaveQueue()
        held.publish(publication(USER))
        assertEquals(SaveQueued.QUEUED, SaveQueue.enqueue(held, crypto, SITE, "ana", "pw", NOW, "safari"))
        val first = held.map.mapValues { it.value.decodeToString() }
        assertNull(SaveQueue.enqueueOrWhy(held, crypto, SITE, "ana", "pw", NOW, "autofill"))
        assertEquals(first.size + 1, held.map.size, "exactly one entry more")
        assertTrue(first.all { (id, bytes) -> held.map[id]?.decodeToString() == bytes }, "the entries before are as they were")
        val second = held.map.mapValues { it.value.decodeToString() }
        val ext = ExtensionFill(crypto, FillUnlockRig.WatchedStore(), InMemoryFillSnapshots(), held, TestKeyWrap(), TestClocks())
        assertNull(ext.queueSaveOrWhy(SITE, "ana", "pw", "autofill"))
        assertEquals(second.size + 1, held.map.size, "exactly one entry more")
        assertTrue(second.all { (id, bytes) -> held.map[id]?.decodeToString() == bytes }, "the entries before are as they were")
    }

    @Test fun anotherAccountsEntriesDoNotFillThisOnesQueueSaysWhy() {
        val held = InMemorySaveQueue()
        held.publish(publication(OTHER_USER))
        repeat(SaveQueue.MAX_ENTRIES) { assertEquals(SaveQueued.QUEUED, SaveQueue.enqueue(held, crypto, SITE, "ana", "pw", NOW, "safari")) }
        assertEquals(SaveNotQueued.QUEUE_FULL, SaveQueue.enqueueOrWhy(held, crypto, SITE, "ana", "pw", NOW, "autofill"), "the other account's queue is full")
        held.publish(publication(USER))
        assertNull(SaveQueue.enqueueOrWhy(held, crypto, SITE, "ana", "pw", NOW, "autofill"))
        assertEquals(SaveQueue.MAX_ENTRIES + 1, held.map.size)
    }

    @Test fun theFiveReasonsHaveFiveKeysOfTheirOwnSaysWhy() {
        val keys = SaveNotQueued.entries.map { IosExtensionWords.key(it) }
        assertEquals(5, keys.size)
        assertEquals(5, keys.toSet().size, "a key of its own for each reason")
        for (reason in SaveNotQueued.entries) {
            val drawn = IphoneSentences.key(IosExtensionWords.key(reason))
            assertEquals(drawn.shown(), IosExtensionWords.of(reason), "$reason: said as the iPhone draws its key")
            assertEquals(IosExtensionWords.key(reason).awaitingOwner, drawn.isPlaceholder, "$reason: a key still to be worded is drawn as such")
        }
    }

    private companion object {
        const val ORIGIN = "https://vault.example.com"
        const val USER = "0b0b0b0b-0000-4000-8000-000000000001"
        const val OTHER_USER = "0b0b0b0b-0000-4000-8000-000000000002"
        const val SITE = "https://shop.test/login"
        const val NOW = 1_794_744_000_000L
    }
}
