package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.content.SpaceCheck
import io.silencelen.andvari.core.app.content.SpaceFor
import io.silencelen.andvari.core.client.items.QuotaRoom
import io.silencelen.andvari.core.client.items.Shortfall
import io.silencelen.andvari.core.client.items.Written
import io.silencelen.andvari.core.ios.IosExtensionWords
import io.silencelen.andvari.core.model.wire.QuotaName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Shared lines that waited for words and now carry the proposed words, byte for byte as the fixture holds them (one line
 * per key: its name, a tab, its words; written by the wording tool from the wording page, never retyped).
 */
class ProposedWordsInPlaceTest {
    private val rows: List<Pair<String, String>> =
        ProposedWordsInPlaceTest::class.java.getResource("/proposed-words-2.tsv")!!.readText(Charsets.UTF_8)
            .split('\n').filter { it.isNotEmpty() }.map {
                val tab = it.indexOf('\t')
                it.substring(0, tab) to it.substring(tab + 1)
            }

    @Test
    fun everyLineCarriesTheProposedWordsByteForByte() {
        assertEquals(214, rows.size, "one fixture row per line put in")
        assertEquals(rows.size, rows.map { it.first }.toSet().size, "each key once")
        for ((name, words) in rows) {
            val key = CopyKey.valueOf(name)
            assertEquals(words, key.english, name)
            assertTrue(words.toByteArray(Charsets.UTF_8).contentEquals(key.english.toByteArray(Charsets.UTF_8)), name)
        }
    }

    @Test
    fun aLineWithWordsIsNoLongerMarkedAsWaiting() {
        for ((name, _) in rows) {
            val key = CopyKey.valueOf(name)
            assertFalse(key.awaitingOwner, name)
            val filled = CopyLine.of(key, "a", "b", "c", "d").english
            assertFalse('⟦' in filled || '⟧' in filled, name)
            assertFalse(Regex("\\{[0-9]+}").containsMatchIn(filled), "$name: every slot filled: $filled")
        }
    }

    /** The count lines with their one-forms, and the line for keys this device does not know (second fixture). */
    private val counted: List<Pair<String, String>> =
        ProposedWordsInPlaceTest::class.java.getResource("/proposed-words-3.tsv")!!.readText(Charsets.UTF_8)
            .split('\n').filter { it.isNotEmpty() }.map {
                val tab = it.indexOf('\t')
                it.substring(0, tab) to it.substring(tab + 1)
            }

    private fun words(name: String): String = counted.single { it.first == name }.second

    private fun key(name: String): CopyKey? = CopyKey.entries.firstOrNull { it.name == name }

    @Test
    fun countLinesTheirOneFormsAndTheKeysLineCarryTheWordsByteForByte() {
        assertEquals(32, counted.size, "one fixture row per line")
        assertEquals(counted.size, counted.map { it.first }.toSet().size, "each key once")
        for ((name, words) in counted) {
            val key = key(name)
            assertNotNull(key, "$name is a line of the shared code")
            assertEquals(words, key.english, name)
            assertTrue(words.toByteArray(Charsets.UTF_8).contentEquals(key.english.toByteArray(Charsets.UTF_8)), name)
            assertFalse(key.awaitingOwner, name)
        }
    }

    @Test
    fun signingOutOverOneUnsentChangeSaysTheOneForm() {
        fun line(n: Int) = assertNotNull(SignOutCheck(n, false, "https://h.example", "u1", false).line)
        assertEquals("SIGN_OUT_UNSENT_LOST_ONE", line(1).key.name)
        assertEquals(words("SIGN_OUT_UNSENT_LOST_ONE"), line(1).english)
        assertEquals("SIGN_OUT_UNSENT_LOST", line(2).key.name)
        assertEquals(words("SIGN_OUT_UNSENT_LOST").replace("{0}", "2"), line(2).english)
    }

    @Test
    fun aWipeThatLostAtLeastOneChangeSaysTheOneForm() {
        fun first(n: Int) = PolicyWipeNotice.of("https://example.org", "Example", notSent = n, unsure = 0, cannotTell = true).lines.first()
        assertEquals("POLICY_COPY_REMOVED_LOST_AT_LEAST_ONE", first(1).key.name)
        assertEquals(words("POLICY_COPY_REMOVED_LOST_AT_LEAST_ONE").replace("{1}", "Example"), first(1).english)
        assertEquals("POLICY_COPY_REMOVED_AT_LEAST_LOST", first(2).key.name)
        assertEquals(words("POLICY_COPY_REMOVED_AT_LEAST_LOST").replace("{0}", "2").replace("{1}", "Example"), first(2).english)
    }

