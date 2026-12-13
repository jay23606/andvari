package io.silencelen.andvari.app.autofill

import android.view.View
import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.VaultItem
import io.silencelen.andvari.core.client.autofill.CardFill
import io.silencelen.andvari.core.client.autofill.FieldKind
import io.silencelen.andvari.core.client.autofill.FormKind
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Only a field the person can see gets a value: a field the structure shows hidden (itself or a node above it not
 * VISIBLE, or see-through), or with no width or no height, is never a fill target and never counts toward a form.
 * A hidden field beside the card fields of the same frame is the classic road to skim a card; a zero-size password
 * box beside a login form would take the password unseen.
 */
class HiddenFieldsGetNothingTest {
    private class Node(
        override val autofillId: String?,
        override val webDomain: String? = null,
        override val htmlInfo: Any? = null,
        override val visibility: Int = View.VISIBLE,
        override val width: Int = 300,
        override val height: Int = 40,
        override val alpha: Float = 1f,
        val children: List<Node> = emptyList(),
    ) : WalkNode<Node, String> {
        override val className: String? = null
        override val webScheme: String? = null
        override val importantForAutofill: Int = 0
        override val childCount: Int get() = children.size
        override fun getChildAt(index: Int): Node = children[index]
    }

    private val html = Any()

    /** What each test field is, as the classifier would read it from its signals. */
    private val kinds = mapOf(
        "pan" to FieldKind.CC_NUMBER, "exp" to FieldKind.CC_EXP, "csc" to FieldKind.CC_CSC,
        "name-hidden" to FieldKind.CC_NAME, "name-gone-above" to FieldKind.CC_NAME, "postal-clear" to FieldKind.CC_POSTAL,
        "user" to FieldKind.USERNAME, "pass" to FieldKind.PASSWORD, "pass-flat" to FieldKind.PASSWORD, "pass-thin" to FieldKind.PASSWORD,
    )

    /** A browser page: the card frame of the processor, with three hidden card fields beside three shown ones. */
    private fun cardPage(): Node = Node(
        "root",
        children = listOf(
            Node(
                "frame", webDomain = "js.pay.example", htmlInfo = html,
                children = listOf(
                    Node("pan", htmlInfo = html),
                    Node("exp", htmlInfo = html),
                    Node("csc", htmlInfo = html),
                    Node("name-hidden", htmlInfo = html, visibility = View.INVISIBLE),
                    Node("box", htmlInfo = html, visibility = View.GONE, children = listOf(Node("name-gone-above", htmlInfo = html))),
                    Node("postal-clear", htmlInfo = html, alpha = 0f),
                ),
            ),
        ),
    )

    /** An app's sign-in screen: a user name and a password shown, two zero-size password boxes next to them. */
    private fun loginScreen(): Node = Node(
        "root",
        children = listOf(
            Node("user"),
            Node("pass"),
            Node("pass-flat", height = 0),
            Node("pass-thin", width = 0),
        ),
    )

    private fun targets(root: Node, browser: Boolean): List<String> =
        StructureParser.fillTargets(StructureParser.walkTree<Node, String>(listOf(root), browser).kept, framesShown = false).map { it.id }

    private fun form(ids: List<String>, pkg: String, domain: String?, focus: String): FormOf<String> {
        val fields = ids.filter { it in kinds }.map { FieldOf(it, kinds.getValue(it), domain, autofillType = 1) }
        val cc = fields.filter { it.kind != FieldKind.USERNAME && it.kind != FieldKind.PASSWORD }
        return FormOf(fields - cc.toSet(), pkg, cc, if (cc.isEmpty()) FormKind.LOGIN else FormKind.CARD, focus)
    }

    private val card = VaultItem(
        "c1", "", 0L, 0L,
        ItemDoc(type = "card", name = "Visa", card = CardData(cardholderName = "Card Holder", number = "4242424242424242", expMonth = "07", expYear = "2031", securityCode = "987", postalCode = "90210")),
    )

    @Test
    fun aHiddenCardFieldInTheSameFrameGetsNothing_theShownOnesStillFill() {
        val ids = targets(cardPage(), browser = true)
        assertEquals(listOf("pan", "exp", "csc"), ids.filter { it in kinds }, "only the shown card fields are fill targets")
        // In a verified browser one pick fills: the values ride the row for the shown fields only.
        val f = form(ids, "com.android.chrome", "js.pay.example", "pan")
        val row = FillPlan.rows(listOf(card), f, FillPlan.Asker.VerifiedBrowser).filterIsInstance<FillRow.Card<String>>().single()
        assertEquals(setOf("pan", "exp", "csc"), row.values.map { it.first }.toSet())
        assertEquals(CardFill.Value.Text("4242424242424242"), row.values.first { it.first == "pan" }.second)
        // In an app, the card confirm returns the same three, and nothing for a hidden one.
        val result = assertNotNull(FillPlan.cardResult(card, form(ids, "com.example.shop", "js.pay.example", "pan")))
        assertEquals(setOf("pan", "exp", "csc"), result.map { it.first }.toSet())
    }

    @Test
    fun aZeroSizePasswordBoxGetsNothing_theShownLoginStillFills() {
        val ids = targets(loginScreen(), browser = false)
        assertEquals(listOf("user", "pass"), ids.filter { it in kinds })
        val login = VaultItem("l1", "", 0L, 0L, ItemDoc(type = "login", name = "Shop", login = LoginData(username = "u-a1", password = "pw-a1", uris = listOf("androidapp://com.example.shop"))))
        val values = assertNotNull(FillPlan.appLoginResult(login, form(ids, "com.example.shop", null, "user")))
        assertEquals(listOf("user" to "u-a1", "pass" to "pw-a1"), values)
    }

    @Test
    fun theWalkMarksWhatIsShownAndWhatIsNot() {
        val kept = (StructureParser.walkTree<Node, String>(listOf(cardPage()), true).kept + StructureParser.walkTree<Node, String>(listOf(loginScreen()), false).kept)
            .associate { it.id to it.shown }
        for (id in listOf("pan", "exp", "csc", "user", "pass")) assertEquals(true, kept[id], id)
        for (id in listOf("name-hidden", "name-gone-above", "postal-clear", "pass-flat", "pass-thin")) assertEquals(false, kept[id], id)
    }

    @Test
    fun theParserClassifiesOnlyTheFillTargets() {
        val parser = File("src/main/kotlin/io/silencelen/andvari/app/autofill/StructureParser.kt").readText()
        val parse = parser.substringAfter("fun parse(structure: AssistStructure, focusedId: AutofillId?): ParsedForm {").substringBefore("\n    }\n")
        val targets = parse.indexOf("fillTargets(walked, framesShownBy(appPackage))")
        assertTrue(targets >= 0, "the parse takes the fill targets: $parse")
        val classified = parse.indexOf("refine(candidates.map")
        assertTrue(classified >= 0, "the parse classifies its candidates: $parse")
        assertTrue(targets < classified, "hidden fields never count toward the form")
        assertTrue(!parse.contains("fillableFrames("), "no path around the shown rule")
        val platform = parser.substringAfter("internal class PlatformNode(").substringBefore("\n}\n")
        for (read in listOf("node.visibility", "node.width", "node.height", "node.alpha")) assertTrue(platform.contains(read), read)
    }
}
