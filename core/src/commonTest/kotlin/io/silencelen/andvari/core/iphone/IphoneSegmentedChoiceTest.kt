package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.items.VaultAccess
import io.silencelen.andvari.core.client.items.VaultStanding
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A segmented choice: two to four choices drawn as one segmented control, each still a choice row of its own with its
 * own id, words and tap, marked as one segment of the same segmented choice and standing together.
 */
class IphoneSegmentedChoiceTest {
    /** The open vault over the engine's fake, the phone keeping [kept] as its appearance. */
    private class Bed(kept: String?) {
        val crashes = Crashes()
        var stored: String? = kept
        val api = FaultyEngine(fake(FakeScene.VAULTS))
        val m = model(api, crashes, keptAppearance = { stored }, keepAppearance = { stored = it })
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun rows(): List<IphoneRow> = screens.rows.rows
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(rows()) { out += it } }
        fun pick(id: String): IphoneRow.Pick = assertIs<IphoneRow.Pick>(all().single { it.id == id }, id)

        fun openSettings() {
            assertIs<IphoneRow.Press>(all().single { it.id == SETTINGS }, SETTINGS).tap.press(emptyMap())
            seen()
            assertTrue(m.settingsOnShow(), "the bed: Settings on show")
        }
    }

    private companion object {
        const val SETTINGS = "vault.settings"
        const val APPEARANCE = "vault.settings.appearance"
        val APPEARANCE_CHOICES = listOf("vault.settings.appearance.auto", "vault.settings.appearance.light", "vault.settings.appearance.dark")
    }

    /**
     * Every segmented choice among [rows] (each row in the list's order, the rows inside an ask and a sheet too) is
     * well formed: its segments stand together (one run, never two), two to four of them, each a choice of several (not
     * an on/off) with no second line, all enabled alike (a segmented control cannot draw one segment off), at most one
     * chosen, and its id is no other row's id. The ids of the segmented choices found come back.
     */
    private fun assertSegmentsWellFormed(rows: List<IphoneRow>, what: String): Set<String> {
        val all = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(rows) { out += it } }
        val groups = LinkedHashMap<String, MutableList<Int>>()
        all.forEachIndexed { at, r -> if (r is IphoneRow.Pick) segmentsOf(r)?.let { groups.getOrPut(it) { ArrayList() } += at } }
        for ((group, places) in groups) {
            assertEquals((places.first()..places.last()).toList(), places, "$what: the segments of $group stand together")
            assertTrue(places.size in 2..4, "$what: $group has 2 to 4 segments: ${places.size}")
            val picks = places.map { all[it] as IphoneRow.Pick }
            picks.forEach { p ->
                assertFalse(p.onOff, "$what: ${p.id} of $group is no on/off")
                assertEquals(null, p.detail, "$what: ${p.id} of $group has no second line")
            }
            assertEquals(1, picks.map { it.enabled }.toSet().size, "$what: the segments of $group enabled alike")
            assertTrue(picks.count { it.chosen } <= 1, "$what: at most one segment of $group chosen")
            assertTrue(all.none { it.id == group }, "$what: the id $group is no row's own")
        }
        return groups.keys
    }

    /** Attack: Appearance's choices drawn as rows of their own, split, out of order, or marked with another choice's id. */
    @Test
    fun appearancesThreeChoicesAreOneSegmentedChoice() {
        for (kept in listOf(null, "system", "light", "dark")) {
            val b = Bed(kept)
            b.openSettings()
            val groups = assertSegmentsWellFormed(b.rows(), "Settings, kept $kept")
            assertTrue(APPEARANCE in groups, "Settings, kept $kept: Appearance is a segmented choice: $groups")
            val segments = b.all().filterIsInstance<IphoneRow.Pick>().filter { segmentsOf(it) == APPEARANCE }.map { it.id }
            assertEquals(APPEARANCE_CHOICES, segments, "Settings, kept $kept: Auto, Light and Dark, in that order")
            b.crashes.none()
        }
    }

    /** Attack: a segment that chooses nothing, or another choice, or that writes into the form instead of the phone. */
    @Test
    fun aSegmentChoosesAsItsRowDid() {
        val b = Bed("system")
        b.openSettings()
        for ((id, kept) in listOf("vault.settings.appearance.dark" to "dark", "vault.settings.appearance.light" to "light", "vault.settings.appearance.auto" to "system")) {
            val p = b.pick(id)
            assertEquals(APPEARANCE, segmentsOf(p), "$id: a segment of Appearance")
            p.tap.press(emptyMap())
            b.seen()
            assertEquals(kept, b.stored, "$id: the phone keeps its choice")
            assertTrue(b.pick(id).chosen, "$id: chosen at the next drawing")
            assertEquals(1, APPEARANCE_CHOICES.count { b.pick(it).chosen }, "$id: one segment chosen")
        }
        b.crashes.none()
    }

    /**
     * Attack: the new item's vault choice drawn as segments at a few vaults, losing each vault's owner line or cutting a
     * vault's name: it is never segmented, at any number of vaults.
     */
    @Test
    fun theNewItemsVaultChoiceIsNeverSegmented() {
        for ((kind, shared) in listOf("login" to 1, "card" to 1, "note" to 1, "login" to 2, "note" to 3)) {
            val b = Bed(null)
            // The personal vault and [shared] shared vaults of this account's own: two to four vaults to choose from.
            val f = assertNotNull(b.api.fake.fakeContent, "the bed: the vault is open")
            for (n in 1..shared) f.addSharedVault("k9-vault-$n", "Shared $n", VaultAccess.ROLE_OWNER, VaultStanding.VERIFIED, FakeVaultContent.Owner.Me)
            b.seen()
            assertIs<IphoneRow.Press>(b.all().single { it.id == "vault.add" }).tap.press(emptyMap())
            b.seen()
            assertIs<IphoneRow.Press>(b.all().single { it.id == "vault.add.$kind" }).tap.press(emptyMap())
            b.seen()
            val vaults = b.all().filterIsInstance<IphoneRow.Pick>().filter { ".into." in it.id }
            assertEquals(shared + 1, vaults.size, "$kind, ${shared + 1} vaults: the bed: a choice of every vault: ${vaults.map { it.id }}")
            vaults.forEach { v ->
                assertEquals(null, segmentsOf(v), "${v.id}: a choice row of its own")
                assertTrue(v.detail != null, "${v.id}: its owner line stays")
            }
            assertEquals(emptySet(), assertSegmentsWellFormed(b.rows(), "the new $kind"), "the new $kind")
            b.crashes.none()
        }
    }

    /** Attack: a choice drawn as a segment where no segmented choice was asked for: the vault list's own rows. */
    @Test
    fun theVaultListHasNoSegmentedChoice() {
        val b = Bed(null)
        assertEquals(emptySet(), assertSegmentsWellFormed(b.rows(), "the vault list"), "the vault list")
        b.crashes.none()
    }
}
