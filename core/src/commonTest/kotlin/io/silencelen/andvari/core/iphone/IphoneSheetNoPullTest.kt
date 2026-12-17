package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.Subscription
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A sheet's list and the frozen base drawn under it offer no pull to sync and carry no sync mark, also while a sync
 * runs, and the sheet's own list holds no search in its bar: only the vault's list drawn in no sheet does.
 */
class IphoneSheetNoPullTest {
    /** The fake, with a content whose engine's own sync this bed sets and hands, as the engine hands a new state. */
    private class EngineSync(val fake: FakeAppApi) : AppApi by fake {
        var syncing = false
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState get() = inner.state.syncingNow(syncing)

            private val listeners = LinkedHashMap<Int, (ContentState) -> Unit>()
            private var nextListener = 0

            override fun observe(listener: (ContentState) -> Unit): Subscription {
                val key = nextListener++
                listeners[key] = listener
                val under = inner.observe { listener(it.syncingNow(syncing)) }
                return object : Subscription {
                    override fun close() {
                        listeners.remove(key)
                        under.close()
                    }
                }
            }

            fun hand() {
                for (l in listeners.values.toList()) l(state)
            }
        }

        fun handState() {
            handed?.hand()
        }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }
    }

    private companion object {
        fun ContentState.syncingNow(isSyncing: Boolean): ContentState = ContentState(
            revision = revision, items = items, query = query, vaults = vaults, vaultNotices = vaultNotices, sync = sync,
            queued = queued, serverStopped = serverStopped, syncing = syncing || isSyncing, busy = busy, error = error, notice = notice,
            trash = trash, history = history, attachmentDraft = attachmentDraft, upload = upload, held = held, copying = copying,
            csvImport = csvImport, exporting = exporting, health = health, pendingSaves = pendingSaves, appliedSaves = appliedSaves,
            deletedVaults = deletedVaults, space = space, storage = storage, noticeKind = noticeKind, lockCut = lockCut,
            noticeToken = noticeToken, removingLine = removingLine,
        )

        /** [l] offers no pull, carries no sync mark and says none. */
        fun noPullNoMark(l: IphoneRowList, what: String) {
            assertNull(l.refresh, "$what: no pull")
            assertFalse(l.syncing, "$what: no sync mark")
            assertNull(l.syncingSaid, "$what: no sync mark heard")
        }
    }

    /**
     * Attack: the vault's list built as the base under Settings or under a new item's editor lends its pull or its sync
     * mark to the sheet's list, or keeps them on the base, at rest or while the engine's own sync runs.
     */
    @Test
    fun aSheetsListAndItsBaseOfferNoPullAndCarryNoMark() {
        for (engineSyncs in listOf(false, true)) {
            for (sheet in listOf(SheetKeys.SETTINGS, SheetKeys.NEW)) {
                val what = "$sheet, the engine's own sync $engineSyncs"
                var wrapped: EngineSync? = null
                val b = SheetBed { f -> EngineSync(f).also { wrapped = it } }
                val api = assertNotNull(wrapped, "the bed: the fake is wrapped")
                if (engineSyncs) {
                    api.syncing = true
                    api.handState()
                    b.seen()
                }
                val plain = b.list()
                assertNotNull(plain.refresh, "$what, the bed: the vault's list offers its pull")
                assertEquals(engineSyncs, plain.syncing, "$what, the bed: the vault's list's mark")
                if (sheet == SheetKeys.SETTINGS) b.settings() else b.add()
                val base = b.inSheet(sheet, what)
                val shown = b.list()
                noPullNoMark(shown, "$what: the sheet's list")
                noPullNoMark(base, "$what: the base")
                assertFalse(shown.rows.any { it is IphoneRow.Input && it.inBar }, "$what: no search in the sheet's bar")
                assertTrue(base.rows.isNotEmpty(), "$what, the bed: the base is drawn")
                b.crashes.none()
            }
        }
    }
}
