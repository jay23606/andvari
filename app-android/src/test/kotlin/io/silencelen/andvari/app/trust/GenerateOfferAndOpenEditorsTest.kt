package io.silencelen.andvari.app.trust

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.tooling.CompositionData
import androidx.compose.runtime.tooling.CompositionGroup
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import io.silencelen.andvari.app.AndvariTheme
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.GeneratorSettings
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.LockCutKind
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.client.items.ItemFailure
import io.silencelen.andvari.core.client.items.VaultAccess
import io.silencelen.andvari.core.client.items.VaultStanding
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Vault health's offer of a new password beside the editors the person opens, on the phone's drawn vault screens. The
 * offer makes no report of unsaved work of its own, so an editor open with typing in it keeps its mark and a lock says
 * it was cut. While the offer's save runs, Add and an item's Edit are disabled, so no editor opens
 * meanwhile; every other press that writes the login (Delete, Remove of its passkey, Restore of an earlier version,
 * Copy and Move to a vault) is disabled and writes nothing, even run past its disabled mark, while Show and Copy of its
 * password stay. A failed offer never replaces an editor that is open, and then holds no password at all: it was never
 * saved, so nothing is lost, and no later editor opens with it or its failure. With no editor open, the failed save's
 * new password is held by the login's editor alone, and goes with it once it is saved. What is
 * typed in an open editor survives a trip to vault health, drawn over it, and goes with a Discard; so do the files added
 * to it or removed from it, held by one draft of its files from the editor's opening to its closing. Every editor the
 * offer opens or leaves open opens through the kept form: it reads no stored secret, and its draft holds none; a Save
 * in one opened before the offer's save is refused as changed elsewhere, so the new password stays; and a field the
 * offer could not read is kept as stored by the Save of the editor its failure opens.
 */
/**
 * An activity whose own words fall back as [EditorGenerateRig.LibraryWordsStandIn]'s do: a window it opens (a dialog)
 * reads the library's words from it, and those are not compiled into this module's unit tests.
 */
internal class WordsActivity : ComponentActivity() {
    private val words by lazy { EditorGenerateRig.LibraryWordsStandIn(baseContext).resources }

    override fun getResources(): android.content.res.Resources = if (baseContext == null) super.getResources() else words
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h3000dp")
class GenerateOfferAndOpenEditorsTest {
    private val newPassword = UiText.ph(Placeholder.HEALTH_NEW_PASSWORD).shown()
    private val edit = UiText.ph(Placeholder.ITEM_EDIT_BUTTON).shown()
    private val add = UiText.ph(Placeholder.ITEM_ADD).shown()
    private val save = UiText.ph(Placeholder.ITEM_SAVE).shown()
    private val username = UiText.ph(Placeholder.ITEM_USERNAME).shown()
    private val discard = UiText.ph(Placeholder.ITEM_DISCARD).shown()
    private val delete = UiText.ph(Placeholder.ITEM_DELETE).shown()
    private val restore = UiText.ph(Placeholder.TRASH_RESTORE).shown()
    private val history = UiText.ph(Placeholder.HISTORY).shown()
    private val moveOrCopy = UiText.ph(Placeholder.MOVE_OR_COPY).shown()
    private val copyTo = UiText.ph(Placeholder.COPY_TO_VAULT).shown()
    private val moveTo = UiText.ph(Placeholder.MOVE_TO_VAULT).shown()
    private val copy = UiText.ph(Placeholder.ITEM_COPY).shown()
    private val removePasskey = UiText.ph(Placeholder.ITEM_PASSKEY_REMOVE).shown()
    private val removeFile = UiText.ph(Placeholder.ATTACHMENT_REMOVE).shown()

    /** Every activity a case drew. */
    private val opened = mutableListOf<ActivityController<*>>()

    /**
     * Closes every activity the case drew and runs the main thread dry, so nothing the drawing started outlives the
     * case. A screen left open keeps its waits running, the copied line's among them: one that ends after the case
     * would post to Compose's shared main-thread dispatcher once the next test has emptied the main queue, and leave
     * that dispatcher stuck for every later test in the same process.
     */
    @After
    fun closeTheWindows() {
        opened.forEach { it.pause().stop().destroy() }
        shadowOf(Looper.getMainLooper()).idle()
    }

    /**
     * [inner] as the screen sees it: each password it makes is kept in [made], each report of unsaved work in [reports],
     * each login save's answer in [answers]; a login save waits at [gate] while one is set.
     */
    private class Watch(private val inner: VaultContent) : VaultContent by inner {
        val made = ArrayList<String>()
        val reports = ArrayList<Boolean>()
        val answers = ArrayList<ActionResult>()
        var gate: CompletableDeferred<Unit>? = null

        override fun generatePassword(settings: GeneratorSettings): String = inner.generatePassword(settings).also { made += it }

        override fun editorUnsaved(unsaved: Boolean) {
            reports += unsaved
            inner.editorUnsaved(unsaved)
        }

        override suspend fun saveLogin(itemId: String?, input: LoginInput, vaultId: String?): ActionResult {
            gate?.await()
            return inner.saveLogin(itemId, input, vaultId).also { answers += it }
        }

        /** Each write of an item other than a login's save that reached the content, in order: what it was and on which item. */
        val writes = ArrayList<String>()

        /** Each hidden value read straight from the content, in order. */
        val reads = ArrayList<SecretField>()

        /** A field read as nothing, as a value the shared code cannot read; null: every field reads. */
        var unread: SecretField? = null

        override suspend fun deleteItem(itemId: String): ActionResult {
            writes += "delete $itemId"
            return inner.deleteItem(itemId)
        }

        override suspend fun restoreItemVersion(itemId: String, rev: Long): ActionResult {
            writes += "restore $itemId"
            return inner.restoreItemVersion(itemId, rev)
        }

        override suspend fun moveOrCopyItem(itemId: String, targetVaultId: String, move: Boolean): ActionResult {
            writes += "${if (move) "move" else "copy"} $itemId"
            return inner.moveOrCopyItem(itemId, targetVaultId, move)
        }

        override suspend fun removePasskey(itemId: String): ActionResult {
            writes += "passkey $itemId"
            return inner.removePasskey(itemId)
        }

        // Vault health's writes are only counted here, never made: each case's duplicates and gone offer stay as they are.
        override suspend fun mergeDuplicates(signature: String): ActionResult {
            writes += "merge"
            return ActionResult.NotDone(null)
        }

        override suspend fun keepDuplicate(signature: String, keepId: String): ActionResult {
            writes += "keep one"
            return ActionResult.NotDone(null)
        }

        override suspend fun trashGoneLogin(): ActionResult {
            writes += "to trash"
            return ActionResult.NotDone(null)
        }

        override fun revealSecret(itemId: String, field: SecretField): String? {
            reads += field
            return if (field == unread) null else inner.revealSecret(itemId, field)
        }

        /** Each opening ("open") and closing ("close") of an editor's files that reached the content, in order. */
        val fileDrafts = ArrayList<String>()

