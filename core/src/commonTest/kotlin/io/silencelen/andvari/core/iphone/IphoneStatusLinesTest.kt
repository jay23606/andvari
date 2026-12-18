package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * A status line ([IphoneRow.Line.announceKey]) is one that appears because of what the person just did, and a screen
 * reader says it once. Seven lines are: the kit's line above a new kit after three wrong entries, the kit's line after
 * a screenshot of it, the lock screen's line after five wrong answers, the ask's line after a wrong answer, the
 * import's closing line on the done step when rows were left out, the bad-password offer's next step on its login's
 * page once the save of its new password answered done, and the offer's note that the new password is saved, said once
 * in the open vault when that save answered done after its login's page had gone. Their own tests prove each one is;
 * this one proves that no other line of any drawn screen is.
 */
class IphoneStatusLinesTest {
    private val statusIds = setOf(
        IphoneKitRows.ENTRY + "void",
        IphoneKitRows.VAULT + "void",
        IphoneKitRows.ENTRY + "screenshot",
        IphoneKitRows.VAULT + "screenshot",
        "lock.askLocked",
        IphoneAskAgainRows.SAID,
        IphoneImportRows.CLOSING,
        IphoneVaultRows.OFFER_STEP,
        IphoneVaultRows.OFFER_SAVED,
    )

    private fun others(place: String, list: IphoneRowList, b: RowsBed): List<String> =
        b.all(list).filter { it is IphoneRow.Line && it.announceKey != null && it.id !in statusIds }.map { "$place: ${it.id}" }

    /** Attack: a line of a screen of any scene, of the open vault or of the gallery carries an announce key. */
    @Test
    fun noOtherLineOfAnyScreenIsAStatusLine() {
        val found = ArrayList<String>()
        var lines = 0
        assertTrue(FakeScene.entries.size in 1..500, "the bed: a bounded walk")
        for (scene in FakeScene.entries) {
            val b = RowsBed(scene)
            lines += b.all(b.screens.rows).count { it is IphoneRow.Line }
            found += others(scene.name, b.screens.rows, b)
            b.pages().forEachIndexed { i, page -> found += others("${scene.name} gallery $i", page, b) }
            b.crashes.none()
        }
        val b = RowsBed()
        val crashes = Crashes()
        val (_, m) = openVault(crashes)
        val open = IphoneScreens(m, crashes.scope, { })
        lines += b.all(open.rows).count { it is IphoneRow.Line }
        found += others("open vault", open.rows, b)
        assertTrue(lines > 0, "the bed: the walk met lines")
        assertTrue(found.isEmpty(), "lines that are no status line carry an announce key: $found")
        b.crashes.none()
        crashes.none()
    }
}
