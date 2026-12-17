package io.silencelen.andvari.core.app.fake

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.client.passkey.toKeyRecord
import io.silencelen.andvari.core.iphone.Crashes
import io.silencelen.andvari.core.iphone.IphoneForm
import io.silencelen.andvari.core.iphone.IphoneItemRows
import io.silencelen.andvari.core.iphone.IphoneRow
import io.silencelen.andvari.core.iphone.IphoneScreens
import io.silencelen.andvari.core.iphone.IphoneVaultRows
import io.silencelen.andvari.core.iphone.fieldValue
import io.silencelen.andvari.core.iphone.model
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The demo vault's one passkey: on its favourite personal login alone, usable, the same in every build, and on its page. */
class DemoVaultPasskeyTest {
    private fun built(): DemoVault.Built = DemoVault.build(FakeAppApi(AppPlatform.IOS, null))

    private fun passkeyOf(b: DemoVault.Built, name: String): PasskeyRecord? =
        b.content.serverDoc(b.itemId(name))?.login?.passkey

    /** The iPhone's model over the demo, its items on show, and the rows of the screen on show. */
    private class Page(val b: DemoVault.Built) {
        val crashes = Crashes()
        val m = model(b.api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        fun rows(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }

        fun ids(): List<String> = rows().map { it.id }

        fun open(name: String) {
            val id = b.itemId(name)
            val many = assertIs<IphoneRow.Many>(rows().single { it.id == IphoneVaultRows.ITEMS })
            many.entries.single { it.id == id }.tap.press(emptyMap())
            assertEquals(id, m.itemOnShow.value?.itemId, "the page of $name")
        }
    }

    /** Attack: the login has no passkey, holds it for another site or account, or holds one no client can sign with. */
    @Test
    fun theFavouriteLoginHoldsAUsablePasskeyForItsSite() {
        val b = built()
        val p = assertNotNull(passkeyOf(b, "Google"))
        assertEquals("google.com", p.rpId)
        assertEquals(DemoVault.EMAIL, p.userName)
        assertEquals(-7L, p.alg)
        assertEquals(FakeVaultContent.PERSONAL_VAULT_ID, b.content.state.items.single { it.name == "Google" }.vaultId)
        val key = assertNotNull(p.toKeyRecord(), "a signing key for the record")
        try {
            assertEquals("google.com", key.rpId)
        } finally {
            key.wipe()
        }
    }

    /** Attack: the passkey stands on a second item as well, or on an item of the shared vault. */
    @Test
    fun noOtherItemAndNothingSharedHoldsAPasskey() {
        val b = built()
        val items = b.content.state.items
        assertEquals(10, items.size)
        val holders = items.filter { s -> b.content.serverDoc(s.itemId)?.login?.passkey != null }
        assertEquals(listOf("Google"), holders.map { it.name })
        val shared = items.filter { it.vaultId == b.homeId }
        assertEquals(3, shared.size)
        for (s in shared) assertNull(b.content.serverDoc(s.itemId)?.login?.passkey, s.name)
    }

    /** Attack: the iPhone's page of the login draws no passkey field, or the field names something but the site. */
    @Test
    fun theFavouriteLoginsPageOnTheIphoneShowsItsPasskeySite() {
        val page = Page(built())
        page.open("Google")
        val ids = page.ids()
        assertTrue(IphoneItemRows.PASSKEY in ids, "the passkey field")
        assertEquals("google.com", fieldValue(page.rows(), "${IphoneItemRows.PASSKEY}.value"))
        page.crashes.none()
    }

    /** Attack: the login with a one-time code gains a passkey field, or loses its code. */
    @Test
    fun theLoginWithACodeKeepsItsCodeOnItsPageAndShowsNoPasskey() {
        val page = Page(built())
        page.open("GitHub")
        val ids = page.ids()
        assertFalse(ids.any { it.startsWith(IphoneItemRows.PASSKEY) }, "no passkey row")
        val github = page.b.itemId("GitHub")
        val field = assertIs<IphoneRow.Field>(page.rows().single { it.id == IphoneItemRows.CODE }, "the one-time code, as one hidden field")
        assertTrue("${IphoneItemRows.CODE}.show.$github" in ids, "behind its Show press")
        val digits = assertNotNull(page.b.content.oneTimeCode(github), "the demo's code").code
        assertFalse(field.value.shown().contains(digits), "the code is not in the field's text on open")
        assertFalse("${IphoneItemRows.CODE}.value" in ids, "the code is not read before the ask")
        page.crashes.none()
    }

    /** Attack: the passkey came with an item more or less, or moved an item to another vault or kind. */
    @Test
    fun theDemoCountsStayAsTheyWere() {
        val b = built()
        val items = b.content.state.items
        assertEquals(mapOf("login" to 7, "card" to 1, "note" to 2), items.groupBy { it.type }.mapValues { it.value.size })
        assertEquals(mapOf(FakeVaultContent.PERSONAL_VAULT_ID to 7, b.homeId to 3), items.groupBy { it.vaultId }.mapValues { it.value.size })
        assertEquals(2, b.content.state.vaults.size)
    }

    /** Attack: the credential id or the user handle is drawn anew in each build, so two pictures differ. */
    @Test
    fun twoBuildsGiveTheSameCredentialIdAndUserHandle() {
        val first = assertNotNull(passkeyOf(built(), "Google"))
        val second = assertNotNull(passkeyOf(built(), "Google"))
        assertEquals(first.credentialId, second.credentialId)
        assertEquals(first.userHandle, second.userHandle)
    }
}