        override fun openAttachmentDraft(itemId: String?) {
            fileDrafts += "open"
            inner.openAttachmentDraft(itemId)
        }

        override fun closeAttachmentDraft() {
            fileDrafts += "close"
            inner.closeAttachmentDraft()
        }
    }

    /**
     * The fake app interface with [own] as its open vault's content; a new [own] while the vault stays open is the shared
     * code composing the same account's vault again, as after the policy's wipe of this phone's copy. Each hidden value
     * asked for is kept in [asked].
     */
    private class SwapContent(private val inner: io.silencelen.andvari.core.app.fake.FakeAppApi, var own: VaultContent) :
        io.silencelen.andvari.core.app.AppApi by inner, io.silencelen.andvari.core.app.AskAgainApi by inner {
        override val content: VaultContent? get() = inner.content?.let { own }
        val asked = ArrayList<Pair<SecretField, io.silencelen.andvari.core.app.SecretUse>>()

        override fun requestSecret(itemId: String, field: SecretField, use: io.silencelen.andvari.core.app.SecretUse, onResult: (String?) -> Unit) {
            asked += field to use
            inner.requestSecret(itemId, field, use, onResult)
        }
    }

    /**
     * The open vault of the fake app with two logins, X ("Bank X1", offered; holding [xPasskey] and [xNotes] where they
     * are given) and Y ("Shed Y2"), drawn on a phone; its composition kept.
     */
    private inner class Open(activityClass: Class<out ComponentActivity> = ComponentActivity::class.java, xPasskey: PasskeyRecord? = null, xNotes: String? = null, xCopy: Boolean = false, yFile: Boolean = false) {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS)
        val fake: FakeVaultContent = assertNotNull(api.fakeContent, "bed: the vault is open")
        val x: String = fake.seed(FakeVaultContent.PERSONAL_VAULT_ID, ItemDoc(type = "login", name = X, notes = xNotes, login = LoginData(username = "ana", password = X_PW, uris = listOf("https://bank.example"), passkey = xPasskey)))
        val y: String = fake.seed(FakeVaultContent.PERSONAL_VAULT_ID, ItemDoc(type = "login", name = Y, login = LoginData(username = "bo", password = Y_PW)))

        /** With [yFile], Y holds one file, [Y_FILE]. */
        init {
            if (yFile) fake.seedAttachment(y, Y_FILE, byteArrayOf(4, 5, 6))
        }

        /** With [xCopy], a second copy of X (its site, user name and password): vault health lists the two as duplicates. */
        val xc: String? = if (xCopy) fake.seed(FakeVaultContent.PERSONAL_VAULT_ID, ItemDoc(type = "login", name = X_COPY, login = LoginData(username = "ana", password = X_PW, uris = listOf("https://bank.example")))) else null
        val watch = Watch(fake)
        val swap = SwapContent(api, watch)
        val m = TrustModel(swap, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }).also { it.onSnapshot(api.snapshot) }
        private var slots: CompositionData? = null
        private val activity: ComponentActivity = Robolectric.buildActivity(activityClass).setup().also { opened += it }.get()

        init {
            activity.setContent {
                slots = currentComposer.compositionData
                // As the app: the vault's screens are drawn only while the vault is open; a lock takes them away.
                val open by m.content.collectAsState()
                CompositionLocalProvider(LocalContext provides EditorGenerateRig.LibraryWordsStandIn(activity)) {
                    AndvariTheme { Surface(Modifier.fillMaxSize()) { if (open != null) VaultItemsSection(m, header = {}) {} } }
                }
            }
            settle()
        }

        /** Lets the frames run, then lays the drawing out, as the phone does before it draws: a screen that came in meanwhile is placed. */
        @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
        fun settle() {
            repeat(60) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
            allRoots().forEach { it.measureAndLayoutForTest() }
            repeat(4) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
            allRoots().forEach { it.measureAndLayoutForTest() }
        }

        /** The drawings of every window this activity has on show: its own, and a dialog's over it. */
        private fun allRoots(): List<RootForTest> {
            fun ofThisActivity(c: android.content.Context?): Boolean {
                var at = c
                while (at != null) {
                    if (at === activity) return true
                    at = (at as? android.content.ContextWrapper)?.baseContext
                }
                return false
            }
            val windows = runCatching {
                val global = Class.forName("android.view.WindowManagerGlobal").getMethod("getInstance").invoke(null)
                val views = global.javaClass.getDeclaredField("mViews").apply { isAccessible = true }.get(global) as List<*>
                views.filterIsInstance<View>().filter { ofThisActivity(it.context) }
            }.getOrDefault(emptyList())
            return (listOf(activity.window.decorView) + windows).distinct().flatMap { roots(it) }.distinct()
        }

        private fun roots(v: View): List<RootForTest> = buildList {
            if (v is RootForTest) add(v)
            if (v is ViewGroup) for (i in 0 until v.childCount) addAll(roots(v.getChildAt(i)))
        }

