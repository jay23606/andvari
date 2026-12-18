package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.model.wire.QuotaMeter
import io.silencelen.andvari.core.model.wire.QuotaUse
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Settings' lines about the account's space on its server: the four meters as the freshest sync served them, each as
 * used of its limit, in Android's order and at Android's place (after the backup's presses, before AutoFill); nothing
 * at all when the server served none.
 */
class IphoneSettingsStorageTest {
    private class Bed {
        val crashes = Crashes()
        val api: FakeAppApi = fake(FakeScene.VAULTS)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun fakeContent(): FakeVaultContent = assertNotNull(api.fakeContent, "the bed: the vault is open")

        fun open() {
            assertIs<IphoneRow.Press>(all().single { it.id == SETTINGS }, SETTINGS).tap.press(emptyMap())
            seen()
            assertTrue(m.settingsOnShow(), "the bed: the page")
        }

        /** The pretend server serves [q] from now on, and a sync runs. */
        fun serve(q: QuotaUse?) {
            fakeContent().setQuota(q)
            crashes.scope.launch { fakeContent().syncQuietly() }
            seen()
        }

        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == id }, id)
    }

    private companion object {
        const val SETTINGS = "vault.settings"
        const val TITLE = "vault.settings.storage.title"
        const val BYTES = "vault.settings.storage.bytes"
        const val ITEMS = "vault.settings.storage.items"
        const val SHARED = "vault.settings.storage.sharedVaults"
        const val LINKS = "vault.settings.storage.links"
        val FIVE = listOf(TITLE, BYTES, ITEMS, SHARED, LINKS)

        /** Four meters whose eight numbers all differ, so a swap of any two shows. */
        val SERVED = QuotaUse(
            accountBytes = QuotaMeter(1536L, 104_857_600L),
            items = QuotaMeter(37L, 1000L),
            ownedSharedVaults = QuotaMeter(2L, 5L),
            openLinks = QuotaMeter(3L, 20L),
        )

        /**
         * Settings' whole id list on this bed when the server serves no meters, as the code before the meters drew it.
         */
        val NO_METERS = listOf(
            "vault.settings.back",
            "vault.settings.title",
            "vault.settings.pages.sharing",
            "vault.settings.pages.health",
            "vault.settings.pages.trash",
            "vault.settings.pages.import",
            "vault.settings.pages.gap",
            "vault.settings.email",
            "vault.settings.accountId",
            "vault.settings.accountId.copy",
            "vault.settings.accountId.line",
            "vault.settings.server.title",
            "vault.settings.server.instance",
            "vault.settings.server.origin",
            "vault.settings.server.keyLabel",
            "vault.settings.server.key",
            "vault.settings.server.card",
            "vault.settings.server.hashLabel",
            "vault.settings.server.hash",
            "vault.settings.server.forget.forget",
            "vault.settings.appearance.title",
            "vault.settings.appearance.line",
            "vault.settings.appearance.auto",
            "vault.settings.appearance.light",
            "vault.settings.appearance.dark",
            "vault.settings.policy.0",
            "vault.settings.policy.1",
            "vault.settings.backup.title",
            "vault.settings.backup.backup",
            "vault.settings.backup.csv",
            "vault.settings.autofill.title",
            "vault.settings.autofill.line",
            "vault.settings.quick.title",
            "vault.settings.quick.line",
            "vault.settings.quick.turnOff",
            "vault.settings.ask.switch",
            "vault.settings.ask.line",
            "vault.settings.twoStep.title",
            "vault.settings.twoStep.open",
            "vault.settings.devices.open",
            "vault.settings.passChange.open",
            "vault.settings.recovery.open",
            IphoneVaultRows.SETTINGS_PRIVACY,
            "vault.settings.deletion.open",
            "vault.settings.lock",
            "vault.settings.signOut",
        )
    }

    private fun ph(row: IphoneRow.Line): IphoneText.Ph = assertIs<IphoneText.Ph>(row.text, row.id)

    /** The page's rows from its way back on. */
    private fun page(b: Bed): List<String> {
        val ids = b.ids()
        val at = ids.indexOf(IphoneVaultRows.SETTINGS_BACK)
        assertTrue(at >= 0, "the way back: $ids")
        return ids.subList(at, ids.size)
    }

    /** The lines' kinds, values and order for [q], as they must stand. */
    private fun assertDrawn(b: Bed, q: QuotaUse) {
        val title = assertIs<IphoneRow.Title>(b.all().single { it.id == TITLE }, TITLE)
        val titleText = assertIs<IphoneText.Ph>(title.text, "title")
        assertEquals(IphonePlaceholder.STORAGE, titleText.placeholder)
        assertEquals(emptyList(), titleText.args, "the title holds no value")
        assertTrue(title.small, "a section's title, as the backup's")
        assertFalse(title.shrinkAtLargeType)
        val expected = listOf(
            Triple(BYTES, IphonePlaceholder.STORAGE_BYTES, listOf(IphoneItemRows.sizeText(q.accountBytes.used), IphoneItemRows.sizeText(q.accountBytes.limit))),
            Triple(ITEMS, IphonePlaceholder.STORAGE_ITEMS, listOf(q.items.used.toString(), q.items.limit.toString())),
            Triple(SHARED, IphonePlaceholder.STORAGE_SHARED_VAULTS, listOf(q.ownedSharedVaults.used.toString(), q.ownedSharedVaults.limit.toString())),
            Triple(LINKS, IphonePlaceholder.STORAGE_LINKS, listOf(q.openLinks.used.toString(), q.openLinks.limit.toString())),
        )
        for ((id, placeholder, args) in expected) {
            val row = b.line(id)
            assertEquals(IphoneLineLook.PLAIN, row.look, id)
            assertEquals(placeholder, ph(row).placeholder, id)
            assertEquals(args, ph(row).args, "used first, then the limit: $id")
            assertEquals(null, ph(row).ownGloss, id)
        }
        val ids = b.ids()
        val at = ids.indexOf(TITLE)
        assertEquals(FIVE, ids.subList(at, at + FIVE.size), "together, in Android's order")
        assertEquals(FIVE, ids.filter { it.startsWith("vault.settings.storage") }, "no other row of the card")
    }

    /** Attack: a meter missing, out of order, in the wrong unit, used and limit swapped, a value in another meter's line. */
    @Test
    fun theServedMetersAreDrawnInAndroidsOrderWithTheirTwoValues() {
        val b = Bed()
        b.open()
        b.serve(SERVED)
        assertDrawn(b, SERVED)
        assertEquals(listOf("2 KB", "100.0 MB"), ph(b.line(BYTES)).args, "the bytes as a size")
        assertEquals(listOf("37", "1000"), ph(b.line(ITEMS)).args)
        assertEquals(listOf("2", "5"), ph(b.line(SHARED)).args)
        assertEquals(listOf("3", "20"), ph(b.line(LINKS)).args)
        b.crashes.none()
    }

    /** Attack: meters drawn that the server never gave; Settings changed when none are served. */
    @Test
    fun noMetersServedDrawsNothingAndLeavesThePageAsItWas() {
        val b = Bed()
        b.open()
        for (id in FIVE) assertFalse(id in b.ids(), "none served: $id")
        assertEquals(NO_METERS, page(b))
        b.serve(null)
        assertEquals(NO_METERS, page(b))
        b.crashes.none()
    }

    /** Attack: meters the server stops serving left on show, or the page left out of its old shape afterwards. */
    @Test
    fun metersNoLongerServedLeaveThePage() {
        val b = Bed()
        b.open()
        b.serve(SERVED)
        assertTrue(TITLE in b.ids(), "the bed: drawn")
        b.serve(null)
        for (id in FIVE) assertFalse(id in b.ids(), "gone: $id")
        assertEquals(NO_METERS, page(b))
        b.crashes.none()
    }

    /** Attack: a stale number after a sync that served new ones. */
    @Test
    fun metersThatChangeAtTheNextSyncAreDrawnAnew() {
        val b = Bed()
        b.open()
        b.serve(SERVED)
        assertDrawn(b, SERVED)
        val next = QuotaUse(QuotaMeter(3_145_728L, 209_715_200L), QuotaMeter(41L, 999L), QuotaMeter(4L, 6L), QuotaMeter(0L, 21L))
        b.serve(next)
        assertDrawn(b, next)
        assertEquals(listOf("3.0 MB", "200.0 MB"), ph(b.line(BYTES)).args)
        assertEquals(listOf("41", "999"), ph(b.line(ITEMS)).args)
        assertEquals(listOf("4", "6"), ph(b.line(SHARED)).args)
        assertEquals(listOf("0", "21"), ph(b.line(LINKS)).args)
        b.crashes.none()
    }

    /** Attack: a limit of zero, a use above its limit or a very large number hidden, clamped, rounded or crashing. */
    @Test
    fun edgeNumbersAreDrawnAsTheyAre() {
        val b = Bed()
        b.open()
        val big = Long.MAX_VALUE
        b.serve(QuotaUse(QuotaMeter(3_145_728L, 1_048_576L), QuotaMeter(5L, 0L), QuotaMeter(big, 0L), QuotaMeter(0L, big)))
        assertEquals(listOf("3.0 MB", "1.0 MB"), ph(b.line(BYTES)).args, "above its limit, as it is")
        assertEquals(listOf("5", "0"), ph(b.line(ITEMS)).args, "a limit of zero")
        assertEquals(listOf("9223372036854775807", "0"), ph(b.line(SHARED)).args)
        assertEquals(listOf("0", "9223372036854775807"), ph(b.line(LINKS)).args)

        b.serve(QuotaUse(QuotaMeter(big, 1_000_000_000_000_000_000L), QuotaMeter(0L, 0L), QuotaMeter(0L, 0L), QuotaMeter(0L, 0L)))
        assertEquals(listOf("8796093022208.0 MB", "953674316406.3 MB"), ph(b.line(BYTES)).args, "the largest sizes, rounded half up to a tenth")
        b.serve(QuotaUse(QuotaMeter(0L, 0L), QuotaMeter(0L, 0L), QuotaMeter(0L, 0L), QuotaMeter(0L, 0L)))
        assertEquals(listOf("0 B", "0 B"), ph(b.line(BYTES)).args)
        b.crashes.none()
    }

    /** Attack: a size that wraps round past the largest number, or that rounds otherwise than for smaller sizes. */
    @Test
    fun aSizeNearTheLargestNumberDoesNotWrap() {
        assertEquals("8796093022208.0 MB", IphoneItemRows.sizeText(Long.MAX_VALUE))
        assertEquals("953674316406.3 MB", IphoneItemRows.sizeText(1_000_000_000_000_000_000L))
        assertEquals("879609302220.8 MB", IphoneItemRows.sizeText(Long.MAX_VALUE / 10))
        assertEquals("1.0 MB", IphoneItemRows.sizeText(1_048_576L))
        assertEquals("1.1 MB", IphoneItemRows.sizeText(1_048_576L + 52_429L))
        assertEquals("1024 KB", IphoneItemRows.sizeText(1_048_575L))
        assertEquals("1023 B", IphoneItemRows.sizeText(1023L))
    }

    /** Attack: the card at another place than Android's, between the backup's presses and AutoFill. */
    @Test
    fun theCardStandsBetweenTheBackupAndAutofill() {
        val b = Bed()
        b.open()
        b.serve(SERVED)
        val ids = page(b)
        val at = ids.indexOf(TITLE)
        assertEquals(IphoneVaultRows.SETTINGS_BACKUP_CSV, ids[at - 1], "after the backup's last press: $ids")
        assertEquals(IphoneAutofillRows.TITLE, ids[at + FIVE.size], "before AutoFill: $ids")
        assertEquals(NO_METERS, ids.filter { it !in FIVE }, "nothing else moved")
        b.crashes.none()
    }

    /** Attack: a vault's id, a vault's name or the account's address carried into an id or a line. */
    @Test
    fun noIdAndNoLineHoldsAVaultOrAName() {
        val b = Bed()
        b.open()
        b.serve(SERVED)
        val vaults = b.fakeContent().state.vaults
        assertTrue(vaults.isNotEmpty(), "the bed: vaults")
        val names = vaults.flatMap { listOf(it.vaultId, it.name) } + FakeVaultContent.PERSONAL_VAULT_ID + assertNotNull(b.api.snapshot.account).email
        for (id in FIVE) {
            for (n in names) assertFalse(n in id, "$id holds $n")
        }
        for (id in FIVE.drop(1)) {
            for (arg in ph(b.line(id)).args) for (n in names) assertFalse(n in arg, "$id: $arg holds $n")
        }
        b.crashes.none()
    }
}
