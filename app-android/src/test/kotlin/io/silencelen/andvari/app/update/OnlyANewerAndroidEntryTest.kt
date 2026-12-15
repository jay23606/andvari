package io.silencelen.andvari.app.update

import io.silencelen.andvari.app.update.AndroidUpdatesSeam.State
import io.silencelen.andvari.app.update.UpdateLists.FRESH
import io.silencelen.andvari.app.update.UpdateLists.INSTALLED
import io.silencelen.andvari.app.update.UpdateLists.NEWER
import io.silencelen.andvari.app.update.UpdateLists.RELEASES_PAGE
import io.silencelen.andvari.app.update.UpdateLists.SERVER
import io.silencelen.andvari.app.update.UpdateLists.entry
import io.silencelen.andvari.app.update.UpdateLists.list
import io.silencelen.andvari.app.update.UpdateLists.serve
import io.silencelen.andvari.app.update.UpdateLists.sign
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Only the list's "android" entry counts, and only a version strictly newer than the installed one is offered.
 * Versions are compared part by part as numbers, as the desktop compares them, so an older version is never offered
 * as a newer one. Another platform's entry, however new, is never read for the phone.
 */
class OnlyANewerAndroidEntryTest {
    /** The state for a genuine, fresh list with these entries, on a phone that has [installed]. */
    private fun stateFor(
        installed: String = INSTALLED,
        android: String?,
        windows: String? = entry(INSTALLED, "https://andvaripass.com/downloads/andvari.msi"),
        linux: String? = entry(INSTALLED, "https://andvaripass.com/downloads/andvari.deb"),
        linuxArch: String? = null,
    ): State {
        val raw = list(seq = 9, android = android, windows = windows, linux = linux, linuxArch = linuxArch)
        return UpdateBed(answers = serve(SERVER, raw, sign(raw)), installedVersion = installed).check()
    }

    @Test
    fun anAndroidEntryThatIsNotNewerIsUpToDate() {
        for ((what, android) in listOf(
            "the installed version" to entry(INSTALLED),
            "an older version" to entry("0.9.9"),
            "a blank version" to entry(""),
            "no android entry" to null,
        )) {
            assertEquals(State.UpToDate(FRESH), stateFor(android = android), "$what in the android entry: up to date, nothing offered")
        }
    }

    @Test
    fun anotherPlatformsNewerEntryIsIgnored() {
        val newer = entry("99.0.0", "https://andvaripass.com/downloads/andvari-99.0.0.msi")
        assertEquals(
            State.UpToDate(FRESH),
            stateFor(android = entry(INSTALLED), windows = newer, linux = newer, linuxArch = newer),
            "the desktop's entries are newer, the android entry is not: up to date",
        )
        assertEquals(State.UpToDate(FRESH), stateFor(android = null, windows = newer, linux = newer), "no android entry and a newer desktop entry: up to date")
    }

    @Test
    fun onlyAStrictlyNewerAndroidEntryIsOffered() {
        assertEquals(State.Available(NEWER, RELEASES_PAGE, FRESH), stateFor(android = entry(NEWER)), "a newer android entry is offered")
        assertEquals(State.Available("1.10.0", RELEASES_PAGE, FRESH), stateFor(installed = "1.9.0", android = entry("1.10.0")), "1.10.0 is newer than 1.9.0: versions are numbers, part by part")
        assertEquals(State.UpToDate(FRESH), stateFor(installed = "1.10.0", android = entry("1.9.0")), "1.9.0 is older than 1.10.0: never offered as an update")
        assertEquals(State.Available("2.0.0", RELEASES_PAGE, FRESH), stateFor(installed = "1.99.99", android = entry("2.0.0")), "2.0.0 is newer than 1.99.99")
    }
}
