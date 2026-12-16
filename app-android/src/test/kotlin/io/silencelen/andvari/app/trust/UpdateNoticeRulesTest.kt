package io.silencelen.andvari.app.trust

import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.app.trust.UpdateNoticeScreenSeam.Line
import io.silencelen.andvari.app.update.AndroidUpdateNotice
import io.silencelen.andvari.app.update.AndroidUpdateState
import io.silencelen.andvari.app.update.AndroidUpdateStore
import io.silencelen.andvari.app.update.UpdateSourceScan
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The new-version notice's rules, without drawing: which offer the vault's notice shows (only an offer, never one the
 * person set aside unless a strictly newer one comes, always while "this server needs a newer andvari" stands), the one
 * line Settings says per state, the words exactly as approved, the set-aside kept across a restart, and the screen's
 * code, which opens nothing but through the notice's own action and never runs or skips the check.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class UpdateNoticeRulesTest {
    private val seam = UpdateNoticeScreenSeam

    @Test
    fun theWordsAreTheApprovedOnesByteForByte() {
        val approved = mapOf(
            Line.SENTENCE to "andvari {0} is available from {1}.",
            Line.OPEN_PAGE to "Open download page",
            Line.SKIP to "Skip this version",
            Line.SKIP_SPOKEN to "Skip andvari {0}. You'll see this again when a newer version is out.",
            Line.NO_BROWSER to "andvari couldn't open a browser for this. Copy the address above and open it in your browser.",
            Line.NOT_VERIFIED to "andvari couldn't verify the list of updates.",
            Line.COULD_NOT_CHECK to "andvari couldn't check for updates.",
            Line.LIST_OLD to "The list of updates is old, so a newer version may be held back.",
        )
        assertEquals(Line.entries.toSet(), approved.keys, "every line has its approved words here")
        for ((line, words) in approved) {
            val kept = assertNotNull(seam.words(line), "$line has its words in the app")
            assertEquals(words.toByteArray(Charsets.UTF_8).toList(), kept.toByteArray(Charsets.UTF_8).toList(), "$line byte for byte")
        }
        // Filled as drawn: the version and the address in their slots, nothing else changed.
        assertEquals("andvari 1.4.0 is available from $OFFER_PAGE.", seam.said(Line.SENTENCE, "1.4.0", OFFER_PAGE))
        assertEquals("Skip andvari 1.4.0. You'll see this again when a newer version is out.", seam.said(Line.SKIP_SPOKEN, "1.4.0"))
    }

    @Test
    fun onlyAnOfferIsShownAndEveryOtherStateShowsNothing() {
        val o = offer("1.4.0")
        assertEquals(o, seam.noticeShown(o, setAside = null, required = false), "an offer with nothing set aside is shown")
        for (state in QUIET_STATES) {
            assertNull(seam.noticeShown(state, setAside = null, required = false), "$state shows no notice")
            assertNull(seam.noticeShown(state, setAside = null, required = true), "$state shows no notice beside the requirement either")
        }
    }

    @Test
    fun aSetAsideKeepsThatOneVersionAndAnyStrictlyNewerOneShowsAgain() {
        // That one version, set aside: hidden. The same version written with a suffix compares equal: hidden too.
        assertNull(seam.noticeShown(offer("1.4.0"), setAside = "1.4.0", required = false))
        assertNull(seam.noticeShown(offer("1.4.0-beta"), setAside = "1.4.0", required = false))
        // An older version set aside, then this one offered: it is newer than what was set aside, so it shows.
        assertEquals(offer("1.4.0"), seam.noticeShown(offer("1.4.0"), setAside = "1.3.9", required = false))
        // Strictly newer, by number and not by letters: shown.
        assertEquals(offer("1.4.1"), seam.noticeShown(offer("1.4.1"), setAside = "1.4.0", required = false))
        assertEquals(offer("1.10.0"), seam.noticeShown(offer("1.10.0"), setAside = "1.9.0", required = false))
        assertEquals(offer("2.0"), seam.noticeShown(offer("2.0"), setAside = "1.99.99", required = false))
        // Never an older one than the one set aside (a list that offers less is not a newer version).
        assertNull(seam.noticeShown(offer("1.3.0"), setAside = "1.4.0", required = false))
    }

    @Test
    fun whileTheServerNeedsANewerAndvariASetAsideOfferShowsAgain() {
        assertEquals(offer("1.4.0"), seam.noticeShown(offer("1.4.0"), setAside = "1.4.0", required = true), "the requirement brings it back")
        assertEquals(offer("1.4.0"), seam.noticeShown(offer("1.4.0"), setAside = null, required = true))
        // Once the requirement no longer stands, the set-aside holds again.
        assertNull(seam.noticeShown(offer("1.4.0"), setAside = "1.4.0", required = false))
    }

    @Test
    fun settingsSaysOneLinePerStateAndNeverThatTheAppIsUpToDate() {
        assertEquals(seam.said(Line.LIST_OLD), seam.settingsLine(AndroidUpdateState.Stale("2025-01-01T00:00:00Z")))
        assertEquals(seam.said(Line.NOT_VERIFIED), seam.settingsLine(AndroidUpdateState.Unverified))
        assertEquals(seam.said(Line.COULD_NOT_CHECK), seam.settingsLine(AndroidUpdateState.Unreachable))
        assertEquals(seam.said(Line.SENTENCE, "1.4.0", OFFER_PAGE), seam.settingsLine(offer("1.4.0")), "an offer: the notice's own sentence")
        assertNull(seam.settingsLine(AndroidUpdateState.NotAsked), "nothing was asked: nothing is said")
        assertNull(seam.settingsLine(AndroidUpdateState.Disabled))
        assertNull(seam.settingsLine(AndroidUpdateState.UpToDate("2026-12-01T00:00:00Z")), "no line says up to date")
        for (line in Line.entries) {
            val words = assertNotNull(seam.words(line)).lowercase()
            assertFalse("up to date" in words || "latest" in words, "$line never says up to date")
        }
    }

    @Test
    fun theSetAsideIsKeptAcrossARestartInThePlainPreferences() {
        val context: android.content.Context = RuntimeEnvironment.getApplication()
        assertNull(seam.keptSetAside(context).version, "nothing set aside on a fresh install")
        seam.keptSetAside(context).setAside("1.4.0")
        assertEquals("1.4.0", seam.keptSetAside(context).version, "a fresh reader over the same app reads it")
        seam.keptSetAside(context).setAside("1.4.1")
        assertEquals("1.4.1", seam.keptSetAside(context).version, "the newest set-aside is the one kept: one version")
    }

    @Test
    fun theScreenOpensOnlyThroughTheNoticesActionAndNeverTouchesTheCheck() {
        val file = File("src/main/kotlin/io/silencelen/andvari/app/trust/${UpdateNoticeScreenSeam.SCREEN_FILE}")
        assertTrue(file.exists(), "the screen has its own file")
        val code = UpdateSourceScan.withoutComments(file.readText())
        assertTrue(".openDownload()" in code, "the press goes through the notice's own action")
        for (banned in listOf("Intent", "Uri", "startActivity", "openInBrowser", "CustomTabs", "\"http", "checkIfDue", "keepFloor", "keepLastCheck")) {
            assertFalse(banned in code, "the screen builds or opens no address of its own and runs no check: $banned")
        }
        assertEquals(emptyList(), UpdateSourceScan.installPathFindings(file.name, code), "nothing downloads or installs")
        // The check still runs as the activity runs it, set aside or not: one call, after the vault opens.
        val activity = File("src/main/kotlin/io/silencelen/andvari/app/MainActivity.kt").readText()
        assertEquals(1, Regex("""AndroidUpdateNotice\.forApp\(applicationContext\)\.checkIfDue\(origin\)""").findAll(activity).count())
    }

    @Test
    fun aSetAsideNeverStopsTheCheckNorTheOffer() {
        val store = object : AndroidUpdateStore {
            override var floor = 0L
            override fun keepFloor(seq: Long) { floor = seq }
            override var lastCheckMs: Long? = null
            override fun keepLastCheck(atMs: Long) { lastCheckMs = atMs }
        }
        var checks = 0
        val notice = AndroidUpdateNotice(store, { checks++; offer("1.4.0") }, { true })
        val setAside = MemorySetAside("1.4.0")
        assertTrue(notice.checkIfDue("https://vault.example"), "the check runs, with this version set aside")
        assertEquals(1, checks)
        assertEquals(offer("1.4.0"), notice.state.value, "the offer stands in the notice's state")
        assertNull(seam.noticeShown(notice.state.value, setAside.version, required = false), "only the vault's notice is hidden")
        assertEquals(seam.said(Line.SENTENCE, "1.4.0", OFFER_PAGE), seam.settingsLine(notice.state.value), "Settings still says it")
    }
}