        private fun walk(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap { walk(it) }

        /** The nodes laid out now, top to bottom. */
        private fun nodes(): List<SemanticsNode> = allRoots().flatMap { walk(it.semanticsOwner.unmergedRootSemanticsNode) }
            .filter { it.boundsInRoot.let { b -> b.width > 0f && b.height > 0f } }
            .sortedBy { it.boundsInRoot.top }

        private fun textOf(n: SemanticsNode): String? =
            (n.config.getOrNull(SemanticsProperties.Text).orEmpty() + listOfNotNull(n.config.getOrNull(SemanticsProperties.EditableText)))
                .joinToString(" ") { it.text }.replace(Char(0x200B).toString(), "").trim().takeIf { it.isNotEmpty() }

        /** The texts drawn now, top to bottom, each field's value among them. */
        fun lines(): List<String> {
            settle()
            return nodes().mapNotNull(::textOf)
        }

        private fun node(text: String): SemanticsNode? = nodes().lastOrNull { textOf(it) == text }

        fun press(text: String): Boolean {
            settle()
            var n: SemanticsNode? = node(text) ?: return false
            while (n != null) {
                val click = n.config.getOrNull(SemanticsActions.OnClick)
                if (click != null) return (click.action?.invoke() ?: false).also { settle() }
                n = n.parent
            }
            return false
        }

        fun type(label: String, value: String): Boolean {
            settle()
            var n: SemanticsNode? = nodes().firstOrNull { textOf(it) == label } ?: return false
            while (n != null) {
                val set = n.config.getOrNull(SemanticsActions.SetText)
                if (set != null) return (set.action?.invoke(AnnotatedString(value)) ?: false).also { settle() }
                n = n.parent
            }
            return false
        }

        /** Types [value] into the kept field labelled [label]: it is read out as unchanged, and typing replaces it. */
        fun typeKept(label: String, value: String): Boolean {
            settle()
            val heard = "{0}, unchanged. Type a new one to replace it.".replace("{0}", label)
            var n: SemanticsNode? = nodes().firstOrNull { heard in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() } ?: return false
            while (n != null) {
                val set = n.config.getOrNull(SemanticsActions.SetText)
                if (set != null) return (set.action?.invoke(AnnotatedString(value)) ?: false).also { settle() }
                n = n.parent
            }
            return false
        }

        /**
         * Like [press], for what draws [text] in a window over the screen (a dialog's own press) where one draws it, else
         * as [press]: the screen's nodes and a dialog's are each placed in their own window, so their order says nothing.
         */
        fun pressOnTop(text: String): Boolean {
            settle()
            val over = allRoots().filter { (it as? View)?.rootView !== activity.window.decorView }
                .flatMap { walk(it.semanticsOwner.unmergedRootSemanticsNode) }
                .filter { it.boundsInRoot.let { b -> b.width > 0f && b.height > 0f } }
            var n: SemanticsNode? = over.lastOrNull { textOf(it) == text } ?: return press(text)
            while (n != null) {
                val click = n.config.getOrNull(SemanticsActions.OnClick)
                if (click != null) return (click.action?.invoke() ?: false).also { settle() }
                n = n.parent
            }
            return false
        }

        /**
         * Presses the control a screen reader names [description] (an icon, which draws no text), as a tap does; false
         * when nothing is so named.
         */
        fun pressDescribed(description: String): Boolean {
            settle()
            var n: SemanticsNode? = nodes().lastOrNull { description in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() } ?: return false
            while (n != null) {
                val click = n.config.getOrNull(SemanticsActions.OnClick)
                if (click != null) return (click.action?.invoke() ?: false).also { settle() }
                n = n.parent
            }
            return false
        }

        /** A second vault of the account's to move or copy X into, and one earlier version of X (X saved again as it is). */
        fun anotherVaultAndAnEarlierVersion() {
            fake.addSharedVault("v-trips-58", "Trips 58", VaultAccess.ROLE_WRITER, VaultStanding.VERIFIED)
            val again = LoginInput(X, "ana", X_PW, listOf("https://bank.example"), "", "", false)
            assertEquals(ActionResult.Ok, runBlocking { fake.saveLogin(x, again, FakeVaultContent.PERSONAL_VAULT_ID) }, "bed: X saved again")
            settle()
        }

        /** Whether what draws [text] is disabled; null when nothing draws it. */
        fun disabled(text: String): Boolean? {
            settle()
            var n: SemanticsNode? = node(text) ?: return null
            while (n != null) {
                if (n.config.contains(SemanticsProperties.Disabled)) return true
                n = n.parent
            }
            return false
        }

        /** Vault health open, its verdict that the site refused X's password recorded: the offer of a new password for X stands. */
        fun offerForX() {
            fake.openHealth()
            fake.checkLogin(x)
            assertFalse(runBlocking { fake.recordCheck(x, "bad") } is ActionResult.Failed, "bed: the verdict is recorded")
            assertEquals(x, fake.state.health?.offerBad?.itemId, "bed: the offer stands for X")
            settle()
        }

        /** The ask on show answered with a yes, as the master password typed (a fingerprint ask turned to it first). */
        fun yes() {
            val asking = assertIs<io.silencelen.andvari.core.app.AskState.Asking>(api.snapshot.ask, "control: the ask is on show")
            if (asking.method == io.silencelen.andvari.core.app.AskMethod.BIOMETRIC) api.useMasterPasswordForAsk()
            api.answerAskWithPassword(FakeScenes.PASSWORD.toCharArray())
            settle()
        }

        /** The open editor's draft, as the drawn screen keeps it; null where none is kept. */
        fun draft(): Any? {
            settle()
            fun find(g: CompositionGroup): Any? = g.data.firstOrNull { it != null && it.javaClass.simpleName == "EditorDraft" } ?: g.compositionGroups.firstNotNullOfOrNull { find(it) }
            return assertNotNull(slots, "the composition is kept").compositionGroups.firstNotNullOfOrNull { find(it) }
        }

        /** Whether anything the drawn screen keeps holds [secret]: a value, a state's value, or a field of the app's own objects. */
        fun keeps(secret: String): Boolean {
            settle()
            fun inValue(v: Any?, depth: Int): Boolean = when {
                v == null -> false
                v == secret -> true
                v is NewPasswordShown -> v.password == secret
                v is State<*> -> depth < 3 && inValue(v.value, depth + 1)
                depth < 3 && v.javaClass.name.startsWith("io.silencelen.andvari.app.trust.") && v !is TrustModel && v !is GuardedContent ->
                    v.javaClass.declaredFields.any { f -> runCatching { f.isAccessible = true; inValue(f.get(v), depth + 1) }.getOrDefault(false) }
                else -> false
            }
            fun walk(g: CompositionGroup): Boolean = g.data.any { inValue(it, 0) } || g.compositionGroups.any { walk(it) }
            return assertNotNull(slots, "the composition is kept").compositionGroups.any { walk(it) }
        }
    }

    /** The texts [draft] holds that are not empty: each field's value, and the values it took as the editor opened. */
    private fun heldIn(draft: Any): List<String> = draft.javaClass.declaredFields.flatMap { f ->
        f.isAccessible = true
        when (val v = f.get(draft)) {
            is State<*> -> listOfNotNull(v.value as? String)
            is List<*> -> v.filterIsInstance<String>()
            is Array<*> -> v.filterNotNull().map { it.toString() }
            else -> emptyList()
        }
    }.filter { it.isNotEmpty() }

    /** The login [name]'s row pressed, then its Edit: its editor open. */
    private fun Open.editorOf(name: String) {
        assertTrue(press(name), "its row opens it: ${lines()}")
        assertTrue(press(edit), "Edit takes the press: ${lines()}")
        assertTrue(save in lines(), "control: the editor is open: ${lines()}")
    }

    @Test
    fun anEditorOpenWithTypingKeepsItsMarkThroughTheOffersSaveAndALockSaysItsCut() {
        val o = Open()
        o.editorOf(Y)
        assertTrue(o.type(username, "bo-typed"), "Y's user name takes the typing")
        assertEquals(true, o.watch.reports.lastOrNull(), "control: Y reports unsaved work: ${o.watch.reports}")
        // The offer for X pressed on vault health's page, drawn over Y's editor; its save is made while Y's editor waits.
        o.offerForX()
        assertTrue(newPassword in o.lines(), "control: the offer is on show: ${o.lines()}")
        assertTrue(o.press(newPassword), "the offer takes the press")
        assertEquals(ActionResult.Ok, o.watch.answers.singleOrNull(), "control: the offer's save was made")
        assertTrue(o.lines().any { "bo-typed" in it }, "Y's editor is back with its typing: ${o.lines()}")
        assertEquals(true, o.watch.reports.lastOrNull(), "Y's mark stays: the offer reports nothing of its own: ${o.watch.reports}")
        // As the app: the model is told of each step, so the lock takes the vault's screens away.
        o.api.lock()
        o.m.onSnapshot(o.api.snapshot)
        o.settle()
        assertFalse(Y in o.lines(), "control: the lock took the screens away: ${o.lines()}")
        runBlocking { o.api.unlock(assertNotNull(o.api.snapshot.locked, "control: locked"), FakeScenes.PASSWORD) }
        o.m.onSnapshot(o.api.snapshot)
        o.settle()
        val cut = assertNotNull(o.api.fakeContent, "control: unlocked again").state.lockCut
        assertEquals(listOf(LockCutKind.EDIT to Y), cut.map { it.kind to it.name }, "the lock says Y's edit was cut")
    }

