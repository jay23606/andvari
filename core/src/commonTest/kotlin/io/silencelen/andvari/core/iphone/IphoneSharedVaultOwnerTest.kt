package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.SeedOwner
import io.silencelen.andvari.core.app.SharedVaultOwnerSeam
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The iPhone's rows where a vault is chosen draw each shared vault's owner as core hands it, so that a vault another
 * person named to look like one of the person's own is told apart from it.
 *
 * Over the engine's fake on iOS: beside the personal vault, the person's own shared "Family", a look-alike "F" + U+0430 +
 * "mily" whose owner is a current contact this device calls "Robert Example", and "Fam" + U+0131 + "ly" (a dotless i)
 * whose owner is no contact here and whom the server calls "Family owner" (seeded through SharedVaultOwnerSeam).
 *
 * PROVES: in the new item's choice of the vault (IphoneItemNewRows, the rows `<editor>.into.<vault>`) and in an item's
 *   move and copy targets (IphoneItemRows, the rows `vault.item.move.to.<vault>.*`): (1) the look-alike's rows carry
 *   "Robert Example"; (2) the stranger's rows carry the fixed words for someone who is not a contact and not the name
 *   the server gives; (3) the rows of the person's own vaults carry neither, and the "yours" form where core hands one;
 *   (4) the look-alike's rows and the own "Family"'s rows read differently.
 * RED TODAY: both places draw the choice's name and nothing of its owner (IphoneItemNewRows.kt:109 `form.choice(...,
 *   IphoneText.Plain(v.name), null, ...)`, IphoneItemRows.kt:258 `IphoneText.Plain(t.name)`), and the choice carries no
 *   owner: the look-alike's rows read "F\u0430mily", with no "Robert Example".
 * GREEN WITH: the owner core hands with each choice drawn in its row (its detail line, say) in both places.
 */
class IphoneSharedVaultOwnerTest {
    private class Bed {
        val crashes = Crashes()
        val api = fake(FakeScene.VAULTS)
        val m: IphoneTrustModel = model(api, crashes, HandClock(1_000L).read)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = IphoneActions(m)
        val personal = FakeVaultContent.PERSONAL_VAULT_ID
        val item: String

        init {
            val f = assertNotNull(api.fakeContent, "the bed: the vault is open")
            SharedVaultOwnerSeam.seedShared(f, OWN, "Family", SeedOwner.Me)
            SharedVaultOwnerSeam.seedShared(f, THEIRS, LOOKALIKE, SeedOwner.Contact(LABEL))
            SharedVaultOwnerSeam.seedShared(f, STRANGER, STRANGERS, SeedOwner.NotAContact(SERVER_NAME))
            item = f.seedNote(personal, "Plans", "k9-note-text")
            m.onSnapshot(api.snapshot)
        }

        fun rows(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }

        fun tap(id: String) = (rows().single { it.id == id } as IphoneRow.Press).tap.press(emptyMap())

        /** Every text the rows whose id starts with [prefix] draw, joined. */
        fun drawn(prefix: String): String = rows().filter { it.id.startsWith(prefix) }.flatMap { r ->
            when (r) {
                is IphoneRow.Pick -> listOfNotNull(r.label.shown(), r.detail?.shown())
                is IphoneRow.Line -> listOf(r.text.shown())
                is IphoneRow.Press -> listOf(r.label.shown())
                else -> emptyList()
            }
        }.joinToString(" | ")
    }

    /** The checks every place makes, over [drawn]: the texts drawn for each vault. */
    private fun checked(where: String, drawn: Map<String, String>, personalOffered: Boolean) {
        val theirs = drawn.getValue(THEIRS)
        val stranger = drawn.getValue(STRANGER)
        val own = drawn.getValue(OWN)
        assertTrue(theirs.contains(LOOKALIKE) && own.contains("Family") && stranger.contains(STRANGERS), "the rig, $where: each vault's rows are drawn: $drawn")
        val mine = listOfNotNull(own, drawn[FakeVaultContent.PERSONAL_VAULT_ID].takeIf { personalOffered })
        val found = mapOf(
            "the look-alike carries this device's label for its owner" to theirs.contains(LABEL),
            "the stranger carries the words for someone who is not a contact" to stranger.contains(SharedVaultOwnerSeam.NOT_A_CONTACT),
            "the stranger never carries the server's name" to !stranger.contains(SERVER_NAME),
            "the person's own vaults carry no one's name" to mine.none { it.contains(LABEL) || it.contains(SERVER_NAME) || it.contains(SharedVaultOwnerSeam.NOT_A_CONTACT) },
            "the person's own vaults carry the form for their own" to mine.all { t -> SharedVaultOwnerSeam.YOURS.let { it == null || t.contains(it) } },
        )
        assertEquals(found.mapValues { true }, found, "$where: $drawn")
        assertNotEquals(own.replace("Family", ""), theirs.replace(LOOKALIKE, ""), "$where: the look-alike and the own vault read differently")
    }

    @Test
    fun theNewItemsVaultChoiceDrawsEachSharedVaultsOwner() {
        val b = Bed()
        b.tap("vault.add")
        b.tap("vault.add.login")
        val n = assertNotNull(b.m.addingItem, "the bed: a new item's editor stands").number
        val root = "${IphoneItemNewRows.ROOT}.$n.into."
        val ids = listOf(b.personal, OWN, THEIRS, STRANGER)
        assertTrue(ids.all { id -> b.rows().any { it.id == root + id } }, "the rig: every vault is offered: ${b.rows().map { it.id }.filter { it.startsWith(root) }}")
        checked("new item", ids.associateWith { b.drawn(root + it) }, personalOffered = true)
        b.crashes.none()
    }

    @Test
    fun theMoveAndCopyTargetsDrawEachSharedVaultsOwner() {
        val b = Bed()
        b.actions.openItem(b.item)
        b.m.onSnapshot(b.api.snapshot)
        b.tap("${IphoneItemRows.MOVE}.${b.item}")
        val root = "${IphoneItemRows.MOVE}.to."
        val ids = listOf(OWN, THEIRS, STRANGER)
        assertTrue(ids.all { id -> b.rows().any { it.id.startsWith("$root$id.") } }, "the rig: every other vault is a target: ${b.rows().map { it.id }.filter { it.startsWith(root) }}")
        checked("move or copy", ids.associateWith { b.drawn("$root$it.") }, personalOffered = false)
        b.crashes.none()
    }

    private companion object {
        const val OWN = "shared-owner-own"
        const val THEIRS = "shared-owner-theirs"
        const val STRANGER = "shared-owner-stranger"
        const val LOOKALIKE = "F\u0430mily"
        const val STRANGERS = "Fam\u0131ly"
        const val LABEL = "Robert Example"
        const val SERVER_NAME = "Family owner"
    }
}
