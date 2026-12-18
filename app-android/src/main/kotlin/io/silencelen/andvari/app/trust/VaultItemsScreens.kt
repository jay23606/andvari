package io.silencelen.andvari.app.trust

import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.silencelen.andvari.app.andvariCardColors
import io.silencelen.andvari.app.copyToClipboard
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.ItemDetail
import io.silencelen.andvari.core.app.ItemSummary
import io.silencelen.andvari.core.app.OneTimeCode
import io.silencelen.andvari.core.app.OneTimeCodeAnswer
import io.silencelen.andvari.core.app.PendingSaveView
import io.silencelen.andvari.core.client.autofill.AppFillGate
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.VaultChoiceOwner
import io.silencelen.andvari.core.app.VaultChoiceView
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.emptyLine
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.content.VaultSyncState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.Color
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.GeneratorSettings
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.CardInput
import io.silencelen.andvari.core.app.NoteInput
import io.silencelen.andvari.core.app.edited
import androidx.compose.runtime.CompositionLocalProvider
import io.silencelen.andvari.core.app.TRASH_EXPLANATION
import io.silencelen.andvari.core.app.TrashItemView
import io.silencelen.andvari.core.app.ItemHistoryView
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.AttachmentView
import io.silencelen.andvari.app.ExternalExcursion
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.DisposableEffect
import androidx.compose.material3.RadioButton
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.runtime.rememberUpdatedState
// The first-run screens' master password field (masked, with its show control), named apart from core's SecretField.
import io.silencelen.andvari.app.SecretField as MaskedField
import io.silencelen.andvari.core.app.AttachmentDraftView
import io.silencelen.andvari.core.app.AttachmentRules
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import io.silencelen.andvari.app.launchOvertakable
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TextButton

/**
 * The open vault's items, read from [TrustModel.content] (a new [VaultContent] at every unlock, none while locked).
 * Every sentence here is the content's own ([ContentState.notice], [ContentState.error]); the labels the content does
 * not carry are placeholders. The list with its search, the sync and failure states, and an item's detail with reveal,
 * copy (cleared after the policy's window) and one-time codes. The editors are not here yet.
 */
@Composable
internal fun VaultItemsSection(model: TrustModel, header: @Composable () -> Unit, endLineStands: Boolean = false, go: (SignedInPage) -> Unit) {
    val content by model.content.collectAsState()
    val c = content
    if (c == null) {
        // No content (it opens with the unlock): the page's own lines, under the vault's top bar.
        PageScaffold(UiText.ph(Placeholder.VAULT_ITEMS), onBack = {}) { header() }
        return
    }
    val state by c.states.collectAsState()
    // Keyed by the opening, not the instance ([GuardedContent.opening]): a new unlock starts on the list, and nothing
    // opened under the last one survives it; but where the shared code composes the same account's vault again while it
    // is open (after the policy's wipe of its copy), the screen on show and what was typed stay, bound to the new content.
    val opening = (c as? GuardedContent)?.opening ?: c
    val first = LocalFirstVaultView.current
    var open by remember(opening) { mutableStateOf(first?.open) }
    // The editor: null = closed; else which kind, and the item being edited (null for a new one).
    var editing by remember(opening) { mutableStateOf(first?.editKind?.let { Editing(it, first.editItem, first.offerSaid?.password, first.offerSaid?.failure) }) }
    // What vault health's offer of a new password said once its save answered, over the login's detail; of a failed save
    // made while an editor the person had open kept the login's editor from opening, only the fact (no password).
    var offerSaid by remember(opening) { mutableStateOf(first?.offerSaid?.takeUnless { it.step == NewPasswordStep.FAILED }) }
    // The offer's save runs here, not in the health page it is pressed on: that page closes as the offer is taken.
    val offerScope = rememberCoroutineScope()
    // While the offer's save runs, nothing opens an editor (Add, an item's Edit): one opened meanwhile could be replaced by
    // the failed save's editor, or hold the login's old password and save it over the new one.
    var offerSaving by remember(opening) { mutableStateOf(false) }
    // The login that save is for: nothing else writes it meanwhile either ([LocalWritesHeld]).
    val offerItem = remember(opening) { mutableStateOf<String?>(null) }
    val writesHeld = remember(offerItem) { { itemId: String -> offerItem.value == itemId } }
    val detail = open?.let { c.itemDetail(it) }
    val e = editing
    // What the open editor holds typed, kept here beside [editing] and not inside the editor's drawing, so that vault
    // health drawn over the editor loses none of it: a new one for each editor that opens, emptied as it closes.
    val draft = remember(opening, e) { e?.let { EditorDraft() } }
    DisposableEffect(draft) { onDispose { draft?.clear() } }
    // The open editor's files ([ContentState.attachmentDraft]) live as long as its draft: opened as the editor opens (and
    // on a content composed again under it), given up only as it closes, never when vault health is drawn over it.
    DisposableEffect(c, draft) {
        if (draft == null) return@DisposableEffect onDispose {}
        c.openAttachmentDraft(e?.itemId)
        onDispose { c.closeAttachmentDraft() }
    }
    val trash = state.trash
    val deleted = state.deletedVaults
    val history = state.history
    val importing = state.csvImport
    val exporting = state.exporting
    val health = state.health
    // Back walks the vault's own screens first, as in the current app: an item's detail goes back to the list.
    ActiveBackHandler(model, enabled = e == null && detail != null) { open = null }
    var barAnswer by remember(c) { mutableStateOf<String?>(null) }
    // The list's sort and filters: kept while an item or another vault screen is open, fresh at each unlock.
    var controls by remember(opening) { mutableStateOf(first?.controls ?: ListControls()) }
    val (bar, transfer) = rememberVaultBarActions(c, state, go) { barAnswer = it }
    // The export and the import are dialogs over whichever screen they were asked from, as the current app's
    // ([ExportPanel], [ImportDialog]).
    val onList = health == null && deleted == null && trash == null &&
        history == null && e == null && detail == null
    // The current app's Trash and Vault health are pages of their own, with their title and the way back in the top bar
    // (and the system Back): so are they here.
    val page = subPage(state)
    val closePage: () -> Unit = {
        when (page) {
            VaultSubPage.HEALTH -> c.closeHealth()
            VaultSubPage.TRASH -> c.closeTrash()
            null -> {}
        }
    }
    ActiveBackHandler(model, enabled = page != null) { closePage() }
    // An open editor and an open item are pages too, with the page bar, exactly while the body below draws them: the
    // editor's title is the one it always had, the item's is its name.
    val drawnOver = health != null || deleted != null || trash != null ||
        (history != null && (detail == null || detail.itemId != history.itemId))
    val editorOnShow = if (drawnOver) null else e
    val itemOnShow = if (drawnOver || e != null) null else detail
    // The bar's back arrow over an open editor is the editor's Cancel, handed in by the editor as it is drawn; until
    // then it closes the editor. One for each editor that opens, as its draft is.
    val editorCancel = remember(opening, e) { EditorCancel { editing = null } }
    // The current app's structure: one top bar over every vault screen, the floating Add button over the list only.
    Scaffold(
        topBar = {
            when {
                page != null -> PageTopBar(subPageTitle(page), closePage)
                editorOnShow != null -> PageTopBar(itemEditorTitle(editorOnShow.itemId, editorOnShow.kind)) { editorCancel.press() }
                itemOnShow != null -> PageTopBar(UiText.Plain(itemOnShow.name)) { open = null }
                else -> VaultTopBar(bar, working = state.busy)
            }
        },
        floatingActionButton = { if (onList && canSave(state)) AddButton(EDITOR_KINDS, offered = !offerSaving) { if (!offerSaving) editing = Editing(it, null) } },
        contentWindowInsets = WindowInsets(0),
    ) { pad ->
        WritesHeldBox(writesHeld, Modifier.padding(pad).fillMaxSize()) {
            // What the page says above whichever vault screen is on show: the account's lines, then the content's notice
            // (a write whose screen left while it was on the wire answers here), then what the bar answered.
            // [told]: the model is told the notice is drawn only where it cannot scroll out of view, the list at its very top.
            val above: @Composable (Boolean) -> Unit = { told ->
                header()
                VaultNotice(model, c, state, told)
                (barAnswer ?: transfer.answer)?.let { Say(UiText.Plain(it), color = MaterialTheme.colorScheme.error) }
            }
            val listState = androidx.compose.runtime.remember(opening) { androidx.compose.foundation.lazy.LazyListState() }
            if (onList) {
                VaultList(c, state, controls, { controls = it }, header = { above(!listState.canScrollBackward); VaultListLines(c, state, endLineStands) }, listState = listState, footer = {
                    RecentlyRemovedSection(c, state)
                    AutofillSavesSection(c, state, model.askAgain)
                }) { open = it }
            } else {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
                    above(false)
                    offerSaid?.takeIf { e == null && detail?.itemId == it.itemId }?.let { NewPasswordStepLine(it) { offerSaid = null } }
                    when {
                        // The bad-password offer opens the item's detail; its offer of a new password saves it first, then
                        // shows the login with the step its save's outcome calls for (a failed save: its editor, the new
                        // password kept in it, unsaved).
                        health != null -> HealthPanel(model, c, state, health) { itemId, generate ->
                            if (generate) {
                                offerSaid = null
                                offerSaving = true
                                offerItem.value = itemId
                                offerScope.launchOvertakable {
                                    try {
                                        takeNewPasswordOffer(c, itemId) { s ->
                                            when {
                                                s.step != NewPasswordStep.FAILED -> {
                                                    // An editor of the login open since before the save: its Save is refused.
                                                    editing?.takeIf { it.itemId == itemId }?.offerLanded = true
                                                    offerSaid = s
                                                    open = itemId
                                                }
                                                // An editor the person has open is never replaced, and no password is
                                                // held for later: it was never saved, so nothing is lost. Only the fact
                                                // of the failure is kept.
                                                editing != null -> offerSaid = NewPasswordShown(s.itemId, s.step, failure = s.failure)
                                                else -> editing = Editing("login", itemId, generated = s.password, failure = s.failure)
                                            }
                                        }
                                    } finally {
                                        offerSaving = false
                                        offerItem.value = null
                                    }
                                }
                            } else {
                                c.closeHealth()
                                open = itemId
                            }
                        }
                        deleted != null -> DeletedVaultsView(model, c, state, deleted)
                        trash != null -> TrashView(c, state, trash)
                        // An item's history is part of its detail, as the current app's "Version history"; one opened
                        // without its item on show is drawn on its own.
                        history != null && (detail == null || detail.itemId != history.itemId) -> HistoryView(model, c, state, history)
                        e != null -> ItemEditor(model, c, opening, state, e.kind, e.itemId, e.itemId?.let { c.itemDetail(it) }, e.generated, e.failure, checkNotNull(draft), editorCancel, { e.offerLanded }) { editing = null }
                        // Edit opens the item's editor as it is stored; never while the offer's save runs.
                        detail != null -> ItemDetailView(model, c, state, detail, history, editOffered = !offerSaving, onEdit = {
                            if (!offerSaving) editing = Editing(detail.type, detail.itemId)
                        }) { open = null }
                    }
                }
            }
            importing?.let { ImportDialog(c, state, it) }
            exporting?.let { ExportPanel(c, it) }
        }
    }
}

/**
 * Whether the writes of an item are held now: true for the login whose new password vault health's offer is saving,
 * while that save runs. Each press that writes the item (Delete, Remove of its passkey, Copy or Move to a vault, Restore
 * of an earlier version; in vault health, Merge and Keep this of its duplicates and To trash of it marked gone) is then
 * drawn disabled, and its action, read again at the press, does nothing: such a write
 * could clash with the save, bring the item back, or take away the new password the screen then says was saved. Show
 * and Copy only read, and stay.
 */
internal val LocalWritesHeld = staticCompositionLocalOf<(String) -> Boolean> { { false } }

/** A [Box] over [modifier] whose content holds the writes of an item while [held] says so ([LocalWritesHeld]). */
@Composable
private fun WritesHeldBox(held: (String) -> Boolean, modifier: Modifier, content: @Composable BoxScope.() -> Unit) {
    CompositionLocalProvider(LocalWritesHeld provides held) { Box(modifier, content = content) }
}

/** The vault's screens that are pages of their own, with their title and the way back in the top bar. */
internal enum class VaultSubPage { HEALTH, TRASH }

/**
 * The page on show, in the order the vault's screens take precedence; null for the list and the screens under the
 * vault's bar. The import and the export are dialogs over the screen they were asked from, not pages.
 */
internal fun subPage(state: ContentState): VaultSubPage? = when {
    state.health != null -> VaultSubPage.HEALTH
    state.exporting != null || state.deletedVaults != null -> null
    state.trash != null -> VaultSubPage.TRASH
    else -> null
}

