package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The empty state of a list: the Mark's variant [IphoneMarkVariant.EMPTY], the empty-hoard diamond, stands directly
 * over the line that says a list holds nothing, on the vault's list, the Trash and the people's page. The line keeps
 * its id, its look and its words; the Mark is a row of its own, under the line's id with ".mark" after it, and stands
 * nowhere else. Today's Mark is the brand's, and stays so where nothing names a variant.
 */
class IphoneEmptyMarkTest {
    private fun seen(b: RowsBed) = b.m.onSnapshot(b.api.snapshot)

    private fun ids(b: RowsBed): List<String> = b.all(b.screens.rows).map { it.id }.filter { !it.startsWith("frame.") }

    private fun fakeContent(b: RowsBed): FakeVaultContent = assertNotNull(b.api.fake.fakeContent, "the bed: the vault is open")

    /** The open vault of the scene, read once. */
    private fun vault(): RowsBed = RowsBed(FakeScene.VAULTS).also { seen(it) }

    /**
     * The row [line] stands directly after an empty Mark of its own id with ".mark", and that Mark is the list's only
     * empty Mark; the line is quiet and says [words].
     */
    private fun assertMarkOver(b: RowsBed, line: String, words: IphonePlaceholder) {
        val l = b.screens.rows
        val ids = ids(b)
        val mark = "$line.mark"
        val at = ids.indexOf(line)
        assertTrue(at > 0, "the line stands: $ids")
        assertEquals(mark, ids[at - 1], "the Mark stands directly over the line: $ids")
        val m = b.row<IphoneRow.Mark>(l, mark)
        assertEquals(IphoneMarkVariant.EMPTY, m.variant, "$mark: the empty variant")
        val marks = b.all(l).filterIsInstance<IphoneRow.Mark>()
        assertEquals(listOf(mark), marks.map { it.id }, "one Mark on the page: $ids")
        val shown = b.row<IphoneRow.Line>(l, line)
        assertEquals(IphoneLineLook.QUIET, shown.look, "$line: still the quiet line")
        assertEquals(words, assertIs<IphoneText.Ph>(shown.text).placeholder, "$line: still its own words")
        assertEquals(IphoneSentences.placeholder(words).shown(), shown.text.shown(), "$line: its words byte for byte")
        b.crashes.none()
    }

    private fun assertNoEmptyMark(b: RowsBed, what: String) {
        val marks = b.all(b.screens.rows).filterIsInstance<IphoneRow.Mark>().filter { it.variant == IphoneMarkVariant.EMPTY }
        assertTrue(marks.isEmpty(), "$what: no empty Mark: ${ids(b)}")
    }

    /** Attack: the variant missing, today's Mark turned into the diamond, or a third variant standing for a size. */
    @Test
    fun theMarkHasAnEmptyVariantAndTodaysMarkStaysTheBrand() {
        assertEquals(listOf(IphoneMarkVariant.BRAND, IphoneMarkVariant.EMPTY), IphoneMarkVariant.entries.toList(), "two variants")
        assertEquals(IphoneMarkVariant.BRAND, IphoneRow.Mark("case.mark").variant, "no variant named: the brand's Mark")
        assertEquals(IphoneMarkVariant.EMPTY, IphoneRow.Mark("case.mark", variant = IphoneMarkVariant.EMPTY).variant)
        val gallery = RowsBed()
        val words = gallery.screens.gallery(0)
        assertEquals(IphoneMarkVariant.BRAND, gallery.row<IphoneRow.Mark>(words, "words.mark").variant, "the gallery's Mark: the brand's")
        gallery.crashes.none()
    }

    /** Attack: an empty vault without the diamond, the diamond under the line or apart from it, or other words. */
    @Test
    fun anEmptyVaultDrawsTheDiamondOverItsLine() {
        val b = vault()
        assertMarkOver(b, IphoneVaultRows.EMPTY, IphonePlaceholder.VAULT_EMPTY)
        assertFalse(IphoneVaultRows.ITEMS in ids(b), "no entries")
    }

    /** Attack: a search that finds nothing drawn without the diamond, as Android draws it over that line too. */
    @Test
    fun aSearchThatFindsNothingDrawsTheDiamondOverItsLine() {
        val b = vault()
        fakeContent(b).seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-note-body")
        seen(b)
        // The search field is typed into on the list drawn last, as a person types into what they see.
        assertTrue(IphoneVaultRows.SEARCH in ids(b), "the bed: the search field stands")
        b.screens.typed(IphoneVaultRows.SEARCH, "zzzz-none")
        assertMarkOver(b, IphoneVaultRows.EMPTY, IphonePlaceholder.VAULT_NO_MATCH)
    }

