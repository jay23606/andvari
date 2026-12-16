package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.HealthTilesView
import io.silencelen.andvari.core.app.HealthView
import io.silencelen.andvari.core.app.LiveUpdates
import io.silencelen.andvari.core.app.LiveUpdatesTrouble
import io.silencelen.andvari.core.app.PersonName
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.StalenessView
import io.silencelen.andvari.core.app.Subscription
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.content.VaultSyncState
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Rows of the phone that no other case holds: the Sharing page's history states that are withheld or purged and a held
 * copy with no known day, the Health page's check presses over a vault that cannot be written, the update notice across a
 * lock, and the vault's state lines with the live-updates line and the Sync now press in one list.
 */
class IphoneRowsUnheldCasesTest {
    // ---- the Sharing page ----

    /** The fake, its snapshot listing the shared vaults a case sets. */
    private class UnheldSharingApi(val fake: FakeAppApi) : AppApi by fake {
        var shared: List<SharedVaultRow>? = null

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                val rows = shared
                val account = s.account?.let { a -> if (rows == null) a else unheldWithVaults(a, rows) }
                return AppSnapshot(s.phase, s.entry, s.locked, account, s.instance, s.oldData, s.busy)
            }
    }

    private class UnheldSharingBed {
        val crashes = Crashes()
        val api = UnheldSharingApi(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)

        fun all(list: IphoneRowList): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

        fun drawn(): IphoneRowList {
            val s = api.snapshot
            return IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, screens.actions) { it }
        }

        fun open() {
            val press = assertIs<IphoneRow.Press>(all(screens.rows).single { it.id == UNHELD_SHARING }, UNHELD_SHARING)
            press.tap.press(emptyMap())
            seen()
            assertTrue(m.sharingOnShow(), "the bed: the page")
        }

        fun page(): List<IphoneRow> {
            val rows = all(drawn()).filter { !it.id.startsWith("frame.") }
            val at = rows.indexOfFirst { it.id == UNHELD_SHARING_BACK }
            assertTrue(at >= 0, "the way back: ${rows.map { it.id }}")
            return rows.subList(at, rows.size)
        }

        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(page().single { it.id == id }, id)

        /** Every id of [vaultId] on the page, the presses too, with the vault's prefix taken off. */
        fun allParts(vaultId: String): List<String> {
            val start = IphoneSharingRows.vaultRowId(vaultId, "")
            return page().map { it.id }.filter { it.startsWith(start) }.map { it.removePrefix(start) }
        }

        /** The ids of [vaultId]'s lines and its entry, in their order, the vault's presses left out. */
        fun lineParts(vaultId: String): List<String> {
            val start = IphoneSharingRows.vaultRowId(vaultId, "")
            return page().filter { (it is IphoneRow.Line || it is IphoneRow.Many) && it.id.startsWith(start) }.map { it.id.removePrefix(start) }
        }

        /** What the row [id] says: a line's words and look; an entry's title and second line. */
        fun said(id: String): List<Any?> = when (val r = page().single { it.id == id }) {
            is IphoneRow.Line -> listOf(r.text.shown(), r.look)
            is IphoneRow.Many -> r.entries.flatMap { listOf(it.title.shown(), it.detail?.shown()) }
            else -> error("$id: neither a line nor an entry")
        }
    }

    // ---- the Health page ----

    /** The fake, handing its open content with a health view this bed sets, noting every ask of the check presses. */
    private class UnheldHealthApi(val fake: FakeAppApi) : AppApi by fake {
        var view: HealthView = unheldView(emptyList())
        var stopped = false
        val asked = ArrayList<String>()
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            var open = false

            override val state: ContentState get() = unheldWith(inner.state, if (open) view else null, stopped)

            private val listeners = LinkedHashMap<Int, (ContentState) -> Unit>()
            private var nextListener = 0

            override fun observe(listener: (ContentState) -> Unit): Subscription {
                val key = nextListener++
                listeners[key] = listener
                val under = inner.observe { listener(unheldWith(it, if (open) view else null, stopped)) }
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

            override fun openHealth() {
                open = true
                hand()
            }

            override fun closeHealth() {
                open = false
                hand()
            }

            override fun refreshHealth() = Unit

            override fun setHealthShowSnoozed(show: Boolean) {
                asked += "show:$show"
            }

            override fun startCheckRun(neverCheckedOnly: Boolean) {
                asked += "run:$neverCheckedOnly"
            }

            override fun checkLogin(itemId: String) {
                asked += "check:$itemId"
            }

            override suspend fun checkBreaches(): ActionResult {
                asked += "breaches"
                return ActionResult.Ok
            }

            override suspend fun unsnoozeLogin(itemId: String): ActionResult {
                asked += "unsnooze:$itemId"
                return ActionResult.Ok
            }
        }

        val flow = MutableStateFlow(fake.snapshot)
        override val snapshots: StateFlow<AppSnapshot> get() = flow

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }
    }

    private class UnheldHealthBed {
        val crashes = Crashes()
        val api = UnheldHealthApi(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            api.view = unheldHealthView()
            seen()
        }

        fun seen() {
            api.flow.value = api.snapshot
            m.onSnapshot(api.snapshot)
        }

        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == id }, id)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == id }, id)

        fun open() {
            press(UNHELD_HEALTH).tap.press(emptyMap())
            seen()
            assertTrue(UNHELD_HEALTH_BACK in ids(), "the bed: the page: ${ids()}")
        }

        /** The page's tab [part] (passwords, duplicates or checked) chosen as a press of its segment chooses it: only that part is drawn. */
        fun tab(part: String) {
            assertIs<IphoneRow.Pick>(all().single { it.id == "vault.health.tabs.$part" }, part).tap.press(emptyMap())
            seen()
            assertTrue(assertIs<IphoneRow.Pick>(all().single { it.id == "vault.health.tabs.$part" }, part).chosen, "the bed: the $part tab is chosen after its press")
        }
    }

    // ---- the open vault's list ----

    /** The content as handed, its state changed by [change] where one is set. */
    private class UnheldCounting(val inner: VaultContent) : VaultContent by inner {
        var change: ((ContentState) -> ContentState)? = null

        override val state: ContentState get() = inner.state.let { s -> change?.invoke(s) ?: s }
    }

    /** The fake, handing its open content through [UnheldCounting] and its account with the live updates a case sets. */
    private class UnheldListApi(val fake: FakeAppApi) : AppApi by fake {
        var handed: UnheldCounting? = null
        var live: LiveUpdates? = null
        val followed = MutableStateFlow(fake.snapshot)

        override val snapshots: StateFlow<AppSnapshot> get() = followed

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else UnheldCounting(c).also { handed = it }
            }

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                val a = s.account ?: return s
                val l = live ?: return s
                return AppSnapshot(s.phase, s.entry, s.locked, unheldWithLive(a, l), s.instance, s.oldData, s.busy)
            }
    }

    private class UnheldListBed {
        val crashes = Crashes()
        val api = UnheldListApi(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() {
            val s = api.snapshot
            api.followed.value = s
            m.onSnapshot(s)
        }

        fun content(): UnheldCounting = assertNotNull(api.handed, "the bed: a content is handed")
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }

        fun set(change: (ContentState) -> ContentState) {
            content().change = change
            seen()
        }
    }

    private companion object {
        const val UNHELD_SHARING = "vault.sharing"
        const val UNHELD_SHARING_BACK = "vault.sharing.back"
        const val UNHELD_HEALTH = "vault.health"
        const val UNHELD_HEALTH_BACK = "vault.health.back"
        const val UNHELD_CHECKED = "vault.health.checked."
        const val UNHELD_SYNC = "vault.sync"
        const val UNHELD_LIVE = "vault.liveUpdates"
        const val UNHELD_SYNC_NOW = "vault.syncNow"
        const val UNHELD_DAY_MS = 1_800_000_000_000L
        const val UNHELD_REMOVING = "k9-removing"

        fun unheldWithVaults(a: AccountSnapshot, rows: List<SharedVaultRow>) = AccountSnapshot(
            a.email, a.accountId, a.operatorAccount, a.serverStopped, a.prompts, rows, a.contacts, a.comparing, a.links, a.opened,
            a.members, a.shareWarning, a.moving, a.devices, a.deviceLink, a.recovery, a.kit, a.deletion, a.quickUnlock, a.policy,
            a.twoStep, a.kitAfterMove, a.contentRevision, a.signedOutByServer, a.sessionNotConfirmed, a.endLine, a.inviteNotUsed,
            a.liveUpdates, a.unfinishedMoves, a.movesStoredOutside, a.signInNotice, a.kitDueAtOpening, a.moveNotes, a.waitingNotices,
            a.restoredStop,
        )

        fun unheldWithLive(a: AccountSnapshot, live: LiveUpdates) = AccountSnapshot(
            a.email, a.accountId, a.operatorAccount, a.serverStopped, a.prompts, a.vaults, a.contacts, a.comparing, a.links, a.opened,
            a.members, a.shareWarning, a.moving, a.devices, a.deviceLink, a.recovery, a.kit, a.deletion, a.quickUnlock, a.policy,
            a.twoStep, a.kitAfterMove, a.contentRevision, a.signedOutByServer, a.sessionNotConfirmed, a.endLine, a.inviteNotUsed,
            live, a.unfinishedMoves, a.movesStoredOutside, a.signInNotice, a.kitDueAtOpening, a.moveNotes, a.waitingNotices,
            a.restoredStop,
        )

        fun unheldRow(
            id: String,
            log: VaultLogState = VaultLogState.VERIFIED,
            owner: PersonName? = null,
            historyHint: Boolean = false,
            heldUntilMs: Long = 0L,
            removedByOwner: Boolean = false,
            heldKeepsUnsaved: Boolean = false,
        ) = SharedVaultRow(
            id, "Team", RoleInVault.WRITER, log, owner, null, null, historyHint, false, 0L, heldUntilMs, removedByOwner, null,
            false, true, true, false, heldKeepsUnsaved = heldKeepsUnsaved,
        )

        fun unheldTiles() = HealthTilesView(2, 0, 0, null, null, 0, 0, 0)

        fun unheldView(staleness: List<StalenessView>) =
            HealthView(unheldTiles(), emptyList(), emptyList(), emptyList(), staleness, false, false, null, false, null, null, null, null)

        fun unheldStale(
            id: String,
            failing: Boolean = false,
            snoozed: Boolean = false,
            neverChecked: Boolean = false,
        ) = StalenessView(id, "k9-name-$id", "k9-user-$id", "k9-state-$id", failing, "k9-dates-$id", snoozed, neverChecked)

        /** A login never checked, a failing one, a snoozed one, and one both failing and snoozed. */
        fun unheldHealthView() = unheldView(
            listOf(
                unheldStale("n", neverChecked = true),
                unheldStale("f", failing = true),
                unheldStale("s", snoozed = true),
                unheldStale("w", failing = true, snoozed = true),
            ),
        )

        fun unheldWith(s: ContentState, h: HealthView?, isStopped: Boolean): ContentState = ContentState(
            revision = s.revision, items = s.items, query = s.query, vaults = s.vaults, vaultNotices = s.vaultNotices, sync = s.sync,
            queued = s.queued, serverStopped = s.serverStopped || isStopped, syncing = s.syncing, busy = s.busy, error = s.error,
            notice = s.notice, trash = s.trash, history = s.history, attachmentDraft = s.attachmentDraft, upload = s.upload,
            held = s.held, copying = s.copying, csvImport = s.csvImport, exporting = s.exporting, health = h,
            pendingSaves = s.pendingSaves, appliedSaves = s.appliedSaves, deletedVaults = s.deletedVaults, space = s.space,
            storage = s.storage, noticeKind = s.noticeKind, lockCut = s.lockCut, noticeToken = s.noticeToken,
            removingLine = s.removingLine,
        )

        fun unheldState(s: ContentState, sync: VaultSyncState, queued: Int, stopped: Boolean, removing: String?): ContentState = ContentState(
            revision = s.revision, items = s.items, query = s.query, vaults = s.vaults, vaultNotices = emptyList(), sync = sync,
            queued = queued, serverStopped = stopped, syncing = s.syncing, busy = s.busy, error = null, notice = s.notice,
            trash = s.trash, history = s.history, attachmentDraft = s.attachmentDraft, upload = s.upload, held = s.held,
            copying = s.copying, csvImport = s.csvImport, exporting = s.exporting, health = s.health, pendingSaves = s.pendingSaves,
            appliedSaves = s.appliedSaves, deletedVaults = s.deletedVaults, space = null, storage = s.storage,
            noticeKind = s.noticeKind, lockCut = s.lockCut, noticeToken = s.noticeToken, removingLine = removing,
        )

        val UNHELD_SYNC_WORDS = setOf(
            IphonePlaceholder.SYNC_OFFLINE, IphonePlaceholder.SYNC_STOPPED, IphonePlaceholder.SYNC_QUEUED,
            IphonePlaceholder.SYNC_ROLLBACK, IphonePlaceholder.SYNC_REFUSED, IphonePlaceholder.SYNC_NOT_YET,
        )
    }

    // ---- case 1 ----

    /**
     * Attack: a withheld or a purged history drawn with another sentence or look than the state's own, or one that moves
     * another line of its vault against the same vault with a plain state.
     */
    @Test
    fun aWithheldAndAPurgedHistoryDrawOnlyTheirLogLine() {
        val b = UnheldSharingBed()
        val states = listOf(VaultLogState.WITHHELD, VaultLogState.PURGED)
        assertTrue(states.size < 10, "the bed: a bounded walk")
        fun full(id: String, log: VaultLogState) = unheldRow(id, log = log, owner = PersonName.Contact("Kim"), historyHint = true)
        b.api.shared = listOf(full("plain", VaultLogState.VERIFIED)) + states.map { full("s-${it.name}", it) }
        b.seen()
        b.open()
        val p = IphoneSharingRows
        val plainParts = b.lineParts("plain")
        assertEquals(listOf(p.NAME, p.OWNER, p.HISTORY_HINT), plainParts, "a plain state draws no log line")
        val plainPresses = b.allParts("plain").filter { it !in plainParts }
        assertTrue(plainPresses.isNotEmpty(), "the bed: the plain vault draws presses: ${b.allParts("plain")}")
        for (s in states) {
            val id = "s-${s.name}"
            val parts = b.lineParts(id)
            assertEquals(listOf(p.NAME, p.OWNER, p.LOG, p.HISTORY_HINT), parts, "$s: the log line stands between the owner and the hint")
            assertEquals(plainParts, parts.filter { it != p.LOG }, "$s: no other line of the vault changes")
            val seenPresses = b.allParts(id).filter { it !in parts }
            val wantPresses = if (s == VaultLogState.PURGED) plainPresses.filter { it != p.MEMBERS && it != p.LEAVE } else plainPresses
            assertEquals(wantPresses, seenPresses, "$s: the presses that stand")
            for (part in plainParts) {
                assertEquals(b.said(p.vaultRowId("plain", part)), b.said(p.vaultRowId(id, part)), "$s: $part says the same, in the same look")
            }
            val log = b.line(p.vaultRowId(id, p.LOG))
            val want = assertNotNull(IphoneSentences.vaultLogState(s), "$s: the state has a sentence")
            assertEquals(want.shown(), log.text.shown(), "$s: the state's own sentence")
            assertEquals(IphoneLineLook.PLAIN, log.look, "$s: not in the error look")
        }
        b.crashes.none()
    }

    // ---- case 2 ----

    /**
     * Attack: a check press drawn enabled over a vault that cannot be written, or one whose tap still asks the engine; a
     * login that is failing and snoozed losing its error look or its Stop snoozing.
     */
    @Test
    fun aVaultThatCannotBeWrittenDrawsTheCheckPressesDisabledAndAsksNothing() {
        val b = UnheldHealthBed()
        b.open()
        b.tab("checked")
        val run = listOf(IphoneHealthRows.RUN_ALL, IphoneHealthRows.RUN_NEVER)
        val logins = listOf("n", "f", "s", "w")
        val presses = run + logins.map { "${UNHELD_CHECKED}$it.check" } + listOf("${UNHELD_CHECKED}s.unsnooze", "${UNHELD_CHECKED}w.unsnooze")
        assertTrue(presses.size < 20, "the bed: a bounded walk")
        for (id in presses) assertTrue(b.press(id).enabled, "$id: enabled while the vault can be written")

        val w = "${UNHELD_CHECKED}w"
        val own = b.ids().filter { it == w || it.startsWith("$w.") }
        assertEquals(listOf(w, "$w.state", "$w.dates", "$w.check", "$w.unsnooze"), own, "failing and snoozed: its lines, then both presses")
        assertEquals(IphoneLineLook.ERROR, b.line("$w.state").look, "failing and snoozed: the error look")
        assertEquals(IphoneLineLook.QUIET, b.line("$w.dates").look)
        assertEquals(IphoneLineLook.QUIET, b.line("${UNHELD_CHECKED}s.state").look, "snoozed alone: quiet")

        b.api.stopped = true
        b.seen()
        assertEquals(own, b.ids().filter { it == w || it.startsWith("$w.") }, "the same rows stand")
        assertEquals(IphoneLineLook.ERROR, b.line("$w.state").look, "still the error look")
        for (id in presses) {
            val press = b.press(id)
            assertFalse(press.enabled, "$id: disabled")
            press.tap.press(emptyMap())
            b.seen()
        }
        assertEquals(emptyList(), b.api.asked, "a tap on each asks nothing of the engine")
        b.crashes.none()
    }

    // ---- case 3 ----

    /**
     * Attack: the update notice lost, or drawn twice, after a lock and the unlock that follows, or kept after the
     * instance's answer clears it.
     */
    @Test
    fun theUpdateNoticeStandsOnceAfterALockAndAfterTheUnlockAndGoesWithTheAnswer() {
        val b = RowsBed(FakeScene.VAULTS)
        val server = assertNotNull(b.api.fake.script.server(assertNotNull(b.api.snapshot.instance).label.origin))
        server.tooNewForThisBuild = true
        b.m.run({ vaults.createVault("Trips") })
        assertTrue(assertNotNull(b.api.snapshot.instance).updateRequired, "the bed: the instance says so")
        fun notices(): Int = b.all(b.screens.rows).count { it.id == "frame.update" }
        assertEquals(1, notices(), "above the open vault")

        b.m.act { lock() }
        assertEquals(AppPhase.LOCKED, b.api.snapshot.phase, "the bed: locked")
        assertEquals(1, notices(), "after the lock")

        server.tooNewForThisBuild = false
        b.m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "the bed: opened")
        assertTrue(assertNotNull(b.api.snapshot.instance).updateRequired, "the bed: no answer has cleared it yet")
        assertEquals(1, notices(), "after the unlock")

        b.m.run({ vaults.createVault("Trips") })
        assertFalse(assertNotNull(b.api.snapshot.instance).updateRequired, "the bed: the answer cleared it")
        assertEquals(0, notices(), "gone once the answer clears it")
        b.crashes.none()
    }

    // ---- case 4 ----

    /**
     * Attack: a copy that is stopped and offline with changes waiting saying its sync state beside or instead of the
     * removing line, or drawing a count of the waiting changes.
     */
    @Test
    fun aRemovingLineStandsAloneWhereTheCopyIsStoppedAndOfflineWithChangesWaiting() {
        val b = UnheldListBed()
        val shapes = listOf(
            Triple(VaultSyncState.OFFLINE, 3, true),
            Triple(VaultSyncState.STOPPED, 3, true),
            Triple(VaultSyncState.STOPPED, 3, false),
            Triple(VaultSyncState.OFFLINE, 3, false),
        )
        assertTrue(shapes.size < 20, "the bed: a bounded walk")
        for ((i, shape) in shapes.withIndex()) {
            val (sync, queued, stopped) = shape
            b.set { unheldState(it, sync, queued, stopped, UNHELD_REMOVING) }
            val lines = b.all().filter { it.id == UNHELD_SYNC }
            val one = assertIs<IphoneRow.Line>(lines.single(), "shape $i: one sync line")
            assertEquals(UNHELD_REMOVING, assertIs<IphoneText.Plain>(one.text, "shape $i").text, "shape $i: the removing line")
            assertEquals(IphoneLineLook.QUIET, one.look, "shape $i")
            val said = b.all().filterIsInstance<IphoneRow.Line>().mapNotNull { (it.text as? IphoneText.Ph)?.placeholder }.filter { it in UNHELD_SYNC_WORDS }
            assertEquals(emptyList(), said, "shape $i: no sentence of the sync state beside it")
        }
        b.set { unheldState(it, VaultSyncState.OFFLINE, 3, true, null) }
        val after = assertIs<IphoneRow.Line>(b.all().single { it.id == UNHELD_SYNC }, "without the removing line")
        assertEquals(IphonePlaceholder.SYNC_STOPPED, assertIs<IphoneText.Ph>(after.text).placeholder, "stopped is said, not the count")
        b.crashes.none()
    }

    /** Attack: the live-updates line out of its place against the sync line and the Sync now press, or twice. */
    @Test
    fun theLiveUpdatesLineTheSyncLineAndTheSyncNowPressStandInOneListInTheRowsOrder() {
        val b = UnheldListBed()
        b.api.live = LiveUpdates(running = true, connected = false, trouble = LiveUpdatesTrouble.BROKEN)
        b.set { unheldState(it, VaultSyncState.OFFLINE, 2, false, null) }
        val ids = b.ids()
        val three = ids.filter { it == UNHELD_LIVE || it == UNHELD_SYNC || it == UNHELD_SYNC_NOW }
        assertEquals(listOf(UNHELD_LIVE, UNHELD_SYNC, UNHELD_SYNC_NOW), three, "each once, in the order the rows give: $ids")
        assertTrue(ids.indexOf(UNHELD_SYNC) < ids.indexOf(IphoneVaultRows.SEARCH), "the sync line before the search: $ids")
        assertTrue(ids.indexOf(IphoneVaultRows.SEARCH) < ids.indexOf(UNHELD_SYNC_NOW), "the press after the search: $ids")
        val live = assertIs<IphoneRow.Line>(b.all().single { it.id == UNHELD_LIVE })
        assertEquals(IphoneLineLook.QUIET, live.look)
        assertEquals(IphoneSentences.line(assertNotNull(b.api.snapshot.account?.liveUpdates?.line)).shown(), live.text.shown())
        val sync = assertIs<IphoneRow.Line>(b.all().single { it.id == UNHELD_SYNC })
        assertEquals(IphonePlaceholder.SYNC_OFFLINE, assertIs<IphoneText.Ph>(sync.text).placeholder)
        val press = assertIs<IphoneRow.Press>(b.all().single { it.id == UNHELD_SYNC_NOW })
        assertEquals(IphonePressStyle.QUIET, press.style)
        assertEquals(IphonePlaceholder.SYNC_NOW, assertIs<IphoneText.Ph>(press.label).placeholder)
        b.crashes.none()
    }

    // ---- case 5 ----

    /**
     * Pins what the rows draw for a removed copy that is not held (its hold day is 0, which the engine reads as not held)
     * and keeps no unsent changes: no line with a day, and no line of the hold at all.
     */
    @Test
    fun aRemovedCopyThatIsNotHeldDrawsNoHeldUntilLine() {
        val b = UnheldSharingBed()
        b.api.shared = listOf(
            unheldRow("noDay", log = VaultLogState.REMOVED, removedByOwner = true),
            unheldRow("noDayUnverified", log = VaultLogState.REMOVED),
            unheldRow("dated", log = VaultLogState.REMOVED, removedByOwner = true, heldUntilMs = UNHELD_DAY_MS),
        )
        b.seen()
        b.open()
        val p = IphoneSharingRows
        for (id in listOf("noDay", "noDayUnverified")) {
            assertEquals(listOf(p.NAME, p.LOG), b.lineParts(id), "$id: the lines that stand")
            assertFalse(p.HELD_UNTIL in b.allParts(id), "$id: no id of the hold: ${b.allParts(id)}")
            assertFalse(b.page().any { it.id.startsWith(p.vaultRowId(id, "")) && it.id.endsWith(p.HELD_UNTIL) }, "$id: none ends in the hold")
        }
        assertEquals(listOf(p.NAME, p.LOG, p.HELD_UNTIL), b.lineParts("dated"), "a known day draws its line")
        assertEquals(
            b.allParts("dated").filter { it != p.HELD_UNTIL },
            b.allParts("noDay"),
            "every other id of the vault, the presses too, is the same with and without the day",
        )
        b.crashes.none()
    }
}
