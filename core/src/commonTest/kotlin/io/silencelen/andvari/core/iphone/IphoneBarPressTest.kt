package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Where a press stands: the plain vault list puts its Settings in the top bar at the leading edge and its Lock at the
 * trailing edge, each with its system symbol; every other press of every page stands in the page's rows, with no symbol
 * but where one leads its words there: the presses that open Settings' cards and the first screen's three choices.
 */
class IphoneBarPressTest {
    /** The fake, whose snapshot can say busy, whose content can say busy, and which can hand no content at all. */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var stateBusy = false
        var noContent = false
        private var wrapped: Wrapped? = null

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState get() = if (stateBusy) busyContentState(inner.state) else inner.state
        }

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                return if (busy) AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true) else s
            }

        override val content: VaultContent?
            get() {
                if (noContent) return null
                val c = fake.content ?: return null
                if (!stateBusy) return c
                val w = wrapped
                return if (w != null && w.inner === c) w else Wrapped(c).also { wrapped = it }
            }
    }

    private class Bed(scene: FakeScene = FakeScene.VAULTS) {
        val crashes = Crashes()
        val api = Api(fake(scene))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun presses(list: IphoneRowList = screens.rows): List<IphoneRow.Press> = all(list).filterIsInstance<IphoneRow.Press>()
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs<IphoneRow.Press>(all(list).single { it.id == id }, id)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        /** The page's tab [part] (passwords, duplicates or checked) chosen as a press of its segment chooses it: only that part is drawn. */
        fun tab(part: String) {
            assertIs<IphoneRow.Pick>(all().single { it.id == "vault.health.tabs.$part" }, part).tap.press(emptyMap())
            seen()
            assertTrue(assertIs<IphoneRow.Pick>(all().single { it.id == "vault.health.tabs.$part" }, part).chosen, "the bed: the $part tab is chosen after its press")
        }

        fun fakeContent(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")

        /** The list built over this snapshot said busy by the engine. */
        fun busyList(): IphoneRowList {
            api.busy = true
            val s = api.snapshot
            api.busy = false
            return IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, screens.actions) { it }
        }

        fun seedItem(): String {
            fakeContent().seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
            seen()
            return fakeContent().state.items.single().itemId
        }

        /** Quick unlock can be had and is off, and the engine asks in front: the list's first row is a question. */
        fun asking() {
            api.fake.script.biometricAvailable = true
            api.fake.script.quickUnlock = false
            assertNotNull(api.fake.sessionServer).offlineCacheAllowed = true
            api.fake.script.quickAskInFront = true
            api.fake.publish()
            seen()
        }
    }

    private companion object {
        const val SETTINGS = "vault.settings"
        const val LOCK = "vault.lock"
        const val SETTINGS_LOCK = "vault.settings.lock"
        const val SIGN_OUT = "vault.settings.signOut"
        const val SEARCH = "vault.search"
        const val NEW = "vault.new"
        const val SORT_FILTER = "vault.sortFilter"
        val NEW_ITEMS = listOf("login", "card", "note").map { "$NEW.$it" }

        /**
         * The presses of Settings' first section, those that open Settings' cards, the export of an encrypted backup and
         * the press that opens the phone's AutoFill settings, each with the symbol that leads its words in the rows.
         */
        val SETTINGS_SYMBOLS = mapOf(
            IphoneVaultRows.SETTINGS_PAGES_SHARING to IphoneVaultRows.SYMBOL_PAGES_SHARING,
            IphoneVaultRows.SETTINGS_PAGES_HEALTH to IphoneVaultRows.SYMBOL_PAGES_HEALTH,
            IphoneVaultRows.SETTINGS_PAGES_TRASH to IphoneVaultRows.SYMBOL_PAGES_TRASH,
            IphoneVaultRows.SETTINGS_PAGES_IMPORT to IphoneVaultRows.SYMBOL_PAGES_IMPORT,
            IphonePassChangeRows.OPEN to IphonePassChangeRows.SYMBOL_OPEN,
            IphoneTwoStepRows.OPEN to IphoneTwoStepRows.SYMBOL_OPEN,
            IphoneDevicesRows.OPEN to IphoneDevicesRows.SYMBOL_OPEN,
            IphoneRecoveryRows.OPEN to IphoneRecoveryRows.SYMBOL_OPEN,
            IphoneVaultRows.SETTINGS_BACKUP_BACKUP to IphoneVaultRows.SYMBOL_EXPORT_BACKUP,
            IphoneAutofillRows.OPEN to IphoneAutofillRows.SYMBOL_OPEN,
        )

        /** The first screen's three choices, each with the symbol that leads its words in the rows. */
        val FIRST_SYMBOLS = mapOf(
            "firstRun.invite" to IphoneEntryRows.SYMBOL_INVITE,
            "firstRun.createAccount" to IphoneEntryRows.SYMBOL_CREATE_ACCOUNT,
            "firstRun.ownServer" to IphoneEntryRows.SYMBOL_OWN_SERVER,
        )
    }

    private fun ph(text: IphoneText, what: String): IphoneText.Ph = assertIs<IphoneText.Ph>(text, what)

    /**
     * Every press in [presses] but those of [except] stands in the page's rows, with the symbol [symbols] names for its id
     * leading its words, and with no symbol where [symbols] names none.
     */
    private fun allInRows(presses: List<IphoneRow.Press>, what: String, except: Set<String> = emptySet(), symbols: Map<String, String> = emptyMap()) {
        val checked = presses.filter { it.id !in except }
        assertTrue(checked.isNotEmpty(), "$what: the bed draws presses")
        for (p in checked) {
            assertEquals(IphonePressPlace.LIST, p.place, "$what: ${p.id} stands in the rows")
            assertEquals(symbols[p.id], p.symbol, "$what: ${p.id}'s symbol")
        }
    }

    /** Attack: Settings or Lock of the plain list left in the rows, in the wrong edge, with a wrong or no symbol, twice, or changed otherwise. */
    @Test
    fun theListsSettingsAndLockStandInTheBarWithTheirSymbols() {
        val b = Bed()
        b.seedItem()
        val ids = b.ids()
        assertEquals(1, ids.count { it == SETTINGS }, "Settings once: $ids")
        assertEquals(1, ids.count { it == LOCK }, "Lock once: $ids")
        assertEquals(ids.indexOf(LOCK) - 1, ids.indexOf(SETTINGS), "where they stood in the rows: $ids")

        val settings = b.press(SETTINGS)
        assertEquals(IphonePressPlace.BAR_LEADING, settings.place)
        assertEquals("gearshape", settings.symbol)
        assertEquals(IphoneVaultRows.SYMBOL_SETTINGS, settings.symbol)
        assertEquals(IphonePressStyle.QUIET, settings.style)
        assertEquals(IphonePlaceholder.SETTINGS, ph(settings.label, "Settings").placeholder)
        assertNull(settings.under, "Settings: no line under it")
        assertTrue(settings.sends.isEmpty() && settings.mayBeEmpty.isEmpty(), "Settings sends nothing")

        val lock = b.press(LOCK)
        assertEquals(IphonePressPlace.BAR_TRAILING, lock.place)
        assertEquals("lock", lock.symbol)
        assertEquals(IphoneVaultRows.SYMBOL_LOCK, lock.symbol)
        assertEquals(IphonePressStyle.SECOND, lock.style)
        assertEquals(IphonePlaceholder.LOCK, ph(lock.label, "Lock").placeholder)
        assertNull(lock.under, "Lock: no line under it")
        assertTrue(lock.sends.isEmpty() && lock.mayBeEmpty.isEmpty(), "Lock sends nothing")
        b.crashes.none()
    }

    /** Attack: the bar's presses enabled otherwise than before, or a tap that no longer opens Settings or locks. */
    @Test
    fun theBarsPressesKeepTheirEnabledRulesAndTheirTaps() {
        val b = Bed()
        assertTrue(b.press(SETTINGS).enabled, "free: Settings enabled")
        assertTrue(b.press(LOCK).enabled, "free: Lock enabled")
        val busy = b.busyList()
        assertFalse(b.press(SETTINGS, busy).enabled, "engine busy: Settings not enabled")
        assertFalse(b.press(LOCK, busy).enabled, "engine busy: Lock not enabled")
        assertEquals(IphonePressPlace.BAR_LEADING, b.press(SETTINGS, busy).place, "busy: still in the bar")
        assertEquals(IphonePressPlace.BAR_TRAILING, b.press(LOCK, busy).place, "busy: still in the bar")

        b.api.stateBusy = true
        b.seen()
        assertTrue(assertNotNull(b.m.content.value).state.busy, "the bed: the content busy")
        assertFalse(b.press(SETTINGS).enabled, "content busy: Settings not enabled")
        assertTrue(b.press(LOCK).enabled, "content busy: Lock still enabled")
        b.api.stateBusy = false
        b.seen()

        b.tap(SETTINGS)
        assertTrue(b.m.settingsOnShow(), "Settings opens its page")

        val c = Bed()
        c.tap(LOCK)
        assertEquals(AppPhase.LOCKED, c.api.snapshot.phase, "Lock locks")
        b.crashes.none()
        c.crashes.none()
    }

    /** Attack: a Settings drawn before the content stands, or the Lock of that list left in the rows. */
    @Test
    fun beforeTheContentStandsOnlyTheLockStandsInTheBar() {
        val b = Bed()
        b.api.noContent = true
        b.seen()
        assertNull(b.m.content.value, "the bed: no content handed")
        val ids = b.ids()
        assertTrue(SEARCH in ids, "the bed: the list: $ids")
        assertFalse(ids.any { it == SETTINGS }, "no Settings: $ids")
        val lock = b.press(LOCK)
        assertEquals(IphonePressPlace.BAR_TRAILING, lock.place)
        assertEquals(IphoneVaultRows.SYMBOL_LOCK, lock.symbol)
        assertNull(lock.under)
        // Any other press drawn before the content stands keeps to the rows (none may stand at all).
        for (p in b.presses().filter { it.id != LOCK }) {
            assertEquals(IphonePressPlace.LIST, p.place, p.id)
            assertNull(p.symbol, p.id)
        }
        b.crashes.none()
    }

    /**
     * Attack: another press of the list moved into the bar or given a symbol, also while a filter or a question stands.
     * The plain list draws no press of its own beside the bar's (Settings' first section holds its pages' presses), so
     * any other press drawn there fails too.
     */
    @Test
    fun everyOtherPressOfTheListStandsInTheRows() {
        val bar = setOf(SETTINGS, LOCK, NEW, SORT_FILTER, IphoneVaultRows.SYNC_NOW) + NEW_ITEMS
        val b = Bed()
        b.seedItem()
        assertEquals(emptyList(), b.presses().map { it.id }.filter { it !in bar }, "the list: no press but the bar's")

        b.screens.actions.chooseListKind("note")
        b.seen()
        assertEquals("note", b.m.listKind, "the bed: a filter")
        assertEquals(emptyList(), b.presses().map { it.id }.filter { it !in bar }, "a filter: no press but the bar's")

        val c = Bed()
        c.asking()
        val ask = assertIs<IphoneRow.Ask>(c.all().single { it.id == IphoneVaultRows.QUICK_FRONT }, "the bed: the question")
        for (p in listOf(ask.yes, ask.no)) {
            assertEquals(IphonePressPlace.LIST, p.place, p.id)
            assertNull(p.symbol, p.id)
        }
        allInRows(c.presses(), "under the question", bar)
        assertEquals(IphonePressPlace.BAR_LEADING, c.press(SETTINGS).place, "the bar's stay in the bar")
        assertEquals(IphonePressPlace.BAR_TRAILING, c.press(LOCK).place, "the bar's stay in the bar")
        b.crashes.none()
        c.crashes.none()
    }

    /** Attack: a page that stands in place of the list drawing a press in the bar, its own Lock above all. */
    @Test
    fun everyPressOfThePagesThatReplaceTheListStandsInTheRows() {
        val b = Bed()
        b.tap(SETTINGS)
        assertTrue(b.m.settingsOnShow(), "the bed: Settings")
        assertTrue(SETTINGS_LOCK in b.ids(), "the page's own Lock: ${b.ids()}")
        assertFalse(LOCK in b.ids(), "not the list's Lock: ${b.ids()}")
        allInRows(b.presses(), "Settings", symbols = SETTINGS_SYMBOLS)
        b.tap(SIGN_OUT)
        assertTrue(b.all().any { it is IphoneRow.Ask }, "the bed: the sign-out question")
        allInRows(b.presses(), "Settings, asking", symbols = SETTINGS_SYMBOLS)

        val c = Bed()
        val id = c.seedItem()
        c.crashes.scope.launch { c.fakeContent().deleteItem(id) }
        c.seen()
        c.screens.actions.openTrash {}
        c.seen()
        assertNotNull(c.m.contentState.value?.trash, "the bed: the Trash")
        assertTrue(LOCK in c.ids(), "the Trash's Lock: ${c.ids()}")
        allInRows(c.presses(), "the Trash")

        val d = Bed()
        d.seedItem()
        d.screens.actions.openHealth()
        d.seen()
        assertTrue(d.m.healthOnShow(), "the bed: Password health")
        assertFalse(SEARCH in d.ids(), "the bed: the page, not the list: ${d.ids()}")
        // The page draws one part at a time under its tabs: the sweep of its presses runs under each of the three.
        for (part in listOf("passwords", "duplicates", "checked")) {
            d.tab(part)
            allInRows(d.presses(), "Password health $part")
        }

        val e = Bed()
        e.screens.actions.openSharing()
        e.seen()
        assertTrue(e.m.sharingOnShow(), "the bed: Sharing")
        assertFalse(SEARCH in e.ids(), "the bed: the page, not the list: ${e.ids()}")
        allInRows(e.presses(), "Sharing")
        b.crashes.none()
        c.crashes.none()
        d.crashes.none()
        e.crashes.none()
    }

    /** Attack: a press of the screens before the vault drawn in the bar. */
    @Test
    fun everyPressOfTheScreensBeforeTheVaultStandsInTheRows() {
        val b = Bed(FakeScene.LOCKED)
        assertEquals(AppPhase.LOCKED, b.api.snapshot.phase, "the bed: locked")
        allInRows(b.presses(), "the lock screen")

        val c = Bed(FakeScene.FIRST_RUN)
        assertEquals(AppPhase.ENTRY, c.api.snapshot.phase, "the bed: signed out")
        allInRows(c.presses(), "the first screen", symbols = FIRST_SYMBOLS)
        b.crashes.none()
        c.crashes.none()
    }

    /** Attack: a press built for the bar that says it stands in the rows. */
    @Test
    fun theBarsBuilderRefusesThePlaceList() {
        val b = Bed()
        val form = IphoneForm(b.m, null, {}, {})
        assertFailsWith<IllegalArgumentException> {
            form.barPress("case.bar", IphoneText.Plain("Case"), IphonePressStyle.QUIET, true, IphonePressPlace.LIST, "lock") { _, run -> run.done() }
        }
        val leading = form.barPress("case.leading", IphoneText.Plain("Case"), IphonePressStyle.QUIET, true, IphonePressPlace.BAR_LEADING, "gearshape") { _, run -> run.done() }
        assertEquals(IphonePressPlace.BAR_LEADING, leading.place)
        assertEquals("gearshape", leading.symbol)
        assertNull(leading.under)
        assertTrue(leading.sends.isEmpty() && leading.mayBeEmpty.isEmpty())
        assertFalse(leading.busy)
        b.crashes.none()
    }

    /** The one bar press [make] builds, drawn alone by a list read of [key] over the gallery's form: a tap is offered only so. */
    private fun barListed(b: RowsBed, key: String, make: () -> IphoneRow.Press): IphoneRow.Press {
        var made: IphoneRow.Press? = null
        b.form.list(key, false, false, false) { listOf(make().also { made = it }) }
        return assertNotNull(made)
    }

    /** Attack: a press in the bar that is not enabled, or one that is busy, runs all the same. */
    @Test
    fun aTapOnABarPressThatIsNotEnabledOrBusyRunsNothing() {
        val b = RowsBed()
        val runs = ArrayList<IphoneRun>()
        val off = barListed(b, "bar:off") {
            b.form.barPress("case.off", IphoneText.Plain("Off"), IphonePressStyle.QUIET, false, IphonePressPlace.BAR_TRAILING, "moon") { _, run -> runs += run }
        }
        assertFalse(off.enabled, "the bed: not enabled")
        off.tap.press(emptyMap())
        assertTrue(runs.isEmpty(), "a press in the bar that is not enabled runs nothing")
        assertFalse(b.form.running("case.off"))

        val make = {
            b.form.barPress("case.slow", IphoneText.Plain("Slow"), IphonePressStyle.QUIET, true, IphonePressPlace.BAR_LEADING, "star") { _, run -> runs += run }
        }
        val first = barListed(b, "bar:slow", make)
        assertFalse(first.busy, "the bed: not busy before its tap")
        first.tap.press(emptyMap())
        assertEquals(1, runs.size, "the bed: the enabled press runs")
        val busy = barListed(b, "bar:slow", make)
        assertTrue(busy.busy, "busy while its run is in flight")
        assertEquals(IphonePressPlace.BAR_LEADING, busy.place, "busy: still in the bar")
        busy.tap.press(emptyMap())
        first.tap.press(emptyMap())
        assertEquals(1, runs.size, "a busy press in the bar runs nothing")
        runs[0].done()
        barListed(b, "bar:slow", make).tap.press(emptyMap())
        assertEquals(2, runs.size, "after its answer it runs again")
        b.crashes.none()
    }

    /** Attack: a press built for the bar with no symbol, which would stand there as an empty picture. */
    @Test
    fun theBarsBuilderRefusesAnEmptySymbol() {
        val b = RowsBed()
        for (place in listOf(IphonePressPlace.BAR_LEADING, IphonePressPlace.BAR_TRAILING)) {
            val refused = assertFailsWith<IllegalArgumentException>(place.name) {
                b.form.barPress("case.empty", IphoneText.Plain("Case"), IphonePressStyle.QUIET, true, place, "") { _, run -> run.done() }
            }
            assertEquals("a press in the bar has a symbol", refused.message, place.name)
        }
        assertFalse(b.form.running("case.empty"))
        b.crashes.none()
    }
}
