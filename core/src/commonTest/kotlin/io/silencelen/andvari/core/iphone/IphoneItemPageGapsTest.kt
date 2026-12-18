package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * No two gaps stand together on an item's page on the iPhone. A login's status lines (its strength and its last use) are
 * a section of their own under its fields: where the one-time code's section is the last of the fields, its closing gap
 * is the only gap over them, and a login's files follow the status section's closing gap with no gap of their own.
 */
class IphoneItemPageGapsTest {
    private class Bed {
        val crashes = Crashes()
        val api = fake(FakeScene.VAULTS)
        val m: IphoneTrustModel = model(api, crashes, HandClock(1_000L).read)
        val screens = IphoneScreens(m, crashes.scope, {})
        val v = FakeVaultContent.PERSONAL_VAULT_ID

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)

        fun content(): FakeVaultContent = assertNotNull(api.fakeContent, "the bed: the vault is open")

        /** The rows of [item]'s page, in their order, as the page holds them. */
        fun page(item: String): List<IphoneRow> {
            screens.actions.openItem(item)
            assertEquals(item, m.itemOnShow.value?.itemId, "the bed: the page of $item")
            return screens.rows.rows
        }
    }

    private companion object {
        const val CODE = "vault.item.code"
        const val CODE_END = "vault.item.code.end"
        const val STRENGTH = "vault.item.health.strength"
        const val USED = "vault.item.health.used"
        const val STATUS_GAP = "vault.item.status.gap"
        const val STATUS_END = "vault.item.status.end"
        const val FILES = "vault.item.files"
        const val SECRET = "JBSWY3DPEHPK3PXP"
    }

    /** Each pair of gaps that stand together in [rows], by their ids. */
    private fun gapsTogether(rows: List<IphoneRow>): List<Pair<String, String>> =
        rows.zipWithNext().filter { (a, b) -> a is IphoneRow.Gap && b is IphoneRow.Gap }.map { (a, b) -> a.id to b.id }

    /** Both status lines stand after every field and every row of the one-time code's section, and the last use closes them. */
    private fun assertStatusUnderTheFields(rows: List<IphoneRow>) {
        val ids = rows.map { it.id }
        assertTrue(STRENGTH in ids && USED in ids, "the bed: both status lines stand: $ids")
        val first = ids.indexOf(STRENGTH)
        val fields = rows.indices.filter { rows[it] is IphoneRow.Field || rows[it].id.startsWith(CODE) }
        assertTrue(fields.isNotEmpty(), "the bed: the page has fields: $ids")
        assertTrue(fields.all { it < first }, "the status lines after every field: $ids")
        assertEquals(ids.indexOf(USED) + 1, ids.indexOf(STATUS_END), "the status section closes after the last use: $ids")
    }

    /** Attack: the status section's own gap drawn under the one-time code's closing gap, so two gaps stand together. */
    @Test
    fun aLoginWhoseOneTimeCodeIsItsLastFieldHasNoTwoGapsTogether() {
        val b = Bed()
        val login = b.content().seed(b.v, ItemDoc(type = "login", name = "Mail", login = LoginData(username = "g6-user", password = "g6-held-word", totp = SECRET)))
        b.seen()
        val rows = b.page(login)
        val ids = rows.map { it.id }
        assertTrue(CODE_END in ids, "the bed: the one-time code's section stands: $ids")
        assertEquals(emptyList(), gapsTogether(rows), "no two gaps together")
        assertEquals(ids.indexOf(CODE_END) + 1, ids.indexOf(STRENGTH), "the code's closing gap stands alone over the status lines: $ids")
        assertTrue(STATUS_GAP !in ids, "no gap of the status section's own over them: $ids")
        assertStatusUnderTheFields(rows)
        b.crashes.none()
    }

    /** Attack: the status section's closing gap and a gap of the files standing together, or the files drawn over the status lines. */
    @Test
    fun aLoginWithFilesHasNoTwoGapsTogether() {
        val b = Bed()
        val login = b.content().seedLogin(b.v, "Bank", "g6-user", "g6-held-word", "https://g6.example")
        b.content().seedAttachment(login, "plan.txt", byteArrayOf(1, 2, 3))
        b.seen()
        val rows = b.page(login)
        val ids = rows.map { it.id }
        assertTrue(FILES in ids, "the bed: the files stand: $ids")
        assertEquals(emptyList(), gapsTogether(rows), "no two gaps together")
        val gap = ids.indexOf(STATUS_GAP)
        assertTrue(gap >= 0, "the status section's own gap stands: $ids")
        assertEquals(listOf(STATUS_GAP, STRENGTH, USED, STATUS_END, FILES), ids.subList(gap, minOf(gap + 5, ids.size)), "the status section, then the files")
        assertStatusUnderTheFields(rows)
        b.crashes.none()
    }
}