    @Test
    fun whileTheOffersSaveRunsAddAndEditAreDisabled() {
        val o = Open()
        o.offerForX()
        assertTrue(newPassword in o.lines(), "control: the offer is on show: ${o.lines()}")
        o.watch.gate = CompletableDeferred()
        assertTrue(o.press(newPassword), "the offer takes the press")
        assertTrue(X in o.lines(), "control: the list is on show while the save runs: ${o.lines()}")
        assertEquals(true, o.disabled(add), "Add is disabled while the offer's save runs: ${o.lines()}")
        o.press(add)
        assertFalse(UiText.ph(Placeholder.KIND_LOGIN).shown() in o.lines(), "a press on Add offers no new item while the save runs: ${o.lines()}")
        assertTrue(o.press(X), "X's row opens it")
        assertEquals(true, o.disabled(edit), "X's Edit is disabled while the offer's save runs: ${o.lines()}")
        o.press(edit)
        assertFalse(save in o.lines(), "a press on X's Edit opens no editor while the save runs: ${o.lines()}")
        assertNotNull(o.watch.gate).complete(Unit)
        o.settle()
        assertEquals(ActionResult.Ok, o.watch.answers.singleOrNull(), "control: the offer's save was made")
        assertEquals(false, o.disabled(edit), "X's Edit is offered again once the save answered")
    }

    /**
     * The press that shows [text], then the question's own press of the same words where the first opened a question
     * (else the same press again): whether the first was disabled. Each press is the control's own action, run past its
     * disabled mark.
     */
    private fun Open.pressedTwice(text: String): Boolean? {
        val disabled = disabled(text)
        press(text)
        pressOnTop(text)
        return disabled
    }

    /**
     * The offer for X pressed with its save held at the gate, and X's detail opened while the save runs; [moreOfX]: a
     * second vault and an earlier version of X first.
     */
    private fun Open.xOpenWhileTheOffersSaveRuns(moreOfX: Boolean = true) {
        if (moreOfX) anotherVaultAndAnEarlierVersion()
        offerForX()
        assertTrue(newPassword in lines(), "control: the offer is on show: ${lines()}")
        watch.gate = CompletableDeferred()
        assertTrue(press(newPassword), "the offer takes the press")
        assertTrue(press(X), "X's row opens it: ${lines()}")
        assertTrue(delete in lines(), "control: X's detail is on show while the save runs: ${lines()}")
    }

    /** The offer's held save let through; with [check], it was made. */
    private fun Open.letTheSaveThrough(check: Boolean = true) {
        assertNotNull(watch.gate).complete(Unit)
        settle()
        if (check) saveWasMade()
    }

    private fun Open.saveWasMade() = assertEquals(ActionResult.Ok, watch.answers.singleOrNull(), "control: the offer's save was made")

    @Test
    fun whileTheOffersSaveRunsEveryPressThatWritesTheLoginIsDisabledAndWritesNothing() {
        // Delete and Restore ask in dialogs, windows of the activity's own: their library words fall back as the screen's do.
        val o = Open(WordsActivity::class.java)
        o.xOpenWhileTheOffersSaveRuns()
        val disabled = LinkedHashMap<String, Boolean?>()
        // Move and Copy are chosen after a press that only opens the choice of vault.
        assertTrue(o.press(moveOrCopy), "the choice of vault opens: ${o.lines()}")
        disabled["copy"] = o.pressedTwice(copyTo)
        disabled["move"] = o.pressedTwice(moveTo)
        disabled["delete"] = o.pressedTwice(delete)
        // Version history only reads; its Restore writes, after its question.
        o.press(history)
        disabled["restore"] = o.pressedTwice(restore)
        val during = o.watch.writes.toList()
        o.letTheSaveThrough(check = false)
        assertEquals<Any>(mapOf("copy" to true, "move" to true, "delete" to true, "restore" to true) to emptyList<String>(), disabled to during, "each press that writes X is disabled and writes nothing while the save runs")
        o.saveWasMade()
    }

    @Test
    fun whileTheOffersSaveRunsRemovingTheLoginsPasskeyIsDisabledAndWritesNothing() {
        val o = Open(WordsActivity::class.java, xPasskey = PASSKEY)
        o.xOpenWhileTheOffersSaveRuns(moreOfX = false)
        val disabled = o.pressedTwice(removePasskey)
        val during = o.watch.writes.toList()
        o.letTheSaveThrough(check = false)
        assertEquals(true to emptyList<String>(), disabled to during, "Remove of X's passkey is disabled and writes nothing while the save runs")
        o.saveWasMade()
        assertEquals(false, o.disabled(removePasskey), "Remove is offered again once the save answered: ${o.lines()}")
        assertTrue(o.press(removePasskey), "Remove takes the press")
        assertTrue(o.pressOnTop(removePasskey), "the question's Remove takes the press: ${o.lines()}")
        assertEquals(listOf("passkey ${o.x}"), o.watch.writes, "the removal reaches the content once the save answered")
    }

    @Test
    fun whileTheOffersSaveRunsShowAndCopyOfThePasswordStay() {
        val o = Open()
        o.xOpenWhileTheOffersSaveRuns()
        assertTrue(o.pressDescribed(UiText.ph(Placeholder.ITEM_REVEAL).shown()), "the password's Show takes the press: ${o.lines()}")
        o.yes()
        assertTrue(X_PW in o.lines(), "the password is shown while the save runs: ${o.lines()}")
        assertEquals(false, o.disabled(copy), "Copy is offered while the save runs")
        val before = o.swap.asked.size
        assertTrue(o.press(copy), "the password's Copy takes the press")
        assertEquals(listOf(SecretField.PASSWORD to io.silencelen.andvari.core.app.SecretUse.CLIPBOARD_COPY), o.swap.asked.drop(before), "the password's Copy asks for it while the save runs")
        o.letTheSaveThrough()
    }

    @Test
    fun onceTheOffersSaveAnsweredEachPressThatWritesTheLoginWritesAgain() {
        val o = Open(WordsActivity::class.java)
        o.xOpenWhileTheOffersSaveRuns()
        o.letTheSaveThrough()
        assertTrue(o.press(moveOrCopy), "the choice of vault opens: ${o.lines()}")
        assertEquals(false, o.disabled(moveTo), "Move is offered again")
        assertEquals(false, o.disabled(copyTo), "Copy is offered again")
        assertTrue(o.press(copyTo), "Copy takes the press")
        assertTrue(o.press(history), "the item's history opens: ${o.lines()}")
        assertEquals(false, o.disabled(restore), "Restore is offered again")
        assertTrue(o.press(restore), "Restore takes the press")
        assertTrue(o.pressOnTop(restore), "the question's Restore takes the press: ${o.lines()}")
        assertEquals(false, o.disabled(delete), "Delete is offered again: ${o.lines()}")
        assertTrue(o.press(delete), "Delete takes the press")
        assertTrue(o.pressOnTop(delete), "the question's Delete takes the press: ${o.lines()}")
        assertEquals(listOf("copy ${o.x}", "restore ${o.x}", "delete ${o.x}"), o.watch.writes, "each write reaches the content once the save answered")
    }

