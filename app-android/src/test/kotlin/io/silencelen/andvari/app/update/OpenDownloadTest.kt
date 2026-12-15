package io.silencelen.andvari.app.update

import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.app.update.AndroidUpdatesSeam.Answer
import io.silencelen.andvari.app.update.AndroidUpdatesSeam.State
import io.silencelen.andvari.app.update.UpdateLists.APK
import io.silencelen.andvari.app.update.UpdateLists.FRESH
import io.silencelen.andvari.app.update.UpdateLists.GITHUB_LIST
import io.silencelen.andvari.app.update.UpdateLists.INSTALLED
import io.silencelen.andvari.app.update.UpdateLists.NEWER
import io.silencelen.andvari.app.update.UpdateLists.RELEASES_PAGE
import io.silencelen.andvari.app.update.UpdateLists.SERVER
import io.silencelen.andvari.app.update.UpdateLists.SERVER_LIST
import io.silencelen.andvari.app.update.UpdateLists.SERVER_SIG
import io.silencelen.andvari.app.update.UpdateLists.STALE_AFTER_DAYS
import io.silencelen.andvari.app.update.UpdateLists.daysAgo
import io.silencelen.andvari.app.update.UpdateLists.entry
import io.silencelen.andvari.app.update.UpdateLists.forger
import io.silencelen.andvari.app.update.UpdateLists.list
import io.silencelen.andvari.app.update.UpdateLists.serve
import io.silencelen.andvari.app.update.UpdateLists.sign
import io.silencelen.andvari.core.client.UpdateVerify
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The notice's one action. openDownload() opens Available's downloadUrl in the browser, that address and no other,
 * and fetches nothing itself: the browser downloads, and Android's own signature check on the update guards the
 * package. In every other state it returns false and opens nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class OpenDownloadTest {
    private fun genuine(raw: ByteArray) = serve(SERVER, raw, sign(raw))

    @Test
    fun openDownloadOpensTheAvailableAddressAndNothingElse() {
        val raw = list(seq = 9, android = entry(NEWER, APK))
        val bed = UpdateBed(answers = genuine(raw))
        val app = bed.afterOneCheck()
        assertEquals(State.Available(NEWER, APK, FRESH), app.state(), "after a check that verified a newer android entry, the notice is Available")
        assertTrue(app.openDownload(), "openDownload() opens the browser")
        assertEquals(listOf(APK), bed.browser.opened.toList(), "at Available's downloadUrl, once, and nothing else")
        assertEquals(listOf(SERVER_LIST, SERVER_SIG), bed.net.urls, "opening the download fetches nothing: the app never downloads the package")

        // The list's own address does not pass: the notice opens the releases page, never the list's address.
        val off = list(seq = 9, android = entry(NEWER, "https://vault.example/andvari.apk"))
        val bed2 = UpdateBed(answers = genuine(off))
        val app2 = bed2.afterOneCheck()
        assertEquals(State.Available(NEWER, RELEASES_PAGE, FRESH), app2.state(), "an address that does not pass gives the releases page")
        assertTrue(app2.openDownload(), "openDownload() opens the browser")
        assertEquals(listOf(RELEASES_PAGE), bed2.browser.opened.toList(), "at the releases page, never the list's own address")
    }

    @Test
    fun inEveryOtherStateOpenDownloadIsFalseAndOpensNothing() {
        val current = list(seq = 9, android = entry(INSTALLED, APK))
        val stale = daysAgo(STALE_AFTER_DAYS + 5)
        val old = list(seq = 9, android = entry(INSTALLED, APK), signedAt = stale)
        val newer = list(seq = 9, android = entry(NEWER, APK))
        val cases: List<Triple<String, () -> UpdateBed, State>> = listOf(
            Triple("up to date", { UpdateBed(answers = genuine(current)) }, State.UpToDate(FRESH)),
            Triple("stale", { UpdateBed(answers = genuine(old)) }, State.Stale(stale)),
            Triple("unverified", { UpdateBed(answers = serve(SERVER, newer, sign(newer, by = forger))) }, State.Unverified),
            Triple("unreachable", { UpdateBed(answers = mapOf(SERVER_LIST to Answer.Failed, GITHUB_LIST to Answer.Failed)) }, State.Unreachable),
            Triple("disabled", { UpdateBed(answers = genuine(newer), pinned = listOf(UpdateVerify.TEST_PUBKEY)) }, State.Disabled),
            Triple("no server yet", { UpdateBed(attachedOrigin = null, answers = genuine(newer)) }, State.NotAsked),
            Triple("a Play install", { UpdateBed(answers = genuine(newer), isPlayInstall = true) }, State.NotAsked),
        )
        for ((what, make, expected) in cases) {
            val bed = make()
            val app = bed.afterOneCheck()
            assertEquals(expected, app.state(), "$what: the notice's state after one check")
            assertFalse(app.openDownload(), "$what: openDownload() is false")
            assertEquals(emptyList(), bed.browser.opened.toList(), "$what: nothing is opened")
        }
    }
}
