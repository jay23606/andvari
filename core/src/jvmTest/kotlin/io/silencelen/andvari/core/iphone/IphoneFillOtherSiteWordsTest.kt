package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.FillPickAsk
import io.silencelen.andvari.core.app.SaveNotQueued
import io.silencelen.andvari.core.ios.IosExtensionWords
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The AutoFill confirm before a login of another website is filled, and the line for a save an app named only by its App
 * ID, carry the approved words byte for byte as the fixture holds them (one row per key: its name, a tab, its words;
 * written from the approved wording file by a script, never retyped). None of them waits for words.
 */
class IphoneFillOtherSiteWordsTest {
    private val rows: List<Pair<String, String>> =
        IphoneFillOtherSiteWordsTest::class.java.getResource("/iphone-proposed-words-10.tsv")!!.readText(Charsets.UTF_8)
            .split('\n').drop(1).filter { it.isNotEmpty() }.map {
                val tab = it.indexOf('\t')
                it.substring(0, tab) to it.substring(tab + 1)
            }

    @Test
    fun everyLineCarriesTheApprovedWordsByteForByte() {
        assertEquals(9, rows.size, "one fixture row per line put in")
        assertEquals(rows.size, rows.map { it.first }.toSet().size, "each key once")
        for ((name, words) in rows) {
            val key = CopyKey.valueOf(name)
            assertTrue(words.toByteArray(Charsets.UTF_8).contentEquals(key.english.toByteArray(Charsets.UTF_8)), name)
            assertFalse(key.awaitingOwner, "$name: still waiting for words")
        }
    }

    @Test
    fun theConfirmIsDrawnWithItsSitesInTheirSlots() {
        val ask = FillPickAsk(CopyKey.FILL_OTHER_SITE_TITLE, CopyKey.FILL_OTHER_SITE_LINE, listOf("examp1e.com", "example.com"), CopyKey.FILL_OTHER_SITE_FILL, CopyKey.FILL_OTHER_SITE_CANCEL)
        val words = IosExtensionWords.of(ask)
        assertEquals(CopyKey.FILL_OTHER_SITE_TITLE.english, words.title)
        assertEquals("This login is saved for example.com, not for examp1e.com. Fill it only if you know examp1e.com belongs to example.com.", words.line)
        assertEquals(CopyKey.FILL_OTHER_SITE_FILL.english, words.fill)
        assertEquals(CopyKey.FILL_OTHER_SITE_CANCEL.english, words.cancel)
        val neither = IosExtensionWords.of(FillPickAsk(CopyKey.FILL_OTHER_SITE_TITLE, CopyKey.FILL_OTHER_SITE_LINE_NEITHER_SITE, emptyList(), CopyKey.FILL_OTHER_SITE_FILL, CopyKey.FILL_OTHER_SITE_CANCEL))
        assertEquals(CopyKey.FILL_OTHER_SITE_LINE_NEITHER_SITE.english, neither.line, "a line with no slot is said as it is")
    }

    @Test
    fun aSaveNamedOnlyByAnAppIdSaysItsOwnLine() {
        assertEquals(CopyKey.SAVE_NOT_KEPT_APP_ID, IosExtensionWords.key(SaveNotQueued.APP_ID_NOT_A_SITE))
        assertEquals(CopyKey.SAVE_NOT_KEPT_APP_ID.english, IosExtensionWords.of(SaveNotQueued.APP_ID_NOT_A_SITE))
    }
}
