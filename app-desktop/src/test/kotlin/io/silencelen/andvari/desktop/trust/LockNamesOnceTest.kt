package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The lock screen names who is locked and on which server once, in the current app's quiet address line (§4.4); the
 * password sign-in names the same way with no empty title space; the moment the vault opens is named; an open list of
 * people with nobody in it says so; an answer on a page of its own stands over the foot of the window, not above its
 * cards.
 */
class LockNamesOnceTest {
    private fun src(name: String) = File("src/main/kotlin/io/silencelen/andvari/desktop/trust/$name").readText()
    private fun body(text: String, head: String) = text.substringAfter(head).substringBefore("\n}\n")

    private fun model(scene: FakeScene) = FakeScenes.desktopAt(scene).let { api ->
        api to TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
    }

    @Test
    fun theLockScreenNamesTheAccountAndTheServersFullAddressOnly() {
        val (api, _) = model(FakeScene.LOCKED)
        val locked = assertNotNull(api.snapshot.locked)
        val instance = locked.prompt.instance
        assertTrue(instance.name.isNotEmpty() && instance.origin.isNotEmpty())
        val lines = lockNaming(locked)
        // The design's rule (section 4.4): the account's email and the server's full origin, each whole, and no server name.
        assertEquals(listOf(assertNotNull(locked.prompt.email), instance.origin), listOf(lines.account, lines.origin))
        assertEquals(listOf("Account, ${locked.prompt.email}", "Server, ${instance.origin}"), listOf(lines.spokenAccount, lines.spokenServer))

        // Nothing else on the screen names them: no instance block, no large title, the field's label says what to type.
        val lock = body(src("AccountScreens.kt"), "internal fun LockScreen(")
        assertFalse(lock.contains("InstanceName(") || lock.contains("lockTitle(") || lock.contains("titleLarge"), lock)
        assertTrue(lock.indexOf("TwoQuietLines(lockNaming(locked))") in 0 until lock.indexOf("SecretField(UiText.ph(Placeholder.PASSWORD_FIELD)"))
        val line = body(src("TrustUi.kt"), "internal fun TwoQuietLines(")
        assertTrue(line.contains("onSurfaceVariant") && line.contains("bodyMedium") && line.contains("Person") && line.contains("Dns") && line.contains("monospacedOrigin("), "two quiet lines, each with its icon, the origin in the fixed-width face")
    }

    @Test
    fun theOriginInTheLineIsMonospacedAndTheWordsAreUnchanged() {
        val styled = monospacedOrigin("Master password for a@b.example on Home (https://home.example)", "https://home.example")
        assertEquals("Master password for a@b.example on Home (https://home.example)", styled.text)
        val span = styled.spanStyles.single()
        assertEquals("https://home.example", styled.text.substring(span.start, span.end))
        assertTrue(monospacedOrigin("no origin here", "https://x.example").spanStyles.isEmpty())
    }

    @Test
    fun thePasswordSignInNamesTheServersFullAddressAloneBeforeAndAfterAnAddressIsTyped() {
        val (api, _) = model(FakeScene.SIGN_IN)
        val screen = assertIs<EntryScreen.SignIn>(api.snapshot.entry)
        assertNull(signInNaming(screen, "").account)
        val typed = signInNaming(screen, "bo@example.com")
        val instance = screen.prompt.instance
        assertEquals(listOf(null, instance.origin), listOf(typed.account, typed.origin), "the server's full address alone; the email is its own field")
        val signIn = body(src("AccountEntryScreens.kt"), "internal fun SignInScreen(")
        assertFalse(signIn.contains("InstanceName(") || signIn.contains("Title("), "named once, with no large title slot")
        assertTrue(signIn.contains("TwoQuietLines(signInNaming(screen, email))"), "the server's full address stands alone above the email field, before and after it is typed")
    }

    @Test
    fun theMomentTheVaultOpensIsNamedAndDraws() {
        val section = body(src("VaultItemsScreens.kt"), "internal fun VaultItemsSection(")
        val nullBranch = section.substringAfter("val c = content ?: return").substringBefore("val state by")
        assertTrue(nullBranch.contains("header()") && nullBranch.contains("VaultOpening()"))
        assertTrue(body(src("VaultItemsScreens.kt"), "internal fun VaultOpening(").contains("Placeholder.VAULT_OPENING"))
        val scene = ImageComposeScene(480, 400, Density(1f)) { MaterialTheme { Column { VaultOpening() } } }
        try {
            scene.render()
        } finally {
            scene.close()
        }
    }

    @Test
    fun anOpenListOfPeopleWithNobodyInItSaysSo() {
        val (api, m) = model(FakeScene.CONTACTS)
        for (c in assertNotNull(api.snapshot.account?.contacts).contacts) m.run({ contacts.removeContact(c) })
        val account = assertNotNull(api.snapshot.account)
        assertTrue(assertNotNull(account.contacts).contacts.isEmpty())
        val people = body(src("PeopleScreens.kt"), "internal fun PeopleSection(")
        assertTrue(people.contains("if (screen.contacts.isEmpty()) Say(UiText.ph(Placeholder.PEOPLE_NONE)"))
        assertTrue(people.indexOf("Placeholder.PEOPLE_NONE") < people.indexOf("Placeholder.CLOSE"))
        val scene = ImageComposeScene(480, 600, Density(1f)) { MaterialTheme { Column { PeopleSection(m, api.snapshot, account) } } }
        try {
            scene.render()
        } finally {
            scene.close()
        }
    }

    @Test
    fun anAnswerOnAPageOfItsOwnStandsAtTheFootOfTheWindowNotAboveTheCards() {
        val pages = body(src("AccountScreens.kt"), "private fun SignedInPages(")
        val own = pages.substringAfter("else -> Box(Modifier.fillMaxSize()) {")
        assertTrue(own.contains("AttentionArea(model, s, account, page, fork, go, saidInPlace = false)"))
        assertTrue(own.contains("Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 16.dp)) { SaidHere(model, s) }"))
        val pageAt = own.indexOf("PageColumn(scroll) {")
        assertTrue(pageAt >= 0, "the page column is found")
        assertTrue(pageAt < own.indexOf("SaidHere(model, s)"), "drawn over the page, after it")
        // The vault page keeps it in its attention area, above the list, as the current app's vault window does.
        assertTrue(body(src("AccountScreens.kt"), "private fun AttentionArea(").contains("if (saidInPlace) SaidHere(model, s)"))
    }
}