    @Test
    fun aKitThatLocksAfterOneSecondSaysTheOneForm() {
        fun warning(ms: Long) = assertNotNull(
            KitScreen(KitReason.NEVER_SAVED, KitStep.REVEAL, "bo@example.org", InstanceLabel("Home", "https://h.example", ServerKind.PRIVATE_SERVER, false),
                emptyList(), 0, idleLockAfterMs = ms, idleWarnBeforeMs = ms, idleWarningLine = CopyKey.KIT_IDLE_WARNING_SHORT).idleWarning)
        assertEquals("KIT_IDLE_WARNING_SHORT_ONE", warning(1_000).key.name)
        assertEquals(words("KIT_IDLE_WARNING_SHORT_ONE"), warning(1_000).english)
        assertEquals("KIT_IDLE_WARNING_SHORT_ONE", warning(400).key.name, "a part of a second is said as one second")
        assertEquals("KIT_IDLE_WARNING_SHORT", warning(2_000).key.name)
        assertEquals(words("KIT_IDLE_WARNING_SHORT").replace("{0}", "2"), warning(2_000).english)
    }

    @Test
    fun aMoveStoppedAtAFrozenOldVaultAfterCopyingOneItemSaysTheOneForm() {
        fun stop(copied: Int) = MoveStop(MoveStage.DELETE_OLD_VAULT, "New", copied, copied, VaultActionResult.READ_ONLY, CopyKey.MOVE_OLD_VAULT_FROZEN)
        assertEquals("MOVE_OLD_VAULT_FROZEN_ONE", stop(1).line.name)
        assertEquals("MOVE_OLD_VAULT_FROZEN", stop(2).line.name)
        assertEquals(words("MOVE_OLD_VAULT_FROZEN_ONE").replace("{0}", "New").replace("{1}", "Old"),
            CopyLine.of(stop(1).line, "New", "Old", "1", "1").english)
    }

    @Test
    fun oneItemOverALimitOfOneItemSaysTheLimitInItsOneForm() {
        fun line(limit: Long) =
            assertNotNull(SpaceCheck.of(QuotaRoom.Short(listOf(Shortfall(QuotaName.ITEMS, limit, limit, 1))), SpaceFor.CSV_IMPORT, null).line)
        assertEquals("SPACE_SHORT_ITEMS_ONE_OVER_LIMIT_ONE", line(1).key.name)
        assertEquals(emptyList(), line(1).values)
        assertEquals(words("SPACE_SHORT_ITEMS_ONE_OVER_LIMIT_ONE"), line(1).english)
        assertTrue(words("SPACE_SHORT_ITEMS_ONE_OVER_LIMIT_ONE").toByteArray(Charsets.UTF_8).contentEquals(line(1).english.toByteArray(Charsets.UTF_8)))
        assertEquals("SPACE_SHORT_ITEMS_ONE_OVER", line(2).key.name)
        assertEquals(CopyKey.SPACE_SHORT_ITEMS_ONE_OVER.english.replace("{0}", "2"), line(2).english)
        assertFalse("limit of 1 items" in line(1).english, line(1).english)
    }

    @Test
    fun severalItemsOverALimitOfOneItemSayTheLimitInItsOneFormAndTheCountOver() {
        fun line(limit: Long, by: Long) =
            assertNotNull(SpaceCheck.of(QuotaRoom.Short(listOf(Shortfall(QuotaName.ITEMS, limit, limit, by))), SpaceFor.CSV_IMPORT, null).line)
        assertEquals("SPACE_SHORT_ITEMS_ONE_OVER_LIMIT_ONE", line(1, 1).key.name, "one item over a limit of one keeps its own line")
        assertEquals("SPACE_SHORT_ITEMS_LIMIT_ONE", line(1, 3).key.name)
        assertEquals(words("SPACE_SHORT_ITEMS_LIMIT_ONE").replace("{1}", "3"), line(1, 3).english)
        assertTrue(words("SPACE_SHORT_ITEMS_LIMIT_ONE").replace("{1}", "3").toByteArray(Charsets.UTF_8).contentEquals(line(1, 3).english.toByteArray(Charsets.UTF_8)))
        assertFalse("limit of 1 items" in line(1, 3).english, line(1, 3).english)
        assertTrue("3 items over" in line(1, 3).english, line(1, 3).english)
        assertEquals("SPACE_SHORT_ITEMS", line(2, 3).key.name, "a larger limit keeps the line for several items over")
        assertEquals(CopyKey.SPACE_SHORT_ITEMS.english.replace("{0}", "2").replace("{1}", "3"), line(2, 3).english)
    }