/** A page's title in its top bar, as the current app's "Trash" and "Vault health". */
internal fun subPageTitle(page: VaultSubPage): UiText = UiText.ph(
    when (page) {
        VaultSubPage.HEALTH -> Placeholder.HEALTH
        VaultSubPage.TRASH -> Placeholder.TRASH
    },
)

/**
 * What [VaultNotice] says: the content's notice; for what a lock cut short (kind LOCK), each thing on its own line, in
 * the shared code's sentence with its name and counts ([ContentState.lockCut]); empty with no notice.
 */
internal fun noticeLines(state: ContentState): List<UiText> {
    val notice = state.notice ?: return emptyList()
    if (state.noticeKind == io.silencelen.andvari.core.app.content.ContentNoticeKind.LOCK && state.lockCut.isNotEmpty()) {
        return state.lockCut.map { UiText.Plain(it.line) }
    }
    return listOf(UiText.Plain(notice))
}

/**
 * A notice is drawn as information when it says something went well, waits, or is in the trash again after a later
 * deletion elsewhere. A notice is drawn as a warning when it says something did not happen: what a lock cut short, a restore or delete for
 * good the server answered as done and did not perform, a refusal whose screen had gone, or what this device keeps for
 * later that could not be read. Never as a success. A notice of no known kind is a warning too (the safer reading).
 */
internal fun noticeWarns(kind: io.silencelen.andvari.core.app.content.ContentNoticeKind?): Boolean = when (kind) {
    io.silencelen.andvari.core.app.content.ContentNoticeKind.DONE,
    io.silencelen.andvari.core.app.content.ContentNoticeKind.QUEUED,
    io.silencelen.andvari.core.app.content.ContentNoticeKind.KEPT_SAVE,
    // An item in the trash again after a later deletion elsewhere: what is so, said plainly; no warning about the server.
    io.silencelen.andvari.core.app.content.ContentNoticeKind.IN_TRASH_AGAIN -> false
    else -> true
}

/**
 * The notice [token] is drawn here: the model is told while this window is in front (resumed), from then until the
 * window pauses, the notice changes or the screen that draws it is left ([TrustModel.noticeDrawn],
 * [TrustModel.noticeNotDrawn]). The model counts the time; a recomposition tells it nothing new.
 */
@Composable
internal fun NoticeOnShow(model: TrustModel, token: Long) {
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(model, token, owner) {
        var drawn = false
        fun tell(now: Boolean) {
            if (now == drawn) return
            drawn = now
            if (now) model.noticeDrawn(token) else model.noticeNotDrawn(token)
        }
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            tell(event.targetState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
        }
        owner.lifecycle.addObserver(observer)
        tell(owner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
        onDispose {
            owner.lifecycle.removeObserver(observer)
            tell(false)
        }
    }
}

/**
 * [ContentState.notice] with its Close: once, above every vault screen, as the current app's bars. A notice that
 * [noticeWarns] is its error bar (the error container, announced at once); any other is its notice bar. While it is
 * drawn and [told], the model is told ([NoticeOnShow]); the screens that scroll the line away pass false.
 */
@Composable
internal fun VaultNotice(model: TrustModel, c: VaultContent, state: ContentState, told: Boolean) {
    val lines = noticeLines(state)
    if (lines.isEmpty()) return
    if (told) state.noticeToken?.let { NoticeOnShow(model, it) }
    val warn = noticeWarns(state.noticeKind)
    val colors = if (warn) {
        androidx.compose.material3.CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
    } else {
        andvariCardColors()
    }
    val text = if (warn) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.secondary
    val region = if (warn) LiveRegionMode.Assertive else LiveRegionMode.Polite
    androidx.compose.material3.Card(Modifier.fillMaxWidth().padding(vertical = 8.dp).semantics { liveRegion = region }, colors = colors) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                for (line in lines) Say(line, style = MaterialTheme.typography.bodySmall, color = text)
            }
            TextButton(
                onClick = { c.dismissNotice() },
                colors = ButtonDefaults.textButtonColors(contentColor = if (warn) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant),
            ) { Say(UiText.ph(Placeholder.CLOSE)) }
        }
    }
}

/**
 * The vault view a drawn screen opens on, for the screen images (ScreenImagesTest) only: an item's detail ([open]) or
 * its editor ([editKind], with [editItem] null for a new item). Nothing in the app provides it, so on a phone the vault
 * opens on its list.
 */
internal class FirstVaultView(
    val open: String? = null,
    val editKind: String? = null,
    val editItem: String? = null,
    val discard: Boolean = false,
    val controls: ListControls? = null,
    /** Vault health's tab on show, for the screen images only; null: Passwords, as on a phone. */
    val healthTab: HealthTab? = null,
    /** The history's question before a restore, open for its newest earlier version, for the screen images only. */
    val restoreAsked: Boolean = false,
    /** The import's sheet open before the file picker, for the screen images only. */
    val importAsked: Boolean = false,
    /**
     * What vault health's offer of a new password said once its save answered, over [open]'s detail (or, for a failed
     * save, in [editKind]'s editor of [editItem], holding the new password), for the screen images only.
     */
    val offerSaid: NewPasswordShown? = null,
)

internal val LocalFirstVaultView = androidx.compose.runtime.staticCompositionLocalOf<FirstVaultView?> { null }

/**
 * [generated]: the editor opens with this password in its field, shown and not saved (vault health's offer of a new
 * password, whose save failed: [failure] is that save's own sentence, said at the editor's top, above Cancel).
 */
private class Editing(val kind: String, val itemId: String?, val generated: String? = null, val failure: String? = null) {
    /**
     * Vault health's offer saved a new password for this editor's item after the editor opened: whatever the editor holds
     * (the password kept, shown, typed or generated), its Save would write the item as it was before that save, so it is
     * refused as changed elsewhere and the new password stays.
     */
    var offerLanded = false
}

/**
 * What an open editor holds: its fields as typed, the stored values it read for them, and its own marks. Held beside
 * [Editing], above the page's choice of screen, not inside the editor's drawing: vault health drawn over the editor takes
 * the editor out of the drawing, and when health closes the editor is drawn again with what was typed. One for each
 * editor that opens, set up by that editor at its first drawing, and emptied as it closes; nothing else holds what it
 * holds.
 */
private class EditorDraft {
    var started = false

    /** Whether the kept form below was asked for: once per editor, whether or not one was handed out. */
    var formOpened = false

    /** The kept form an edit opened through ([keptForm]); null for a new item, or where none could be opened. */
    var form: Any? = null

    /** The secret fields still held kept: drawn as the fixed stand-in and written back as stored. */
    val kept = androidx.compose.runtime.mutableStateListOf<SecretField>()
    val lastRead = arrayOfNulls<ItemDetail>(1)
    val name = mutableStateOf("")
    val username = mutableStateOf("")
    val password = mutableStateOf("")
    val passwordShown = mutableStateOf(false)
    val uri = mutableStateOf("")
    val notes = mutableStateOf("")
    val totp = mutableStateOf("")
    val holder = mutableStateOf("")
    val number = mutableStateOf("")
    val expMonth = mutableStateOf("")
    val expYear = mutableStateOf("")
    val code = mutableStateOf("")
    val postal = mutableStateOf("")
    val vaultId = mutableStateOf<String?>(null)
    val answer = mutableStateOf<String?>(null)
    var start: List<String> = emptyList()
    val confirmDiscard = mutableStateOf(false)
    val confirmGenerate = mutableStateOf(false)

    /** The typed fields, in one list (never the vault picked, which is not work to lose). */
    fun fields(): List<String> = listOf(
        name.value, username.value, password.value, uri.value, notes.value, totp.value, holder.value, number.value,
        expMonth.value, expYear.value, code.value, postal.value,
    )

    /**
     * The kept field [f] was filled with its stored value after a yes: that value is the item as it opened, so [start]
     * takes it too, and showing it is no work not saved.
     */
    fun filledAsStored(f: SecretField) {
        val i = draftIndexOf(f)
        if (i < 0 || i >= start.size) return
        start = start.toMutableList().also { it[i] = fields()[i] }
    }

    /** Empties every field and mark: the editor closed. */
    fun clear() {
        started = false
        formOpened = false
        form = null
        kept.clear()
        lastRead[0] = null
        for (s in listOf(name, username, password, uri, notes, totp, holder, number, expMonth, expYear, code, postal)) s.value = ""
        passwordShown.value = false
        vaultId.value = null
        answer.value = null
        start = emptyList()
        confirmDiscard.value = false
        confirmGenerate.value = false
    }
}

/** Where the secret field [f] stands in an editor draft's fields (EditorDraft.fields). */
private fun draftIndexOf(f: SecretField): Int = when (f) {
    SecretField.PASSWORD -> 2
    SecretField.NOTES -> 4
    SecretField.TOTP_SECRET -> 5
    SecretField.CARD_NUMBER -> 7
    SecretField.CARD_CODE -> 10
}

/**
 * What vault health's offer of a new password says over the login's detail once its save answered: the saved-first
 * line for a save that reached the server; for a save that waits, the step to change it on the site (the content's own
 * notice above says it waits). With its Close.
 */
@Composable
private fun NewPasswordStepLine(s: NewPasswordShown, onClose: () -> Unit) {
    val line = when (s.step) {
        NewPasswordStep.SAVED_THEN_SITE -> Placeholder.HEALTH_NEW_PASSWORD_SAVED
        NewPasswordStep.WAITING_THEN_SITE -> Placeholder.HEALTH_NEW_PASSWORD_SITE_STEP
        NewPasswordStep.FAILED -> return
    }
    androidx.compose.material3.Card(Modifier.fillMaxWidth().padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }, colors = andvariCardColors()) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Say(UiText.ph(line), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary) }
            TextButton(onClick = onClose, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant)) { Say(UiText.ph(Placeholder.CLOSE)) }
        }
    }
}

/**
 * An attached file's Save opens the system's picker: not on a copy stopped at a jump of the server's change counter,
 * whose files are not fetched from that server. The picker makes its document before the file is read, so it is not
 * opened where no file can come.
 */
internal fun attachmentSaveOpensPicker(copyStopped: Boolean): Boolean = !copyStopped

/**
 * An item's files on its detail: each by name and size, saved on request to a place the person picks (the picker is
 * another app's screen, so the excursion is armed). The decrypted bytes live only for the write and are zeroed after.
 * On a stopped copy ([LocalRestoredStop]) the files stay listed, and Save says the stopped server's line at once.
 *
 * The picker makes its new document before the file is read, and the read waits on the ask outside the grace: the
 * document is opened and written only after a yes. Where nothing was written (a cancel, a lock, no file to read), the
 * picker's document goes while it is still empty; one that holds anything stays.
 */
@Composable
private fun AttachmentsOnDetail(c: VaultContent, d: ItemDetail) {
    if (d.attachments.isEmpty()) return
    val copyStopped = LocalRestoredStop.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember(c, d.itemId) { mutableStateOf<AttachmentView?>(null) }
    var answer by remember(c, d.itemId) { mutableStateOf<String?>(null) }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val a = pending
        pending = null
        if (uri != null && a != null) {
            scope.launchOvertakable {
                var written = false
                try {
                    val got = c.readAttachment(d.itemId, a.id)
                    val bytes = got.bytes
                    answer = if (bytes == null) {
                        got.error
                    } else {
                        try {
                            writeTruncated(context, uri, bytes)
                            written = true
                            null
                        } catch (e: Exception) {
                            // The platform's own words would not help here; the file was not written.
                            UiText.ph(Placeholder.ATTACHMENT_NOT_WRITTEN).shown()
                        } finally {
                            bytes.fill(0)
                        }
                    }
                } finally {
                    // Also when the screen left or the lock came while the ask waited: the empty document goes.
                    if (!written) withContext(NonCancellable + Dispatchers.IO) { runCatching { ResolverPickedDocument(context, uri).removeIfStillEmpty() } }
                }
            }
        }
    }
    Say(Placeholder.ATTACHMENTS, style = MaterialTheme.typography.labelMedium)
    answer?.let { Say(UiText.Plain(it), color = MaterialTheme.colorScheme.error) }
    d.attachments.forEach { a ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(a.name + "  ·  " + sizeText(a.size), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Quieter(UiText.ph(Placeholder.ATTACHMENT_SAVE)) {
                if (!attachmentSaveOpensPicker(copyStopped)) {
                    answer = UiText.ph(Placeholder.ATTACHMENT_SAVE_COPY_STOPPED).shown()
                } else {
                    pending = a
                    ExternalExcursion.begin()
                    saver.launch(a.name)
                }
            }
        }
    }
}

/**
 * The open editor's files ([ContentState.attachmentDraft]): the kept and the added, each removable, and Add, which reads
 * a file the person picks and hands it to the content (it encrypts and zeroes the bytes). The draft is opened and closed
 * with the editor's own draft ([VaultItemsSection]), not here: vault health drawn over the editor leaves it open.
 */
