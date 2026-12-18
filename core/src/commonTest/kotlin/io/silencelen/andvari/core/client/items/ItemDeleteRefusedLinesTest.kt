package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.client.HouseholdCopy
import io.silencelen.andvari.core.client.LifecycleNotice
import io.silencelen.andvari.core.client.LifecycleNoticeCopy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * The line of a delete the server refused ([ItemNotice.ITEM_DELETE_REFUSED]) on both engines: the item engine's through
 * [ContentCopy.notice] and its [CopyKey] entries, the sync engine's through [LifecycleNoticeCopy.body] and its
 * [HouseholdCopy] constants. Each form is the entry's own words with its slots filled, never a warning; a vault with no
 * name to show takes the forms without a vault; and the two engines' words are the same, byte for byte. No words are
 * typed here: every expected line is read from the code's own entries.
 */
class ItemDeleteRefusedLinesTest {

    /** One form: its key on the item engine, its constant on the sync engine, and the notice that takes it. */
    private class Form(val key: CopyKey, val constant: String, val count: Int, val itemName: String?, val vaultName: String, val slots: List<String>)

    private val forms = listOf(
        Form(CopyKey.NOTICE_ITEM_DELETE_REFUSED_ONE, HouseholdCopy.ITEM_DELETE_REFUSED_ONE, 1, ITEM, VAULT, listOf(ITEM, VAULT)),
        Form(CopyKey.NOTICE_ITEM_DELETE_REFUSED_UNNAMED, HouseholdCopy.ITEM_DELETE_REFUSED_UNNAMED, 1, null, VAULT, listOf(VAULT)),
        Form(CopyKey.NOTICE_ITEM_DELETE_REFUSED_MANY, HouseholdCopy.ITEM_DELETE_REFUSED_MANY, 3, null, VAULT, listOf("3", VAULT)),
        Form(CopyKey.NOTICE_ITEM_DELETE_REFUSED_ONE_NO_VAULT_NAME, HouseholdCopy.ITEM_DELETE_REFUSED_ONE_NO_VAULT_NAME, 1, ITEM, "", listOf(ITEM)),
        Form(CopyKey.NOTICE_ITEM_DELETE_REFUSED_UNNAMED_NO_VAULT_NAME, HouseholdCopy.ITEM_DELETE_REFUSED_UNNAMED_NO_VAULT_NAME, 1, null, "", emptyList()),
        Form(CopyKey.NOTICE_ITEM_DELETE_REFUSED_MANY_NO_VAULT_NAME, HouseholdCopy.ITEM_DELETE_REFUSED_MANY_NO_VAULT_NAME, 3, null, "", listOf("3")),
    )

    /** [template] with `{0}`, `{1}` replaced by [slots] in order (the test values hold no braces). */
    private fun filled(template: String, slots: List<String>): String =
        slots.foldIndexed(template) { i, t, v -> t.replace("{$i}", v) }

    @Test
    fun theItemEngineSaysEachFormAsItsEntryFilled_neverAsAWarning() {
        for (f in forms) {
            val n = ItemNotice("n", "v", f.vaultName, ItemNotice.ITEM_DELETE_REFUSED, f.count, itemName = f.itemName)
            val (line, warning) = ContentCopy.notice(n)
            assertEquals(filled(f.key.english, f.slots), line, f.key.name)
            assertFalse(warning, "${f.key.name}: not a warning")
        }
    }

    @Test
    fun theSyncEngineSaysEachFormAsItsConstantFilled_neverAsAWarning() {
        for (f in forms) {
            val n = LifecycleNotice("n", "v", f.vaultName, ItemNotice.ITEM_DELETE_REFUSED, parkedCount = f.count, itemName = f.itemName)
            val (line, warning) = LifecycleNoticeCopy.body(n)
            assertEquals(filled(f.constant, f.slots), line, f.key.name)
            assertFalse(warning, "${f.key.name}: not a warning")
        }
    }

    @Test
    fun bothEnginesHoldTheSameWordsByteForByte_andSayTheSameLine() {
        for (f in forms) {
            assertEquals(f.key.english, f.constant, f.key.name)
            assertFalse(f.key.awaitingOwner, f.key.name)
            val item = ContentCopy.notice(ItemNotice("n", "v", f.vaultName, ItemNotice.ITEM_DELETE_REFUSED, f.count, itemName = f.itemName)).first
            val sync = LifecycleNoticeCopy.body(LifecycleNotice("n", "v", f.vaultName, ItemNotice.ITEM_DELETE_REFUSED, parkedCount = f.count, itemName = f.itemName)).first
            assertEquals(item, sync, f.key.name)
        }
    }

    @Test
    fun aCountOfOneWithNoCountGivenIsOneDelete() {
        val item = ContentCopy.notice(ItemNotice("n", "v", VAULT, ItemNotice.ITEM_DELETE_REFUSED, null, itemName = ITEM)).first
        val sync = LifecycleNoticeCopy.body(LifecycleNotice("n", "v", VAULT, ItemNotice.ITEM_DELETE_REFUSED, itemName = ITEM)).first
        assertEquals(filled(CopyKey.NOTICE_ITEM_DELETE_REFUSED_ONE.english, listOf(ITEM, VAULT)), item)
        assertEquals(item, sync)
    }

    private companion object {
        const val ITEM = "item-1"
        const val VAULT = "vault-1"
    }
}
