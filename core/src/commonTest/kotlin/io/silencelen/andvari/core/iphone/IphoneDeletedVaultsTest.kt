package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.DeletedVaultView
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.SharedVaultsApi
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class IphoneDeletedVaultsTest {
    /**
     * The fake, whose snapshot can say busy, whose content counts each open and close of the deleted vaults' list, can
     * hold an open back, can hand the case's own list and a stopped server, and whose shared vaults record each restore
     * and each create, answering at once or when a case lets them.
     */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var opens = 0
        var closes = 0
        var openGate: CompletableDeferred<ActionResult>? = null
        var lastOpen: ActionResult? = null
        var listed: List<DeletedVaultView>? = null
        var stopped = false
        val restored = ArrayList<DeletedVaultView>()
        var restoreGate: CompletableDeferred<VaultActionResult>? = null
        var restoreAnswer = VaultActionResult.DONE
        val created = ArrayList<String>()
        var createGate: CompletableDeferred<VaultActionResult>? = null
        var renameGate: CompletableDeferred<ActionResult>? = null
        val renamed = ArrayList<String>()
        private var wrapped: Wrapped? = null
        private val shared = Shared(fake.vaults)

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState
                get() {
                    val s = inner.state
                    val list = listed
                    return if (list == null && !stopped) s else withParts(s, if (list != null && s.deletedVaults != null) list else s.deletedVaults, stopped || s.serverStopped)
                }

            override suspend fun openDeletedVaults(): ActionResult {
                opens++
                val g = openGate
                if (g != null) {
                    openGate = null
                    return g.await()
                }
                return inner.openDeletedVaults().also { lastOpen = it }
            }

            override fun closeDeletedVaults() {
                closes++
                listed = null
                inner.closeDeletedVaults()
            }

            override suspend fun renameSharedVault(vaultId: String, name: String): ActionResult {
                renamed += vaultId
                return renameGate?.await() ?: ActionResult.Ok
            }
        }

        inner class Shared(val inner: SharedVaultsApi) : SharedVaultsApi by inner {
            override suspend fun restoreDeletedVault(vault: DeletedVaultView): VaultActionResult {
                restored += vault
                return restoreGate?.await() ?: restoreAnswer
            }

            override suspend fun createVault(name: String): VaultActionResult {
                created += name
                return createGate?.await() ?: VaultActionResult.DONE
            }
        }

        override val vaults: SharedVaultsApi get() = shared

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                return AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, busy || s.busy)
            }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val w = wrapped
                return if (w != null && w.inner === c) w else Wrapped(c).also { wrapped = it }
            }

        val seeded: FakeVaultContent get() = assertNotNull(fake.fakeContent, "the bed: a content")
    }

    private class Bed {
        val crashes = Crashes()
        val api = Api(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions get() = screens.actions

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(drawn().rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == id }, id)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == id }, id)

        fun drawn(): IphoneRowList {
            val s = api.snapshot
            return IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, actions) { it }
        }

        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun open() {
            actions.openSharing()
            seen()
            assertTrue(m.sharingOnShow(), "the bed: the page")
        }

        fun lock() {
            actions.lock()
            seen()
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened")
        }

        /** The rows after the create's press up to the links' press, but the presses that open the people and the links. */
        fun between(): List<String> {
            val ids = ids()
            return ids.subList(ids.indexOf(IphoneSharingRows.CREATE) + 1, ids.indexOf(IphoneSharingRows.LINKS) + 1).filter { it != IphoneSharingRows.PEOPLE_OPEN && it != IphoneSharingRows.LINKS }
        }

        /** A shared vault of the fake world this account owns and may rename. */
        fun owned(): SharedVaultRow = assertNotNull(api.snapshot.account?.vaults?.firstOrNull { IphoneSharingRows.renameOffered(it) }, "the bed: an owned vault")
    }

    private companion object {
        const val OPEN = "vault.sharing.deleted.open"
        const val SAID = "vault.sharing.deleted.said"
        const val BACK = "vault.sharing.deleted.back"
        const val TITLE = "vault.sharing.deleted.title"
        const val NONE = "vault.sharing.deleted.none"
        const val BOUND = 12
        const val DAY_MS = 86_400_000L

        fun rowId(vaultId: String, part: String) = "vault.sharing.deleted.${IphoneSharingRows.idPart(vaultId)}.$part"
        fun rowIds(vaultId: String) = listOf(rowId(vaultId, "name"), rowId(vaultId, "line"), rowId(vaultId, "restore"))

        fun withParts(s: ContentState, deleted: List<DeletedVaultView>?, stopped: Boolean) = ContentState(
            revision = s.revision,
            items = s.items,
            query = s.query,
            vaults = s.vaults,
            vaultNotices = s.vaultNotices,
            sync = s.sync,
            queued = s.queued,
            serverStopped = stopped,
            syncing = s.syncing,
            busy = s.busy,
            error = s.error,
            notice = s.notice,
            trash = s.trash,
            history = s.history,
            attachmentDraft = s.attachmentDraft,
            upload = s.upload,
            held = s.held,
            copying = s.copying,
            csvImport = s.csvImport,
            exporting = s.exporting,
            health = s.health,
            pendingSaves = s.pendingSaves,
            appliedSaves = s.appliedSaves,
            deletedVaults = deleted,
            space = s.space,
            storage = s.storage,
            noticeKind = s.noticeKind,
            lockCut = s.lockCut,
            noticeToken = s.noticeToken,
            removingLine = s.removingLine,
        )
    }

    /** Attack: rows of the list while it is closed, or the open list's rows in another order or another place. */
    @Test
    fun closedIsOnePressAndOpenDrawsBackTitleAndRowsBeforeTheLastLine() {
        val b = Bed()
        val newer = b.api.seeded.seedDeletedVault("Alpha", daysAgo = 1)
        val older = b.api.seeded.seedDeletedVault("Beta", daysAgo = 3)
        b.open()
        assertEquals(listOf(OPEN), b.between(), "closed: one press")
        val press = b.press(OPEN)
        assertEquals(IphonePlaceholder.RECENTLY_DELETED, assertIs<IphoneText.Ph>(press.label).placeholder)
        assertEquals(IphonePressStyle.QUIET, press.style)
        assertTrue(press.enabled && !press.busy)
        assertEquals(0, b.api.opens, "nothing read before the press")

        b.tap(OPEN)
        assertEquals(1, b.api.opens)
        assertEquals(listOf(BACK, TITLE) + rowIds(newer) + rowIds(older), b.between(), "newest first, as the content lists them")
        val back = b.press(BACK)
        assertEquals(IphonePlaceholder.ITEM_BACK, assertIs<IphoneText.Ph>(back.label).placeholder)
        assertEquals(IphonePressStyle.QUIET, back.style)
        val title = assertIs<IphoneRow.Title>(b.all().single { it.id == TITLE })
        assertEquals(IphonePlaceholder.RECENTLY_DELETED, assertIs<IphoneText.Ph>(title.text).placeholder)
        assertEquals("Alpha", b.line(rowId(newer, "name")).text.shown())
        assertEquals(IphoneLineLook.PLAIN, b.line(rowId(newer, "name")).look)
        val restore = b.press(rowId(newer, "restore"))
        assertEquals(IphonePlaceholder.VAULT_RESTORE, assertIs<IphoneText.Ph>(restore.label).placeholder)
        assertEquals(IphonePressStyle.QUIET, restore.style)
        assertTrue(restore.enabled)

        b.tap(BACK)
        assertEquals(1, b.api.closes)
        assertEquals(listOf(OPEN), b.between(), "closed again")

        // A list with nothing in it: the line that says so.
        val e = Bed()
        e.open()
        e.tap(OPEN)
        assertEquals(listOf(BACK, TITLE, NONE), e.between())
        assertEquals(IphonePlaceholder.RECENTLY_DELETED_NONE, assertIs<IphoneText.Ph>(e.line(NONE).text).placeholder)
        b.crashes.none()
        e.crashes.none()
    }

    /** Attack: Restore by position, by the object drawn, or a vault restored that the list no longer holds. */
    @Test
    fun restoreHandsTheObjectListedAtTheTapForTheTappedVault() {
        val b = Bed()
        val a = b.api.seeded.seedDeletedVault("Alpha", daysAgo = 1)
        val c = b.api.seeded.seedDeletedVault("Beta", daysAgo = 2)
        b.open()
        b.tap(OPEN)
        val drawnA = assertNotNull(b.api.content?.state?.deletedVaults).single { it.vaultId == a }
        val keptA = b.press(rowId(a, "restore")).tap
        val keptC = b.press(rowId(c, "restore")).tap

        // The list read anew: new objects, in the other order.
        val now = assertNotNull(b.api.content?.state?.deletedVaults).map { DeletedVaultView(it.vaultId, it.name, it.deletedAtMs, it.purgeAtMs, it.deleted) }.reversed()
        b.api.listed = now
        b.seen()
        keptA.press(emptyMap())
        b.seen()
        val handed = b.api.restored.single()
        assertEquals(a, handed.vaultId)
        assertSame(now.single { it.vaultId == a }, handed, "the object listed at the tap")
        assertNotSame(drawnA, handed)

        // Read anew once more with no drawing between: a direct call hands the object listed now, not one drawn before.
        val again = now.map { DeletedVaultView(it.vaultId, it.name, it.deletedAtMs, it.purgeAtMs, it.deleted) }
        b.api.listed = again
        b.actions.restoreDeletedVault(a) {}
        assertEquals(2, b.api.restored.size)
        assertSame(again.single { it.vaultId == a }, b.api.restored[1], "the object listed at the call")
        b.api.restored.removeAt(1)
        b.seen()

        // A vault no longer listed restores nothing, by a kept press or a direct call.
        b.api.listed = listOf(now.single { it.vaultId == a })
        b.seen()
        keptC.press(emptyMap())
        b.seen()
        b.actions.restoreDeletedVault(c) {}
        b.actions.restoreDeletedVault("vault-unknown") {}
        assertEquals(1, b.api.restored.size, "${b.api.restored}")
        b.crashes.none()
    }

    /** Attack: a second restore, a restore beside another awaited answer, or a second open while one is awaited. */
    @Test
    fun oneAskAtATime() {
        val b = Bed()
        val a = b.api.seeded.seedDeletedVault("Alpha", daysAgo = 1)
        val c = b.api.seeded.seedDeletedVault("Beta", daysAgo = 2)
        b.open()
        b.tap(OPEN)

        // Two taps on Restore and a tap on another row's Restore while the first is awaited.
        val gate = CompletableDeferred<VaultActionResult>().also { b.api.restoreGate = it }
        val kept = b.press(rowId(a, "restore")).tap
        b.tap(rowId(a, "restore"))
        assertFalse(b.press(rowId(a, "restore")).enabled, "off while awaited")
        assertFalse(b.press(rowId(c, "restore")).enabled, "off while awaited")
        kept.press(emptyMap())
        b.actions.restoreDeletedVault(c) {}
        assertEquals(1, b.api.restored.size)
        b.api.restoreGate = null
        gate.complete(VaultActionResult.DONE)
        b.seen()

        // A Restore while the create's answer is awaited.
        val create = CompletableDeferred<VaultActionResult>().also { b.api.createGate = it }
        b.press(IphoneSharingRows.CREATE).tap.press(mapOf(IphoneSharingRows.CREATE_NAME to "Team"))
        b.seen()
        assertEquals(1, b.api.created.size, "the bed: a create awaited")
        assertFalse(b.press(rowId(a, "restore")).enabled)
        b.actions.restoreDeletedVault(a) {}
        assertEquals(1, b.api.restored.size, "nothing beside the create")
        b.api.createGate = null
        create.complete(VaultActionResult.DONE)
        b.seen()

        // A Restore while the rename's Save is awaited.
        val owned = b.owned().vaultId
        b.actions.openRename(owned)
        val rename = CompletableDeferred<ActionResult>().also { b.api.renameGate = it }
        b.actions.renameVault(owned, "Gamma") {}
        b.seen()
        assertEquals(1, b.api.renamed.size, "the bed: a rename awaited")
        b.actions.restoreDeletedVault(a) {}
        assertEquals(1, b.api.restored.size, "nothing beside the rename")
        rename.complete(ActionResult.Ok)
        b.api.renameGate = null
        b.seen()

        // A second open while one is awaited, and no other ask of the page meanwhile.
        b.tap(BACK)
        val opening = CompletableDeferred<ActionResult>().also { b.api.openGate = it }
        val keptOpen = b.press(OPEN).tap
        b.tap(OPEN)
        assertFalse(b.press(OPEN).enabled, "off while awaited")
        keptOpen.press(emptyMap())
        b.actions.openDeletedVaults {}
        assertEquals(2, b.api.opens, "one open each")
        b.press(IphoneSharingRows.CREATE).tap.press(mapOf(IphoneSharingRows.CREATE_NAME to "Other"))
        assertEquals(1, b.api.created.size, "no create beside the open")
        opening.complete(ActionResult.Ok)
        b.seen()
        b.crashes.none()
    }

    /** Attack: the open, the close or a restore acting behind another page, while locked, or from the vault's list. */
    @Test
    fun onlyOnTheDrawnSharingPage() {
        val ways = listOf("members", "nameField", "move", "kit", "locked", "list")
        assertTrue(ways.size <= BOUND)
        for (i in 0 until minOf(ways.size, BOUND)) {
            val way = ways[i]
            for (listOpen in listOf(false, true)) {
                val b = Bed()
                val a = b.api.seeded.seedDeletedVault("Alpha", daysAgo = 1)
                b.open()
                if (listOpen) b.tap(OPEN)
                val opens = b.api.opens
                val kept = if (listOpen) listOf(b.press(BACK).tap, b.press(rowId(a, "restore")).tap) else listOf(b.press(OPEN).tap)
                when (way) {
                    "members" -> {
                        val v = b.owned()
                        b.m.run({ vaults.openMembers(v) })
                        b.seen()
                        assertNotNull(b.api.snapshot.account?.members, "the bed: the members list")
                    }
                    "nameField" -> {
                        b.actions.openRename(b.owned().vaultId)
                        assertNotNull(b.actions.renameOpen, "the bed: a name field")
                    }
                    "move" -> {
                        val v = b.owned()
                        b.m.run({ vaults.openMoveEverything(v) })
                        b.seen()
                        assertNotNull(b.api.snapshot.account?.moving, "the bed: the move's page")
                    }
                    "kit" -> {
                        b.m.run({ recovery.makeKit(FakeScenes.PASSWORD) })
                        b.seen()
                        assertNotNull(b.api.snapshot.account?.kit, "the bed: a kit")
                    }
                    "locked" -> b.lock()
                    "list" -> {
                        b.actions.closeSharing()
                        b.seen()
                    }
                }
                for (k in kept) k.press(emptyMap())
                b.seen()
                b.actions.openDeletedVaults {}
                b.actions.closeDeletedVaults()
                b.actions.restoreDeletedVault(a) {}
                b.seen()
                assertEquals(opens, b.api.opens, "$way/$listOpen: no open")
                assertEquals(0, b.api.closes, "$way/$listOpen: no close")
                assertTrue(b.api.restored.isEmpty(), "$way/$listOpen: no restore")
                b.crashes.none()
            }
        }
    }

    /** Attack: a refusal said elsewhere or not at all, a list that opens anyway, or a late answer said after the page went. */
    @Test
    fun anOpenRefusedOfflineIsSaidOnTheListsLine() {
        val b = Bed()
        b.api.seeded.seedDeletedVault("Alpha", daysAgo = 1)
        b.api.seeded.setOffline(true)
        b.open()
        b.tap(OPEN)
        assertEquals(1, b.api.opens)
        assertNull(b.api.content?.state?.deletedVaults, "nothing opens")
        assertEquals(listOf(OPEN, SAID), b.between())
        val refused = assertIs<ActionResult.Failed>(b.api.lastOpen, "the bed: the content refused")
        val said = b.line(SAID)
        assertEquals(IphoneLineLook.ERROR, said.look)
        assertEquals(refused.message, said.text.shown())
        assertNull(b.m.said.value, "said on the list's line only")

        // A done open lets the line go.
        b.api.seeded.setOffline(false)
        b.tap(OPEN)
        assertFalse(SAID in b.ids())
        b.tap(BACK)
        assertEquals(listOf(OPEN), b.between())

        // A late answer, after the page was left, says nothing anywhere.
        val gate = CompletableDeferred<ActionResult>().also { b.api.openGate = it }
        b.tap(OPEN)
        b.actions.closeSharing()
        b.seen()
        gate.complete(ActionResult.Failed("k9-late"))
        b.seen()
        assertNull(b.actions.deletedVaultsSaid)
        assertNull(b.m.said.value)
        b.open()
        assertFalse(SAID in b.ids(), "${b.ids()}")
        b.crashes.none()
    }

    /** Attack: a day drawn where none is served, a line for a vault not marked deleted, a raw mark, Restore on where Android has it off. */
    @Test
    fun eachRowsLineAndRestoreAsAndroidHasThem() {
        val b = Bed()
        b.open()
        b.tap(OPEN)
        val purge = 1_900_000_000_000L
        val mark = Char(0x202E)
        val day = DeletedVaultView("vault-day", "Al" + mark + "pha", purge - 7 * DAY_MS, purge)
        val noDay = DeletedVaultView("vault-noday", "Beta", purge - DAY_MS, 0L)
        val notMarked = DeletedVaultView("vault-plain", "Gamma", purge - DAY_MS, purge, deleted = false)
        b.api.listed = listOf(day, noDay, notMarked)
        b.seen()
        assertEquals(listOf(BACK, TITLE) + rowIds(day.vaultId) + rowIds(noDay.vaultId) + listOf(rowId(notMarked.vaultId, "name"), rowId(notMarked.vaultId, "restore")), b.between())

        val withDay = b.line(rowId(day.vaultId, "line"))
        assertEquals(IphonePlaceholder.VAULT_DELETED_IN_GRACE, assertIs<IphoneText.Ph>(withDay.text).placeholder)
        assertEquals(IphoneText.ph(IphonePlaceholder.VAULT_DELETED_IN_GRACE, daySlot(purge)).shown(), withDay.text.shown())
        assertEquals(IphoneLineLook.QUIET, withDay.look)
        val without = b.line(rowId(noDay.vaultId, "line"))
        assertEquals(IphoneSharingRows.line(assertNotNull(noDay.deletedNoDayLine)).shown(), without.text.shown())
        assertEquals(IphoneLineLook.QUIET, without.look)
        assertFalse(mark in b.line(rowId(day.vaultId, "name")).text.shown(), "no raw mark in the name")
        for (id in b.ids()) assertFalse(mark in id || "Al" in id, id)

        val all = listOf(day, noDay, notMarked)
        for (v in all) assertTrue(b.press(rowId(v.vaultId, "restore")).enabled, v.vaultId)
        b.api.busy = true
        b.seen()
        for (v in all) assertFalse(b.press(rowId(v.vaultId, "restore")).enabled, "busy: ${v.vaultId}")
        b.api.busy = false
        b.api.stopped = true
        b.seen()
        for (v in all) assertFalse(b.press(rowId(v.vaultId, "restore")).enabled, "stopped: ${v.vaultId}")
        b.actions.restoreDeletedVault(day.vaultId) {}
        assertTrue(b.api.restored.isEmpty(), "stopped: nothing handed")
        b.api.stopped = false
        b.seen()
        b.tap(rowId(notMarked.vaultId, "restore"))
        assertSame(notMarked, b.api.restored.single())
        b.crashes.none()
    }

    /** Attack: leaving with the list open that closes it unlike Android, or a line, a mark or an answer that outlives the page. */
    @Test
    fun leavingWithTheListOpenKeepsItOpenAndHoldsNothingOfThePage() {
        val b = Bed()
        val a = b.api.seeded.seedDeletedVault("Alpha", daysAgo = 1)
        b.api.seeded.setOffline(true)
        b.open()
        b.tap(OPEN)
        assertNotNull(b.actions.deletedVaultsSaid, "the bed: a refusal said")
        b.actions.closeSharing()
        assertNull(b.actions.deletedVaultsSaid, "gone with the page")
        b.seen()
        b.open()
        assertEquals(listOf(OPEN), b.between())

        b.api.seeded.setOffline(false)
        b.tap(OPEN)
        val gate = CompletableDeferred<VaultActionResult>().also { b.api.restoreGate = it }
        b.tap(rowId(a, "restore"))
        assertEquals(1, b.api.restored.size)
        b.actions.closeSharing()
        b.seen()
        assertEquals(0, b.api.closes, "the content's list stays open, as Android leaves it")
        assertNotNull(b.api.content?.state?.deletedVaults)
        b.api.restoreGate = null
        gate.complete(VaultActionResult.NOT_ALLOWED)
        b.seen()
        assertNull(b.m.said.value, "a late answer says nothing")
        b.open()
        assertEquals(listOf(BACK, TITLE) + rowIds(a), b.between(), "the list stands open again")
        assertTrue(b.press(rowId(a, "restore")).enabled, "no mark held")
        assertNull(b.actions.deletedVaultsSaid)

        // A refusal said before a lock is not said after the unlock.
        b.tap(BACK)
        b.api.seeded.setOffline(true)
        b.tap(OPEN)
        assertNotNull(b.actions.deletedVaultsSaid, "the bed: a refusal said")
        b.api.seeded.setOffline(false)
        b.lock()
        b.unlock()
        b.open()
        assertFalse(SAID in b.ids(), "${b.ids()}")
        assertNull(b.actions.deletedVaultsSaid)
        assertNull(b.m.said.value)
        b.crashes.none()
    }

    /**
     * Attack: a Restore the engine refuses is said nowhere, or hands the engine a copy of the vault it listed. The fake
     * engine itself answers here, with no stand-in for its shared vaults: it refuses a copy as stale, and the very
     * object it listed as failed, since its world holds no such vault.
     */
    @Test
    fun aRefusedRestoreIsSaidOnThePageWithTheVeryObjectListed() {
        val crashes = Crashes()
        val api = fake(FakeScene.VAULTS)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = screens.actions
        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> {
            val s = api.snapshot
            val rows = IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, actions) { it }.rows
            return ArrayList<IphoneRow>().also { out -> IphoneForm.walk(rows) { out += it } }
        }
        fun tap(id: String) {
            assertIs<IphoneRow.Press>(all().single { it.id == id }, id).tap.press(emptyMap())
            seen()
        }
        seen()
        val seeded = assertNotNull(api.fakeContent, "the bed: a content")
        val first = seeded.seedDeletedVault("Alpha", daysAgo = 1)
        val second = seeded.seedDeletedVault("Beta", daysAgo = 2)
        actions.openSharing()
        seen()
        assertTrue(m.sharingOnShow(), "the bed: the page")
        tap(OPEN)
        assertTrue(rowId(second, "restore") in all().map { it.id }, "the bed: listed")
        assertNull(m.said.value, "the bed: nothing said before")

        var got: VaultActionResult? = null
        actions.restoreDeletedVault(second) { got = it }
        seen()
        assertEquals(VaultActionResult.FAILED, got, "the engine got the very object it listed")
        assertNotNull(m.saidOn(api.snapshot), "the refusal is said on the page")
        assertTrue(m.sharingOnShow(), "the page still stands")
        assertTrue(rowId(second, "restore") in all().map { it.id }, "the vault's row still stands")

        m.clearSaid()
        tap(rowId(first, "restore"))
        assertNotNull(m.saidOn(api.snapshot), "a tap of another row: its refusal said too")
        assertTrue(rowId(first, "restore") in all().map { it.id }, "that row still stands")
        crashes.none()
    }
}