    /** Attack: a vault that holds an item still drawing the diamond. */
    @Test
    fun aVaultWithAnItemDrawsNoDiamond() {
        val b = vault()
        fakeContent(b).seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-note-body")
        seen(b)
        assertTrue(IphoneVaultRows.ITEMS in ids(b), "the bed: the entries stand: ${ids(b)}")
        assertFalse("${IphoneVaultRows.EMPTY}.mark" in ids(b), "no Mark: ${ids(b)}")
        assertNoEmptyMark(b, "a vault with an item")
        b.crashes.none()
    }

    /** Attack: an empty Trash without the diamond, or a Trash with an item drawing one. */
    @Test
    fun anEmptyTrashDrawsTheDiamondOverItsLineAndAFullOneNone() {
        val b = vault()
        b.screens.actions.openTrash {}
        seen(b)
        assertMarkOver(b, IphoneVaultRows.TRASH_EMPTY, IphonePlaceholder.VAULT_EMPTY)

        val c = vault()
        fakeContent(c).seedDeleted(FakeVaultContent.PERSONAL_VAULT_ID, "k9-gone", "k9-user", 2)
        seen(c)
        c.screens.actions.openTrash {}
        seen(c)
        assertTrue(ids(c).any { it.startsWith("vault.trash.") && it.endsWith(".purge") }, "the bed: an item in the Trash: ${ids(c)}")
        assertFalse(IphoneVaultRows.TRASH_EMPTY in ids(c), "the bed: no empty line: ${ids(c)}")
        assertNoEmptyMark(c, "a Trash with an item")
        c.crashes.none()
    }

    /** The people's page opened from the Sharing page, with nobody left in the engine's contacts where [nobody]. */
    private fun people(nobody: Boolean): RowsBed {
        val b = vault()
        val session = assertNotNull(b.api.fake.session, "the bed: signed in")
        session.account.addContact("Ann", compared = true)
        b.api.fake.script.changed()
        seen(b)
        b.screens.actions.openSharing()
        seen(b)
        b.row<IphoneRow.Press>(b.screens.rows, IphoneSharingRows.PEOPLE_OPEN).tap.press(emptyMap())
        seen(b)
        assertTrue(IphonePeopleRows.TITLE in ids(b), "the bed: the people's page: ${ids(b)}")
        if (nobody) {
            session.account.contacts.clear()
            b.api.fake.script.changed()
            seen(b)
        }
        return b
    }

    /** Attack: nobody to draw without the diamond, the diamond away from the line, or a person drawing one. */
    @Test
    fun anEmptyPeoplePageDrawsTheDiamondOverItsLineAndAPersonNone() {
        val b = people(nobody = true)
        assertEquals(
            listOf(IphonePeopleRows.TITLE, "${IphonePeopleRows.EMPTY}.mark", IphonePeopleRows.EMPTY, IphonePeopleRows.CLOSE),
            ids(b).filter { it.startsWith(IphonePeopleRows.ROOT) },
            "the title, the Mark, the line, Close",
        )
        assertMarkOver(b, IphonePeopleRows.EMPTY, IphonePlaceholder.PEOPLE_EMPTY)

        val c = people(nobody = false)
        assertFalse(IphonePeopleRows.EMPTY in ids(c), "the bed: a person: ${ids(c)}")
        assertNoEmptyMark(c, "a page with a person")
        c.crashes.none()
    }

    /** Attack: an empty Mark standing on any screen of any scene apart from a line of its own id. */
    @Test
    fun noSceneDrawsAnEmptyMarkApartFromItsLine() {
        for (scene in FakeScene.entries) {
            val b = RowsBed(scene)
            seen(b)
            val rows = b.all(b.screens.rows)
            rows.forEachIndexed { i, r ->
                if (r is IphoneRow.Mark && r.variant == IphoneMarkVariant.EMPTY) {
                    val next = rows.getOrNull(i + 1)
                    assertIs<IphoneRow.Line>(next, "$scene: a line under ${r.id}")
                    assertEquals(r.id, next.id + ".mark", "$scene: the Mark carries its line's id")
                }
            }
            b.crashes.none()
        }
    }
}