@Composable
private fun AttachmentsInEditor(c: VaultContent, state: ContentState, key: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var answer by remember(c, key) { mutableStateOf<String?>(null) }
    val currentDraft by rememberUpdatedState(state.attachmentDraft)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val d = currentDraft
        if (uri != null && d != null) {
            scope.launchOvertakable {
                // Never more than the draft lets this file be: its own limit and what the item still has room for.
                val room = attachmentRoom(d)
                val picked = withContext(Dispatchers.IO) { PickedFiles.read(context, uri, room) }
                answer = when (picked) {
                    is PickedFiles.Picked.Read -> sentence(c.addAttachment(picked.name, picked.bytes))
                    is PickedFiles.Picked.TooLarge -> attachmentTooLarge(picked.size, d)
                    PickedFiles.Picked.NotRead -> UiText.ph(Placeholder.ATTACHMENT_NOT_READ).shown()
                }
            }
        }
    }
    val draft = state.attachmentDraft ?: return
    Say(Placeholder.ATTACHMENTS, style = MaterialTheme.typography.labelMedium)
    answer?.let { Say(UiText.Plain(it), color = MaterialTheme.colorScheme.error) }
    (draft.kept + draft.added).forEach { a ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(a.name + "  ·  " + sizeText(a.size), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Quieter(UiText.ph(Placeholder.ATTACHMENT_REMOVE), enabled = !state.busy) { c.removeAttachment(a.id) }
        }
    }
    Say(Placeholder.ATTACHMENT_LIMITS, sizeText(draft.totalBytes), sizeText(draft.limits.perFileBytes), sizeText(draft.limits.perItemBytes), style = MaterialTheme.typography.bodySmall)
    state.upload?.let { Say(Placeholder.ATTACHMENT_UPLOADING, it.done.toString(), it.total.toString()) }
    Quieter(UiText.ph(Placeholder.ATTACHMENT_ADD), enabled = !state.busy && canSave(state)) {
        ExternalExcursion.begin()
        picker.launch(arrayOf("*/*"))
    }
}

/** A size for people: bytes, KB or MB. */
internal fun sizeText(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${(bytes + 1023) / 1024} KB"
    else -> String.format(java.util.Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0))
}

/** Open [uri] for writing, truncated ("wt"): plain "w" leaves stale bytes when a longer file is overwritten. */
private fun writeTruncated(context: Context, uri: Uri, bytes: ByteArray) {
    val out = runCatching { context.contentResolver.openOutputStream(uri, "wt") }.getOrNull()
        ?: context.contentResolver.openOutputStream(uri)
        ?: throw IllegalStateException("could not open the chosen destination")
    out.use { it.write(bytes) }
}

/** The most a picked file is read to for [draft]: the per-file limit, or the room the item has left if that is less. */
internal fun attachmentRoom(draft: AttachmentDraftView): Long =
    minOf(draft.limits.perFileBytes, draft.limits.perItemBytes - draft.totalBytes).coerceAtLeast(0)

/** The content's own sentence for a file of [size] bytes the draft cannot take. */
internal fun attachmentTooLarge(size: Long, draft: AttachmentDraftView): String =
    AttachmentRules.refusal(size, draft.totalBytes, draft.limits) ?: UiText.ph(Placeholder.ATTACHMENT_NOT_READ).shown()

/** What an intent answered, as the sentence to show in place; null for done. */
private fun sentence(r: ActionResult): String? = when (r) {
    is ActionResult.Failed -> r.message
    is ActionResult.NotDone -> r.message
    else -> null
}

/**
 * "Recently removed" (spec 02 §10.6): vaults this account no longer has, whose copy this device keeps for a while. A
 * readable one can be copied into the personal vault, behind the check-what-you-copy warning; any can be removed from
 * this device, behind a confirmation whose way out comes first.
 */
@Composable
private fun RecentlyRemovedSection(c: VaultContent, state: ContentState) {
    if (state.held.isEmpty()) return
    val scope = rememberCoroutineScope()
    var asking by remember(c) { mutableStateOf<Pair<String, Boolean>?>(null) } // vault id, true = copy, false = remove
    var answer by remember(c) { mutableStateOf<String?>(null) }
    Gap()
    Say(Placeholder.RECENTLY_REMOVED, style = MaterialTheme.typography.titleSmall)
    answer?.let { Say(UiText.Plain(it), color = MaterialTheme.colorScheme.error) }
    state.copying?.let { Say(Placeholder.COPYING, it.done.toString(), it.total.toString()) }
    state.held.forEach { h ->
        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Text(h.name.ifEmpty { "—" }, style = MaterialTheme.typography.bodyLarge)
            Say(UiText.Plain(h.line), style = MaterialTheme.typography.bodySmall)
            Say(Placeholder.HELD_ITEM_COUNT, h.itemCount.toString(), style = MaterialTheme.typography.bodySmall)
            val ask = asking
            if (ask != null && ask.first == h.vaultId) {
                if (ask.second) Say(CopyKey.CHECK_WHAT_YOU_COPY) else Say(removeQuestion(h.lostWithCopy))
                ButtonRow {
                    Quieter(UiText.ph(Placeholder.ITEM_BACK)) { asking = null }
                    if (ask.second) {
                        Quieter(UiText.ph(Placeholder.HELD_COPY_TO_PERSONAL), enabled = canSave(state) && !state.busy) {
                            asking = null
                            scope.launchOvertakable { answer = sentence(c.saveVaultItemsToPersonal(h.vaultId)) }
                        }
                    } else {
                        Quieter(UiText.of(CopyKey.REMOVE_FROM_THIS_DEVICE)) {
                            asking = null
                            answer = sentence(c.removeFromDevice(h.vaultId))
                        }
                    }
                }
            } else {
                ButtonRow {
                    if (h.readable && canSave(state)) Quieter(UiText.ph(Placeholder.HELD_COPY_TO_PERSONAL), enabled = !state.busy) { asking = h.vaultId to true }
                    Quieter(UiText.of(CopyKey.REMOVE_FROM_THIS_DEVICE), enabled = !state.busy) { asking = h.vaultId to false }
                }
            }
        }
    }
}

/**
 * Move or copy one item into another vault ([VaultContent.moveTargets]); move only where [VaultContent.canMoveOut]
 * allows it. Back cancels, so an unfinished try is not kept.
 */
@Composable
private fun MoveOrCopy(c: VaultContent, state: ContentState, d: ItemDetail, onMoved: () -> Unit) {
    val scope = rememberCoroutineScope()
    // The choice of vault still opens while the item's writes are held; its Copy and Move do not ([LocalWritesHeld]).
    val held = LocalWritesHeld.current
    val waits = held(d.itemId)
    var open by remember(c, d.itemId) { mutableStateOf(false) }
    var answer by remember(c, d.itemId) { mutableStateOf<String?>(null) }
    answer?.let { Say(UiText.Plain(it), color = MaterialTheme.colorScheme.error) }
    if (!open) {
        if (canSave(state)) Quieter(UiText.ph(Placeholder.MOVE_OR_COPY)) { open = true }
        return
    }
    val targets = c.moveTargets(d.itemId)
    val canMove = c.canMoveOut(d.itemId)
    Quieter(UiText.ph(Placeholder.ITEM_BACK)) { c.cancelMove(d.itemId); open = false; answer = null }
    if (targets.isEmpty()) Say(Placeholder.MOVE_NO_TARGETS)
    targets.forEach { choice ->
        ChoiceLines(vaultChoiceLines(choice), nameStyle = MaterialTheme.typography.bodyLarge)
        if (!choice.personal) Say(Placeholder.ITEM_SHARED_VAULT_SEES)
        ButtonRow {
            Quieter(UiText.ph(Placeholder.COPY_TO_VAULT), enabled = !state.busy && !waits) {
                if (!held(d.itemId)) scope.launchOvertakable {
                    val r = c.moveOrCopyItem(d.itemId, choice.vaultId, move = false)
                    answer = sentence(r)
                    if (r is ActionResult.Ok) open = false
                }
            }
            if (canMove) {
                Quieter(UiText.ph(Placeholder.MOVE_TO_VAULT), enabled = !state.busy && !waits) {
                    if (!held(d.itemId)) scope.launchOvertakable {
                        val r = c.moveOrCopyItem(d.itemId, choice.vaultId, move = true)
                        answer = sentence(r)
                        if (r is ActionResult.Ok) onMoved()
                    }
                }
            }
        }
    }
}

/**
 * An item's earlier versions, newest first, while the content has them open ([ContentState.history]). On the item's
 * detail ([inline]) it is the current app's "Version history": a quiet heading, one row per version with its date first
 * and the password hidden until shown, and the way to hide it again under the list. Opened without its item on show,
 * it has its own way back.
 */
