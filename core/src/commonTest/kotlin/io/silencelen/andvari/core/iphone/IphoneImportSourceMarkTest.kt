package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.CsvImport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.fail

class IphoneImportSourceMarkTest {
    private class Api(val ends: Ends) : AppApi by ends {
        var gate: CompletableDeferred<ActionResult>? = null
        var answer: ActionResult = ActionResult.Failed("engine-a")
        val handed = ArrayList<ByteArray>()
        private var wrapped: Wrapped? = null

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner {
            override suspend fun importCsv(bytes: ByteArray): ActionResult {
                handed += bytes
                return gate?.await() ?: answer
            }
        }

        override val content: VaultContent?
            get() {
                val c = ends.content ?: return null.also { wrapped = null }
                val w = wrapped
                return if (w != null && w.inner === c) w else Wrapped(c).also { wrapped = it }
            }
    }

    private class Queue : CoroutineDispatcher() {
        val tasks = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            tasks.addLast(block)
        }

        fun drain() {
            var n = 0
            while (n < 1000) {
                val t = tasks.removeFirstOrNull() ?: return
                t.run()
                n++
            }
            fail("the queue did not empty")
        }
    }

    private class Bed(queued: Boolean) {
        val crashes = Crashes()
        val queue: Queue? = if (queued) Queue() else null
        val scope = CoroutineScope((queue ?: Dispatchers.Unconfined) + CoroutineExceptionHandler { _, t -> crashes.seen += t })
        val ends = Ends(fake(FakeScene.VAULTS))
        val api = Api(ends)
        val m = IphoneTrustModel(api, scope, JOIN_BASE, { 0L }, { false }, {})
        val screens = IphoneScreens(m, scope, {})
        val actions = screens.actions

        init {
            seen()
        }

        fun drain() {
            queue?.drain()
        }

        fun seen() {
            m.onSnapshot(api.snapshot)
            drain()
        }

        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }
        fun press(id: String): IphoneRow.Press = all().single { it.id == id } as IphoneRow.Press
        fun said(): IphoneRow.Line? = all().singleOrNull { it.id == SAID } as IphoneRow.Line?

        fun open() {
            actions.openImportSource()
            drain()
            assertTrue(m.importSourceOnShow(), "the bed: the page stands")
        }

        fun back() = (all().single { it.id == BACK } as IphoneRow.Back).tap.press(emptyMap())

        fun lock() {
            actions.lock()
            seen()
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened")
        }
    }

    private companion object {
        const val BACK = "vault.import.source.back"
        const val SAID = "vault.import.source.said"
        const val CHOOSE = "vault.import.source.choose"

        fun fresh(): ByteArray = byteArrayOf(4, 5, 6)
        fun zeros(b: ByteArray): Boolean = b.all { it == 0.toByte() }
    }

    /** A file whose work had not started when the page went back: on the next opening a file is handed again. */
    @Test
    fun aFileWhoseWorkNeverStartedLeavesTheNextFileFree() {
        val b = Bed(queued = true)
        b.open()
        val first = fresh()
        b.press(CHOOSE).tap.fileChosen("a.csv", first)
        b.back()
        b.drain()
        assertTrue(zeros(first))
        assertEquals(0, b.api.handed.size)
        b.open()
        val second = fresh()
        b.press(CHOOSE).tap.fileChosen("b.csv", second)
        b.drain()
        assertEquals(1, b.api.handed.size, "the page is blocked after the start-of-work road")
        assertSame(second, b.api.handed.single())
        assertTrue(zeros(second))
        assertEquals("engine-a", (b.said()?.text as? IphoneText.Plain)?.text)
        b.crashes.none()
    }

    /** A launch whose job is cancelled before its block ran: bytes zeroed, the mark gone, the next file handed. */
    @Test
    fun aJobThatNeverRanItsBlockZeroesItsBytesAndLeavesTheNextFileFree() {
        val b = Bed(queued = true)
        b.open()
        val first = fresh()
        val given = ArrayList<ActionResult>()
        val job = assertNotNull(b.m.importCsvAnswering(first) { given += it })
        job.cancel()
        b.drain()
        assertTrue(job.isCompleted)
        assertTrue(zeros(first), "the bytes of a job that never ran its block")
        assertEquals(0, b.api.handed.size)
        assertEquals(emptyList(), given)
        val second = fresh()
        b.press(CHOOSE).tap.fileChosen("b.csv", second)
        b.drain()
        assertEquals(1, b.api.handed.size, "the mark stayed after a job that never ran")
        assertTrue(zeros(second))
        b.crashes.none()
    }

    /**
     * A hand-over of the old content still awaited across a lock and unlock while a newer one runs on the new content: the
     * old end clears nothing of the new, the new one's answer is said, and a third choice waits for the new one only.
     */
    @Test
    fun anOlderEndClearsNothingOfANewerHandOver() {
        val b = Bed(queued = false)
        b.open()
        val oldGate = CompletableDeferred<ActionResult>()
        b.api.gate = oldGate
        val old = fresh()
        b.press(CHOOSE).tap.fileChosen("a.csv", old)
        assertEquals(1, b.api.handed.size)
        b.lock()
        b.unlock()
        b.open()
        val newGate = CompletableDeferred<ActionResult>()
        b.api.gate = newGate
        val newer = fresh()
        b.press(CHOOSE).tap.fileChosen("b.csv", newer)
        assertEquals(2, b.api.handed.size, "a file on the new content is handed while the old one is awaited")
        oldGate.complete(ActionResult.Failed("old-answer"))
        b.seen()
        assertTrue(zeros(old))
        assertEquals(null, b.said(), "the old answer is not said")
        // A third file while the newer is still awaited: refused, whatever the older end did.
        val third = fresh()
        val answers = ArrayList<ActionResult?>()
        b.actions.importCsv(third) { answers += it }
        assertEquals(listOf<ActionResult?>(null), answers)
        assertTrue(zeros(third))
        assertEquals(2, b.api.handed.size, "the older end cleared the newer mark")
        newGate.complete(ActionResult.Failed("new-answer"))
        b.seen()
        assertTrue(zeros(newer))
        assertEquals("new-answer", (b.said()?.text as? IphoneText.Plain)?.text)
        b.crashes.none()
    }

    /** A file read whole one byte past the import's room is never handed: zeroed, said as too large. */
    @Test
    fun aFileReadPastTheRoomIsNotHanded() {
        val b = Bed(queued = false)
        b.open()
        val big = ByteArray(CsvImport.MAX_BYTES + 1) { 7 }
        b.press(CHOOSE).tap.fileChosen("big.csv", big)
        assertEquals(0, b.api.handed.size)
        assertTrue(zeros(big))
        val said = b.said()?.text as? IphoneText.Ph
        assertEquals(IphonePlaceholder.IMPORT_TOO_LARGE, said?.placeholder)
        val exact = ByteArray(CsvImport.MAX_BYTES) { 7 }
        b.press(CHOOSE).tap.fileChosen("exact.csv", exact)
        assertEquals(1, b.api.handed.size)
        assertTrue(zeros(exact))
        assertFalse(b.said()?.text is IphoneText.Ph)
        b.crashes.none()
    }
}
