package io.silencelen.andvari.core.app.fake

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.ItemSummary
import io.silencelen.andvari.core.app.PersonName
import io.silencelen.andvari.core.app.QuickUnlockState
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.iphone.Crashes
import io.silencelen.andvari.core.iphone.IphoneRow
import io.silencelen.andvari.core.iphone.IphoneScreens
import io.silencelen.andvari.core.iphone.model
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The demo vault built on a fresh fake app interface: its account, people, items, health and times. */
class DemoVaultTest {
    private val now = 1_800_000_000_000L
    private val day = 86_400_000L

    private fun built(platform: AppPlatform = AppPlatform.IOS, samShares: Boolean = true): DemoVault.Built =
        DemoVault.build(FakeAppApi(platform, null), samShares)

    /** Home's members as this account's contacts see them: label to role. Everyone else on the list must be this account. */
    private fun homeMembers(b: DemoVault.Built): Map<String, RoleInVault> {
        val home = requireNotNull(b.api.snapshot.account).vaults.single { it.name == DemoVault.HOME }
        runBlocking { b.api.vaults.openMembers(home) }
        val rows = requireNotNull(requireNotNull(b.api.snapshot.account).members).members
        assertTrue(rows.all { it.who is PersonName.Contact || it.who is PersonName.You }, "every member is known by name")
        return rows.mapNotNull { r -> (r.who as? PersonName.Contact)?.let { it.label to r.role } }.toMap()
    }

    private fun item(b: DemoVault.Built, name: String): ItemSummary = b.content.state.items.single { it.name == name }