    private val toTrash = UiText.ph(Placeholder.HEALTH_TO_TRASH).shown()
    private val merge = UiText.ph(Placeholder.HEALTH_MERGE).shown()
    private val keepThis = UiText.ph(Placeholder.HEALTH_KEEP_THIS).shown()
    private val duplicatesTab = UiText.ph(Placeholder.HEALTH_TAB_DUPLICATES).shown()

    /**
     * The offer for X pressed with its save held at the gate; then vault health opened again while the save runs, X
     * marked as gone there, so its offer to the trash stands beside the duplicates of X and its copy.
     */
    private fun Open.healthOpenWhileTheOffersSaveRuns() {
        offerForX()
        assertTrue(newPassword in lines(), "control: the offer is on show: ${lines()}")
        watch.gate = CompletableDeferred()
        assertTrue(press(newPassword), "the offer takes the press")
        fake.openHealth()
        fake.checkLogin(x)
        assertFalse(runBlocking { fake.recordCheck(x, "gone") } is ActionResult.Failed, "bed: the verdict is recorded")
        assertEquals(x, fake.state.health?.offerDelete?.itemId, "bed: the offer to the trash stands for X")
        assertEquals<Set<String?>?>(setOf(x, xc), fake.state.health?.duplicates?.singleOrNull()?.members?.map { it.itemId }?.toSet(), "bed: X and its copy are duplicates")
        assertTrue(toTrash in lines(), "control: vault health is on show while the save runs: ${lines()}")
    }

    /**
     * Vault health's three writes of X pressed, each run past its disabled mark: To trash once (it asks nothing), Merge and
     * Keep this as [pressedTwice] (each asks first). Whether each was disabled.
     */
    private fun Open.healthsWritesOfX(): Map<String, Boolean?> {
        val seen = LinkedHashMap<String, Boolean?>()
        seen["to trash"] = disabled(toTrash)
        press(toTrash)
        assertTrue(press(duplicatesTab), "the Duplicates tab opens: ${lines()}")
        seen["merge"] = pressedTwice(merge)
        seen["keep one"] = pressedTwice(keepThis)
        return seen
    }

    @Test
    fun whileTheOffersSaveRunsHealthsMergeKeepOneAndToTrashOfTheLoginAreDisabledAndWriteNothing() {
        val o = Open(xCopy = true)
        o.healthOpenWhileTheOffersSaveRuns()
        val disabled = o.healthsWritesOfX()
        val during = o.watch.writes.toList()
        o.letTheSaveThrough()
        assertEquals<Any>(
            mapOf("to trash" to true, "merge" to true, "keep one" to true) to emptyList<String>(), disabled to during,
            "vault health's writes of X are disabled and write nothing while the save runs",
        )
    }

    @Test
    fun onceTheOffersSaveAnsweredHealthsMergeKeepOneAndToTrashOfTheLoginWriteAgain() {
        val o = Open(xCopy = true)
        o.healthOpenWhileTheOffersSaveRuns()
        o.letTheSaveThrough()
        assertTrue(toTrash in o.lines(), "control: vault health is still on show: ${o.lines()}")
        val disabled = o.healthsWritesOfX()
        assertEquals<Any>(
            mapOf("to trash" to false, "merge" to false, "keep one" to false) to listOf("to trash", "merge", "keep one"), disabled to o.watch.writes,
            "each of vault health's writes of X is offered and reaches the content once the save answered",
        )
    }

    /** The offer for X pressed on vault health's page and its save failed: the failure's sentence. */
    private fun Open.offerForXFails(): String {
        offerForX()
        assertTrue(newPassword in lines(), "control: the offer is on show: ${lines()}")
        fake.failNextWith(ItemFailure.Refused("forbidden", 403))
        assertTrue(press(newPassword), "the offer takes the press")
        return when (val r = watch.answers.lastOrNull()) {
            is ActionResult.Failed -> r.message
            else -> null
        } ?: throw AssertionError("control: the offer's save failed: ${watch.answers}")
    }

    @Test
    fun aFailedOfferNeverReplacesAnOpenEditorAndHoldsNoPassword() {
        val o = Open()
        o.editorOf(Y)
        val failure = o.offerForXFails()
        val made = o.watch.made.last()
        val lines = o.lines()
        assertTrue(Y in lines && X !in lines, "Y's editor stays on show, never replaced by X's: $lines")
        assertFalse(failure in lines, "the failure is not said over Y's editor: $lines")
        assertFalse(o.keeps(made), "nothing on the screen holds the failed save's new password while Y's editor is open")
        // Y's editor closed by its own Save; X's editor then opens as any edit does.
        assertTrue(o.press(save), "Y's Save takes the press")
        assertFalse(save in o.lines(), "control: Y's editor closed: ${o.lines()}")
        assertTrue(o.pressDescribed(UiText.ph(Placeholder.BACK_TO_VAULT).shown()), "Y's detail goes back to the list: ${o.lines()}")
        o.editorOf(X)
        assertFalse(failure in o.lines(), "X's editor says no failure of an offer it never held: ${o.lines()}")
        assertFalse(o.keeps(made), "X's editor holds no new password that was never saved")
    }

    @Test
    fun aFailedOfferWhileTheLoginsOwnEditorIsOpenLeavesNothingForItsNextEdit() {
        val o = Open()
        o.editorOf(X)
        val failure = o.offerForXFails()
        val made = o.watch.made.last()
        assertTrue(save in o.lines(), "control: X's editor stays on show: ${o.lines()}")
        assertFalse(o.keeps(made), "nothing on the screen holds the failed save's new password while X's editor is open")
        assertTrue(o.press(save), "X's Save takes the press")
        assertFalse(save in o.lines(), "control: X's editor closed: ${o.lines()}")
        assertTrue(o.press(edit), "X's Edit takes the press: ${o.lines()}")
        assertTrue(save in o.lines(), "control: X's editor is open again: ${o.lines()}")
        assertFalse(failure in o.lines(), "X's next editor says no failure: ${o.lines()}")
        assertFalse(o.keeps(made), "X's next editor holds no new password that was never saved")
    }