    @Test
    fun theSignedOutNoCardLineCarriesTheWordsByteForByte() {
        val key = assertNotNull(key("CARD_NOT_SERVED_ENTRY"))
        assertTrue(words("CARD_NOT_SERVED_ENTRY").toByteArray(Charsets.UTF_8).contentEquals(key.english.toByteArray(Charsets.UTF_8)))
        assertFalse(key.awaitingOwner)
        assertTrue(CopyKey.CARD_NOT_SERVED != key, "the signed-in line keeps its own key")
    }

    @Test
    fun eachReasonASafariSaveWasNotKeptSaysThePageWordsByteForByte() {
        // A Safari save names a web page, never an App ID: that reason's line is pinned in IphoneFillOtherSiteWordsTest.
        val reasons = SaveNotQueued.entries.filter { it != SaveNotQueued.APP_ID_NOT_A_SITE }
        assertEquals(4, reasons.size, "one line for each reason")
        assertEquals(reasons.size, reasons.map { IosExtensionWords.key(it) }.toSet().size, "each reason its own line")
        for (reason in reasons) {
            val key = IosExtensionWords.key(reason)
            val page = words(key.name)
            assertTrue(page.toByteArray(Charsets.UTF_8).contentEquals(key.english.toByteArray(Charsets.UTF_8)), key.name)
            assertFalse(key.awaitingOwner, key.name)
            assertTrue(page.toByteArray(Charsets.UTF_8).contentEquals(IosExtensionWords.of(reason).toByteArray(Charsets.UTF_8)), reason.name)
        }
    }

    @Test
    fun everyCountLineIsSaidInItsOneFormAtOneAndInItselfAtTwo() {
        val plural = Regex("(?<![0-9])1 (changes|items|edits|moves|copies|seconds|files|vaults)\\b")
        assertEquals(12, ONE_FORMS.size, "every count line with words for one")
        for ((many, one) in ONE_FORMS) {
            assertEquals(one, many.forCount(1), many.name)
            assertEquals(one, many.forCount(1L), many.name)
            assertEquals(many, many.forCount(2), many.name)
            assertEquals(many, many.forCount(0), many.name)
            assertEquals(many, one.manyForm(), one.name)
            assertEquals(one, one.forCount(2), "${one.name}: a one-form has no other form")
            assertNotNull(counted.singleOrNull { it.first == one.name }, "${one.name}: its words from the page")
            assertFalse(plural.containsMatchIn(CopyLine.of(one, "1", "1", "1", "1").english), one.name)
            assertTrue(CopyLine.of(many, "2", "2", "2", "2").english.contains("2 "), many.name)
        }
        assertEquals(CopyKey.MOVE_HALF_MADE_KEPT_CANNOT_TELL, CopyKey.MOVE_HALF_MADE_KEPT_CANNOT_TELL.forCount(1), "a line that counts nothing")
    }

    @Test
    fun aCountOfOneIsNeverSaidWithAPluralNoun() {
        val plural = Regex("(?<![0-9])1 (changes|items|edits|moves|copies|seconds|files|vaults)\\b")
        val lines = mutableListOf<String>()
        for (unsure in 0..2) for (moves in 0..2) for (cannotTell in listOf(false, true)) {
            lines += PolicyWipeNotice.of("https://example.org", "Example", notSent = 1, unsure = unsure, cannotTell = cannotTell,
                unfinishedMoves = moves).lines.map { it.english }
        }
        lines += ContentCopy.unsavedAtRest(1)
        lines += listOfNotNull(ContentCopy.importStopped(1, 1, null), ContentCopy.importStopped(1, 3, null), ContentCopy.importStopped(3, 1, null))
        lines += ContentCopy.importDoneListedLater(1, "Home")
        lines += ContentCopy.importKept(1, Written.KEPT_SESSION_ENDED)
        lines += ContentCopy.importKept(1, Written.QUEUED)
        lines += ContentCopy.keptSaveGivenUp("Bank", newItem = true, files = 1, why = "Why.")
        lines += ContentCopy.writeDenied(1, "Bank", "Home")
        assertTrue(lines.size >= 30, "every case drawn: ${lines.size}")
        for (line in lines) assertFalse(plural.containsMatchIn(line), line)
    }
}
