package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.InstanceApi
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.InstanceDetails
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The engine's fake, keeping every forgetting asked of it: its check is [standIn] where [useStandIn], its answer [answer]
 * where set (the fake is then not asked), held until [hold] completes where that is set; [over] is the snapshot read in
 * place of the fake's where set.
 */
private class SettingsForgetRecorder(val inner: FaultyEngine, val wrap: Boolean = false, still: Boolean = false) : AppApi by inner {
    val plain = ArrayList<InstanceSnapshot>()
    val confirmed = ArrayList<ForgetServerCheck>()
    var useStandIn = false
    var standIn: ForgetServerCheck? = null
    var answer: PlainResult? = null
    var hold: CompletableDeferred<PlainResult>? = null
    var over: AppSnapshot? = null

    /** Where [wrap]: the content's state says busy while this is set, the engine itself free. */
    var contentBusy = false
    private var wrapped: BusyContent? = null

    /** The engine's content, the same object for the same content, whose state says busy while [contentBusy]. */
    inner class BusyContent(val within: VaultContent) : VaultContent by within {
        override val state: ContentState get() = if (contentBusy) busyContentState(within.state) else within.state
    }

    override val content: VaultContent?
        get() {
            val c = inner.content ?: return null
            if (!wrap) return c
            val w = wrapped
            return if (w != null && w.within === c) w else BusyContent(c).also { wrapped = it }
        }

    /** Where [wrap]: the same content of the engine, handed as another object from now on. */
    fun newContent() {
        wrapped = null
    }

    override val snapshot: AppSnapshot get() = over ?: inner.snapshot

    /** Where still: the engine's own snapshots never reach the model; only what a case hands does. */
    override val snapshots: StateFlow<AppSnapshot> = if (still) MutableStateFlow(inner.snapshot) else inner.snapshots

    override val instance: InstanceApi = object : InstanceApi by inner.instance {
        override suspend fun forgetServer(instance: InstanceSnapshot): PlainResult {
            plain += instance
            hold?.let { return it.await() }
            return answer ?: inner.instance.forgetServer(instance)
        }

        override suspend fun forgetServerConfirmed(check: ForgetServerCheck): PlainResult {
            confirmed += check
            hold?.let { return it.await() }
            return answer ?: inner.instance.forgetServerConfirmed(check)
        }

        override fun forgetServerCheck(instance: InstanceSnapshot): ForgetServerCheck? =
            if (useStandIn) standIn else inner.instance.forgetServerCheck(instance)
    }
}

/** The iPhone's model and screens over an open vault, on a clock the case sets. */
private class SettingsServerBed(scene: FakeScene = FakeScene.VAULTS, wrap: Boolean = false, still: Boolean = false) {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(scene))
    val api = SettingsForgetRecorder(faulty, wrap, still)
    var t = 5_000L
    val m = model(api, crashes, clock = { t })
    val screens = IphoneScreens(m, crashes.scope, {})
    val actions: IphoneActions get() = screens.actions

    var over: AppSnapshot?
        get() = api.over
        set(v) {
            api.over = v
        }

    fun seen() = m.onSnapshot(api.snapshot)

    /** A form whose taps hold whatever the screen's key is now, so that the list built here can be tapped. */
    val form = IphoneForm(m, null, {}, {})

    /** The screen on show; while a stand-in snapshot is set, the vault's own list drawn over that snapshot. */
    fun drawn(): IphoneRowList =
        if (over != null) IphoneVaultRows.open(form, m, "case", { api.snapshot }, actions) { it } else screens.rows

    fun all(list: IphoneRowList = drawn()): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    fun ids(list: IphoneRowList = drawn()): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }

    fun section(): List<String> = ids().filter { it.startsWith(ROOT) }

    fun forgetIds(): List<String> = ids().filter { it.startsWith(F) }

    inline fun <reified T : IphoneRow> row(id: String): T = assertIs<T>(all().single { it.id == id }, id)

    fun line(id: String): IphoneRow.Line = row(id)

    fun press(id: String) = row<IphoneRow.Press>(id).tap.press(emptyMap())

    fun tap(id: String) {
        press(id)
        seen()
    }

    fun asked(): Int = api.plain.size + api.confirmed.size

    fun fakeContent(): FakeVaultContent = assertNotNull(faulty.fake.fakeContent, "the bed: the vault is open")

    fun instance(): InstanceSnapshot = assertNotNull(api.snapshot.instance, "the bed: a server on show")

    fun openSettings() {
        tap(SETTINGS)
        assertTrue(m.settingsOnShow(), "the bed: the Settings page")
    }

    /** The open vault with the server's card [card] and its details [details] (a new instance object), or no server at all. */
    fun showWith(card: InstanceCardState?, details: InstanceDetails? = null, busy: Boolean = false, noServer: Boolean = false, keep: InstanceSnapshot? = null): InstanceSnapshot? {
        val s = faulty.snapshot
        val on = assertNotNull(s.instance, "the bed: a server on show")
        val inst = if (noServer) null else keep ?: InstanceSnapshot(on.label, card ?: on.card, details ?: on.details)
        over = AppSnapshot(AppPhase.UNLOCKED, null, null, s.account, inst, s.oldData, busy)
        seen()
        return inst
    }

    fun open() {
        press(FORGET)
        seen()
        assertNotNull(actions.forgetServerAsked, "the bed: the question is open")
    }

    fun lock() {
        over = null
        actions.lock()
        seen()
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "the bed: locked")
    }

    companion object {
        const val SETTINGS = "vault.settings"
        const val BACK = "vault.settings.back"
        /** The last row of the account's ID: its line, under the ID's field row. */
        const val ID_LAST = "vault.settings.accountId.line"
        const val POLICY_FIRST = "vault.settings.policy.0"
        val APPEARANCE = listOf(
            "vault.settings.appearance.title", "vault.settings.appearance.line", "vault.settings.appearance.auto",
            "vault.settings.appearance.light", "vault.settings.appearance.dark",
        )
        const val CARD_YES = "vault.card.forget.yes"
        const val ROOT = "vault.settings.server."
        const val TITLE = "vault.settings.server.title"
        const val NAME = "vault.settings.server.instance"
        const val ORIGIN = "vault.settings.server.origin"
        const val SELF_NAMED = "vault.settings.server.selfNamed"
        const val KEY_LABEL = "vault.settings.server.keyLabel"
        const val KEY = "vault.settings.server.key"
        const val CARD = "vault.settings.server.card"
        const val HASH_LABEL = "vault.settings.server.hashLabel"
        const val HASH = "vault.settings.server.hash"
        const val F = "vault.settings.server.forget."
        const val FORGET = "vault.settings.server.forget.forget"
        const val Q_TITLE = "vault.settings.server.forget.title"
        const val Q_NAME = "vault.settings.server.forget.name"
        const val Q_ORIGIN = "vault.settings.server.forget.origin"
        const val Q_LINE = "vault.settings.server.forget.line."
        const val YES = "vault.settings.server.forget.yes"
        const val CANCEL = "vault.settings.server.forget.cancel"
        const val NOT_DRAWN = "vault.settings.server.forget.notDrawn"
        const val Q_BACKUP = "vault.settings.server.forget.backup"
        const val HOLD = IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS

        const val KEY_SHORT = "0123456789abcdef0123456789abcdef"
        const val KEY_GROUPED = "0123 4567 89ab cdef 0123 4567 89ab cdef"
        const val CARD0 = "fedcba9876543210fedcba9876543210ab"
        const val CARD0_GROUPED = "fedc ba98 7654 3210 fedc ba98 7654 3210 ab"

        fun details(pinned: String, seq: Long = 7L) = InstanceDetails(operatorKeyShort = KEY_SHORT, cardSeq = seq, card0Hash = "", pinnedCard0Hash = pinned)

        /** A check that needs the person's confirmation, with no backup file to offer. */
        fun confirming() = ForgetServerCheck("https://stopped.example", true, 3, false)
    }
}