    @Test
    fun anAccountIsSignedInWithThePersonalVaultAndHomeOnBothPhones() {
        for (platform in listOf(AppPlatform.IOS, AppPlatform.ANDROID)) {
            val b = built(platform)
            assertEquals(platform, b.api.platform)
            assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "$platform")
            assertEquals(DemoVault.EMAIL, requireNotNull(b.api.snapshot.account).email)
            val vaults = b.content.state.vaults
            assertEquals(2, vaults.size, "$platform")
            assertEquals(FakeVaultContent.PERSONAL_VAULT_ID, vaults.single { it.personal }.vaultId)
            val home = vaults.single { !it.personal }
            assertEquals(DemoVault.HOME, home.name)
            assertEquals(b.homeId, home.vaultId)
            assertEquals("owner", home.role)
            val row = requireNotNull(b.api.snapshot.account).vaults.single()
            assertEquals(DemoVault.HOME, row.name)
            assertEquals(RoleInVault.OWNER, row.role)
            assertEquals(mapOf("Alex" to RoleInVault.WRITER, "Sam" to RoleInVault.READER), homeMembers(b), "$platform")
        }
    }

    @Test
    fun theTenItemsStandInTheirVaultsWithOneCodeAndOneFavourite() {
        val b = built()
        val personal = FakeVaultContent.PERSONAL_VAULT_ID
        val expected = mapOf(
            "Google" to personal, "Amazon" to personal, "Spotify" to personal, "GitHub" to personal, "PayPal" to personal,
            "Everyday Visa" to personal, "Home Wi-Fi" to personal,
            "Netflix" to b.homeId, "Disney+" to b.homeId, "Alarm code" to b.homeId,
        )
        val items = b.content.state.items
        assertEquals(10, items.size)
        assertEquals(expected, items.associate { it.name to it.vaultId })
        assertEquals(listOf("GitHub"), items.filter { it.hasTotp }.map { it.name })
        assertEquals(listOf("Google"), items.filter { it.favorite }.map { it.name })
        assertEquals(setOf("Everyday Visa"), items.filter { it.type == "card" }.map { it.name }.toSet())
        assertEquals(setOf("Home Wi-Fi", "Alarm code"), items.filter { it.type == "note" }.map { it.name }.toSet())
        assertTrue(items.none { it.pendingSync }, "everything is on the server")
    }

    @Test
    fun healthShowsTheReusedPairAndTheWeakOne() {
        val b = built()
        b.content.openHealth()
        val h = assertNotNull(b.content.state.health)
        val reused = h.passwords.filter { it.reused > 0 }
        assertEquals(setOf("Amazon", "Spotify"), reused.map { it.name }.toSet())
        assertTrue(reused.all { it.reused == 1 }, "one pair")
        assertEquals(listOf("PayPal"), h.passwords.filter { it.weak }.map { it.name })
        assertEquals(listOf("PayPal"), h.staleness.filter { it.neverChecked }.map { it.name })
        assertTrue(h.staleness.none { it.failing })
        assertTrue(h.duplicates.isEmpty())
        assertEquals(7, h.tiles.logins)
        assertEquals(1, h.tiles.weak)
        assertEquals(2, h.tiles.reused)
        assertNull(h.tiles.breached)
        assertEquals(0, h.tiles.duplicates)
        assertEquals(1, h.tiles.unchecked)
        assertEquals(0, h.tiles.failing)
    }

    @Test
    fun eachChangeAndCheckStandsItsDaysBeforeTheFixedNow() {
        val b = built()
        assertEquals(now - 720 * day, item(b, "Amazon").updatedAt)
        assertEquals(now - 95 * day, item(b, "GitHub").updatedAt)
        assertEquals(now - 400 * day, item(b, "Home Wi-Fi").updatedAt)
        assertNull(assertNotNull(b.content.serverDoc(b.itemId("PayPal"))).check)
        val gitHub = assertNotNull(assertNotNull(b.content.serverDoc(b.itemId("GitHub"))).check)
        assertEquals(now - 21 * day, gitHub.at)
    }

    @Test
    fun withoutSamSharingSamIsAContactReadyToCompare() {
        val b = built(samShares = false)
        assertEquals(mapOf("Alex" to RoleInVault.WRITER), homeMembers(b))
        runBlocking { b.api.contacts.openContacts() }
        val sam = requireNotNull(requireNotNull(b.api.snapshot.account).contacts).contacts.single { it.label == "Sam" }
        assertTrue(sam.codesReady)
        assertFalse(sam.compared)
    }

    /**
     * Attack: the demo as a Debug launch asks for the quick-unlock question (the script set as the iPhone's bridge sets it
     * after the build) shows no question, or the plain demo shows one. The plain demo has quick unlock on and no question;
     * with the script set, quick unlock is off, the engine asks in front and the iPhone's list opens on the question.
     */
    @Test
    fun withTheQuickQuestionAskedTheIphoneListOpensOnIt() {
        val b = built()
        val crashes = Crashes()
        val m = model(b.api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        // The list's large title left out: the bar draws it.
        fun first(): IphoneRow = screens.rows.rows.first { !it.id.startsWith("frame.") && it.id != "vault.title" }
        m.onSnapshot(b.api.snapshot)
        assertEquals(QuickUnlockState.ON, requireNotNull(b.api.snapshot.account).quickUnlock.state, "the plain demo")
        assertNotEquals("vault.quickFront", first().id, "no question on the plain demo")
        b.api.script.quickUnlock = false
        b.api.script.quickAskInFront = true
        b.api.script.changed()
        val setting = requireNotNull(b.api.snapshot.account).quickUnlock
        assertEquals(QuickUnlockState.OFF, setting.state)
        assertTrue(setting.askInFront, "the engine asks in front")
        m.onSnapshot(b.api.snapshot)
        val ask = assertIs<IphoneRow.Ask>(first(), "the first row")
        assertEquals("vault.quickFront", ask.id)
        assertEquals("vault.quickFront.yes", ask.yes.id)
        assertEquals("vault.quickFront.no", ask.no.id)
        crashes.none()
    }

    /** A passkey's private key is drawn anew at each build, so it is left out of the comparison; all else is compared. */
    @Test
    fun twoBuildsGiveTheSameItemsInTheSameOrder() {
        val first = built()
        val second = built()
        fun rows(b: DemoVault.Built) = b.content.state.items.map { s ->
            val home = if (s.vaultId == b.homeId) "home" else s.vaultId
            val doc = b.content.serverDoc(s.itemId)
            val passkey = doc?.login?.passkey
            val keyless = if (doc == null || passkey == null) doc else doc.copy(login = doc.login?.copy(passkey = passkey.copy(privateKey = "")))
            listOf(s.copy(itemId = "", vaultId = home), keyless)
        }
        val a = rows(first)
        assertEquals(10, a.size)
        assertEquals(a, rows(second))
    }
}
