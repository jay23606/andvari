package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A search of the vault's list that finds items draws those items as the list's entries and no line of no match, at
 * every text size alike: the rows do not depend on it, so an entry the phone does not show is the drawing's, not the
 * rows'.
 */
class IphoneVaultSearchFindsTest {
    /** Attack: a search that finds two logins of one site drawing neither of them, or the line of no match over them. */
    @Test
    fun aSearchForASiteListsItsLoginsAndNoLineOfNoMatch() {
        val b = RowsBed(FakeScene.VAULTS)
        val c = assertNotNull(b.api.fake.fakeContent, "the bed: the vault is open")
        c.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "UITest Site", "alice", "k9-pw-1", "https://site.andvari-uitest.test:8443")
        c.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "UITest Site second", "alice.second", "k9-pw-2", "https://site.andvari-uitest.test:8443")
        c.seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-note-body")
        b.m.onSnapshot(b.api.snapshot)
        // The search field is typed into on the list drawn last, as a person types into what they see.
        assertTrue(IphoneVaultRows.SEARCH in b.all(b.screens.rows).map { it.id }, "the bed: the search field stands")
        b.screens.typed(IphoneVaultRows.SEARCH, "UITest Site")
        val ids = b.all(b.screens.rows).map { it.id }
        val many = b.row<IphoneRow.Many>(b.screens.rows, IphoneVaultRows.ITEMS)
        assertEquals<List<String>>(listOf("UITest Site", "UITest Site second"), many.entries.map { it.title.shown() }, "the two logins the search finds, and nothing else")
        assertFalse(IphoneVaultRows.EMPTY in ids, "a search that finds draws no line of no match: $ids")
        b.crashes.none()
    }
}
