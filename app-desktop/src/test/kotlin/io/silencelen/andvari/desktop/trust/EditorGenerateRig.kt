package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.GeneratorSettings
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.content.ContentNoticeKind
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame

/**
 * The rig of the tests that vault health's offer of a new password saves it first, and that the item editor reports its
 * unsaved work. No placeholder here: the names the change supplies are in [EditorGenerateSeam].
 */
internal object EditorGenerateRig {
    /** The login's password before the offer. */
    const val OLD_PW = "old-pw-fake"

    /** The login's notes: a field the offer's save must keep. */
    const val NOTES = "door code 4417"

    /** The login's two web addresses: the second is one the editor does not show, and the save must keep it too. */
    val URIS = listOf("https://bank.example", "https://login.bank.example")

    /**
     * A vault holding one login, "Bank" (user name "ana", [OLD_PW], [NOTES], the two [URIS], marked a favourite),
     * over the fake content. [offerOpen]: vault health is open, the person answered that the site refused the login's
     * password, and the offer of a new password for it stands, as on the screen at the moment of the press.
     */
    class Bed(offerOpen: Boolean) {
        val fake = FakeVaultContent()
        val bank: String = fake.seed(
            FakeVaultContent.PERSONAL_VAULT_ID,
            ItemDoc(type = "login", name = "Bank", notes = NOTES, favorite = true, login = LoginData(username = "ana", password = OLD_PW, uris = URIS)),
        )

        init {
            if (offerOpen) {
                fake.openHealth()
                fake.startCheckRun(false)
                assertEquals(bank, fake.state.health?.run?.itemId, "bed: the check run starts on the login")
                val r = runBlocking { fake.recordCheck(bank, "bad") }
                assertFalse(r is ActionResult.Failed, "bed: the answer that the site refused the password is recorded: $r")
                assertEquals(bank, fake.state.health?.offerBad?.itemId, "bed: vault health offers a new password for the login")
            }
        }
    }

    /** One save of a login the screen asked the content for: what it asked, its answer, and the content's notice kind right after. */
    class LoginSave(val itemId: String?, val input: LoginInput, val vaultId: String?) {
        var result: ActionResult? = null
        var noticeKind: ContentNoticeKind? = null
    }

    /**
     * [inner] as the screen sees it, watched: every password generated through it is kept in [generated], every login
     * save in [saves]; and [events] takes, in order, "generated", "save asked" and "save answered" (the tests add their
     * own entries to the same list). Everything else goes to [inner] unchanged.
     */
    class Watched(private val inner: VaultContent, val events: MutableList<String>) : VaultContent by inner {
        val generated = ArrayList<String>()
        val saves = ArrayList<LoginSave>()

        override fun generatePassword(settings: GeneratorSettings): String =
            inner.generatePassword(settings).also {
                generated += it
                events += "generated"
            }

        override suspend fun saveLogin(itemId: String?, input: LoginInput, vaultId: String?): ActionResult {
            val s = LoginSave(itemId, input, vaultId)
            saves += s
            events += "save asked"
            val r = inner.saveLogin(itemId, input, vaultId)
            s.result = r
            s.noticeKind = inner.state.noticeKind
            events += "save answered"
            return r
        }
    }

    /** A list for the editor's reports that also puts each one, in order, among [events] ("reported true", "reported false"). */
    fun reportsInto(events: MutableList<String>): MutableList<Boolean> = object : ArrayList<Boolean>() {
        override fun add(element: Boolean): Boolean {
            events += "reported $element"
            return super.add(element)
        }
    }

    /** The fake desktop interface with [own] as its open vault's content. */
    class WithContent(private val inner: FakeDesktopAppApi, private val own: VaultContent) : DesktopAppApi by inner, AskAgainApi by inner {
        override val content: VaultContent? get() = inner.content?.let { own }
    }

    /** The computer's model over the open vault, its content [own]. */
    fun model(own: VaultContent): TrustModel {
        val api = WithContent(FakeScenes.desktopAt(FakeScene.VAULTS), own)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        assertSame(own, m.content.value, "rig: the screens work on the watched content")
        return m
    }

    /** The drawn lines once [text] is among them: redraws up to 20 times (no sleep), then answers what is drawn. */
    fun showing(d: RestoreTestKit.Drawn, text: String): List<String> {
        var l = d.lines()
        var n = 0
        while (text !in l && n++ < 20) l = d.lines()
        return l
    }
}