    @Test
    fun theFailedOffersNewPasswordGoesWithItsEditorWhenItIsSaved() {
        val o = Open()
        o.offerForX()
        assertTrue(newPassword in o.lines(), "control: the offer is on show: ${o.lines()}")
        o.fake.failNextWith(ItemFailure.Refused("forbidden", 403))
        assertTrue(o.press(newPassword), "the offer takes the press")
        assertTrue(save in o.lines(), "control: X's editor is open: ${o.lines()}")
        val made = o.watch.made.last()
        assertTrue(o.keeps(made), "control: the editor holds the new password while it is open")
        assertTrue(o.press(save), "Save takes the press")
        assertEquals(ActionResult.Ok, o.watch.answers.lastOrNull(), "control: the editor's save was made")
        assertFalse(save in o.lines(), "control: the editor closed: ${o.lines()}")
        assertFalse(o.keeps(made), "nothing on the screen holds the new password once its editor is saved")
    }

    @Test
    fun whatIsTypedInAnOpenEditorSurvivesATripToVaultHealthAndDiscardClearsIt() {
        // Discard is asked in a dialog, a window of the activity's own: its library words fall back as the screen's do.
        val o = Open(WordsActivity::class.java)
        o.editorOf(Y)
        assertTrue(o.type(username, "bo-typed"), "Y's user name takes the typing")
        assertTrue(o.lines().any { "bo-typed" in it }, "control: the field shows the typing: ${o.lines()}")
        // Vault health is drawn over the editor, then closed again.
        o.fake.openHealth()
        o.settle()
        assertFalse(save in o.lines(), "control: vault health is on show, not the editor: ${o.lines()}")
        o.fake.closeHealth()
        o.settle()
        assertTrue(save in o.lines(), "control: the editor is on show again: ${o.lines()}")
        assertTrue(o.lines().any { "bo-typed" in it }, "the typed user name is still in the field: ${o.lines()}")
        assertEquals(true, o.watch.reports.lastOrNull(), "the editor still reports unsaved work: ${o.watch.reports}")
        val draft = assertNotNull(o.draft(), "control: the open editor's draft is kept beside it")
        assertTrue("bo-typed" in heldIn(draft), "control: the draft holds the typing: ${heldIn(draft)}")
        // Discard: the typing goes with it.
        assertTrue(o.pressDescribed(UiText.ph(Placeholder.BACK_TO_VAULT).shown()), "the page bar's back arrow (Cancel) takes the press")
        assertTrue(o.press(discard), "Discard takes the press: ${o.lines()}")
        assertFalse(save in o.lines(), "control: the editor closed: ${o.lines()}")
        assertEquals(emptyList(), heldIn(draft), "the closed editor's draft is emptied")
        assertEquals(null, o.draft(), "no draft is kept once the editor closed")
        assertFalse(o.keeps("bo-typed"), "nothing on the screen holds the typing once it is discarded")
        assertFalse(o.keeps(Y_PW), "nothing on the screen holds Y's stored password once its editor closed")
        assertTrue(o.press(edit), "Y's Edit takes the press: ${o.lines()}")
        val lines = o.lines()
        assertTrue(lines.none { "bo-typed" in it } && lines.any { it.endsWith("bo") }, "Y's editor opens again on the stored user name: $lines")
    }

    /** Y's editor open, [change] made to its files, then vault health drawn over the editor and closed again. */
    private fun Open.filesThroughHealth(change: Open.() -> Unit) {
        editorOf(Y)
        change()
        assertEquals(true, watch.reports.lastOrNull(), "control: Y's editor reports the change of its files: ${watch.reports}")
        fake.openHealth()
        settle()
        assertFalse(save in lines(), "control: vault health is on show, not the editor: ${lines()}")
        fake.closeHealth()
        settle()
        assertTrue(save in lines(), "control: the editor is on show again: ${lines()}")
    }

    /** A file added to the open editor's files, as its Add hands a picked file to the content. */
    private fun Open.addFile() {
        assertEquals(ActionResult.Ok, runBlocking { watch.addAttachment(ADDED_FILE, byteArrayOf(7, 8, 9)) }, "control: the file is added")
        assertTrue(lines().any { ADDED_FILE in it }, "control: the editor lists the added file: ${lines()}")
    }

    @Test
    fun aFileAddedInAnOpenEditorSurvivesATripToVaultHealthAndItsSaveKeepsIt() {
        val o = Open()
        o.filesThroughHealth { addFile() }
        assertTrue(o.lines().any { ADDED_FILE in it }, "the added file is still listed: ${o.lines()}")
        assertEquals(true, o.watch.reports.lastOrNull(), "the editor still reports unsaved work: ${o.watch.reports}")
        assertEquals(listOf("open"), o.watch.fileDrafts, "one draft of the files stayed open through the trip, none given up")
        assertTrue(o.press(save), "Save takes the press")
        assertEquals(ActionResult.Ok, o.watch.answers.lastOrNull(), "control: the editor's save was made")
        assertEquals(listOf(ADDED_FILE), o.fake.itemDetail(o.y)?.attachments?.map { it.name }, "the saved login holds the added file")
    }

    @Test
    fun aFileRemovedInAnOpenEditorStaysRemovedThroughATripToVaultHealthAndItsSaveDropsIt() {
        val o = Open(yFile = true)
        o.filesThroughHealth {
            assertTrue(lines().any { Y_FILE in it }, "control: the editor lists Y's file: ${lines()}")
            assertTrue(press(removeFile), "Remove takes the press: ${lines()}")
            assertFalse(lines().any { Y_FILE in it }, "control: the file is no longer listed: ${lines()}")
        }
        assertFalse(o.lines().any { Y_FILE in it }, "the removed file stays removed: ${o.lines()}")
        assertEquals(true, o.watch.reports.lastOrNull(), "the editor still reports unsaved work: ${o.watch.reports}")
        assertEquals(listOf("open"), o.watch.fileDrafts, "one draft of the files stayed open through the trip, none given up")
        assertTrue(o.press(save), "Save takes the press")
        assertEquals(ActionResult.Ok, o.watch.answers.lastOrNull(), "control: the editor's save was made")
        assertEquals(emptyList(), o.fake.itemDetail(o.y)?.attachments?.map { it.name }, "the saved login no longer holds the file")
    }

    @Test
    fun closingTheEditorForGoodAfterATripToVaultHealthGivesItsFilesUp() {
        // Discard is asked in a dialog, a window of the activity's own: its library words fall back as the screen's do.
        val o = Open(WordsActivity::class.java)
        o.filesThroughHealth { addFile() }
        assertTrue(o.pressDescribed(UiText.ph(Placeholder.BACK_TO_VAULT).shown()), "the page bar's back arrow (Cancel) takes the press")
        assertTrue(o.press(discard), "Discard takes the press: ${o.lines()}")
        assertFalse(save in o.lines(), "control: the editor closed: ${o.lines()}")
        assertEquals(listOf("open", "close"), o.watch.fileDrafts, "the draft of the files opened once and was given up as the editor closed")
        assertEquals(null, o.fake.state.attachmentDraft, "no draft of files is open once the editor closed")
        assertEquals(emptyList(), o.fake.itemDetail(o.y)?.attachments?.map { it.name }, "nothing was saved")
    }