@Composable
internal fun HistoryView(model: TrustModel, c: VaultContent, state: ContentState, h: ItemHistoryView, inline: Boolean = false) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var answer by remember(c, h.itemId) { mutableStateOf<String?>(null) }
    val shown = remember(c, h.itemId) { mutableStateMapOf<Long, String>() }
    // An earlier password that comes back after the history left the screen is dropped.
    val present = stillDrawn()
    // The version the person asked to restore (its rev and when it was archived), until they confirm or cancel.
    // A drawn screen may open on the question for the newest earlier version (FirstVaultView.restoreAsked).
    val drawnRestore = LocalFirstVaultView.current?.restoreAsked == true
    var restoring by remember(c, h.itemId) { mutableStateOf(if (drawnRestore) h.versions.firstOrNull()?.let { it.rev to it.archivedAtMs } else null) }
    // While the item's writes are held ([LocalWritesHeld]), Restore and its question's Restore are disabled, and the
    // question's does nothing; the versions and their passwords still show.
    val held = LocalWritesHeld.current
    val waits = held(h.itemId)
    restoring?.let { (rev, archivedAt) ->
        AlertDialog(
            onDismissRequest = { restoring = null },
            title = { Say(UiText.ph(Placeholder.HISTORY_RESTORE_CONFIRM)) },
            text = { Say(UiText.ph(Placeholder.HISTORY_RESTORE_CONFIRM_BODY, Dates.date(archivedAt))) },
            confirmButton = {
                TextButton(enabled = canSave(state) && !state.busy && !waits, onClick = {
                    restoring = null
                    if (!held(h.itemId)) scope.launchOvertakable {
                        answer = when (val r = c.restoreItemVersion(h.itemId, rev)) {
                            is ActionResult.Failed -> r.message
                            is ActionResult.NotDone -> r.message
                            else -> null
                        }
                    }
                }) { Say(UiText.ph(Placeholder.TRASH_RESTORE)) }
            },
            dismissButton = { TextButton(onClick = { restoring = null }) { Say(CopyKey.CANCEL) } },
        )
    }
    if (!inline) Quieter(UiText.ph(Placeholder.ITEM_BACK)) { c.closeItemHistory() }
    Say(UiText.ph(Placeholder.HISTORY), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    answer?.let { Say(UiText.Plain(it), color = MaterialTheme.colorScheme.error) }
    // An item with no earlier versions: the shared code's own line, never the empty vault's "Nothing here yet.".
    h.emptyLine?.let { Quiet(UiText.of(it)) }
    // At the largest font the date stands on its own line above the version: in its column it broke a word a line.
    val stacked = largeFont()
    h.versions.forEach { v ->
        if (stacked) {
            Text(
                Dates.dateTime(v.archivedAtMs), Modifier.padding(top = 4.dp),
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.Top) {
            if (!stacked) {
                Text(
                    Dates.dateTime(v.archivedAtMs), Modifier.width(96.dp).padding(top = 2.dp),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
          Column(Modifier.weight(1f)) {
            Text(v.name, style = MaterialTheme.typography.bodyMedium)
            v.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (v.hasPassword) {
                Text(
                    shown[v.rev] ?: MASK, Modifier.hiddenName(shown[v.rev] == null, UiText.ph(Placeholder.ITEM_PASSWORD).shown()),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                )
            }
            ButtonRow {
                if (v.hasPassword) {
                    if (shown[v.rev] == null) {
                        Quieter(UiText.ph(Placeholder.ITEM_REVEAL)) { historyAsked(model.askAgain, h.itemId, v.rev, SecretUse.SHOW, present) { shown[v.rev] = it } }
                    } else {
                        Quieter(UiText.ph(Placeholder.ITEM_HIDE)) { shown.remove(v.rev) }
                    }
                    Quieter(UiText.ph(Placeholder.ITEM_COPY)) {
                        historyAsked(model.askAgain, h.itemId, v.rev, SecretUse.CLIPBOARD_COPY, present) {
                            copyToClipboard(context, "password", it, maxOf(1, (model.clipboardClearMs() / 1000).toInt()))
                        }
                    }
                }
                if (h.canRestore) {
                    // The current app asks first ("Restore this version?"): a restore replaces the current version.
                    Quieter(UiText.ph(Placeholder.TRASH_RESTORE), enabled = canSave(state) && !state.busy && !waits) { restoring = v.rev to v.archivedAtMs }
                }
            }
          }
        }
    }
    if (inline) Quieter(UiText.ph(Placeholder.HISTORY_HIDE)) { c.closeItemHistory() }
}

/**
 * The trash, while the content has it open ([ContentState.trash]): the content's own explanation, each deleted item
 * with restore and delete forever where the content allows them, the latter behind a confirmation.
 */
@Composable
private fun TrashView(c: VaultContent, state: ContentState, rows: List<TrashItemView>) {
    val scope = rememberCoroutineScope()
    var answer by remember(c) { mutableStateOf<String?>(null) }
    var purging by remember(c) { mutableStateOf<String?>(null) }
    fun said(r: ActionResult) {
        answer = when (r) {
            is ActionResult.Failed -> r.message
            is ActionResult.NotDone -> r.message
            else -> null
        }
    }
    // The current app's trash: the title and the way back are in the top bar; the explanation is its quiet line.
    Text(TRASH_EXPLANATION, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(12.dp))
    answer?.let { Say(UiText.Plain(it), color = MaterialTheme.colorScheme.error) }
    if (rows.isEmpty()) Say(Placeholder.VAULT_EMPTY)
    rows.forEach { t ->
        // The trash row: the item's tile, the name (or what stands in for it) over one quiet line, the actions at its end.
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            ItemTile(tileMark(t.type, t.name))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                val name = trashRowName(t)
                if (name.isPlaceholder) Say(name, style = MaterialTheme.typography.bodyLarge) else Text(name.shown(), style = MaterialTheme.typography.bodyLarge)
                Text(trashRowLine(t), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val canWrite = canSave(state) && !state.busy
            Column(horizontalAlignment = Alignment.End) {
                if (t.canRestore) Quieter(UiText.ph(Placeholder.TRASH_RESTORE), enabled = canWrite) { scope.launchOvertakable { said(c.restoreFromTrash(t.itemId)) } }
                if (t.canPurge) {
                    if (purging == t.itemId) {
                        Quieter(UiText.ph(Placeholder.ITEM_BACK)) { purging = null }
                        Quieter(UiText.ph(Placeholder.TRASH_PURGE_CONFIRM), enabled = canWrite) {
                            purging = null
                            scope.launchOvertakable { said(c.purgeFromTrash(t.itemId)) }
                        }
                    } else {
                        TextButton(enabled = canWrite, onClick = { purging = t.itemId }) {
                            Say(UiText.ph(Placeholder.TRASH_PURGE), color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }
}

/**
 * A trash row's name: the item's own; for a row this device has not read yet, that it is not read yet (it can still be
 * restored: the restore reads it first); for one with no readable version, that it can only be deleted forever.
 */
internal fun trashRowName(t: TrashItemView): UiText = t.name?.let { UiText.Plain(it) } ?: when {
    t.notReadYet -> UiText.ph(Placeholder.TRASH_NOT_READ_YET)
    else -> UiText.ph(Placeholder.TRASH_UNREADABLE)
}

/**
 * A trash row's quiet line, as the current app's "deleted 2026-11-17 · view only": its detail and vault where they are
 * known, the day it was deleted (as the phone's language writes a date, not a machine's timestamp), and "view only" in a vault this account only reads (it offers neither action there).
 */
internal fun trashRowLine(t: TrashItemView): String =
    (listOfNotNull(t.detail, t.vault) +
        UiText.ph(Placeholder.TRASH_DELETED_ON, Dates.date(t.deletedAtMs)).shown() +
        listOfNotNull(UiText.ph(Placeholder.ITEM_VIEW_ONLY).shown().takeIf { !t.canPurge })).joinToString(" · ")

/** What a content action's answer says, or null when it was done. */
internal fun actionAnswer(r: ActionResult): String? = when (r) {
    is ActionResult.Failed -> r.message
    is ActionResult.NotDone -> r.message
    else -> null
}

/**
 * "Recently deleted" ([ContentState.deletedVaults]): the shared vaults this account deleted, still in their grace, as
 * this device's verified log shows them. Restore brings one back for everyone ([io.silencelen.andvari.core.app.SharedVaultsApi.restoreDeletedVault]);
 * its answer is said above, where every intent's is. Not offered while the server is stopped on this device.
 */
@Composable
internal fun DeletedVaultsView(model: TrustModel, c: VaultContent, state: ContentState, rows: List<io.silencelen.andvari.core.app.DeletedVaultView>) {
    Quieter(UiText.ph(Placeholder.ITEM_BACK)) { c.closeDeletedVaults() }
    Say(Placeholder.RECENTLY_DELETED, style = MaterialTheme.typography.titleSmall)
    if (rows.isEmpty()) Say(Placeholder.RECENTLY_DELETED_NONE)
    rows.forEach { v ->
        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Text(v.name, style = MaterialTheme.typography.bodyLarge)
            deletedVaultListLine(v)?.let { Quiet(it) }
            Quieter(UiText.ph(Placeholder.VAULT_RESTORE), enabled = canSave(state) && !state.busy) {
                model.run({ vaults.restoreDeletedVault(v) })
            }
        }
    }
}

/**
 * A row of "Recently deleted", as the vault's own row on Sharing says it ([deletedLine]): the state read from
 * [io.silencelen.andvari.core.app.DeletedVaultView.deleted], never from the day; the day its grace ends only where the
 * server served one; else the shared code's line that names no day, as handed. Never a date made of an empty day.
 */
internal fun deletedVaultListLine(v: io.silencelen.andvari.core.app.DeletedVaultView): UiText? = when {
    !v.deleted -> null
    v.purgeAtMs > 0 -> UiText.ph(Placeholder.VAULT_DELETED_IN_GRACE, Dates.date(v.purgeAtMs))
    else -> v.deletedNoDayLine?.let { UiText.of(it) }
}

/** The kinds the editors make, as [ItemSummary.type] names them. */
internal val EDITOR_KINDS = listOf("login", "card", "note")

/** The editing screen's title: "Edit login", "Edit note", "Edit card" for an item that exists; a new item keeps its own line. */
internal fun itemEditorTitle(itemId: String?, kind: String): UiText =
    if (itemId == null) UiText.ph(Placeholder.ITEM_NEW, kind) else UiText.ph(Placeholder.ITEM_EDIT, kind)

/**
 * What the page bar's back arrow does over an open editor: the editor's Cancel, which the editor hands in as it is
 * drawn. Until it does (an editor that could not open), the arrow closes the editor.
 */
internal class EditorCancel(var press: () -> Unit)

/** Anything can be saved at all: the server is not stopped on this device. */
internal fun canSave(state: ContentState): Boolean = !state.serverStopped && state.sync != VaultSyncState.STOPPED

/**
 * What a vault choice's row draws, in order: the vault's name, then, on the line under it, who owns the vault ("Yours"
 * alone on the person's own vaults, else "Owned by" and the owner core hands with the choice). The new item's vault
 * choice, the move and copy targets and the import's vault choice all draw these lines, so a vault another person named
 * like one of the person's own still reads as theirs.
 */
internal fun vaultChoiceLines(c: VaultChoiceView): List<String> = listOfNotNull(c.name, vaultOwnerLine(c.owner))

/** The owner's line under a vault's name: "Yours" alone on the person's own vaults, else "Owned by" and the owner. */
internal fun vaultOwnerLine(owner: VaultChoiceOwner?): String? =
    owner?.let { o -> if (o.yours) o.text else UiText.ph(Placeholder.VAULT_OWNED_BY, o.text).shown() }

/**
 * [lines] ([vaultChoiceLines]) as a vault choice's row draws them: the name in [nameStyle], then the owner's line small and
 * quiet, as the Sharing rows draw their owner. Each line wraps and none is cut short: the owner is what tells two vaults
 * apart.
 */
@Composable
internal fun ChoiceLines(lines: List<String>, modifier: Modifier = Modifier, nameStyle: TextStyle = LocalTextStyle.current) {
    Column(modifier) {
        lines.firstOrNull()?.let { Text(it, style = nameStyle) }
        lines.drop(1).forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/**
 * Adds or edits a login, a card or a note. An edit is bound to the vault the editor opened on (the content refuses an
 * item that changed vaults meanwhile); a new item goes to the vault picked here, the personal vault first.
 */
@Composable
private fun ItemEditor(
    model: TrustModel, c: VaultContent, opening: Any, state: ContentState, kind: String, itemId: String?, found: ItemDetail?,
    generated: String?, failure: String?, draft: EditorDraft, barCancel: EditorCancel, offerLanded: () -> Boolean, onClose: () -> Unit,
) {
    // The editor closes after a Save that was kept or a Discard: it holds no unsaved work then.
    val onDone: () -> Unit = {
        c.editorUnsaved(false)
        onClose()
    }
    val scope = rememberCoroutineScope()
    val key = kind + ":" + (itemId ?: "")
    // What is typed is held by [draft], the open editor's own, kept per opening ([GuardedContent.opening]) and through a
    // trip to vault health: when the shared code composes the account's vault again while it is open (the policy's wipe
    // of the copy), it stays on the screen, and Save goes to the new content. The item as last read here stands in while
    // the new content does not hold it yet (before its sync).
    val lastRead = draft.lastRead
    if (found != null) lastRead[0] = found
    val d = found ?: lastRead[0]
    // An edit opens through the kept form, opened once with the draft and held by it: no secret is read into the editor.
    // A secret set in the item stays kept (the fixed stand-in) until it is typed over, cleared, or shown after a yes; a
    // save writes a kept one back as stored.
    if (!draft.started && !draft.formOpened) {
        draft.formOpened = true
        draft.form = itemId?.let { keptForm(c, kind, it) }
        draft.kept.addAll(keptFieldsOf(draft.form))
    }
    val form = draft.form
    if (itemId != null && form == null) {
        EditorCouldNotOpen(model, onDone)
        return
    }
    val kept = draft.kept
    val present = stillDrawn()
    fun keptDraw(f: SecretField, fill: (String) -> Unit) = KeptDraw(f in kept) { filled ->
        if (itemId != null) model.askAgain?.requestSecret(itemId, f, SecretUse.SHOW) { value ->
            value?.takeIf { present() && f in kept }?.let { fill(it); kept.remove(f); draft.filledAsStored(f); filled() }
        }
    }
    // Read from the content on show, again when it changes or the copy's removal begins or ends: none is offered while
    // the copy is being removed (the screen then says the removal's line), and they come back with the new content.
    val choices = remember(c, key, state.removingLine) { if (itemId == null) c.vaultsForNewItems() else emptyList() }
    val drawnAsking = LocalFirstVaultView.current?.discard == true
    // The fields as the kept form holds them (empty for a new item), taken once, as the editor opens: a secret set in the
    // item is empty and kept.
    if (!draft.started) {
        draft.started = true
        draft.name.value = d?.name ?: ""
        draft.username.value = d?.username ?: ""
        draft.password.value = ""
        draft.passwordShown.value = generated != null
        draft.uri.value = d?.uris?.firstOrNull() ?: ""
        draft.notes.value = ""
        draft.totp.value = ""
        draft.holder.value = d?.card?.cardholder ?: ""
        draft.number.value = ""
        draft.expMonth.value = d?.card?.expMonth ?: ""
        draft.expYear.value = d?.card?.expYear ?: ""
        draft.code.value = ""
        draft.postal.value = d?.card?.postalCode ?: ""
        draft.vaultId.value = d?.vaultId ?: choices.firstOrNull { it.personal }?.vaultId ?: choices.firstOrNull()?.vaultId
        draft.answer.value = null
        // The editor holds work not saved while what is typed differs from these, or a file was added or removed (the
        // vault picked for a new item is not work).
        draft.start = draft.fields()
        // The offer's new password, kept after its save failed, is work not saved, typed over the kept one.
        generated?.let {
            draft.password.value = it
            draft.kept.remove(SecretField.PASSWORD)
        }
        draft.confirmDiscard.value = drawnAsking
        draft.confirmGenerate.value = false
    }
    // Each field is the draft's own state, remembered per opening and kind of editor as it is drawn.
    var name by remember(opening, key) { draft.name }
    var username by remember(opening, key) { draft.username }
    var password by remember(opening, key) { draft.password }
    val passwordShown = remember(opening, key) { draft.passwordShown }
    var uri by remember(opening, key) { draft.uri }
    var notes by remember(opening, key) { draft.notes }
    var totp by remember(opening, key) { draft.totp }
    var holder by remember(opening, key) { draft.holder }
    var number by remember(opening, key) { draft.number }
    var expMonth by remember(opening, key) { draft.expMonth }
    var expYear by remember(opening, key) { draft.expYear }
    var code by remember(opening, key) { draft.code }
    var postal by remember(opening, key) { draft.postal }
    var vaultId by remember(opening, key) { draft.vaultId }
    // What a Save pressed here answered; the offer's own failure is said at the top instead ([OfferFailedLine]).
    var answer by remember(opening, key) { draft.answer }
    val start = draft.start
    val draftNow = state.attachmentDraft
    val filesChanged = draftNow != null && (draftNow.added.isNotEmpty() || draftNow.kept.size != (d?.attachments?.size ?: 0))
    val unsaved = filesChanged || listOf(name, username, password, uri, notes, totp, holder, number, expMonth, expYear, code, postal) != start
    var confirmDiscard by remember(opening, key) { draft.confirmDiscard }
    // The page bar's back arrow is this editor's Cancel: it asks, as Cancel always did, typed or not.
    barCancel.press = { confirmDiscard = true }
    // Generate over a password already typed asks first, as the current app does: one more tap replaces it.
    var confirmGenerate by remember(opening, key) { draft.confirmGenerate }

    // The current app's editor: Cancel (the page bar's back arrow) and Back both ask before typed work is thrown away.
    ActiveBackHandler(model) { confirmDiscard = true }
    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Say(Placeholder.ITEM_DISCARD_TITLE, style = MaterialTheme.typography.headlineSmall) },
            text = { Say(Placeholder.ITEM_DISCARD_BODY) },
            confirmButton = { TextButton(onClick = { confirmDiscard = false; onDone() }) { Say(Placeholder.ITEM_DISCARD) } },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Say(Placeholder.ITEM_KEEP_EDITING) } },
        )
    }
    // An editor opened by vault health's offer of a new password, whose save failed: why it opened, first.
    failure?.let { OfferFailedLine(it) }
    // Then the vault a new item goes to, the fields, and Save as the main button (the title is in the page bar).
    Spacer(Modifier.height(8.dp))
    // No vault is offered for a new item while the copy is being removed: "New" stays, and the removal's line says why
    // (a save meanwhile is refused, and its answer says so).
    if (itemId == null && choices.isEmpty()) state.removingLine?.let { Say(UiText.Plain(it), color = MaterialTheme.colorScheme.onSurfaceVariant) }
    if (itemId == null && choices.size > 1) {
        Say(Placeholder.ITEM_VAULT, style = MaterialTheme.typography.labelMedium)
        choices.forEach { choice ->
            // The row is the one radio, the button drawn inside it, so the vault's name and its owner's line are read
            // with it as one stop.
            Row(Modifier.fillMaxWidth().selectable(selected = vaultId == choice.vaultId, role = Role.RadioButton) { vaultId = choice.vaultId }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = vaultId == choice.vaultId, onClick = null, modifier = Modifier.minimumInteractiveComponentSize())
                ChoiceLines(vaultChoiceLines(choice), Modifier.weight(1f))
            }
        }
        // Everyone in a shared vault sees what is put there.
        choices.firstOrNull { it.vaultId == vaultId && !it.personal }?.let { Say(Placeholder.ITEM_SHARED_VAULT_SEES) }
    }
    Field(UiText.ph(Placeholder.ITEM_NAME), name) { name = it }
    when (kind) {
        "login" -> {
            Field(UiText.ph(Placeholder.ITEM_USERNAME), username) { username = it }
            // Masked like the master password, with its show control; Generate shows what will be saved.
            CompositionLocalProvider(LocalKeptField provides keptDraw(SecretField.PASSWORD) { password = it }) {
                MaskedField(UiText.ph(Placeholder.ITEM_PASSWORD).shown(), password, revealed = passwordShown) { password = it; kept.remove(SecretField.PASSWORD); confirmGenerate = false }
            }
            TextButton(onClick = {
                if ((password.isNotEmpty() || SecretField.PASSWORD in kept) && !confirmGenerate) {
                    confirmGenerate = true
                } else {
                    password = c.generatePassword(GeneratorSettings.standard)
                    kept.remove(SecretField.PASSWORD)
                    passwordShown.value = true
                    confirmGenerate = false
                }
            }) {
                Icon(Icons.Default.Refresh, null)
                Text(" " + UiText.ph(if (confirmGenerate) Placeholder.ITEM_GENERATE_REPLACE else Placeholder.ITEM_GENERATE).shown())
            }
            if (confirmGenerate) {
                Text(
                    UiText.ph(Placeholder.ITEM_GENERATE_REPLACE_NOTE).shown(),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            Field(UiText.ph(Placeholder.ITEM_ADDRESS), uri, KeyboardType.Uri) { uri = it }
            CompositionLocalProvider(LocalKeptField provides keptDraw(SecretField.TOTP_SECRET) { totp = it }) {
                MaskedField(UiText.ph(Placeholder.ITEM_TOTP).shown(), totp) { totp = it; kept.remove(SecretField.TOTP_SECRET) }
            }
        }
        "card" -> {
            Field(UiText.ph(Placeholder.ITEM_CARDHOLDER), holder) { holder = it }
            // The current app's label: "Card number · Visa" once the typed digits name a brand.
            CompositionLocalProvider(LocalKeptField provides keptDraw(SecretField.CARD_NUMBER) { number = it }) {
                MaskedField(cardNumberLabel(c, number), number, digits = true) { number = it; kept.remove(SecretField.CARD_NUMBER) }
            }
            c.cardNumberWarning(number)?.let { Say(UiText.Plain(it), color = MaterialTheme.colorScheme.error) }
            Field(UiText.ph(Placeholder.ITEM_EXP_MONTH), expMonth, KeyboardType.Number) { expMonth = it }
            Field(UiText.ph(Placeholder.ITEM_EXP_YEAR), expYear, KeyboardType.Number) { expYear = it }
            CompositionLocalProvider(LocalKeptField provides keptDraw(SecretField.CARD_CODE) { code = it }) {
                MaskedField(UiText.ph(Placeholder.ITEM_CARD_CODE).shown(), code, digits = true) { code = it; kept.remove(SecretField.CARD_CODE) }
            }
            Field(UiText.ph(Placeholder.ITEM_POSTAL_CODE), postal) { postal = it }
        }
    }
    // Notes hold secrets too, so the keyboard is asked not to learn them (a password input
    // type, which keyboards keep out of their dictionaries and suggestions; nothing is masked). It holds lines.
    CompositionLocalProvider(LocalKeptField provides keptDraw(SecretField.NOTES) { notes = it }) {
        LinesField(UiText.ph(Placeholder.ITEM_NOTES), notes) { notes = it; kept.remove(SecretField.NOTES) }
    }
    AttachmentsInEditor(c, state, key)
    // The content hears whether this editor holds work not saved (never what), after the draft above opened it, so that a
    // lock that closes the editor is said at the next unlock.
    DisposableEffect(c, key, unsaved) {
        c.editorUnsaved(unsaved)
        onDispose {}
    }
    Spacer(Modifier.height(16.dp))
    answer?.let { Say(UiText.Plain(it), color = MaterialTheme.colorScheme.error) }
    Main(UiText.ph(Placeholder.ITEM_SAVE), enabled = canSave(state) && !state.busy && name.isNotBlank(), busy = state.busy) {
        val fav = d?.favorite ?: false
        // The vault chosen, or (where none could be offered when the editor opened) the content's own default now.
        val into = vaultId ?: choices.firstOrNull { it.personal }?.vaultId ?: choices.firstOrNull()?.vaultId
        scope.launchOvertakable {
            val typed = when (kind) {
                // Only the first web address is editable here; the others the login has are kept as they are.
                "login" -> LoginInput(name, username, password, listOf(uri) + (d?.uris?.drop(1) ?: emptyList()), notes, totp, fav)
                "card" -> CardInput(name, holder, number, expMonth, expYear, code, postal, notes, fav)
                else -> NoteInput(name, notes, fav)
            }
            // Vault health's offer saved a new password for the item since this editor opened: refused, as changed
            // elsewhere, whatever the editor holds ([Editing.offerLanded]).
            if (itemId != null && offerLanded()) {
                answer = ContentCopy.forRefusal("item_changed", 409, ContentCopy.During.SAVE)
                return@launchOvertakable
            }
            val r = saveTyped(c, itemId, typed, form, kept, into)
            when (r) {
                is ActionResult.Ok -> onDone()
                is ActionResult.Failed -> answer = r.message
                is ActionResult.NotDone -> answer = r.message
                else -> answer = null
            }
        }
    }
}

/** The kept form an edit of [itemId] opens through, by its [kind]; null where none can be opened. */
internal fun keptForm(c: VaultContent, kind: String, itemId: String): Any? = when (kind) {
    "login" -> c.keptLoginForm(itemId)
    "card" -> c.keptCardForm(itemId)
    else -> c.keptNoteForm(itemId)
}

/** The fields [form] holds kept; none for a new item. */
internal fun keptFieldsOf(form: Any?): Set<SecretField> = when (form) {
    is LoginInput -> form.keptFields
    is CardInput -> form.keptFields
    is NoteInput -> form.keptFields
    else -> emptySet()
}

/**
 * What is typed here as an edit of the kept [form]: a field still [kept] is left out, so the save keeps it as stored.
 * No form (a new item) gives what is typed; a form of another type gives null, and nothing is saved through it.
 */
internal fun LoginInput.keeping(form: Any?, kept: Collection<SecretField>): LoginInput? {
    if (form == null) return this
    val from = form as? LoginInput ?: return null
    fun typed(f: SecretField, v: String) = v.takeIf { f !in kept }
    return from.edited(name, username, uris, favorite,
        password = typed(SecretField.PASSWORD, password), notes = typed(SecretField.NOTES, notes), totp = typed(SecretField.TOTP_SECRET, totp))
}

internal fun CardInput.keeping(form: Any?, kept: Collection<SecretField>): CardInput? {
    if (form == null) return this
    val from = form as? CardInput ?: return null
    fun typed(f: SecretField, v: String) = v.takeIf { f !in kept }
    return from.edited(name, cardholder, expMonth, expYear, postalCode, favorite,
        number = typed(SecretField.CARD_NUMBER, number), securityCode = typed(SecretField.CARD_CODE, securityCode), notes = typed(SecretField.NOTES, notes))
}

internal fun NoteInput.keeping(form: Any?, kept: Collection<SecretField>): NoteInput? {
    if (form == null) return this
    val from = form as? NoteInput ?: return null
    return from.edited(name, favorite, text = text.takeIf { SecretField.NOTES !in kept })
}

/**
 * Saves [typed] as an edit of the kept [form] ([keeping]), or as a new item where there is no form. A form of another
 * type than [typed] saves nothing and answers the save-failed line: the fields this editor never read are empty and
 * would be written over the stored ones.
 */
internal suspend fun saveTyped(c: VaultContent, itemId: String?, typed: Any, form: Any?, kept: Collection<SecretField>, vaultId: String?): ActionResult =
    when (typed) {
        is LoginInput -> typed.keeping(form, kept)?.let { c.saveLogin(itemId, it, vaultId) }
        is CardInput -> typed.keeping(form, kept)?.let { c.saveCard(itemId, it, vaultId) }
        is NoteInput -> typed.keeping(form, kept)?.let { c.saveNote(itemId, it, vaultId) }
        else -> null
    } ?: ActionResult.Failed(ContentCopy.SAVE_FAILED)

/**
 * In place of an editor's fields when its form could not be opened: the line, in the error colour (an edit that failed),
 * and Close under it. Nothing is shown or saved.
 */
@Composable
private fun EditorCouldNotOpen(model: TrustModel, onDone: () -> Unit) {
    ActiveBackHandler(model) { onDone() }
    Say(UiText.ph(Placeholder.EDITOR_COULD_NOT_OPEN), color = MaterialTheme.colorScheme.error)
    Quieter(UiText.ph(Placeholder.CLOSE)) { onDone() }
}

/**
 * Why the editor opened holding a new password not saved: vault health's offer saved it first, and that save failed
 * ([text] is its own sentence). The person pressed the offer, not this editor's Save, and lands at the editor's top, so
 * the line stands there, above Cancel and the title, in the error bar's colours. It is said as the editor opens: an
 * assertive live region, as the error bar's. It stays while the editor is open; a Save pressed here says its own
 * answer above Save.
 */
@Composable
private fun OfferFailedLine(text: String) {
    androidx.compose.material3.Card(
        Modifier.fillMaxWidth().padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Assertive },
        colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Say(UiText.Plain(text), Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
    }
}

/** The line for how the last sync went, or null when there is nothing to say (synced, nothing waiting). */
internal fun syncLine(state: ContentState): UiText? = when {
    // The copy is being removed for the server's policy: the shared code's line, where a stopped server's would be. It is
    // not a stopped server, so Save and the other writes stay offered (each is refused meanwhile with the shared code's
    // line for a change not made).
    state.removingLine != null -> UiText.Plain(state.removingLine!!)
    state.serverStopped || state.sync == VaultSyncState.STOPPED -> UiText.ph(Placeholder.SYNC_STOPPED)
    state.sync == VaultSyncState.ROLLBACK -> UiText.ph(Placeholder.SYNC_ROLLBACK)
    state.sync == VaultSyncState.REFUSED -> UiText.ph(Placeholder.SYNC_REFUSED)
    state.sync == VaultSyncState.OFFLINE -> UiText.ph(Placeholder.SYNC_OFFLINE, state.queued.toString())
    state.queued > 0 -> UiText.ph(Placeholder.SYNC_QUEUED, state.queued.toString())
    state.sync == VaultSyncState.NOT_YET -> UiText.ph(Placeholder.SYNC_NOT_YET)
    else -> null
}

/**
 * The list's sync line as drawn: [syncLine], except its line that the server is no longer used here while the session's
 * end is said above the copy left open to read ([endLineStands], [EndLine]), which says already that the copy is only
 * read and nothing is changed: that end's line is the one notice.
 */
internal fun listSyncLine(state: ContentState, endLineStands: Boolean): UiText? =
    syncLine(state)?.takeUnless { endLineStands && it is UiText.Ph && it.placeholder == Placeholder.SYNC_STOPPED }

/**
 * The lines above the vault's search field: how the last sync went, the content's error, and its notices about
 * vaults. The actions that stood here as a row of buttons are in the top bar, its menu and the Add button now, as in
 * the current app.
 */
@Composable
private fun VaultListLines(c: VaultContent, state: ContentState, endLineStands: Boolean) {
    // A newer version of the app on offer: the list's own notice, first of its lines (only the list draws these lines).
    UpdateAvailableNotice()
    listSyncLine(state, endLineStands)?.let { Say(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    state.error?.let {
        Say(UiText.Plain(it), color = MaterialTheme.colorScheme.error)
        Quieter(UiText.ph(Placeholder.CLOSE)) { c.dismissError() }
    }
    // A copy that went on although, by the sizes its files state, it may not fit: said once, for information.
    declaredSpaceLine(state)?.let { Say(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    state.vaultNotices.forEach { n ->
        Say(UiText.Plain(n.text), color = if (n.warning) MaterialTheme.colorScheme.error else Color.Unspecified)
        Quieter(UiText.ph(Placeholder.CLOSE)) { c.dismissVaultNotice(n.id) }
    }
}

/**
 * What autofill captured (the content's save queue, [ContentState.pendingSaves] and [ContentState.appliedSaves]): what
 * core saved by itself, each with an undo until the list is dismissed, and what waits for the person, each with its
 * reason, its password on request, Save and Discard. Every answer is the content's own sentence.
 */
/**
 * What the list of logins to check says under its title while [listed] of them are listed: how long each is kept (the
 * content removes one at its first read 30 days after it was caught). Nothing while none is listed.
 */
internal fun pendingSavesLines(listed: Int): List<UiText> =
    if (listed > 0) listOf(UiText.ph(Placeholder.PENDING_SAVES_HOW_LONG)) else emptyList()

/**
 * The lines one listed capture's row draws under its first line, in order. A login typed in an app the fill gate would
 * not fill without asking, that would replace a saved password ([PendingSaveView.app]), is the update step: its title,
 * the line naming the app (its label made safe as the fill confirm makes it, else its package) and the saved login, the
 * app's package beneath when a label is shown, and the line saying andvari can't confirm the app. No other sentence.
 * Any other capture: what it would replace, the plain-http line, and why it waits.
 */
internal fun pendingSaveLines(p: PendingSaveView): List<UiText> {
    val app = p.app
    if (app != null) {
        val shownApp = AppFillGate.oneLine(app.label) ?: app.packageName
        val login = AppFillGate.oneLine(app.login) ?: app.login
        return buildList {
            add(UiText.ph(Placeholder.APP_UPDATE_TITLE))
            add(UiText.ph(Placeholder.APP_UPDATE_LINE, shownApp, login))
            if (shownApp != app.packageName) add(UiText.Plain(app.packageName))
            add(UiText.ph(Placeholder.APP_UPDATE_NOT_VERIFIED, shownApp))
        }
    }
    return buildList {
        p.replaces?.let { add(UiText.ph(Placeholder.PENDING_SAVE_REPLACES, it)) }
        if (p.plainHttp) add(UiText.ph(Placeholder.PENDING_SAVE_HTTP))
        p.reason?.let { add(UiText.Plain(it)) }
    }
}

/** The controls one listed capture's row draws, in order: the update step's two, or show, save and discard. */
internal fun pendingSaveControls(p: PendingSaveView): List<Placeholder> =
    if (p.app != null) {
        listOf(Placeholder.APP_UPDATE_CONFIRM, Placeholder.APP_UPDATE_KEEP)
    } else {
        listOf(Placeholder.PENDING_SAVE_SHOW, Placeholder.PENDING_SAVE_SAVE, Placeholder.PENDING_SAVE_DISCARD)
    }

/** [AutofillSavesSection] alone, for a drawn test that hands in its own content and ask. */
@Composable
internal fun AutofillSavesSectionAlone(c: VaultContent, state: ContentState, ask: AskAgainApi?) = AutofillSavesSection(c, state, ask)

@Composable
private fun AutofillSavesSection(c: VaultContent, state: ContentState, ask: AskAgainApi?) {
    if (state.pendingSaves.isEmpty() && state.appliedSaves.isEmpty()) return
    val scope = rememberCoroutineScope()
    var answer by remember(c) { mutableStateOf<String?>(null) }
    val shown = remember(c) { mutableStateMapOf<String, String>() }
    // A caught password that comes back after the section left the screen is dropped.
    val present = stillDrawn()
    // A shown password goes when the vault locks (a new content) or the row leaves.
    DisposableEffect(c) { onDispose { shown.clear() } }
    fun act(block: suspend () -> ActionResult) {
        scope.launchOvertakable { answer = actionAnswer(block()) }
    }
    answer?.let { Say(UiText.Plain(it), color = MaterialTheme.colorScheme.error) }
    if (state.appliedSaves.isNotEmpty()) {
        Say(Placeholder.APPLIED_SAVES, style = MaterialTheme.typography.titleSmall)
        state.appliedSaves.forEach { a ->
            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Text(a.host + (if (a.username.isEmpty()) "" else "  ·  " + a.username), style = MaterialTheme.typography.bodyLarge)
                a.replaced?.let { Quiet(UiText.ph(Placeholder.APPLIED_SAVE_REPLACED, it)) }
                if (a.plainHttp) Quiet(UiText.ph(Placeholder.PENDING_SAVE_HTTP))
                Quieter(UiText.ph(Placeholder.APPLIED_SAVE_UNDO), enabled = !state.busy) { act { c.undoAppliedSave(a.id) } }
            }
        }
        ButtonRow {
            Quieter(UiText.ph(Placeholder.APPLIED_SAVES_UNDO_ALL), enabled = !state.busy) { act { c.undoAllAppliedSaves() } }
            Quieter(UiText.ph(Placeholder.APPLIED_SAVES_DISMISS), enabled = !state.busy) { act { c.dismissAppliedSaves() } }
        }
    }
    if (state.pendingSaves.isNotEmpty()) {
        Say(Placeholder.PENDING_SAVES, style = MaterialTheme.typography.titleSmall)
        for (line in pendingSavesLines(state.pendingSaves.size)) Quiet(line)
        state.pendingSaves.forEach { p ->
            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                // An app's package on the first line breaks only before its dots; the line is read aloud as it is.
                val firstLine = p.host + (if (p.username.isEmpty()) "" else "  " + Char(0xB7) + "  " + p.username)
                val drawnLine = if (p.app == null) firstLine else packageBreaks(p.host) + firstLine.substring(p.host.length)
                Text(drawnLine, Modifier.readAloudAs(firstLine, drawnLine), style = MaterialTheme.typography.bodyLarge)
                // The update step carries no sentence but its own.
                if (p.app == null) Text(p.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                for (line in pendingSaveLines(p)) PendingSaveLine(line, step = p.app != null)
                shown[p.id]?.let { Text(it, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace)) }
                ButtonRow {
                    for (control in pendingSaveControls(p)) {
                        when (control) {
                            Placeholder.PENDING_SAVE_SHOW ->
                                if (shown[p.id] == null) Quieter(UiText.ph(control)) { pendingAsked(ask, p.id, SecretUse.SHOW, present) { shown[p.id] = it } }
                            Placeholder.PENDING_SAVE_SAVE, Placeholder.APP_UPDATE_CONFIRM ->
                                Quieter(UiText.ph(control), enabled = canSave(state) && !state.busy) { shown.remove(p.id); act { c.confirmPendingSave(p.id) } }
                            Placeholder.PENDING_SAVE_DISCARD, Placeholder.APP_UPDATE_KEEP ->
                                Quieter(UiText.ph(control), enabled = !state.busy) { shown.remove(p.id); act { c.discardPendingSave(p.id) } }
                            else -> {}
                        }
                    }
                }
            }
        }
    }
}

/** One line of a listed capture's row ([pendingSaveLines]), in the tone its kind takes. */
@Composable
private fun PendingSaveLine(line: UiText, step: Boolean) {
    when ((line as? UiText.Ph)?.placeholder) {
        Placeholder.APP_UPDATE_TITLE -> Say(line, style = MaterialTheme.typography.bodyLarge)
        // What the update step asks, and why andvari can't confirm the app: what the person decides on, in plain ink.
        Placeholder.APP_UPDATE_LINE, Placeholder.APP_UPDATE_NOT_VERIFIED -> Say(line)
        // Another capture's replace line is an aside to the row's detail.
        Placeholder.PENDING_SAVE_REPLACES -> Quiet(line)
        Placeholder.PENDING_SAVE_HTTP -> Say(line, color = MaterialTheme.colorScheme.error)
        // A plain line is the step's package beneath the app's name, or why another capture waits.
        else -> if (step) {
            val pkg = line.shown()
            val drawn = packageBreaks(pkg)
            Text(drawn, Modifier.readAloudAs(pkg, drawn), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Say(line, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ItemDetailView(model: TrustModel, c: VaultContent, state: ContentState, d: ItemDetail, history: ItemHistoryView?, editOffered: Boolean = true, onEdit: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    // What was revealed lives only while this detail is on show.
    val shown = remember(c, d.itemId) { mutableStateMapOf<SecretField, String>() }
    val clearSeconds = maxOf(1, (model.clipboardClearMs() / 1000).toInt())
    fun copy(label: String, value: String) = copyToClipboard(context, label, value, clearSeconds)

    // The current app's detail, under the page bar that holds the way back and the name: a line with its kind and
    // vault, then one row per field with its label above, its value, and Show and Copy beside it; a copy says so under
    // its row for a moment.
    val kindParts = listOfNotNull(kindWords(d.type).shown(), d.card?.summary, c.vaultName(d.vaultId)) +
        listOfNotNull(UiText.ph(Placeholder.ITEM_VIEW_ONLY).shown().takeIf { !d.editable })
    Text(
        kindParts.joinToString(" · "),
        modifier = Modifier.spokenAs(kindLineSpoken(kindParts, d.card?.summary)),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    // The current app's per-item health line, under the kind line of a login with a password.
    if (d.type == "login") LoginHealthLine(c, state, d.itemId)
    Spacer(Modifier.height(16.dp))
    d.username?.let { u -> PlainCopyRow(Placeholder.ITEM_USERNAME, u, clearSeconds) { copy("username", u) } }
    if (d.hasPassword) SecretRow(Placeholder.ITEM_PASSWORD, SecretField.PASSWORD, c, d, shown, clearSeconds, model.askAgain, ::copy)
    if (d.hasTotp) OneTimeCodeRow(c, d.itemId, clearSeconds, model.askAgain, ::copy)
    d.uris.forEach { LabelledValue(Placeholder.ITEM_ADDRESS, it) }
    // A login's passkey record, in whichever vault it is: after the web addresses, data only (never the key or the handle).
    passkeyRow(d, state)?.let { PasskeyRow(c, d, it, removable = passkeyRemoveOffered(d, state)) }
    d.card?.let { card ->
        card.cardholder?.let { h -> PlainCopyRow(Placeholder.ITEM_CARDHOLDER, h, clearSeconds) { copy("cardholder", h) } }
        if (card.hasNumber) SecretRow(Placeholder.ITEM_CARD_NUMBER, SecretField.CARD_NUMBER, c, d, shown, clearSeconds, model.askAgain, ::copy)
        // The current app's ExpiryRow: the expiry, "expired" once its month is over, and Copy of the short form.
        val expiry = remember(state, d.itemId) { c.cardExpiry(d.itemId) }
        if (expiry != null) ExpiryRow(expiry, clearSeconds) { copy("expiry", it) }
        else card.expiry?.let { LabelledValue(Placeholder.ITEM_EXPIRY, it, mono = true) }
        if (card.hasCode) SecretRow(Placeholder.ITEM_CARD_CODE, SecretField.CARD_CODE, c, d, shown, clearSeconds, model.askAgain, ::copy)
        // The billing postal code, after the security code, as the current app's card shows it.
        card.postalCode?.takeIf { it.isNotBlank() }?.let { p -> PlainCopyRow(Placeholder.ITEM_POSTAL_CODE, p, clearSeconds) { copy("postal code", p) } }
    }
    if (d.hasNotes) SecretRow(Placeholder.ITEM_NOTES, SecretField.NOTES, c, d, shown, clearSeconds, model.askAgain, ::copy)
    AttachmentsOnDetail(c, d)
    Spacer(Modifier.height(16.dp))
    val scope = rememberCoroutineScope()
    var historyAnswer by remember(c, d.itemId) { mutableStateOf<String?>(null) }
    // The current app's "Version history": opened in place on the detail, under the fields.
    if (history != null && history.itemId == d.itemId) HistoryView(model, c, state, history, inline = true)
    else Quieter(UiText.ph(Placeholder.HISTORY), enabled = !c.state.busy) {
        scope.launchOvertakable {
            historyAnswer = when (val r = c.openItemHistory(d.itemId)) {
                is ActionResult.Failed -> r.message
                is ActionResult.NotDone -> r.message
                else -> null
            }
        }
    }
    historyAnswer?.let { Say(UiText.Plain(it), color = MaterialTheme.colorScheme.error) }
    Spacer(Modifier.height(24.dp))
    // Edit, the main action, and Delete beside it in the error tone, as the current app's detail ends.
    if (canDelete(d, c.state)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (d.type in EDITOR_KINDS) {
                Button(onClick = onEdit, enabled = editOffered, modifier = Modifier.weight(1f)) { Text(UiText.ph(Placeholder.ITEM_EDIT_BUTTON).shown()) }
                Spacer(Modifier.width(12.dp))
            }
            DeleteItem(c, d, onBack)
        }
    }
    Spacer(Modifier.height(8.dp))
    MoveOrCopy(c, c.state, d, onBack)
}

/**
 * A login's health as the current app's ItemHealthLine says it: its strength (in the error tone when weak), how many
 * other logins reuse it and, once checked, its breaches, on one line; when it was last used under it. From the
 * shared code's [VaultContent.itemHealth], asked once per state. A login with no password has none.
 */
@Composable
private fun LoginHealthLine(c: VaultContent, state: ContentState, itemId: String) {
    val line = remember(state, itemId) { c.itemHealth()[itemId] }
    if (line == null) {
        // A login with no password has no health line, but it has an age and a last use ([VaultContent.loginAges]),
        // as the current app's staleness list shows it: said here too.
        val age = remember(state, itemId) { c.loginAges()[itemId] } ?: return
        Spacer(Modifier.height(8.dp))
        Say(lastUsedLine(age), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    Spacer(Modifier.height(8.dp))
    Column {
        // Wraps at the largest font instead of squeezing a mark to a letter a line.
        ButtonRow(spacing = 10) {
            for ((text, bad) in healthMarks(line)) {
                Say(text, style = MaterialTheme.typography.bodySmall, color = if (bad) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Say(lastUsedLine(line), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The marks of a login's health line, in the current app's order, each with whether it is bad. */
internal fun healthMarks(line: io.silencelen.andvari.core.app.content.ItemHealthLine): List<Pair<UiText, Boolean>> = listOfNotNull(
    UiText.ph(Placeholder.ITEM_HEALTH_STRENGTH, line.strength) to line.weak,
    // [reused] counts the OTHER logins with this exact password.
    (counted(line.reused.toLong(), Placeholder.HEALTH_REUSED, Placeholder.HEALTH_REUSED_ONE) to true).takeIf { line.reused > 0 },
    line.breaches?.takeIf { it > 0 }?.let { counted(it.toLong(), Placeholder.HEALTH_BREACHED, Placeholder.HEALTH_BREACHED_ONE) to true },
)

/** When the login was last used, as this account's devices recorded it; "no use recorded" is not "never used". */
internal fun lastUsedLine(line: io.silencelen.andvari.core.app.content.ItemHealthLine): UiText = lastUsedLine(line.lastUsedAt)

/** The same line for a login with no password, from its age ([VaultContent.loginAges]). */
internal fun lastUsedLine(age: io.silencelen.andvari.core.app.content.LoginAgeLine): UiText = lastUsedLine(age.lastUsedAt)

private fun lastUsedLine(lastUsedAt: Long?): UiText =
    lastUsedAt?.let { UiText.ph(Placeholder.ITEM_HEALTH_LAST_USED, Dates.date(it)) } ?: UiText.ph(Placeholder.ITEM_HEALTH_NO_USE_RECORD)

/** The card editor's number label, with the brand the typed digits name ([VaultContent.cardBrandOf]), as the current app's. */
internal fun cardNumberLabel(c: VaultContent, typed: String): String =
    UiText.ph(Placeholder.ITEM_CARD_NUMBER).shown() + (c.cardBrandOf(typed)?.let { " · $it" } ?: "")

/**
 * The current app's ExpiryRow: the label above, the expiry, "expired" beside it in the error tone once its month is
 * over, and Copy of the short form a checkout takes ("07/31") where both halves are there.
 */
@Composable
private fun ExpiryRow(expiry: io.silencelen.andvari.core.app.content.CardExpiryView, clearSeconds: Int, copy: (String) -> Unit) {
    var copied by remember { mutableStateOf(false) }
    Column(Modifier.padding(vertical = 6.dp)) {
        Say(UiText.ph(Placeholder.ITEM_EXPIRY), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(expiry.label, fontFamily = FontFamily.Monospace)
            if (expiry.expired) {
                Spacer(Modifier.width(8.dp))
                Say(UiText.ph(Placeholder.ITEM_EXPIRED), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
            }
            expiry.shortExpiry?.let { short ->
                Spacer(Modifier.weight(1f))
                CopyButton(copied) { copy(short); copied = true }
            }
        }
        if (copied) CopiedLine(clearSeconds) { copied = false }
    }
}

/** A field's label above its value, read only (the current app's ReadOnlyRow). */
@Composable
private fun LabelledValue(label: Placeholder, value: String, mono: Boolean = false) {
    Column(Modifier.padding(vertical = 6.dp)) {
        Say(UiText.ph(label), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontFamily = if (mono) FontFamily.Monospace else null)
    }
}

/** A field that is not secret, with Copy beside it (the current app's CopyRow). */
@Composable
private fun PlainCopyRow(label: Placeholder, value: String, clearSeconds: Int, copy: () -> Unit) {
    var copied by remember { mutableStateOf(false) }
    Column(Modifier.padding(vertical = 6.dp)) {
        Say(UiText.ph(label), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(value, Modifier.weight(1f), fontFamily = FontFamily.Monospace)
            CopyButton(copied) { copy(); copied = true }
        }
        if (copied) CopiedLine(clearSeconds) { copied = false }
    }
}

/** The current app's Copy: it reads "copied" once used, until the line under the row goes. */
@Composable
private fun CopyButton(copied: Boolean, onClick: () -> Unit) {
    TextButton(onClick = onClick) { Text(UiText.ph(if (copied) Placeholder.ITEM_COPIED else Placeholder.ITEM_COPY).shown()) }
}

/**
 * The current app's note after a copy, for about three and a half seconds and read out politely: that it was copied,
 * that andvari clears it after [clearSeconds] while it is open, and that the device hides it from other apps.
 */
@Composable
private fun CopiedLine(clearSeconds: Int, onGone: () -> Unit) {
    Text(
        counted(clearSeconds.toLong(), Placeholder.ITEM_COPIED_NOTE, Placeholder.ITEM_COPIED_NOTE_ONE).shown(),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
    LaunchedEffect(Unit) { delay(COPIED_LINE_MS); onGone() }
}

internal const val COPIED_LINE_MS = 3500L

/** Delete is offered only on an item this account may change, while something can be saved at all. */
internal fun canDelete(d: ItemDetail, state: ContentState): Boolean =
    d.editable && !state.serverStopped && state.sync != VaultSyncState.STOPPED

/**
 * What a login's passkey row shows: its label, the site id and the user name under it, the date the record says it was
 * created (the creating device's clock), and, where andvari can't sign in with the record, one more line saying so.
 */
internal class PasskeyRowView(val label: UiText, val site: String, val user: String, val created: UiText, val notUsable: UiText?)

/**
 * The passkey row of [d], or null where the login holds no record. The line that andvari can't sign in with it is drawn
 * only once the vault was read since the unlock ([vaultReadSinceUnlock]): before that the shared code offers nothing
 * yet, so every record reads as not usable and the line would show for a moment on a record that can sign in.
 */
internal fun passkeyRow(d: ItemDetail, state: ContentState): PasskeyRowView? {
    val pk = d.passkey ?: return null
    return PasskeyRowView(
        label = UiText.ph(Placeholder.ITEM_PASSKEY),
        site = pk.rpId,
        user = pk.userName,
        created = UiText.ph(Placeholder.ITEM_PASSKEY_CREATED, Dates.date(pk.createdAt)),
        notUsable = UiText.ph(Placeholder.ITEM_PASSKEY_NOT_USABLE).takeIf { !pk.usable && vaultReadSinceUnlock(state) },
    )
}

/** A sync of this unlock has ended, so what the shared code says of a record's use is no longer the closed vault's empty answer. */
internal fun vaultReadSinceUnlock(state: ContentState): Boolean = state.sync != VaultSyncState.NOT_YET

/** Remove is offered on a login with a record exactly where Delete is offered ([canDelete]). */
internal fun passkeyRemoveOffered(d: ItemDetail, state: ContentState): Boolean = d.passkey != null && canDelete(d, state)

/** The question after Remove: the item's name as its title, one line, Remove to go on, Keep to leave it as it is. */
internal class PasskeyQuestion(val title: String, val line: UiText, val yes: UiText, val no: UiText)

internal fun passkeyQuestion(d: ItemDetail): PasskeyQuestion = PasskeyQuestion(
    title = d.name,
    line = UiText.ph(Placeholder.ITEM_PASSKEY_REMOVE_CONFIRM),
    yes = UiText.ph(Placeholder.ITEM_PASSKEY_REMOVE),
    no = UiText.ph(Placeholder.ITEM_KEEP),
)

/** The answer to the question: only Yes asks the vault anything ([VaultContent.removePasskey]); No writes nothing. */
internal suspend fun answerPasskeyQuestion(c: VaultContent, itemId: String, yes: Boolean): ActionResult? =
    if (yes) c.removePasskey(itemId) else null

/**
 * A login's passkey as a labelled field: the label above, the site and the user name, the created date quiet under
 * them, the line that andvari can't sign in with it where that holds, and Remove in the error tone where [removable].
 * Remove asks first; a refusal is said under the press, as Delete's is.
 */
@Composable
private fun PasskeyRow(c: VaultContent, d: ItemDetail, row: PasskeyRowView, removable: Boolean) {
    val scope = rememberCoroutineScope()
    var asking by remember(c, d.itemId) { mutableStateOf(false) }
    var answer by remember(c, d.itemId) { mutableStateOf<String?>(null) }
    // While the item's writes are held ([LocalWritesHeld]), Remove is disabled and asks nothing.
    val held = LocalWritesHeld.current
    val waits = held(d.itemId)
    Column(Modifier.padding(vertical = 6.dp)) {
        Say(row.label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(row.site)
        Text(row.user)
        Say(row.created, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        row.notUsable?.let { Say(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (removable) {
            OutlinedButton(onClick = { if (!held(d.itemId)) asking = true }, enabled = !waits, colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                Text(UiText.ph(Placeholder.ITEM_PASSKEY_REMOVE).shown())
            }
        }
        answer?.let { Say(UiText.Plain(it), color = MaterialTheme.colorScheme.error) }
    }
    if (!asking || !removable) return
    val q = passkeyQuestion(d)
    AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text(q.title) },
        text = { Say(q.line) },
        confirmButton = {
            TextButton(enabled = !c.state.busy && !waits, onClick = {
                if (!held(d.itemId)) scope.launchOvertakable {
                    answer = when (val r = answerPasskeyQuestion(c, d.itemId, yes = true)) {
                        is ActionResult.Failed -> r.message
                        is ActionResult.NotDone -> r.message
                        else -> null
                    }
                    asking = false
                }
            }) { Text(q.yes.shown()) }
        },
        dismissButton = { TextButton(onClick = { asking = false }) { Text(q.no.shown()) } },
    )
}

@Composable
private fun DeleteItem(c: VaultContent, d: ItemDetail, onGone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var asking by remember(c, d.itemId) { mutableStateOf(false) }
    var answer by remember(c, d.itemId) { mutableStateOf<String?>(null) }
    // While the item's writes are held ([LocalWritesHeld]), Delete is disabled and asks nothing.
    val held = LocalWritesHeld.current
    val waits = held(d.itemId)
    Column {
        OutlinedButton(onClick = { if (!held(d.itemId)) asking = true }, enabled = !waits, colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
            Text(UiText.ph(Placeholder.ITEM_DELETE).shown())
        }
        answer?.let { Say(UiText.Plain(it), color = MaterialTheme.colorScheme.error) }
    }
    if (!asking) return
    // The current app asks in a dialog; the way out is the dismiss button.
    AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text(d.name) },
        text = { Say(UiText.ph(Placeholder.ITEM_DELETE_CONFIRM)) },
        confirmButton = {
            TextButton(enabled = !c.state.busy && !waits, onClick = {
                if (!held(d.itemId)) scope.launchOvertakable {
                    when (val r = c.deleteItem(d.itemId)) {
                        is ActionResult.Ok -> onGone()
                        is ActionResult.Failed -> { answer = r.message; asking = false }
                        is ActionResult.NotDone -> { answer = r.message; asking = false }
                        else -> { answer = null; asking = false }
                    }
                }
            }) { Text(UiText.ph(Placeholder.ITEM_DELETE).shown()) }
        },
        dismissButton = { TextButton(onClick = { asking = false }) { Text(UiText.ph(Placeholder.ITEM_KEEP).shown()) } },
    )
}

/**
 * Show on a hidden value: the value is asked for through [ask] and put in [shown] only when it comes back (at once inside
 * the grace, after a yes otherwise). A cancel, a lock, or an app interface without the ask shows nothing; a value that
 * comes back when [present] says the row has left the screen is dropped.
 */
internal fun showAsked(
    ask: AskAgainApi?,
    itemId: String,
    field: SecretField,
    shown: MutableMap<SecretField, String>,
    present: () -> Boolean = { true },
) {
    ask?.requestSecret(itemId, field, SecretUse.SHOW) { value -> value?.takeIf { present() }?.let { shown[field] = it } }
}

/** Copy of a hidden value: asked for through [ask] like [showAsked]; [copy] runs only with the value that comes back while [present]. */
internal fun copyAsked(ask: AskAgainApi?, itemId: String, field: SecretField, present: () -> Boolean = { true }, copy: (String) -> Unit) {
    ask?.requestSecret(itemId, field, SecretUse.CLIPBOARD_COPY) { value -> value?.takeIf { present() }?.let(copy) }
}

/**
 * The current one-time code of [itemId] for [use], asked for through [ask]; [got] runs only with an answer that comes
 * back while [present]: the code, or that the stored key makes none. A cancel or a lock gives no answer at all.
 */
internal fun codeAsked(ask: AskAgainApi?, itemId: String, use: SecretUse, present: () -> Boolean = { true }, got: (OneTimeCodeAnswer) -> Unit) {
    ask?.requestOneTimeCode(itemId, use) { answer -> answer?.takeIf { present() }?.let(got) }
}

/** An earlier password of [itemId], its version [rev], for [use], asked for through [ask]; [got] runs only while [present]. */
internal fun historyAsked(ask: AskAgainApi?, itemId: String, rev: Long, use: SecretUse, present: () -> Boolean = { true }, got: (String) -> Unit) {
    ask?.requestHistoryPassword(itemId, rev, use) { value -> value?.takeIf { present() }?.let(got) }
}

/** The password of the caught save [saveId] for [use], asked for through [ask]; [got] runs only while [present]. */
internal fun pendingAsked(ask: AskAgainApi?, saveId: String, use: SecretUse, present: () -> Boolean = { true }, got: (String) -> Unit) {
    ask?.requestPendingSavePassword(saveId, use) { value -> value?.takeIf { present() }?.let(got) }
}

/** Whether the row that holds this is still on screen: false from the moment it leaves, for an answer that comes later. */
@Composable
internal fun stillDrawn(): () -> Boolean {
    val here = remember { java.util.concurrent.atomic.AtomicBoolean(true) }
    DisposableEffect(here) { onDispose { here.set(false) } }
    return here::get
}

@Composable
internal fun SecretRow(
    label: Placeholder,
    field: SecretField,
    c: VaultContent,
    d: ItemDetail,
    shown: MutableMap<SecretField, String>,
    clearSeconds: Int,
    ask: AskAgainApi? = null,
    copy: (String, String) -> Unit,
) {
    // The current app's SecretCopyRow: the label above, the value masked, the eye to show or hide it, Copy beside.
    val value = shown[field]
    val name = UiText.ph(label).shown()
    var copied by remember { mutableStateOf(false) }
    // A yes given after the row left the screen shows and copies nothing.
    val present = stillDrawn()
    Column(Modifier.padding(vertical = 6.dp)) {
        Say(UiText.ph(label), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            // The mask stays on one line: at the largest font it broke into a second line of one dot.
            // Hidden, the value's place holds a stand-in that tells nothing of its length, read out as the field's name, hidden.
            // Hidden or shown, the value takes the row's free width, so Show does not move the row.
            if (value == null) {
                Text(
                    hiddenStandIn(field, d), Modifier.weight(1f).clearAndSetSemantics { contentDescription = hiddenSpoken(field, d, name) },
                    fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Clip,
                )
            } else {
                Text(value, Modifier.weight(1f), fontFamily = FontFamily.Monospace)
            }
            IconButton(onClick = {
                if (value == null) showAsked(ask, d.itemId, field, shown, present) else shown.remove(field)
            }) {
                Icon(
                    if (value == null) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                    UiText.ph(if (value == null) Placeholder.ITEM_REVEAL else Placeholder.ITEM_HIDE).shown(),
                )
            }
            // A copy asks for the value afresh and keeps nothing on screen.
            CopyButton(copied) { copyAsked(ask, d.itemId, field, present) { copy(field.name.lowercase(), it); copied = true } }
        }
        if (copied) CopiedLine(clearSeconds) { copied = false }
    }
}

/** What a hidden value shows in its place: the same eight dots whatever its length or kind. */
internal const val MASK = "••••••••"

/**
 * The stand-in of a hidden [field] of [d]: a card number keeps its last four as the lists show them ("••4242"), taken
 * from the card's own line; every other value, or a card line without them, shows [MASK]. Never read from the value.
 */
internal fun hiddenStandIn(field: SecretField, d: ItemDetail): String =
    if (field != SecretField.CARD_NUMBER) MASK
    else d.card?.summary?.substringAfterLast(' ')?.takeIf { it.length > 2 && it.startsWith("••") } ?: MASK

/**
 * What a screen reader says for a hidden [field] of [d] named [name]: the name and that it is hidden, the same whatever
 * the value's length; a card number whose last four the stand-in shows is read by those four. Never the dots.
 */
internal fun hiddenSpoken(field: SecretField, d: ItemDetail, name: String): String {
    val standIn = hiddenStandIn(field, d)
    return if (field == SecretField.CARD_NUMBER && standIn != MASK) UiText.ph(Placeholder.ITEM_CARD_NUMBER_HIDDEN_SPOKEN, standIn.removePrefix("••")).shown()
    else UiText.ph(Placeholder.ITEM_HIDDEN_SPOKEN, name).shown()
}

/**
 * What a screen reader says for a card's identity line as drawn ("Visa ••4242", or "••4242" without a network): the
 * network as shown and the last four in words, or the last four alone where no network is shown; never the dots. Null
 * for a line that holds no last four.
 */
internal fun cardIdentitySpoken(shown: String): String? {
    val last = shown.substringAfterLast(' ')
    if (last.length <= 2 || !last.startsWith("••")) return null
    val digits = last.removePrefix("••")
    val network = shown.substringBeforeLast(' ', "").trim()
    return if (network.isEmpty()) UiText.ph(Placeholder.ITEM_CARD_IDENTITY_UNKNOWN_SPOKEN, digits).shown()
    else UiText.ph(Placeholder.ITEM_CARD_IDENTITY_SPOKEN, network, digits).shown()
}

/** An item's kind line as a screen reader says it: its [parts] as drawn, a card's [summary] in words; null without one. */
internal fun kindLineSpoken(parts: List<String>, summary: String?): String? {
    val said = summary?.let(::cardIdentitySpoken) ?: return null
    return parts.joinToString(" · ") { if (it == summary) said else it }
}

/**
 * A text drawn as [drawn] (its [words] with break marks added) is read aloud as [words], with no break mark in it, and
 * keeps its own text's other properties; a text drawn as its words is left as it is.
 */
private fun Modifier.readAloudAs(words: String, drawn: String): Modifier =
    if (drawn == words) this else semantics { text = AnnotatedString(words) }

/** Reads a line as [spoken] where it has a reading of its own (a card's identity in words); otherwise as drawn. */
internal fun Modifier.spokenAs(spoken: String?): Modifier =
    if (spoken == null) this else clearAndSetSemantics { contentDescription = spoken }

/** A hidden value's stand-in is read out as the field's [name] and that it is hidden, never as its dots; a shown value reads as itself. */
internal fun Modifier.hiddenName(hidden: Boolean, name: String): Modifier =
    if (hidden) clearAndSetSemantics { contentDescription = UiText.ph(Placeholder.ITEM_HIDDEN_SPOKEN, name).shown() } else this

/** A one-time code as the current app shows it: in groups of three, large, and copied with a tap on the code itself. */
internal fun groupedCode(code: String): String = code.chunked(3).joinToString(" ")

@Composable
internal fun OneTimeCodeRow(c: VaultContent, itemId: String, clearSeconds: Int, ask: AskAgainApi?, copy: (String, String) -> Unit) {
    // Hidden until asked for: Show asks for the current code, and each new period asks again (at once inside the grace).
    var got by remember(c, itemId) { mutableStateOf<OneTimeCode?>(null) }
    var left by remember(c, itemId) { mutableStateOf(0) }
    var copied by remember { mutableStateOf(false) }
    // Known only after a yes: the stored key makes no code, so the row shows no stand-in and nothing to ask with,
    // as the row showed no code for such a key before.
    var unreadable by remember(c, itemId) { mutableStateOf(false) }
    val present = stillDrawn()
    val take: (OneTimeCodeAnswer) -> Unit = { answer ->
        when (answer) {
            is OneTimeCodeAnswer.Code -> { unreadable = false; got = answer.code }
            OneTimeCodeAnswer.Unreadable -> { got = null; unreadable = true }
        }
    }
    LaunchedEffect(c, itemId, got) {
        val otp = got ?: return@LaunchedEffect
        for (s in otp.secondsRemaining downTo 1) {
            left = s
            delay(1000)
        }
        got = null
        codeAsked(ask, itemId, SecretUse.SHOW, present, take)
    }
    val code = got?.let { OneTimeCode(it.code, left, it.periodSeconds) }
    val name = UiText.ph(Placeholder.ITEM_CODE).shown()
    Column(Modifier.padding(vertical = 8.dp)) {
        Say(UiText.ph(Placeholder.ITEM_CODE), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        // A stored key that does not make a code says so, with the repair, once a yes has been given.
        if (unreadable) Say(UiText.ph(Placeholder.TOTP_KEY_MAKES_NO_CODE), color = MaterialTheme.colorScheme.error)
        if (code == null && !unreadable) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(MASK, Modifier.weight(1f).hiddenName(true, name), fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Clip)
                IconButton(onClick = { codeAsked(ask, itemId, SecretUse.SHOW, present, take) }) {
                    Icon(Icons.Default.Visibility, UiText.ph(Placeholder.ITEM_REVEAL).shown())
                }
                CopyButton(copied) {
                    codeAsked(ask, itemId, SecretUse.CLIPBOARD_COPY, present) { answer ->
                        when (answer) {
                            is OneTimeCodeAnswer.Code -> { copy("one-time code", answer.code.code); copied = true }
                            OneTimeCodeAnswer.Unreadable -> unreadable = true
                        }
                    }
                }
            }
        }
        code?.let { otp ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                val tapToCopy = UiText.ph(Placeholder.ITEM_CODE_TAP_TO_COPY).shown()
                TextButton(
                    // The code on show was handed after the ask; a tap copies that code, not a new read.
                    onClick = { copy("one-time code", otp.code); copied = true },
                    modifier = Modifier.semantics { contentDescription = tapToCopy },
                ) {
                    Text(groupedCode(otp.code), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.secondary)
                }
                // Counted every second; not read out at every tick.
                Text("${otp.secondsRemaining}s", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.clearAndSetSemantics {})
            }
        }
        if (copied) CopiedLine(clearSeconds) { copied = false }
    }
}