/**
 * Settings' section about the server: its rows in Android's order directly after the account's ID, and "Forget this
 * server" offered there as on Android, acting once for the server whose question was drawn, and only while Settings is
 * the page drawn.
 */
class IphoneSettingsServerTest {
    private fun ph(text: IphoneText, what: String): IphoneText.Ph = assertIs<IphoneText.Ph>(text, what)

    /** Attack: the section out of place or order, the key not in groups of four, the hash rows without a pin, a section without a server. */
    @Test
    fun theSectionsRowsStandAfterTheAccountIdInAndroidsOrder() {
        val b = SettingsServerBed()
        b.openSettings()
        val inst = b.showWith(null, SettingsServerBed.details(SettingsServerBed.CARD0))
        val label = assertNotNull(inst).label
        val nameRows = listOfNotNull(
            SettingsServerBed.NAME.takeIf { label.name.isNotEmpty() },
            SettingsServerBed.ORIGIN,
            SettingsServerBed.SELF_NAMED.takeIf { label.selfNamed },
        )
        val expected = listOf(SettingsServerBed.TITLE) + nameRows + listOf(
            SettingsServerBed.KEY_LABEL, SettingsServerBed.KEY, SettingsServerBed.CARD,
            SettingsServerBed.HASH_LABEL, SettingsServerBed.HASH, SettingsServerBed.FORGET,
        )
        val ids = b.ids()
        assertEquals(ids.distinct(), ids, "no id twice: $ids")
        assertEquals(expected, b.section(), "the section's rows")
        val at = ids.indexOf(SettingsServerBed.ID_LAST)
        assertEquals(expected, ids.subList(at + 1, at + 1 + expected.size), "directly after the account's ID: $ids")
        assertEquals(SettingsServerBed.APPEARANCE + SettingsServerBed.POLICY_FIRST, ids.subList(at + 1 + expected.size, at + 2 + expected.size + SettingsServerBed.APPEARANCE.size), "what followed the ID follows the section: $ids")

        val title = b.row<IphoneRow.Title>(SettingsServerBed.TITLE)
        assertEquals(IphonePlaceholder.SERVER_SECTION, ph(title.text, "title").placeholder)
        assertEquals(IphoneLineLook.MONO, b.line(SettingsServerBed.ORIGIN).look, "the address monospaced")
        if (label.name.isNotEmpty()) assertEquals(label.name, b.line(SettingsServerBed.NAME).text.shown(), "the server's name")
        val keyLabel = b.line(SettingsServerBed.KEY_LABEL)
        assertEquals(IphonePlaceholder.OPERATOR_KEY, ph(keyLabel.text, "key label").placeholder)
        assertEquals(IphoneLineLook.QUIET, keyLabel.look)
        val key = b.line(SettingsServerBed.KEY)
        assertEquals(SettingsServerBed.KEY_GROUPED, assertIs<IphoneText.Plain>(key.text).text, "the key in groups of four")
        assertEquals(IphoneLineLook.MONO, key.look)
        val card = b.line(SettingsServerBed.CARD)
        assertEquals(IphonePlaceholder.CARD_SEQ, ph(card.text, "card").placeholder)
        assertEquals(listOf("7"), ph(card.text, "card").args, "the card's number")
        assertEquals(IphoneLineLook.QUIET, card.look, "the card's line is quiet")
        val hashLabel = b.line(SettingsServerBed.HASH_LABEL)
        assertEquals(IphoneText.of(assertNotNull(inst).details.pinnedCard0Label).shown(), hashLabel.text.shown(), "the pin's own label")
        val hash = b.line(SettingsServerBed.HASH)
        assertEquals(SettingsServerBed.CARD0_GROUPED, assertIs<IphoneText.Plain>(hash.text).text, "the hash in groups of four")
        assertEquals(IphoneLineLook.MONO, hash.look)
        b.crashes.none()

        // No pin held: no hash rows; the rest as before.
        val n = SettingsServerBed()
        n.openSettings()
        n.showWith(null, SettingsServerBed.details("", seq = 12L))
        assertEquals(expected - SettingsServerBed.HASH_LABEL - SettingsServerBed.HASH, n.section(), "no pin: no hash rows")
        assertEquals(listOf("12"), ph(n.line(SettingsServerBed.CARD).text, "card").args)
        n.crashes.none()

        // No server: no section at all; the ID is followed by what followed it before.
        val none = SettingsServerBed()
        none.openSettings()
        none.showWith(null, noServer = true)
        assertTrue(none.section().isEmpty(), "no server: no section: ${none.ids()}")
        val noneIds = none.ids()
        val afterId = noneIds.indexOf(SettingsServerBed.ID_LAST) + 1
        assertEquals(SettingsServerBed.APPEARANCE + SettingsServerBed.POLICY_FIRST, noneIds.subList(afterId, afterId + 1 + SettingsServerBed.APPEARANCE.size), "no server: $noneIds")
        none.crashes.none()

        // The fake's own server as the engine hands it.
        val real = SettingsServerBed()
        real.openSettings()
        val on = real.instance()
        assertEquals(on.details.operatorKeyShort.chunked(4).joinToString(" "), assertIs<IphoneText.Plain>(real.line(SettingsServerBed.KEY).text).text)
        assertEquals(on.details.pinnedCard0Hash.isNotEmpty(), SettingsServerBed.HASH in real.section(), "the hash rows follow the pin")
        assertEquals(listOf(SettingsServerBed.FORGET), real.forgetIds(), "one press")
        real.crashes.none()
    }