    @Test
    fun aLockEmptiesTheOpenEditorsDraftAndTheNextUnlockShowsNothingFromIt() {
        val o = Open()
        o.editorOf(Y)
        assertTrue(o.type(username, "bo-typed"), "Y's user name takes the typing")
        val draft = assertNotNull(o.draft(), "control: the open editor's draft is kept beside it")
        assertTrue("bo-typed" in heldIn(draft), "control: the draft holds the typing: ${heldIn(draft)}")
        o.api.lock()
        o.m.onSnapshot(o.api.snapshot)
        o.settle()
        assertEquals(emptyList(), heldIn(draft), "the lock empties the draft")
        runBlocking { o.api.unlock(assertNotNull(o.api.snapshot.locked, "control: locked"), FakeScenes.PASSWORD) }
        // The unlock's own content, as the app has it.
        o.swap.own = Watch(assertNotNull(o.api.fakeContent, "control: unlocked again"))
        o.m.onSnapshot(o.api.snapshot)
        o.settle()
        assertFalse(save in o.lines(), "the unlock opens on the list, no editor: ${o.lines()}")
        assertFalse(o.lines().any { "bo-typed" in it }, "nothing typed before the lock is drawn: ${o.lines()}")
        assertFalse(o.keeps("bo-typed"), "nothing on the screen holds the typing from before the lock")
        assertEquals(null, o.draft(), "no draft is kept after the lock")
    }

    @Test
    fun aSignOutEmptiesTheOpenEditorsDraft() {
        val o = Open()
        o.editorOf(Y)
        assertTrue(o.type(username, "bo-typed"), "Y's user name takes the typing")
        val draft = assertNotNull(o.draft(), "control: the open editor's draft is kept beside it")
        assertEquals(io.silencelen.andvari.core.app.PlainResult.DONE, runBlocking { o.api.signOutConfirmed(assertNotNull(o.api.signOutCheck())) }, "control: signed out")
        o.m.onSnapshot(o.api.snapshot)
        o.settle()
        assertEquals(null, o.m.content.value, "control: no vault is open")
        assertEquals(emptyList(), heldIn(draft), "the sign-out empties the draft")
        assertFalse(o.keeps("bo-typed"), "nothing on the screen holds the typing")
    }

    @Test
    fun theVaultComposedAgainAfterThePolicysWipeKeepsWhatWasTyped() {
        val o = Open()
        o.editorOf(Y)
        assertTrue(o.type(username, "bo-typed"), "Y's user name takes the typing")
        val before = assertIs<GuardedContent>(o.m.content.value, "control: the open vault")
        val draft = assertNotNull(o.draft(), "control: the open editor's draft is kept beside it")
        // The shared code composes the same account's vault again while it stays open (the policy's wipe of the copy).
        o.swap.own = Watch(o.fake)
        o.m.onSnapshot(o.api.snapshot)
        o.settle()
        val after = assertIs<GuardedContent>(o.m.content.value, "control: the vault is still open")
        assertTrue(after.inner !== before.inner && after.opening === before.opening, "control: a new content under the same opening")
        assertTrue(o.lines().any { "bo-typed" in it }, "the typing stays on the screen: ${o.lines()}")
        assertSame(draft, o.draft(), "the same draft goes on")
        assertTrue("bo-typed" in heldIn(draft), "the draft still holds the typing: ${heldIn(draft)}")
    }

    /** The open editor's draft lives in memory only: nothing of it is saved into the activity's saved state. */
    @Test
    fun theEditorsDraftIsKeptInMemoryOnly() {
        val screens = java.io.File("src/main/kotlin/io/silencelen/andvari/app/trust/VaultItemsScreens.kt").readText()
        for (saved in listOf("rememberSaveable", "SavedStateHandle", "Bundle", "Saver")) {
            assertFalse(saved in screens, "the vault's item screens use no saved state ($saved)")
        }
        assertEquals(1, Regex("EditorDraft\\(\\)").findAll(screens).count(), "one place makes a draft")
        assertTrue("val draft = remember(opening, e) { e?.let { EditorDraft() } }" in screens, "made in memory, for the open editor")
        assertTrue("DisposableEffect(draft) { onDispose { draft?.clear() } }" in screens, "emptied as it goes")
    }

    @Test
    fun theFailedOffersEditorOpensThroughTheKeptFormAndSoDoesTheNextEdit() {
        val o = Open()
        val failure = o.offerForXFails()
        assertTrue(save in o.lines(), "control: X's editor is open: ${o.lines()}")
        assertTrue(failure in o.lines(), "control: the editor says the offer's failure: ${o.lines()}")
        assertEquals(emptyList(), o.watch.reads, "the failed offer's editor reads no stored secret")
        assertTrue(o.press(save), "Save takes the press")
        assertFalse(save in o.lines(), "control: the editor closed: ${o.lines()}")
        assertEquals(o.watch.made.last(), o.fake.revealSecret(o.x, SecretField.PASSWORD), "control: the new password is saved")
        o.editorOf(X)
        assertEquals(emptyList(), o.watch.reads, "X's next editor reads no stored secret either")
    }

    @Test
    fun anEditorOpenAtAFailedOfferAndTheLoginsNextEditOpenThroughTheKeptForm() {
        val o = Open()
        o.editorOf(X)
        o.offerForXFails()
        assertTrue(save in o.lines(), "control: X's editor stays on show: ${o.lines()}")
        assertTrue(o.press(save), "X's Save takes the press")
        assertFalse(save in o.lines(), "control: X's editor closed: ${o.lines()}")
        assertTrue(o.press(edit), "X's Edit takes the press: ${o.lines()}")
        assertTrue(save in o.lines(), "control: X's editor is open again: ${o.lines()}")
        assertEquals(emptyList(), o.watch.reads, "neither editor reads a stored secret")
        assertEquals(X_PW, o.fake.revealSecret(o.x, SecretField.PASSWORD), "the stored password stays")
    }

    /**
     * X's editor opened and [before] done in it, then the offer for X taken and its save made: the editor's Save is refused
     * with the changed-elsewhere line before it saves anything, the editor stays open, and the new password stays.
     */
    private fun staleEditorIsRefused(what: String, before: Open.() -> Unit) {
        val o = Open()
        o.editorOf(X)
        o.before()
        o.offerForX()
        assertTrue(newPassword in o.lines(), "control: the offer is on show: ${o.lines()}")
        assertTrue(o.press(newPassword), "the offer takes the press")
        assertEquals(listOf<ActionResult>(ActionResult.Ok), o.watch.answers, "control: the offer's save was made")
        val saved = o.watch.made.last()
        assertEquals(saved, o.fake.revealSecret(o.x, SecretField.PASSWORD), "control: the new password is stored")
        assertTrue(save in o.lines(), "control: X's editor, open before the offer, is back: ${o.lines()}")
        assertTrue(o.press(save), "X's Save takes the press")
        val line = io.silencelen.andvari.core.app.content.ContentCopy.forRefusal("item_changed", 409, io.silencelen.andvari.core.app.content.ContentCopy.During.SAVE)
        assertTrue(line in o.lines(), "$what: the editor says it changed elsewhere: ${o.lines()}")
        assertEquals(listOf<ActionResult>(ActionResult.Ok), o.watch.answers, "$what: the old editor's Save saves nothing")
        assertTrue(save in o.lines(), "$what: the editor stays open: ${o.lines()}")
        assertEquals(saved, o.fake.revealSecret(o.x, SecretField.PASSWORD), "$what: the new password stays")
    }

