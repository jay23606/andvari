package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.ItemHealthLine
import io.silencelen.andvari.core.app.content.LoginAgeLine
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.Staleness
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A login's health on its own page on the iPhone, in a section of its own under the fields: its strength, the other
 * logins that use the same password, its breaches once known, and when it was last used; read from what the device
 * holds, once per drawing, and never for another kind of item or while an editor stands on the page.
 */
class IphoneItemHealthTest {
    /** The fake, its content answering the health reads with the maps chosen here (the engine's where none is), counting each read. */
    private class Health(val fake: FakeAppApi) : AppApi by fake {
        var health: Map<String, ItemHealthLine>? = null
        var ages: Map<String, LoginAgeLine>? = null
        var healthAsked = 0
        var agesAsked = 0
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override fun itemHealth(): Map<String, ItemHealthLine> {
                healthAsked++
                return health ?: inner.itemHealth()
            }

            override fun loginAges(): Map<String, LoginAgeLine> {
                agesAsked++
                return ages ?: inner.loginAges()
            }
        }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }
    }

    private class Bed(scene: FakeScene = FakeScene.VAULTS) {
        val crashes = Crashes()
        val api = Health(fake(scene))
        val m: IphoneTrustModel = model(api, crashes, HandClock(1_000L).read)
        val screens = IphoneScreens(m, crashes.scope, {})
        val v = FakeVaultContent.PERSONAL_VAULT_ID
        var login = ""
        var card = ""
        var note = ""

        init {
            seen()
        }

        fun fake(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")
        fun seen() = m.onSnapshot(api.snapshot)

        fun seedThree() {
            val f = fake()
            login = f.seedLogin(v, "Bank", "h5-user", "h5-held-word", "https://h5.example")
            card = f.seedCard(v, "Visa", "4111111111111111", "07", "2031")
            note = f.seedNote(v, "Plans", "h5-note-text")
            seen()
        }

        fun rows(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = screens.rows): List<String> = rows(list).map { it.id }.filter { !it.startsWith("frame.") }

        fun open(item: String) {
            if (m.itemOnShow.value != null) screens.actions.closeItem()
            screens.actions.openItem(item)
            assertEquals(item, m.itemOnShow.value?.itemId, "the bed: the page of $item")
        }

        /** One drawing of the list on show, with how many times each health read was asked for it. */
        fun drawn(): Triple<List<IphoneRow>, Int, Int> {
            val h = api.healthAsked
            val a = api.agesAsked
            val rows = rows(screens.rows)
            return Triple(rows, api.healthAsked - h, api.agesAsked - a)
        }
    }

    private fun entry(id: String, weak: Boolean = false, reused: Int = 0, lastUsedAt: Long? = USED_AT, breaches: Long? = null) =
        ItemHealthLine(id, STRENGTH, weak, reused, lastUsedAt, breaches)

    private fun age(id: String, lastUsedAt: Long?) =
        LoginAgeLine(id, 1_000L, lastUsedAt, null, Staleness.StaleBucket.NEVER, false)

    private fun healthIds(rows: List<IphoneRow>): List<String> = rows.map { it.id }.filter { it.startsWith(ROOT) }

    private fun ph(row: IphoneRow): IphoneText.Ph = assertIs<IphoneText.Ph>(assertIs<IphoneRow.Line>(row).text)

    private fun line(rows: List<IphoneRow>, id: String): IphoneRow.Line = assertIs(rows.single { it.id == id }, id)

    private fun assertUsedAt(rows: List<IphoneRow>, at: Long, what: String) {
        val used = line(rows, USED)
        assertEquals(IphonePlaceholder.ITEM_HEALTH_LAST_USED, ph(used).placeholder, what)
        assertEquals(listOf(daySlot(at)), ph(used).args, "$what: the day in its one slot")
        assertEquals(IphoneLineLook.QUIET, used.look, what)
        assertTrue(rows.none { it is IphoneRow.Moment && it.id == USED }, "$what: not a moment")
    }

    private fun assertNoUse(rows: List<IphoneRow>, what: String) {
        val used = line(rows, USED)
        assertEquals(IphonePlaceholder.ITEM_HEALTH_NO_USE_RECORD, ph(used).placeholder, what)
        assertEquals(emptyList(), ph(used).args, what)
        assertEquals(IphoneLineLook.QUIET, used.look, what)
    }

    private companion object {
        const val ROOT = "vault.item.health"
        const val STRENGTH_ID = "vault.item.health.strength"
        const val REUSED = "vault.item.health.reused"
        const val BREACHED = "vault.item.health.breached"
        const val USED = "vault.item.health.used"
        const val GAP = "vault.item.status.gap"
        const val END = "vault.item.status.end"
        const val STRENGTH = "h5-middling"
        const val USED_AT = 1_700_000_000_000L
    }

    /** Attack: the rows misplaced, the strength in the wrong look or slot, a reused or breached row with nothing to say, the use not a quiet line with its day. */
    @Test
    fun aLoginWithAnEntryShowsItsStrengthAndItsLastUseUnderTheFields() {
        val b = Bed()
        b.seedThree()
        b.api.health = mapOf(b.login to entry(b.login))
        b.open(b.login)
        val (rows, _, _) = b.drawn()
        val ids = rows.map { it.id }
        val kind = ids.indexOf(IphoneItemRows.KIND)
        assertEquals(listOf(IphoneItemRows.KIND, IphoneItemRows.USERNAME), ids.subList(kind, kind + 2))
        val gap = ids.indexOf(GAP)
        assertEquals(listOf(IphoneItemRows.ADDRESS + ".0.copy." + b.login, GAP, STRENGTH_ID, USED, END, IphoneItemRows.HISTORY_OPEN + "." + b.login), ids.subList(gap - 1, gap + 5))
        val strength = line(rows, STRENGTH_ID)
        assertEquals(IphonePlaceholder.ITEM_HEALTH_STRENGTH, ph(strength).placeholder)
        assertEquals(listOf(STRENGTH), ph(strength).args)
        assertEquals(IphoneLineLook.QUIET, strength.look)
        assertUsedAt(rows, USED_AT, "the entry's use")
        assertTrue(REUSED !in ids && BREACHED !in ids, "no reused or breached row")
        b.crashes.none()
    }

    /** Attack: a weak password in the quiet look, the one-entry and the many-entry swapped, a count lost, a breach row for none or not known, the order changed. */
    @Test
    fun weakReusedAndBreachedSayWhatAndroidSaysInItsOrder() {
        val b = Bed()
        b.seedThree()
        b.open(b.login)
        b.api.health = mapOf(b.login to entry(b.login, weak = true))
        assertEquals(IphoneLineLook.ERROR, line(b.drawn().first, STRENGTH_ID).look, "weak")

        for ((n, want) in listOf(1 to (IphonePlaceholder.HEALTH_REUSED_ONE to emptyList()), 3 to (IphonePlaceholder.HEALTH_REUSED to listOf("3")))) {
            b.api.health = mapOf(b.login to entry(b.login, reused = n))
            val r = line(b.drawn().first, REUSED)
            assertEquals(want.first, ph(r).placeholder, "reused $n")
            assertEquals(want.second, ph(r).args, "reused $n")
            assertEquals(IphoneLineLook.ERROR, r.look, "reused $n")
        }
        for ((n, want) in listOf(1L to (IphonePlaceholder.HEALTH_BREACHED_ONE to emptyList()), 5L to (IphonePlaceholder.HEALTH_BREACHED to listOf("5")))) {
            b.api.health = mapOf(b.login to entry(b.login, breaches = n))
            val r = line(b.drawn().first, BREACHED)
            assertEquals(want.first, ph(r).placeholder, "breaches $n")
            assertEquals(want.second, ph(r).args, "breaches $n")
            assertEquals(IphoneLineLook.ERROR, r.look, "breaches $n")
        }
        for (none in listOf(0L, null)) {
            b.api.health = mapOf(b.login to entry(b.login, breaches = none))
            assertTrue(BREACHED !in healthIds(b.drawn().first), "breaches $none: no row")
        }

        b.api.health = mapOf(b.login to entry(b.login, weak = true, reused = 2, breaches = 4))
        val rows = b.drawn().first
        assertEquals(listOf(STRENGTH_ID, REUSED, BREACHED, USED), healthIds(rows))
        val ids = rows.map { it.id }
        assertEquals(ids.indexOf(IphoneItemRows.ADDRESS + ".0.copy." + b.login) + 1, ids.indexOf(GAP), "directly after the fields")
        assertEquals(ids.indexOf(END) + 1, ids.indexOf(IphoneItemRows.HISTORY_OPEN + "." + b.login), "the earlier versions directly after")
        b.crashes.none()
    }

    /** Attack: a use never recorded drawn as a moment, or in the error look. */
    @Test
    fun noUseRecordedIsAQuietLine() {
        val b = Bed()
        b.seedThree()
        b.api.health = mapOf(b.login to entry(b.login, lastUsedAt = null))
        b.open(b.login)
        val rows = b.drawn().first
        assertNoUse(rows, "no use")
        assertEquals(listOf(STRENGTH_ID, USED), healthIds(rows))
        b.crashes.none()
    }

    /** Attack: a login without an entry drawing a strength, its age ignored, or a row drawn with neither. */
    @Test
    fun aLoginWithNoEntryShowsOnlyItsUseFromItsAge() {
        val b = Bed()
        b.seedThree()
        b.api.health = emptyMap()
        b.open(b.login)

        b.api.ages = mapOf(b.login to age(b.login, USED_AT))
        var rows = b.drawn().first
        assertEquals(listOf(USED), healthIds(rows), "an age with a use")
        assertUsedAt(rows, USED_AT, "the age's use")
        val ids = rows.map { it.id }
        assertEquals(listOf(IphoneItemRows.ADDRESS + ".0.copy." + b.login, GAP, USED, END), ids.subList(ids.indexOf(GAP) - 1, ids.indexOf(GAP) + 3), "under the fields, in a section of its own")

        b.api.ages = mapOf(b.login to age(b.login, null))
        rows = b.drawn().first
        assertEquals(listOf(USED), healthIds(rows), "an age without a use")
        assertNoUse(rows, "the age without a use")

        b.api.ages = mapOf(b.card to age(b.card, USED_AT))
        assertEquals(emptyList(), healthIds(b.drawn().first), "no age of this item")
        b.crashes.none()
    }

    /** Attack: a card or a note drawing a health row, or asking the content for either read. */
    @Test
    fun aCardAndANoteHaveNoneAndAskNothing() {
        val b = Bed()
        b.seedThree()
        b.api.health = mapOf(b.card to entry(b.card), b.note to entry(b.note))
        b.api.ages = mapOf(b.card to age(b.card, USED_AT), b.note to age(b.note, USED_AT))
        for (item in listOf(b.card, b.note)) {
            b.open(item)
            val (rows, health, ages) = b.drawn()
            assertTrue(IphoneItemRows.KIND in rows.map { it.id }, "the bed: the page of $item")
            assertEquals(emptyList(), healthIds(rows), "$item: no row")
            assertEquals(0, health, "$item: no health read")
            assertEquals(0, ages, "$item: no ages read")
        }
        b.crashes.none()
    }

    /** Attack: a read asked per row or twice a drawing, the ages read over an entry, or empty answers drawing a row or throwing. */
    @Test
    fun oneDrawingAsksOnceAndEmptyAnswersDrawNothing() {
        val b = Bed()
        b.seedThree()
        b.open(b.login)
        b.api.health = mapOf(b.login to entry(b.login, weak = true, reused = 2, breaches = 3))
        b.api.ages = mapOf(b.login to age(b.login, USED_AT))
        val (rows, health, ages) = b.drawn()
        assertEquals(4, healthIds(rows).size, "the bed: the rows of an entry")
        assertEquals(1, health, "the health read once")
        assertEquals(0, ages, "no ages read over an entry")

        b.api.health = emptyMap()
        val (aged, agedHealth, agedAges) = b.drawn()
        assertEquals(listOf(USED), healthIds(aged), "the bed: the age's row")
        assertEquals(1, agedHealth, "the health read once")
        assertEquals(1, agedAges, "the ages read once")

        b.api.ages = emptyMap()
        val (empty, h, a) = b.drawn()
        assertEquals(emptyList(), healthIds(empty), "empty answers: no row")
        assertTrue(IphoneItemRows.USERNAME in empty.map { it.id }, "the page drawn")
        assertTrue(empty.none { it.id.startsWith("drawFailed") }, "built")
        assertEquals(1, h)
        assertEquals(1, a)
        b.crashes.none()
    }

    /** Attack: an editor's rows carrying a health row or asking a read, an id twice, a scene that builds no list. */
    @Test
    fun noHealthUnderAnEditorNoIdTwiceAndEverySceneBuilds() {
        val b = Bed()
        b.seedThree()
        b.api.health = mapOf(b.login to entry(b.login, weak = true, reused = 2, breaches = 3))
        b.open(b.login)
        val ids = b.ids()
        assertEquals(4, healthIds(b.rows()).size, "the bed: the page's rows")
        assertEquals(ids.toSet().size, ids.size, "no id twice")

        b.screens.actions.openItemEditor(b.login)
        assertNotNull(b.m.itemOnShow.value?.editor, "the bed: an editor stands")
        val (rows, health, ages) = b.drawn()
        assertEquals(emptyList(), healthIds(rows), "no row under an editor")
        assertEquals(0, health, "no health read under an editor")
        assertEquals(0, ages, "no ages read under an editor")
        assertEquals(rows.map { it.id }.toSet().size, rows.size, "no id twice under an editor")

        b.api.health = emptyMap()
        b.api.ages = mapOf(b.login to age(b.login, USED_AT))
        b.screens.actions.closeItem()
        b.open(b.login)
        val aged = b.ids()
        assertEquals(aged.toSet().size, aged.size, "no id twice with an age")

        for (scene in FakeScene.entries) {
            val c = Bed(scene)
            val content = c.api.fake.fakeContent
            if (content != null && c.api.snapshot.phase == AppPhase.UNLOCKED) {
                val id = content.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "h5-user", "h5-held-word", "https://h5.example")
                c.seen()
                c.screens.actions.openItem(id)
            }
            val l = c.screens.rows
            assertTrue(l.rows.isNotEmpty(), "$scene: a list")
            val all = c.ids(l)
            assertTrue(all.none { it.startsWith("drawFailed") }, "$scene: built")
            assertEquals(all.toSet().size, all.size, "$scene: no id twice")
        }
    }
}
