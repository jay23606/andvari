package io.silencelen.andvari.cli

import io.silencelen.andvari.core.client.items.ItemNotice
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The end-of-command line for a save of a kept value or a moved copy that went over a change made elsewhere: one line
 * per vault, by its count (one named, one unnamed, several), nothing for any other notice, and a vault whose name this
 * device cannot read said as "a vault", unquoted. Each expected line is written out in full.
 */
class SavedOverLinesTest {
    private val v1 = "00000000-0000-4000-8000-0000000000a1"
    private val v2 = "00000000-0000-4000-8000-0000000000a2"
    private val names = mapOf(v1 to "Family", v2 to "Work")
    private val kind = ItemNotice.CONFLICT_COPY_SAVED_OVER

    private fun notice(vaultId: String, count: Int, itemName: String?, kind: String = this.kind) =
        ItemNotice("n-$vaultId-$count", vaultId, names[vaultId] ?: "", kind, count, itemName = itemName)

    private fun lines(vararg notices: ItemNotice) = savedOverLines(notices.toList()) { names[it] }

    @Test
    fun oneSaveOverAChange_namesTheItemAsSaved_andItsVault() {
        assertEquals(
            listOf("andvari-cli saved “Router (conflict 2026-12-14)” in “Family” over a change made elsewhere. That change is still in the item's history in the web vault and the andvari apps."),
            lines(notice(v1, 1, "Router (conflict 2026-12-14)")),
        )
    }

    @Test
    fun anItemWithNoName_andSeveralInOneVault_byCount() {
        val unnamed = "andvari-cli saved an item in “Family” over a change made elsewhere. That change is still in the item's history in the web vault and the andvari apps."
        assertEquals(listOf(unnamed), lines(notice(v1, 1, null)))
        assertEquals(listOf(unnamed), lines(notice(v1, 1, "")))
        assertEquals(
            listOf("andvari-cli saved 2 items in “Family” over changes made elsewhere. Those changes are still in the items' history in the web vault and the andvari apps."),
            lines(notice(v1, 2, null)),
        )
    }

    @Test
    fun oneLinePerVault_andNothingForAnyOtherNotice() {
        val said = lines(notice(v1, 1, "Router"), notice(v2, 3, null), notice(v1, 1, "Mail", kind = ItemNotice.LEFT))
        assertEquals(
            listOf(
                "andvari-cli saved “Router” in “Family” over a change made elsewhere. That change is still in the item's history in the web vault and the andvari apps.",
                "andvari-cli saved 3 items in “Work” over changes made elsewhere. Those changes are still in the items' history in the web vault and the andvari apps.",
            ),
            said,
        )
        assertEquals(emptyList(), lines())
        assertEquals(emptyList(), lines(notice(v1, 1, "Router", kind = ItemNotice.LEFT)))
    }

    @Test
    fun aVaultWithNoNameHere_isAVault_unquoted() {
        fun unread(n: ItemNotice) = savedOverLines(listOf(n)) { null }
        assertEquals(
            listOf("andvari-cli saved “Router” in a vault over a change made elsewhere. That change is still in the item's history in the web vault and the andvari apps."),
            unread(notice(v1, 1, "Router")),
        )
        assertEquals(
            listOf("andvari-cli saved an item in a vault over a change made elsewhere. That change is still in the item's history in the web vault and the andvari apps."),
            unread(notice(v1, 1, null)),
        )
        assertEquals(
            listOf("andvari-cli saved 2 items in a vault over changes made elsewhere. Those changes are still in the items' history in the web vault and the andvari apps."),
            unread(notice(v1, 2, null)),
        )
    }
}