    @Test
    fun anEditorOpenBeforeTheOfferSavesIsRefusedWithTheChangedElsewhereLineAndTheNewPasswordStays() =
        staleEditorIsRefused("the password kept") {}

    @Test
    fun anEditorWhosePasswordWasShownBeforeTheOfferSavesIsRefusedAndTheNewPasswordStays() = staleEditorIsRefused("the password shown") {
        assertTrue(pressDescribed("Show " + UiText.ph(Placeholder.ITEM_PASSWORD).shown()), "the kept password's Show takes the press: ${lines()}")
        yes()
        assertTrue(X_PW in lines(), "control: the password fills its field after the yes: ${lines()}")
    }

    @Test
    fun anEditorWithAPasswordTypedBeforeTheOfferSavesIsRefusedAndTheNewPasswordStays() = staleEditorIsRefused("a password typed") {
        assertTrue(typeKept(UiText.ph(Placeholder.ITEM_PASSWORD).shown(), "typed-pw-fake"), "the kept password takes typing: ${lines()}")
        assertEquals(true, watch.reports.lastOrNull(), "control: the typing is work not saved: ${watch.reports}")
    }

    @Test
    fun anEditorWithAPasswordGeneratedBeforeTheOfferSavesIsRefusedAndTheNewPasswordStays() = staleEditorIsRefused("a password generated") {
        val generate = UiText.ph(Placeholder.ITEM_GENERATE).shown().trim()
        assertTrue(press(generate), "Generate takes the press: ${lines()}")
        // Over a kept password, Generate asks once more before it replaces it.
        press(UiText.ph(Placeholder.ITEM_GENERATE_REPLACE).shown().trim())
        assertEquals(1, watch.made.size, "control: the editor generated a password: ${lines()}")
    }

    @Test
    fun theFailedOffersEditorKeepsNotesItCannotReadAndItsSaveWritesThemAsStored() {
        val o = Open(xNotes = X_NOTES)
        // The notes read as nothing wherever they are read straight from the content.
        o.watch.unread = SecretField.NOTES
        o.offerForXFails()
        val made = o.watch.made.last()
        assertTrue(save in o.lines(), "X's editor opens: ${o.lines()}")
        assertTrue(o.press(save), "Save takes the press")
        assertEquals(ActionResult.Ok, o.watch.answers.lastOrNull(), "control: the editor's save was made")
        assertEquals(emptyList(), o.watch.reads, "neither the offer nor its editor reads a stored secret")
        assertEquals(X_NOTES, o.fake.revealSecret(o.x, SecretField.NOTES), "the notes are kept as stored, never saved empty")
        assertEquals(made, o.fake.revealSecret(o.x, SecretField.PASSWORD), "the editor saves the offer's new password")
    }

    @Test
    fun theDraftHoldsOnlyWhatTheKeptFormEditorHolds() {
        val o = Open(xNotes = X_NOTES)
        o.editorOf(X)
        val opened = heldIn(assertNotNull(o.draft(), "control: the open editor's draft is kept beside it"))
        assertTrue("ana" in opened, "control: the draft holds the user name: $opened")
        assertTrue(opened.none { it == X_PW || it == X_NOTES }, "an edit's draft holds no stored secret: $opened")
        assertTrue(o.press(save), "X's Save takes the press")
        assertFalse(save in o.lines(), "control: X's editor closed: ${o.lines()}")
        assertTrue(o.pressDescribed(UiText.ph(Placeholder.BACK_TO_VAULT).shown()), "X's detail goes back to the list: ${o.lines()}")
        o.offerForXFails()
        assertTrue(save in o.lines(), "control: X's editor is open: ${o.lines()}")
        val failed = heldIn(assertNotNull(o.draft(), "control: the failed offer's editor has a draft"))
        assertTrue(o.watch.made.last() in failed, "control: the failed offer's draft holds its new password: $failed")
        assertTrue(failed.none { it == X_PW || it == X_NOTES }, "the failed offer's draft holds no stored secret: $failed")
    }

    @Test
    fun showingAKeptPasswordAfterAYesIsNoWorkNotSaved() {
        val o = Open()
        o.editorOf(X)
        assertEquals(false, o.watch.reports.lastOrNull(), "control: the editor holds no work not saved: ${o.watch.reports}")
        assertTrue(o.pressDescribed("Show " + UiText.ph(Placeholder.ITEM_PASSWORD).shown()), "the kept password's Show takes the press: ${o.lines()}")
        o.yes()
        assertTrue(X_PW in o.lines(), "control: the password fills its field after the yes: ${o.lines()}")
        assertEquals(false, o.watch.reports.lastOrNull(), "the stored password shown is no work not saved: ${o.watch.reports}")
        assertTrue(o.type(username, "ana-typed"), "the user name takes the typing")
        assertEquals(true, o.watch.reports.lastOrNull(), "control: typing is work not saved: ${o.watch.reports}")
        assertTrue(o.type(username, "ana"), "the user name typed back as it opened")
        assertEquals(false, o.watch.reports.lastOrNull(), "control: back as it opened, the editor holds no work not saved: ${o.watch.reports}")
        // A lock now, with the stored password shown in the editor: it says no edit was cut.
        o.api.lock()
        o.m.onSnapshot(o.api.snapshot)
        o.settle()
        assertFalse(X in o.lines(), "control: the lock took the screens away: ${o.lines()}")
        runBlocking { o.api.unlock(assertNotNull(o.api.snapshot.locked, "control: locked"), FakeScenes.PASSWORD) }
        o.m.onSnapshot(o.api.snapshot)
        o.settle()
        val cut = assertNotNull(o.api.fakeContent, "control: unlocked again").state.lockCut
        assertEquals(emptyList(), cut.map { it.kind to it.name }, "a lock after the Show says no edit was cut")
    }

    private companion object {
        const val X = "Bank X1"
        const val Y = "Shed Y2"
        const val X_COPY = "Bank X1 copy"

        /** The logins' made-up stored passwords, and X's notes where it has them. */
        const val X_PW = "old-pw-fake"
        const val Y_PW = "shed-pw-fake"
        const val X_NOTES = "gate code 88"

        /** Y's own file where it has one, and a file added in an editor. */
        const val Y_FILE = "shed-plan.txt"
        const val ADDED_FILE = "trip-list.txt"

        /** A passkey record for X's site. */
        val PASSKEY = PasskeyRecord(
            credentialId = "Y3JlZC1iYW5r", rpId = "bank.example", userHandle = "dXNlci1oYW5kbGU", userName = "ana@bank.example",
            alg = -7, privateKey = "S0VZLUJZVEVT", createdAt = 1_700_000_000_000L,
        )
    }
}