    /**
     * Attack: the section offers forget on a stopped or a damaged card, loud instead of quiet, or opens a question of its
     * own there beside the card's.
     */
    @Test
    fun forgetIsOfferedOnlyWhereAndroidOffersItAndQuiet() {
        val b = SettingsServerBed()
        b.openSettings()
        val p = b.row<IphoneRow.Press>(SettingsServerBed.FORGET)
        assertEquals(IphoneText.of(CopyKey.FORGET_THIS_SERVER).shown(), p.label.shown(), "the press's label")
        assertEquals(IphonePressStyle.QUIET, p.style, "the quiet look")
        assertTrue(p.enabled, "enabled")
        assertEquals(b.section().last(), SettingsServerBed.FORGET, "the section's last row")
        b.crashes.none()

        for (card in listOf<InstanceCardState>(InstanceCardState.Stopped(), InstanceCardState.Damaged())) {
            val c = SettingsServerBed()
            c.openSettings()
            val inst = assertNotNull(c.showWith(card))
            assertTrue(SettingsServerBed.TITLE in c.section(), "$card: the section stands: ${c.section()}")
            assertTrue(c.forgetIds().isEmpty(), "$card: no forget: ${c.section()}")
            c.actions.askToForgetServer(inst)
            c.seen()
            // The section opens nothing of its own: the question is the card's above the page, with one yes.
            assertNotNull(c.actions.forgetServerAsked, "$card: the card's question opens")
            assertTrue(c.forgetIds().isEmpty(), "$card: none in the section: ${c.section()}")
            assertEquals(1, c.ids().count { it == SettingsServerBed.CARD_YES }, "$card: one yes, the card's: ${c.ids()}")
            c.crashes.none()
        }

        for (scene in listOf(FakeScene.CARD_STOPPED, FakeScene.CARD_DAMAGED)) {
            val r = SettingsServerBed(scene)
            r.openSettings()
            assertTrue(SettingsServerBed.TITLE in r.section(), "$scene: the section stands: ${r.ids()}")
            assertTrue(r.forgetIds().isEmpty(), "$scene: no forget: ${r.section()}")
            r.actions.askToForgetServer(r.instance())
            r.seen()
            assertNotNull(r.actions.forgetServerAsked, "$scene: the card's question opens")
            assertTrue(r.forgetIds().isEmpty(), "$scene: none in the section: ${r.section()}")
            assertEquals(1, r.ids().count { it == SettingsServerBed.CARD_YES }, "$scene: one yes, the card's: ${r.ids()}")
            r.crashes.none()
        }
    }

