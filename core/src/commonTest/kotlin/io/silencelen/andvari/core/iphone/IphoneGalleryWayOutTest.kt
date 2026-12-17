package io.silencelen.andvari.core.iphone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The gallery's ways out drawn in the bar as their words ([IphoneForm.backWords], [IphoneRow.Back.barRole]): Cancel at the
 * bar's leading edge and Done at its trailing edge, each the only way out of a page of its own and alone on its edge of
 * the bar, as a sheet of the app draws them; the system's way back stays on the page of words. A press on each says so on
 * its page's line and changes nothing outside the gallery.
 */
class IphoneGalleryWayOutTest {
    private companion object {
        /** The words each way out is drawn with, as the form makes a sheet's way out: Cancel's and Done's. */
        val WORDS = listOf(IphoneBarWord.CANCEL, IphoneBarWord.DONE)

        /** What a press on the way out drawn in each role says on its page's line. */
        val SAYS = mapOf(
            IphoneBarRole.CANCEL to listOf("pressed", "back", "cancel"),
            IphoneBarRole.CONFIRM to listOf("pressed", "back", "confirm"),
        )
    }

    /** Each page of the gallery by its number, with the ways back that stand at its top level. */
    private fun waysByPage(b: RowsBed): Map<Int, List<IphoneRow.Back>> =
        (0 until b.screens.galleryPages).associateWith { p -> b.screens.gallery(p).rows.filterIsInstance<IphoneRow.Back>() }

    /** The number of the page whose way back is drawn as [word], or null where no page has one. */
    private fun pageOf(b: RowsBed, word: IphoneBarWord): Int? =
        waysByPage(b).entries.firstOrNull { (_, ways) -> ways.any { it.barRole == word.role } }?.key

    /** Attack: a role a way out may have that no way back of the gallery is drawn in. */
    @Test
    fun theGalleryHoldsAWayBackInEveryRoleAWayOutMayHave() {
        val b = RowsBed()
        val ways = b.pages().flatMap { b.all(it) }.filterIsInstance<IphoneRow.Back>()
        val roles = ways.map { it.barRole }.toSet()
        assertEquals(setOf<IphoneBarRole?>(null) + WORDS.map { it.role }, roles, "the system's way back, Cancel and Done: ${ways.map { it.id }}")
        b.crashes.none()
    }

    /**
     * Attack: a way out on a page with another way back, beside another press at its edge of the bar, sharing a page with
     * the other way out, or made otherwise than the form makes a sheet's way out.
     */
    @Test
    fun eachWayOutIsTheOnlyWayOffAPageOfItsOwnAndAloneOnItsEdge() {
        val b = RowsBed()
        val pages = HashSet<Int>()
        for (word in WORDS) {
            val at = waysByPage(b).filterValues { ways -> ways.any { it.barRole == word.role } }.keys
            assertEquals(1, at.size, "${word.name}: drawn on one page: $at")
            val p = at.single()
            assertTrue(pages.add(p), "${word.name}: a page of its own: $p")
            val l = b.screens.gallery(p)
            val all = b.all(l)
            assertEquals(1, all.count { it is IphoneRow.Back }, "${word.name}: the only way back of page $p: ${all.map { it.id }}")
            val way = l.rows.filterIsInstance<IphoneRow.Back>().single()
            assertEquals<IphoneBarRole?>(word.role, way.barRole, way.id)
            val onEdge = all.filterIsInstance<IphoneRow.Press>().filter { it.place == word.place }
            assertTrue(onEdge.isEmpty(), "${way.id} stands alone at ${word.place}: ${onEdge.map { it.id }}")
            // Made by the form as a sheet's way out is: the tap of a way back, enabled, in the gallery's plain words.
            assertEquals(listOf("back", way.id), way.tap.offer, way.id)
            assertTrue(way.enabled, way.id)
            assertTrue(way.label is IphoneText.Plain, "${way.id}: the gallery's plain words")
        }
        b.crashes.none()
    }

    /** Attack: a press on a way out that says nothing, stays in flight, faults or changes the screen on show. */
    @Test
    fun aPressOnEachWayOutIsSaidOnItsPageAndChangesNothingOutsideTheGallery() {
        val b = RowsBed()
        val shown = b.screens.rows.screenKey
        for (word in WORDS) {
            val p = assertNotNull(pageOf(b, word), "${word.name}: a page of the gallery")
            val way = b.screens.gallery(p).rows.filterIsInstance<IphoneRow.Back>().single()
            way.tap.press(emptyMap())
            val said = b.all(b.screens.gallery(p)).filterIsInstance<IphoneRow.Line>().singleOrNull { it.id.endsWith(".said") }
            val text = assertNotNull(said, "${way.id}: the page's said line").text
            assertEquals(SAYS[word.role], (text as IphoneText.Plain).text.split(IphoneGallery.PARTS), way.id)
            assertFalse(b.form.running(way.id), "${way.id}: its run ended")
        }
        assertEquals(shown, b.screens.rows.screenKey, "the screen on show is the one before")
        assertNull(b.m.wentWrong.value, "nothing went wrong")
        b.crashes.none()
    }
}
