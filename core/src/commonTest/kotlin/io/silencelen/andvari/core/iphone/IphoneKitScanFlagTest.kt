package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The camera that reads a recovery kit, and only that one, says so to Swift ([IphoneRow.Scan.kitCode]): while the
 * phone's screen is captured, Swift covers that camera's live picture, since a printed kit held up to it is the kit on
 * screen. Every other camera (an invitation, a device link, a sent link, the gallery's samples) keeps its picture, and the
 * kit's line, which names the kit, is never drawn over it.
 */
class IphoneKitScanFlagTest {
    /** Each scan row of [rows] that breaks the rule, with why: the kit's scan without the flag, or another with it. */
    private fun wrong(rows: List<IphoneRow>): List<String> = rows.filterIsInstance<IphoneRow.Scan>()
        .filter { (it.id == KIT_SCAN) != it.kitCode }
        .map { if (it.kitCode) "${it.id} carries the kit's flag" else "${it.id} lacks the kit's flag" }

    /** The scan rows of [rows], by id; the sent link's, whose id carries the page's opening number, by its prefix. */
    private fun scans(rows: List<IphoneRow>): List<String> = rows.filterIsInstance<IphoneRow.Scan>()
        .map { if (it.id.startsWith(IphoneLinksRows.OPEN + ".")) IphoneLinksRows.OPEN else it.id }

    /**
     * Attack: the kit's flag on another camera, or missing from the kit's. Every scan row the shared code builds is
     * reached: the first screen of every made-up scene (the kit's, an invitation's and a device link's entries among
     * them), the Links page's camera for a sent link, and every page of the gallery; and the set of them is pinned, so
     * that a camera added later is looked at here.
     */
    @Test
    fun onlyTheKitEntrysScanCarriesTheKitFlag() {
        val seen = LinkedHashSet<String>()
        for (scene in FakeScene.entries) {
            val b = RowsBed(scene)
            val rows = b.all(b.screens.rows)
            assertEquals(emptyList(), wrong(rows), "$scene: its cameras")
            seen += scans(rows)
            b.crashes.none()
        }

        val links = RowsBed(FakeScene.VAULTS)
        links.screens.actions.openSharing()
        links.m.onSnapshot(links.api.snapshot)
        links.press(IphoneSharingRows.LINKS)
        val linkRows = links.all(links.screens.rows)
        assertTrue(linkRows.any { it.id == IphoneLinksRows.TITLE }, "the bed: the Links page stands: ${linkRows.map { it.id }}")
        assertEquals(emptyList(), wrong(linkRows), "the Links page's cameras")
        seen += scans(linkRows)
        links.crashes.none()

        val gallery = RowsBed()
        for (page in gallery.pages()) {
            val rows = gallery.all(page)
            assertEquals(emptyList(), wrong(rows), "the gallery's cameras")
            seen += scans(rows)
        }
        gallery.crashes.none()

        assertEquals(EVERY_SCAN, seen, "every camera the shared code builds, each reached once at least")
    }

    /**
     * The check above bites, on a fixed sample built by the form as the rows build it: the kit's camera without the flag
     * and another camera with it are both named; the kit's camera with it and another without it pass.
     */
    @Test
    fun theCheckNamesAKitCameraWithoutTheFlagAndAnotherWithIt() {
        val b = RowsBed()
        val sample = b.form.list("sample", false, false, false) {
            listOf(
                b.form.scan(KIT_SCAN, IphoneText.Plain("kit"), true) { _ -> },
                b.form.scan("linkEntry.scan", IphoneText.Plain("link"), true, kitCode = true) { _ -> },
            )
        }
        assertEquals(
            listOf("$KIT_SCAN lacks the kit's flag", "linkEntry.scan carries the kit's flag"),
            wrong(b.all(sample)),
            "the wrong sample is named, camera by camera",
        )
        val right = b.form.list("sample", false, false, false) {
            listOf(
                b.form.scan(KIT_SCAN, IphoneText.Plain("kit"), true, kitCode = true) { _ -> },
                b.form.scan("linkEntry.scan", IphoneText.Plain("link"), true) { _ -> },
            )
        }
        assertEquals(emptyList(), wrong(b.all(right)), "the right sample passes")
        b.crashes.none()
    }

    private fun RowsBed.press(id: String) {
        val rows = all(screens.rows)
        val press = assertNotNull(rows.filterIsInstance<IphoneRow.Press>().singleOrNull { it.id == id }, "the bed: the press $id stands: ${rows.map { it.id }}")
        press.tap.press(emptyMap())
        m.onSnapshot(api.snapshot)
    }

    private companion object {
        const val KIT_SCAN = "kitEntry.scan"

        /** Every camera the shared code builds, the sent link's by its prefix. */
        val EVERY_SCAN = setOf(KIT_SCAN, "inviteEntry.scan", "linkEntry.scan", IphoneLinksRows.OPEN, "inputs.scan", "inputs.scan.disabled")
    }
}