    /** Attack: a yes before the hold, twice, from a kept press or an earlier question, from an ask that no longer stands, or while busy. */
    @Test
    fun theYesForgetsOnce() {
        val b = SettingsServerBed()
        b.openSettings()
        val inst = b.instance()
        val keptOpen = b.row<IphoneRow.Press>(SettingsServerBed.FORGET)
        b.open()
        assertSame(inst, b.actions.forgetServerAsked?.instance, "opened for the server on show")
        assertEquals(0, b.asked(), "opening forgets nothing")
        b.press(SettingsServerBed.YES)
        assertEquals(0, b.asked(), "before the hold: nothing")
        b.t += SettingsServerBed.HOLD
        keptOpen.tap.press(emptyMap())
        b.seen()
        assertEquals(0, b.asked(), "a press kept from before the question: nothing")
        val yes = b.row<IphoneRow.Press>(SettingsServerBed.YES)
        val ask = assertNotNull(b.actions.forgetServerAsked)
        yes.tap.press(emptyMap())
        yes.tap.press(emptyMap())
        b.actions.forgetServer(ask) {}
        b.seen()
        assertSame(inst, b.api.plain.single(), "once, this server")
        assertTrue(b.api.confirmed.isEmpty(), "nothing to confirm")
        assertEquals(AppPhase.ENTRY, b.api.snapshot.phase, "the server forgotten: the first screen")
        assertNull(b.actions.forgetServerAsked, "no question left")
        b.crashes.none()

        // A yes kept from a question that was cancelled and opened again.
        val c = SettingsServerBed()
        c.openSettings()
        c.api.answer = PlainResult.DONE
        c.open()
        c.t += SettingsServerBed.HOLD
        val keptYes = c.row<IphoneRow.Press>(SettingsServerBed.YES)
        val oldAsk = assertNotNull(c.actions.forgetServerAsked)
        c.tap(SettingsServerBed.CANCEL)
        assertNull(c.actions.forgetServerAsked, "cancel closes")
        assertEquals(listOf(SettingsServerBed.FORGET), c.forgetIds(), "the closed press again")
        c.open()
        c.t += SettingsServerBed.HOLD
        keptYes.tap.press(emptyMap())
        c.actions.forgetServer(oldAsk) {}
        assertEquals(0, c.asked(), "a yes of an earlier question: nothing")
        assertNotNull(c.actions.forgetServerAsked, "the new question stands")
        c.crashes.none()

        // A yes kept from one server's question, once another instance object is on show.
        val d = SettingsServerBed()
        d.openSettings()
        val first = assertNotNull(d.showWith(null))
        d.api.answer = PlainResult.DONE
        d.open()
        assertSame(first, d.actions.forgetServerAsked?.instance)
        d.t += SettingsServerBed.HOLD
        val kept = d.row<IphoneRow.Press>(SettingsServerBed.YES)
        val dAsk = assertNotNull(d.actions.forgetServerAsked)
        val second = d.showWith(null)
        assertFalse(first === second, "the bed: another instance object")
        assertNull(d.actions.forgetServerAsked, "another server on show: closed")
        kept.tap.press(emptyMap())
        d.actions.forgetServer(dAsk) {}
        assertEquals(0, d.asked(), "another server on show: nothing")
        d.crashes.none()

        // While the engine is busy no press of the section is enabled, and none asks.
        val e = SettingsServerBed()
        e.openSettings()
        val eInst = e.showWith(null)
        e.api.answer = PlainResult.DONE
        e.open()
        e.showWith(null, busy = true, keep = eInst)
        assertSame(eInst, e.actions.forgetServerAsked?.instance, "the bed: the question stands while busy")
        e.t += SettingsServerBed.HOLD
        val presses = e.all().filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(SettingsServerBed.F) }
        assertTrue(SettingsServerBed.YES in presses.map { it.id }, "the bed: the yes drawn: ${presses.map { it.id }}")
        assertTrue(presses.none { it.enabled }, "busy: no press of the section enabled")
        presses.forEach { it.tap.press(emptyMap()) }
        assertEquals(0, e.asked(), "busy: nothing")
        e.crashes.none()
    }

    /** Attack: the question kept after Back, another page of the vault, a lock or a sign-out, or a kept yes forgetting after one. */
    @Test
    fun theQuestionDoesNotOutliveTheSettingsPage() {
        // Back.
        val a = SettingsServerBed()
        a.openSettings()
        a.api.answer = PlainResult.DONE
        a.open()
        a.t += SettingsServerBed.HOLD
        val aYes = a.row<IphoneRow.Press>(SettingsServerBed.YES)
        val aAsk = assertNotNull(a.actions.forgetServerAsked)
        assertIs<IphoneRow.Back>(a.all().single { it.id == SettingsServerBed.BACK }).tap.press(emptyMap())
        a.seen()
        assertFalse(a.m.settingsOnShow(), "the bed: the list")
        assertNull(a.actions.forgetServerAsked, "Back: no question")
        assertTrue(a.section().isEmpty(), "the list draws no section: ${a.ids()}")
        aYes.tap.press(emptyMap())
        a.actions.forgetServer(aAsk) {}
        assertEquals(0, a.asked(), "Back: a kept yes forgets nothing")
        a.openSettings()
        assertEquals(listOf(SettingsServerBed.FORGET), a.forgetIds(), "Settings again: the closed press, not the question")
        a.t += SettingsServerBed.HOLD
        a.actions.forgetServer(aAsk) {}
        assertEquals(0, a.asked(), "Settings again: the old yes forgets nothing")
        a.crashes.none()

        // Another page of the vault, opened from Settings itself: the export of Vault backup.
        val x = SettingsServerBed()
        x.openSettings()
        x.api.answer = PlainResult.DONE
        x.open()
        x.t += SettingsServerBed.HOLD
        val xYes = x.row<IphoneRow.Press>(SettingsServerBed.YES)
        val xAsk = assertNotNull(x.actions.forgetServerAsked)
        x.tap(IphoneVaultRows.SETTINGS_BACKUP_BACKUP)
        assertNotNull(x.m.contentState.value?.exporting, "the bed: the export's page")
        assertNull(x.actions.forgetServerAsked, "another page: no question")
        assertTrue(x.section().isEmpty(), "another page: no section: ${x.ids()}")
        xYes.tap.press(emptyMap())
        x.actions.forgetServer(xAsk) {}
        assertEquals(0, x.asked(), "another page: a kept yes forgets nothing")
        x.crashes.none()

        // A lock.
        val l = SettingsServerBed()
        l.openSettings()
        l.api.answer = PlainResult.DONE
        l.open()
        l.t += SettingsServerBed.HOLD
        val lYes = l.row<IphoneRow.Press>(SettingsServerBed.YES)
        val lAsk = assertNotNull(l.actions.forgetServerAsked)
        l.lock()
        assertNull(l.actions.forgetServerAsked, "locked: no question")
        lYes.tap.press(emptyMap())
        l.actions.forgetServer(lAsk) {}
        l.t += SettingsServerBed.HOLD
        l.actions.forgetServer(lAsk) {}
        assertEquals(0, l.asked(), "locked: a kept yes forgets nothing")
        assertEquals(AppPhase.LOCKED, l.api.snapshot.phase, "still locked")
        l.crashes.none()

        // A sign-out.
        val s = SettingsServerBed()
        s.openSettings()
        s.api.answer = PlainResult.DONE
        s.open()
        s.t += SettingsServerBed.HOLD
        val sYes = s.row<IphoneRow.Press>(SettingsServerBed.YES)
        val sAsk = assertNotNull(s.actions.forgetServerAsked)
        s.crashes.scope.launch { s.faulty.signOut() }
        s.seen()
        assertEquals(AppPhase.ENTRY, s.api.snapshot.phase, "the bed: signed out")
        assertNull(s.actions.forgetServerAsked, "signed out: no question")
        sYes.tap.press(emptyMap())
        s.actions.forgetServer(sAsk) {}
        assertEquals(0, s.asked(), "signed out: a kept yes forgets nothing")
        s.crashes.none()
    }

    /** Attack: the question opened, or a kept yes acting, while a recovery kit, a device link or a comparison stands in front of Settings, or from the list. */
    @Test
    fun theQuestionActsOnlyWhileSettingsIsThePageDrawn() {
        val fronts = listOf<Pair<String, (SettingsServerBed) -> Unit>>(
            "a recovery kit" to { b -> b.m.run({ recovery.makeKit(FakeScenes.PASSWORD) }) },
            "a device link" to { b -> b.m.run({ devices.startDeviceLink() }) },
            "a comparison" to { b ->
                b.m.run({ contacts.openContacts() })
                b.seen()
                val row = assertNotNull(b.api.snapshot.account?.contacts?.contacts?.firstOrNull(), "the bed: a contact")
                b.m.run({ contacts.openCompare(row) })
            },
        )
        for ((what, front) in fronts) {
            // A question open when the page comes in front.
            val b = SettingsServerBed()
            b.openSettings()
            b.api.answer = PlainResult.DONE
            b.open()
            b.t += SettingsServerBed.HOLD
            val keptYes = b.row<IphoneRow.Press>(SettingsServerBed.YES)
            val ask = assertNotNull(b.actions.forgetServerAsked)
            front(b)
            b.seen()
            assertTrue(b.m.settingsOnShow(), "$what: the bed: Settings is still held")
            assertTrue(b.section().isEmpty(), "$what: in front: ${b.ids()}")
            keptYes.tap.press(emptyMap())
            b.actions.forgetServer(ask) {}
            b.t += SettingsServerBed.HOLD
            b.actions.forgetServer(ask) {}
            assertEquals(0, b.asked(), "$what: a kept yes forgets nothing")
            assertNull(b.actions.forgetServerAsked, "$what: no question stands")
            b.crashes.none()

            // The question asked for while the page stands in front.
            val c = SettingsServerBed()
            c.openSettings()
            c.api.answer = PlainResult.DONE
            val keptOpen = c.row<IphoneRow.Press>(SettingsServerBed.FORGET)
            front(c)
            c.seen()
            keptOpen.tap.press(emptyMap())
            c.actions.askToForgetServer(c.instance())
            c.seen()
            assertNull(c.actions.forgetServerAsked, "$what: the question cannot be opened")
            assertEquals(0, c.asked(), "$what: nothing forgotten")
            c.crashes.none()
        }

        // From the vault's list.
        val l = SettingsServerBed()
        assertFalse(l.m.settingsOnShow(), "the bed: the list")
        l.api.answer = PlainResult.DONE
        l.actions.askToForgetServer(l.instance())
        l.seen()
        assertNull(l.actions.forgetServerAsked, "the list: a direct call opens nothing")
        assertEquals(0, l.asked(), "the list: nothing forgotten")
        l.crashes.none()
    }

    /** Attack: the check's lines missing, out of order or look, or not before the yes. */
    @Test
    fun theChecksLinesStandBeforeTheYes() {
        val b = SettingsServerBed()
        val check = SettingsServerBed.confirming()
        b.api.useStandIn = true
        b.api.standIn = check
        b.api.answer = PlainResult.DONE
        b.openSettings()
        val inst = b.instance()
        b.open()
        val lines = listOfNotNull(check.restoredLine, check.countLine)
        assertEquals(2, lines.size, "the bed: two lines")
        val lineIds = lines.indices.map { SettingsServerBed.Q_LINE + (it + 1) }
        assertEquals(
            listOf(SettingsServerBed.Q_TITLE, SettingsServerBed.Q_NAME, SettingsServerBed.Q_ORIGIN) + lineIds + SettingsServerBed.YES + SettingsServerBed.CANCEL,
            b.forgetIds(), "the question's rows",
        )
        lines.forEachIndexed { i, line ->
            val row = b.line(lineIds[i])
            assertEquals(IphoneText.of(line).shown(), row.text.shown(), "line ${i + 1}")
            assertEquals(IphoneLineLook.ERROR, row.look, "line ${i + 1}: the error look")
        }
        assertEquals(inst.label.name.ifEmpty { inst.label.origin }, b.line(SettingsServerBed.Q_NAME).text.shown(), "the name, else the address")
        assertEquals(IphonePressStyle.DANGER, b.row<IphoneRow.Press>(SettingsServerBed.YES).style, "the yes as elsewhere")
        b.t += SettingsServerBed.HOLD
        b.press(SettingsServerBed.YES)
        assertSame(check, b.api.confirmed.single(), "that check confirmed once")
        assertTrue(b.api.plain.isEmpty(), "not the plain road")
        b.crashes.none()
    }

    /** The Settings page's own Back press, tapped with no snapshot handed after it, as the Swift side hands none. */
    private fun backUnseen(b: SettingsServerBed) {
        assertIs<IphoneRow.Back>(b.all().single { it.id == SettingsServerBed.BACK }).tap.press(emptyMap())
    }

    /** The list's Settings press, tapped with no snapshot handed after it. */
    private fun settingsUnseen(b: SettingsServerBed) {
        b.press(SettingsServerBed.SETTINGS)
    }

    /**
     * A question open in Settings, its hold spent; [away] leaves Settings and [again] brings it back, with no snapshot
     * handed between: no question stands after [away], Settings again draws the closed press, and the yes kept from before
     * forgets nothing, pressed or called.
     */
    private fun awayAndBackForgetsNothing(what: String, away: (SettingsServerBed) -> Unit, again: (SettingsServerBed) -> Unit, prepare: (SettingsServerBed) -> Unit = {}) {
        val b = SettingsServerBed()
        prepare(b)
        b.seen()
        b.openSettings()
        b.api.answer = PlainResult.DONE
        b.open()
        b.t += SettingsServerBed.HOLD
        val keptYes = b.row<IphoneRow.Press>(SettingsServerBed.YES)
        val ask = assertNotNull(b.actions.forgetServerAsked)
        away(b)
        assertNull(b.actions.forgetServerAsked, "$what: no question stands")
        b.t += 10 * SettingsServerBed.HOLD
        again(b)
        assertTrue(b.m.settingsOnShow(), "$what: the bed: Settings again")
        assertNull(b.actions.forgetServerAsked, "$what: Settings again: no question")
        assertEquals(listOf(SettingsServerBed.FORGET), b.forgetIds(), "$what: Settings again: the closed press")
        keptYes.tap.press(emptyMap())
        b.actions.forgetServer(ask) {}
        assertEquals(0, b.asked(), "$what: a kept yes forgets nothing")
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "$what: still open")
        b.crashes.none()
    }

    /** Attack: Back leaves the question standing undrawn, and Settings again draws it with its hold spent. */
    @Test
    fun backThenSettingsAgainWithNoSnapshotBetweenClosesTheQuestion() {
        awayAndBackForgetsNothing("Back", { b -> backUnseen(b) }, { b -> settingsUnseen(b) })
    }

    /** Attack: a page of the model's own drawn over Settings leaves the question standing undrawn under it. */
    @Test
    fun aPageOverSettingsWithNoSnapshotBetweenClosesTheQuestion() {
        awayAndBackForgetsNothing(
            "an item's page",
            { b ->
                b.actions.openItem(assertNotNull(b.m.contentState.value).items.first().itemId)
                assertNotNull(b.m.itemOnShow.value, "the bed: the item's page")
            },
            { b -> b.actions.closeItem() },
            { b ->
                val saved = runBlocking { b.fakeContent().saveLogin(null, LoginInput("kept", "me", "", listOf("https://kept.test"), "", "", false), null) }
                assertEquals(ActionResult.Ok, saved, "the bed: an item, sent")
            },
        )
        awayAndBackForgetsNothing(
            "the Trash",
            { b ->
                b.actions.openTrash {}
                assertNotNull(b.m.contentState.value?.trash, "the bed: the Trash")
            },
            { b -> b.actions.closeTrash() },
        )
    }

    /** Attack: a new content lands under Settings and the question comes back over it with its hold spent. */
    @Test
    fun aNewContentUnderSettingsClosesTheQuestion() {
        val b = SettingsServerBed(wrap = true)
        b.openSettings()
        b.api.answer = PlainResult.DONE
        b.open()
        b.t += SettingsServerBed.HOLD
        val keptYes = b.row<IphoneRow.Press>(SettingsServerBed.YES)
        val ask = assertNotNull(b.actions.forgetServerAsked)
        b.api.newContent()
        b.seen()
        assertFalse(b.m.settingsOnShow(), "the bed: Settings went with the content")
        assertNull(b.actions.forgetServerAsked, "no question stands")
        settingsUnseen(b)
        assertTrue(b.m.settingsOnShow(), "the bed: Settings again")
        assertNull(b.actions.forgetServerAsked, "Settings again: no question")
        assertEquals(listOf(SettingsServerBed.FORGET), b.forgetIds(), "Settings again: the closed press")
        b.t += 10 * SettingsServerBed.HOLD
        keptYes.tap.press(emptyMap())
        b.actions.forgetServer(ask) {}
        assertEquals(0, b.asked(), "a kept yes forgets nothing")
        b.crashes.none()
    }

    /** Attack: Settings' own Backup press leaves the question standing under the export where no snapshot follows. */
    @Test
    fun settingsOwnBackupPressClosesTheQuestionByItself() {
        val b = SettingsServerBed(still = true)
        b.openSettings()
        b.api.answer = PlainResult.DONE
        b.open()
        b.t += SettingsServerBed.HOLD
        val keptYes = b.row<IphoneRow.Press>(SettingsServerBed.YES)
        val ask = assertNotNull(b.actions.forgetServerAsked)
        b.press(IphoneVaultRows.SETTINGS_BACKUP_BACKUP)
        assertNotNull(b.m.contentState.value?.exporting, "the bed: the export")
        assertNull(b.actions.forgetServerAsked, "no question under the export")
        keptYes.tap.press(emptyMap())
        b.actions.forgetServer(ask) {}
        assertEquals(0, b.asked(), "a kept yes forgets nothing")
        b.actions.closeExport()
        assertTrue(b.m.settingsOnShow(), "the bed: Settings again")
        assertEquals(listOf(SettingsServerBed.FORGET), b.forgetIds(), "Settings again: the closed press")
        b.crashes.none()
    }

    /** Attack: a backup offered leaves no way to forget, no press to the backup, or the question standing over the export. */
    @Test
    fun aBackupOfferedInSettingsDrawsItsPressAndKeepsTheYes() {
        val o = SettingsServerBed()
        o.fakeContent().stopAtJump()
        o.seen()
        o.openSettings()
        o.open()
        val offer = assertNotNull(o.actions.forgetServerAsked?.check, "the bed: a check")
        assertTrue(offer.backupOffered, "the bed: a backup offered")
        val lines = listOfNotNull(offer.restoredLine, offer.countLine).indices.map { SettingsServerBed.Q_LINE + (it + 1) }
        assertTrue(lines.isNotEmpty(), "the bed: a line")
        assertEquals(
            listOf(SettingsServerBed.Q_TITLE, SettingsServerBed.Q_NAME, SettingsServerBed.Q_ORIGIN, lines.first(), SettingsServerBed.Q_BACKUP) +
                lines.drop(1) + SettingsServerBed.YES + SettingsServerBed.CANCEL,
            o.forgetIds(), "the backup's press under the first line, and the yes",
        )
        val backup = o.row<IphoneRow.Press>(SettingsServerBed.Q_BACKUP)
        assertEquals(IphonePlaceholder.EXPORT_BACKUP, ph(backup.label, "the backup's press").placeholder, "Android's own words for it")
        assertTrue(backup.enabled, "enabled")
        backup.tap.press(emptyMap())
        o.seen()
        assertNotNull(o.m.contentState.value?.exporting, "the export's page, as Settings' own Backup opens it")
        assertNull(o.actions.forgetServerAsked, "no question stands over it")
        assertEquals(0, o.asked(), "the backup forgets nothing")
        o.crashes.none()

        val y = SettingsServerBed()
        y.fakeContent().stopAtJump()
        y.seen()
        y.openSettings()
        y.api.answer = PlainResult.DONE
        y.open()
        val check = assertNotNull(y.actions.forgetServerAsked?.check)
        y.press(SettingsServerBed.YES)
        assertEquals(0, y.asked(), "before the hold: nothing")
        y.t += SettingsServerBed.HOLD
        val yes = y.row<IphoneRow.Press>(SettingsServerBed.YES)
        yes.tap.press(emptyMap())
        yes.tap.press(emptyMap())
        y.seen()
        assertSame(check, y.api.confirmed.single(), "that check confirmed once")
        assertTrue(y.api.plain.isEmpty(), "not the plain road")
        y.crashes.none()
    }

    /** Attack: the backup's press or a yes reaching the lock screen or the changed-server screen. */
    @Test
    fun aBackupOfferedElsewhereLeavesTheRowsAsTheyWere() {
        val offer = ForgetServerCheck("https://stopped.example", true, 3, true)
        assertTrue(offer.backupOffered, "the bed: a backup offered")
        val shapes = listOf<Triple<String, FakeScene, String>>(
            Triple("the lock screen", FakeScene.LOCKED, "lock.forget."),
            Triple("the changed-server screen", FakeScene.SERVER_STOPPED, "serverChanged.forget."),
        )
        for ((what, scene, prefix) in shapes) {
            val b = SettingsServerBed(scene)
            b.seen()
            if (scene == FakeScene.LOCKED) {
                val s = b.faulty.snapshot
                val on = assertNotNull(s.instance, "$what: the bed: a server")
                b.over = AppSnapshot(AppPhase.LOCKED, null, assertNotNull(s.locked), null, InstanceSnapshot(on.label, InstanceCardState.Damaged(), on.details), s.oldData, false)
                b.seen()
            }
            b.api.useStandIn = true
            b.api.standIn = offer
            b.api.answer = PlainResult.DONE
            val rows = {
                if (scene == FakeScene.LOCKED) IphoneLockRows.locked(b.form, b.m, "case", { b.api.snapshot }, b.actions)
                else IphoneServerRows.serverChanged(b.form, "case", { b.api.snapshot }, b.actions)
            }
            b.all(rows()).filterIsInstance<IphoneRow.Press>().single { it.id == prefix + "forget" }.tap.press(emptyMap())
            assertNotNull(b.actions.forgetServerAsked, "$what: the bed: the question open")
            assertEquals(
                listOf("title", "name", "origin", "line.1", "line.2", "notDrawn", "cancel").map { prefix + it },
                b.ids(rows()).filter { it.startsWith(prefix) }, "$what: the rows as they were",
            )
            b.t += 10 * SettingsServerBed.HOLD
            b.all(rows()).filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(prefix) && it.id != prefix + "cancel" }.forEach { it.tap.press(emptyMap()) }
            b.actions.forgetServer(assertNotNull(b.actions.forgetServerAsked)) {}
            assertEquals(0, b.asked(), "$what: nothing forgotten")
            b.crashes.none()
        }
    }

    /** Attack: the question's presses enabled, or a direct call acting, while the content is busy. */
    @Test
    fun theQuestionsPressesWaitForTheContent() {
        val b = SettingsServerBed(wrap = true)
        b.openSettings()
        b.api.answer = PlainResult.DONE
        b.open()
        b.t += SettingsServerBed.HOLD
        val ask = assertNotNull(b.actions.forgetServerAsked)
        b.api.contentBusy = true
        b.seen()
        assertTrue(b.m.settingsOnShow(), "the bed: Settings still")
        assertFalse(b.api.snapshot.busy, "the bed: the engine free")
        assertSame(ask, b.actions.forgetServerAsked, "the bed: the question stands")
        val presses = b.all().filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(SettingsServerBed.F) }
        assertTrue(SettingsServerBed.YES in presses.map { it.id }, "the bed: the yes drawn: ${presses.map { it.id }}")
        assertTrue(presses.none { it.enabled }, "content busy: no press of the question enabled")
        b.actions.forgetServer(ask) {}
        assertEquals(0, b.asked(), "content busy: a direct yes forgets nothing")
        b.api.contentBusy = false
        b.seen()
        b.actions.forgetServer(assertNotNull(b.actions.forgetServerAsked)) {}
        assertEquals(1, b.asked(), "the content free: the yes forgets once")
        b.crashes.none()

        // The closed press, the content busy: drawn off, and a direct ask opens nothing.
        val c = SettingsServerBed(wrap = true)
        c.openSettings()
        c.api.contentBusy = true
        c.seen()
        assertFalse(c.row<IphoneRow.Press>(SettingsServerBed.FORGET).enabled, "content busy: the closed press drawn off")
        c.actions.askToForgetServer(c.instance())
        assertNull(c.actions.forgetServerAsked, "content busy: a direct ask opens nothing")
        c.crashes.none()
    }

    /**
     * Attack: a change waiting on a healthy copy forgotten with no question, or its count line missing. The vault is open in
     * Settings, so the line over the backup file and its press come first.
     */
    @Test
    fun aChangeWaitingInSettingsIsAskedAboutWithItsCount() {
        val b = SettingsServerBed()
        b.faulty.fake.offlineSave("waiting")
        b.seen()
        b.openSettings()
        val inst = b.instance()
        assertTrue(inst.card !is InstanceCardState.Stopped && inst.card !is InstanceCardState.Damaged, "the bed: a healthy card")
        b.open()
        val check = assertNotNull(b.actions.forgetServerAsked?.check, "a check")
        assertTrue(check.needsConfirmation, "the forgetting asks")
        assertFalse(check.restoredStop, "the bed: not stopped")
        assertEquals(1, check.unsentChanges, "one change waiting")
        val count = assertNotNull(check.countLine, "the count line")
        assertTrue(check.backupOffered, "the vault is open: the backup file is offered")
        val first = assertNotNull(check.restoredLine, "the line over the backup file")
        assertEquals("FORGET_UNSENT_KEEP_BACKUP", first.key.name)
        assertEquals(
            listOf(
                SettingsServerBed.Q_TITLE, SettingsServerBed.Q_NAME, SettingsServerBed.Q_ORIGIN, SettingsServerBed.Q_LINE + 1,
                SettingsServerBed.Q_BACKUP, SettingsServerBed.Q_LINE + 2, SettingsServerBed.YES, SettingsServerBed.CANCEL,
            ),
            b.forgetIds(), "the question's rows",
        )
        assertEquals(IphoneText.of(first).shown(), b.line(SettingsServerBed.Q_LINE + 1).text.shown(), "its line drawn first")
        assertEquals(IphoneText.of(count).shown(), b.line(SettingsServerBed.Q_LINE + 2).text.shown(), "the count line drawn")
        b.t += SettingsServerBed.HOLD
        val yes = b.row<IphoneRow.Press>(SettingsServerBed.YES)
        yes.tap.press(emptyMap())
        yes.tap.press(emptyMap())
        b.seen()
        assertSame(check, b.api.confirmed.single(), "that check confirmed once")
        assertTrue(b.api.plain.isEmpty(), "not the plain road")
        assertEquals(AppPhase.ENTRY, b.api.snapshot.phase, "the server forgotten: the first screen")
        b.crashes.none()
    }

    /**
     * Another account's copy held at this server is stopped and this account's is not, its vault open in Settings with
     * a change waiting: the forgetting deletes that change too, so the line over the backup file, the backup press under
     * it, the line that the count cannot be told, and the yes.
     */
    @Test
    fun anotherAccountsStoppedCopyInSettingsOffersTheBackupOfTheOpenVault() {
        val b = SettingsServerBed()
        b.faulty.fake.offlineSave("waiting")
        b.faulty.fake.script.anotherAccountStoppedAtServer = true
        b.seen()
        b.openSettings()
        b.open()
        val check = assertNotNull(b.actions.forgetServerAsked?.check, "a check")
        assertTrue(check.restoredStop, "the other account's copy is stopped")
        assertNull(check.unsentChanges, "cannot be told")
        assertTrue(check.backupOffered, "this account's vault is open: the backup file is offered")
        val first = assertNotNull(check.restoredLine, "the line over the backup file")
        assertEquals("FORGET_UNSENT_KEEP_BACKUP", first.key.name)
        assertEquals("FORGET_SERVER_UNSENT_UNKNOWN", check.countLine?.key?.name)
        assertEquals(
            listOf(
                SettingsServerBed.Q_TITLE, SettingsServerBed.Q_NAME, SettingsServerBed.Q_ORIGIN, SettingsServerBed.Q_LINE + 1,
                SettingsServerBed.Q_BACKUP, SettingsServerBed.Q_LINE + 2, SettingsServerBed.YES, SettingsServerBed.CANCEL,
            ),
            b.forgetIds(), "the question's rows",
        )
        assertEquals(IphoneText.of(first).shown(), b.line(SettingsServerBed.Q_LINE + 1).text.shown(), "its line drawn first")
        b.crashes.none()
    }

    /** Attack: the lock screen's forget under a damaged card acting with no question, or without the line that it cannot count. */
    @Test
    fun theLockScreensForgetAsksWhereItCannotCount() {
        val b = SettingsServerBed()
        b.seen()
        b.lock()
        b.faulty.fake.script.pinRecordDamaged(null)
        b.seen()
        assertEquals(AppPhase.LOCKED, b.api.snapshot.phase, "the bed: locked")
        assertIs<InstanceCardState.Damaged>(b.instance().card, "the bed: the record damaged")
        val rows = { IphoneLockRows.locked(b.form, b.m, "case", { b.api.snapshot }, b.actions) }
        b.all(rows()).filterIsInstance<IphoneRow.Press>().single { it.id == "lock.forget.forget" }.tap.press(emptyMap())
        val check = assertNotNull(b.actions.forgetServerAsked?.check, "a check")
        assertTrue(check.needsConfirmation, "the forgetting asks")
        assertNull(check.unsentChanges, "it cannot count")
        val line = assertNotNull(check.countLine, "the cannot-tell line")
        assertEquals(
            listOf("title", "name", "origin", "line.1", "yes", "cancel").map { "lock.forget.$it" },
            b.ids(rows()).filter { it.startsWith("lock.forget.") }, "the question's rows",
        )
        val drawn = assertIs<IphoneRow.Line>(b.all(rows()).single { it.id == "lock.forget.line.1" })
        assertEquals(IphoneText.of(line).shown(), drawn.text.shown(), "the line drawn")
        b.t += SettingsServerBed.HOLD
        val yes = assertIs<IphoneRow.Press>(b.all(rows()).single { it.id == "lock.forget.yes" })
        yes.tap.press(emptyMap())
        yes.tap.press(emptyMap())
        b.seen()
        assertSame(check, b.api.confirmed.single(), "that check confirmed once")
        assertTrue(b.api.plain.isEmpty(), "not the plain road")
        b.crashes.none()
    }

    /** Attack: a refusal not said, said elsewhere than above the page on show, or a late answer said after a lock. */
    @Test
    fun aRefusalIsSaidAndALateAnswerAfterALockSaysNothing() {
        val b = SettingsServerBed()
        b.openSettings()
        b.api.answer = PlainResult.FAILED
        b.open()
        b.t += SettingsServerBed.HOLD
        b.press(SettingsServerBed.YES)
        b.seen()
        assertEquals(1, b.api.plain.size, "the bed: asked")
        val said = assertNotNull(b.m.saidOn(b.api.snapshot), "the refusal said")
        assertEquals(b.m.placeOf(b.api.snapshot), said.place, "above the screen on show")
        assertNull(said.words.own, "the engine's answer, not a line of the model's own")
        b.crashes.none()

        val l = SettingsServerBed()
        l.openSettings()
        val hold = CompletableDeferred<PlainResult>()
        l.api.hold = hold
        l.open()
        l.t += SettingsServerBed.HOLD
        l.press(SettingsServerBed.YES)
        assertEquals(1, l.api.plain.size, "the bed: asked and held")
        l.lock()
        hold.complete(PlainResult.FAILED)
        l.seen()
        assertNull(l.m.saidOn(l.api.snapshot), "a late answer after a lock: nothing said")
        assertEquals(AppPhase.LOCKED, l.api.snapshot.phase, "still locked")
        l.crashes.none()
    }
}
