package io.silencelen.andvari.app

import android.content.Context
import io.silencelen.andvari.app.trust.BuildConstants
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.silencelen.andvari.core.client.Account
import io.silencelen.andvari.core.client.AndvariApi
import io.silencelen.andvari.core.client.ApiException
import io.silencelen.andvari.core.client.AttachmentPlan
import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.client.Backup
import io.silencelen.andvari.core.client.BackupAttachmentEntry
import io.silencelen.andvari.core.client.BackupItem
import io.silencelen.andvari.core.client.BackupPayload
import io.silencelen.andvari.core.client.BackupPreflight
import io.silencelen.andvari.core.client.BackupRequest
import io.silencelen.andvari.core.client.BackupResult
import io.silencelen.andvari.core.client.BackupSkipped
import io.silencelen.andvari.core.client.BackupVault
import io.silencelen.andvari.core.app.VaultMoves
import io.silencelen.andvari.core.client.CopyDeniedException
import io.silencelen.andvari.core.client.ClientPolicyClamps
import io.silencelen.andvari.core.client.CsvPreflight
import io.silencelen.andvari.core.client.CSV_CHANGED_NOTICE
import io.silencelen.andvari.core.client.Duplicates
import io.silencelen.andvari.core.client.ExportPlanner
import io.silencelen.andvari.core.client.ExportVault
import io.silencelen.andvari.core.client.HouseholdCopy
import io.silencelen.andvari.core.client.SaveOutcome
import io.silencelen.andvari.core.client.KdfPolicyViolationException
import io.silencelen.andvari.core.client.PlannedAttachment
import io.silencelen.andvari.core.client.CsvImport
import io.silencelen.andvari.core.client.DecryptedItemVersion
import io.silencelen.andvari.core.client.DeletedItemView
import io.silencelen.andvari.core.client.DeletedVaultInfo
import io.silencelen.andvari.core.client.EnrollLink
import io.silencelen.andvari.core.client.EnrollPayload
import io.silencelen.andvari.core.client.ExportCsv
import io.silencelen.andvari.core.client.HeldVaultInfo
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.IncomingTransfer
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LifecycleNotice
import io.silencelen.andvari.core.client.PendingUpload
import io.silencelen.andvari.core.client.Staleness
import io.silencelen.andvari.core.client.Strength
import io.silencelen.andvari.core.client.SyncEngine
import io.silencelen.andvari.core.client.session.*
import io.silencelen.andvari.core.client.Tokens
import io.silencelen.andvari.core.client.UpgradeRequiredException
import io.silencelen.andvari.core.client.UsageLedger
import io.silencelen.andvari.core.client.VaultHealth
import io.silencelen.andvari.core.client.VaultInfo
import io.silencelen.andvari.core.client.VaultItem
import io.silencelen.andvari.core.client.sqliteVaultCache
import io.silencelen.andvari.core.model.PendingTransfer
import io.silencelen.andvari.core.model.VaultMemberSummary
import java.io.File
import java.io.IOException
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoException
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.CryptoUnavailableException
import io.silencelen.andvari.core.crypto.Escrow
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.MemberRecovery
import io.silencelen.andvari.core.crypto.Hibp
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.AccountKeys
import io.silencelen.andvari.core.model.ClientPolicy
import io.silencelen.andvari.core.model.LoginRequest
import io.silencelen.andvari.core.model.RecoveryVerifyResponse
import io.silencelen.andvari.core.model.TotpSetupResponse
import io.silencelen.andvari.core.model.TotpStatus
import io.silencelen.andvari.core.client.OriginProbeFence
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

// P5 (design 2026-07-10): copy for the blocking 426 "Update required" screen. Android updates
// come from the DEVSTORE (not /downloads, which is the desktop/web/extension channel), so the
// wording differs from desktop's. Set into UiState.upgradeRequired from op() and backgroundSync()
// when the server pins minVersion above this build; kept here so both catch sites stay identical.
private const val UPGRADE_REQUIRED_MSG =
    "This andvari server needs a newer version of the app. Update from the devstore, then reopen andvari."

// F26 (N2 design 2026-07-10 §6/B6): the pinned lock/session-end reason strings — web's exact
// copy ("Locked after inactivity." is native-only). The "device revoked" string is unreachable
// on Android (no server-events client — a dead token surfaces as a plain 401), so no revoked
// variant exists here; do not invent one.
private const val REASON_LOCKED = "Locked."
private const val REASON_IDLE = "Locked after inactivity."
// Lock-on-background (design 2026-08-23 §7). Named rather than reusing the bare "Locked."
// so the first time it happens the user can tell it from an idle timeout and knows the
// rule — this is the behaviour change they will feel most often.
private const val REASON_BACKGROUND = "Locked when you left the app."
private const val REASON_SESSION_ENDED = "Your session ended — sign in again."

// §F.7/§F.9 (desktop v2 #15 parity): the idle-reason variant for a lock that lands mid-reveal —
// the shown-once phrase died unconfirmed, and the vault-entry capture gate re-issues a fresh one
// at the next unlock. Desktop's exact copy; not a new session-end class (the rule above bans a
// REVOKED variant, not this honesty line).
private const val REASON_IDLE_RECOVERY =
    "Locked after inactivity. Your recovery phrase was not confirmed — you'll be shown a fresh one after you unlock."

// Piece-binding (design 2026-07-13 §3): the STATIC replaced-phrase notice — shown when a bound
// confirm is refused `409 recovery_piece_stale` (a concurrent setup, possibly on another device,
// rotated the piece away). No secret material, no interpolation (§F.7). Shared by the capture
// gate (which re-runs setup+reveal under it) and the enroll path (which proceeds unconfirmed —
// the vault-entry gate re-fires at the next entry and heals). Internal so both gate screens in
// MainActivity render the same pinned copy.
internal const val RECOVERY_PHRASE_REPLACED_NOTICE =
    "This recovery phrase was replaced — a newer one was created, possibly from another device. " +
        "A fresh phrase will be shown; discard any phrase you saved before it."

// H12 (audit 2026-09-13; web Recover.tsx CR-02 twin, the sibling that is right): the forgot-password
// wizard's reset step holds a UVK-equivalent recovery secret (spec 05 R9 / TM-R9) in memory PRE-
// session — where neither the idle lock (keyed to an unlocked VaultSession) nor lock-on-background
// (which returns early when VaultSession is null) ever reached it, so a member who got the phrase
// accepted and walked away left a secret that decrypts their whole vault resident until the
// process died. Web bounds that window with a fixed conservative 300 s idle cap (KH-22 / TM-T4);
// this is the same cap, on the same clock the vault idle lock uses, with web's exact notice.
internal const val RECOVER_IDLE_TIMEOUT_S = 300L
internal const val RECOVER_TIMEOUT_NOTICE = "Timed out for your security. Sign in again — a fresh recovery phrase will be shown."

/** The pure H12 gate: only the reset step (phrase verified, secret held) is bounded — phase 1
 *  holds nothing yet, and an actively-typing user is never interrupted (idle resets on input). */
internal fun recoverSecretIdleExpired(onRecoverScreen: Boolean, recoverVerified: Boolean, idleSeconds: Long): Boolean =
    onRecoverScreen && recoverVerified && idleSeconds >= RECOVER_IDLE_TIMEOUT_S

/**
 * H26 (audit 2026-09-13; G35's "never a false none" rule applied to the CHANGED-since-scan half):
 * the breach map is keyed by the stable itemId while the thing it describes is the password, so
 * an edit that rotated a breached password kept rendering the old red count — and, worse, an item
 * that read green "none" and was edited to a breached password stayed green until a rescan. Each
 * scan now records the item's `rev` beside its count; a verdict whose rev no longer matches the
 * live item is dropped here, so the row renders "—" (absent key, G35's branch) and the Breached
 * tile stops counting it.
 *
 * `rev` alone is NOT a sufficient key (recheck R09): since H18 the engine's `items()` overlays
 * unflushed queued puts, and the overlay deliberately carries the PRIOR rev (LWW stays
 * server-relative) — so an offline password edit changes the doc while the rev the scan recorded
 * still matches. Any item with a pending write ([UiState.pendingSyncIds]) is therefore retired
 * too, until the server acks it and the rev moves. Pure; pinned in `HealthVerdictGatesTest`.
 */
internal fun freshBreachVerdicts(
    byItem: Map<String, Long>?,
    scannedRev: Map<String, Long>,
    pendingIds: Set<String>,
    liveRev: (String) -> Long?,
): Map<String, Long>? = byItem?.filterKeys { id -> id !in pendingIds && scannedRev[id] != null && scannedRev[id] == liveRev(id) }

/**
 * R08: did [freshBreachVerdicts] retire anything the scan had a verdict on? A retired verdict is a
 * NON-verdict — the row renders "—" — and the Breached tile must say so the way it says
 * "incomplete" for a failed range (H75: the state is text, never a good-tone "0"). Without this
 * a vault whose only breached login was edited offline read as a clean bill.
 */
internal fun breachVerdictsRetired(scanned: Map<String, Long>?, fresh: Map<String, Long>?): Boolean =
    scanned != null && fresh != null && scanned.keys.any { it !in fresh }

/** "July 14"-style day (spec 03 §11 copy). Falls back gracefully for a missing time. (Moved from the deleted
 *  SharingScreen.kt; the controller's own notices use it.) */
internal fun fmtDay(ms: Long?): String {
    if (ms == null || ms <= 0) return "soon"
    return java.text.SimpleDateFormat("MMMM d", java.util.Locale.getDefault()).format(java.util.Date(ms))
}

sealed interface Screen {
    data object Loading : Screen
    data object Welcome : Screen
    data class Unlock(val email: String) : Screen
    data object Vault : Screen
    data object Sharing : Screen
    data object Settings : Screen
    data object Trash : Screen
    // Vault health (design 2026-08-23): the phone's half of the health surface web has
    // owned since 0.25.0 — strength/reuse/breach rows, duplicate clusters, and the
    // staleness ranking with its guided verification run.
    data object Health : Screen
    data object AutofillStatus : Screen
    // Shown-once recovery-phrase gate (design 2026-07-12 §F.4/§F.7): the per-member self-service
    // piece is MANDATORY, so a member who never SEES it is silently unrecoverable. This screen
    // reveals it once — after a fresh enroll, or a fresh piece via the RecoveryCapture gate below —
    // and makes the user type it back before the vault opens. Un-skippable (no back/skip) — the
    // silent-total-loss guard.
    data object RecoverySetup : Screen
    // §F.9 vault-entry capture gate, native (desktop RecoveryCapture / web RecoveryCaptureGate
    // parity): reached from unlock/sign-in when the server reports recoveryConfirmed=false — an
    // interrupted reveal (idle lock / process death mid-RecoverySetup destroyed the shown-once
    // phrase before the user typed it back) or a pre-flag migration account. Commits a FRESH piece
    // (PUT /recovery/self-setup, which does NOT flip the flag), then hands off to the same
    // un-skippable RecoverySetup reveal; only the type-back confirm — BOUND to the pieceId the
    // setup minted and AWAITED (piece-binding design 2026-07-13 §3) — flips recoveryConfirmed.
    // Offline unlocks never gate (the setup PUT needs the network anyway).
    data object RecoveryCapture : Screen
    // Self-service forgot-master-password recovery (design 2026-07-12 §F.3; recovery-cut-2's
    // deferred native half; web Recover.tsx twin): email + saved recovery phrase →
    // POST /recovery/self/verify, then a fresh master password → Account.recover →
    // POST /recovery/self/commit. Pre-session (both endpoints are unauthenticated), reached
    // from the Unlock screen's "Forgot your master password?" signpost — [email] prefills
    // from the stored session, exactly like [Unlock].
    data class Recover(val email: String) : Screen
}

/**
 * FLAG_SECURE (MainActivity.onCreate) is cleared for the WHOLE window on the Autofill Status screen, so the owner's
 * debugging protocol can screenshot it. Security review 2026-10 (q30): that is safe only while nothing else in the
 * window shows vault values, so [showsAttentionArea] is false on every exempt screen. Pure, and pinned together.
 */
internal fun flagSecureExempt(screen: Screen): Boolean = screen is Screen.AutofillStatus

/** The attention area (vault names, co-holders, invitations, transfers) is composed above the screen switch on every
 *  screen except the two recovery gates (§F.9) and any FLAG_SECURE-exempt screen (q30). */
internal fun showsAttentionArea(screen: Screen): Boolean =
    screen !is Screen.RecoverySetup && screen !is Screen.RecoveryCapture && !flagSecureExempt(screen)

data class UiState(
    val screen: Screen = Screen.Loading,
    val items: List<VaultItem> = emptyList(),
    /** H18: itemIds with a QUEUED (unflushed) offline save/delete — the list's "pending sync"
     *  mark (web's pendingSyncItemIds twin). `items` already projects the queued doc. */
    val pendingSyncIds: Set<String> = emptySet(),
    // ---- vault health (design 2026-08-23) ----
    /** Which half of the Health screen is showing: "passwords" | "duplicates" | "staleness". */
    val healthTab: String = "passwords",
    /**
     * The usage ledger, decrypted FOR DISPLAY (spec 02 §8.2). Behavioural data about the user's
     * own items, so it is cleared by [sessionCleared] like every other decrypted artifact — a
     * lock must not leave "which logins you use" readable in a locked process.
     *
     * An itemId ABSENT here renders "—", never "never used": those are different statements and
     * only one of them is true (an Android autofill FILL is still not recordable, so the phone's
     * contribution is copy-driven and partial).
     */
    val usage: Map<String, UsageLedger.Entry> = emptyMap(),
    /**
     * itemId → breach count from the last scan. **In memory only, never persisted** — CR-08 /
     * WC-13 §E.4 ripped out web's `localStorage` version because a map derived from decrypted
     * passwords (a >10M count fingerprints a top-100 password) outlived sign-out. The Android
     * temptations are `SharedPreferences` and the SQLite cache; neither is used, and this rides
     * [sessionCleared] so it dies with the session.
     *
     * DELIBERATE DIVERGENCE FROM WEB: web retains this across a LOCK and drops it on sign-out.
     * Android drops it on both, following this file's own precedent for `deletedItems` /
     * `itemVersions` — decrypted material does not outlive an Android lock, and `checkIdleLock`
     * locks far more readily than a browser tab does.
     *
     * null = never scanned this session (the column renders "—" and the button reads "Scan").
     */
    val breachByItem: Map<String, Long>? = null,
    /** H26: itemId → the item's `rev` at scan time. A verdict is only rendered while the live
     *  item still carries that rev ([freshBreachVerdicts]); same wipe rules as [breachByItem]. */
    val breachScanRev: Map<String, Long> = emptyMap(),
    val breachScanning: Boolean = false,
    /** done / total prefix ranges, for the scan button's progress text. */
    val breachProgress: Pair<Int, Int> = 0 to 0,
    /** The last scan skipped ≥1 failed range: those logins render "—", and the Breached tile
     *  must render an incomplete verdict (neutral zero), never a clean good-tone one. */
    val breachScanIncomplete: Boolean = false,
    /** A refusal or failure from a health action, rendered verbatim (the plan* refusal idiom). */
    val healthMessage: String? = null,
    /** H27 (web Staleness.tsx `offerDelete` twin): the itemId whose "Account gone" verdict just
     *  landed. The run has already advanced, so the offer row names the item; never automatic —
     *  a deletion the user did not ask for is the one outcome the health view exists to avoid. */
    val healthOfferDelete: String? = null,
    /** H117 (design 2026-08-22 §4 "Wrong password → bad → offers: open the item / generate a new
     *  password"): the itemId whose "Refused" verdict just landed. The design ratified four
     *  verdicts precisely BECAUSE each maps to a different next action, and this was the one
     *  follow-up no client ever built — a member who answered "Refused" was advanced to the next
     *  login with no path to the password they had just declared broken. Same shape as
     *  [healthOfferDelete] and mutually exclusive with it: one verdict, one offer. */
    val healthOfferBad: String? = null,
    /** The verification run: the ordered itemIds still to visit, and where we are in them. */
    val verifyQueue: List<String> = emptyList(),
    val verifyIndex: Int = 0,
    val verifyRunning: Boolean = false,
    /** Show snoozed rows in the staleness list (the "show snoozed" toggle). */
    val showSnoozed: Boolean = false,
    /** Cross-screen "open this item": Health hands an itemId back to the vault list, whose
     *  `detailId` is composition state and therefore unreachable from another screen.
     *  VaultScreen consumes it once and calls [AndvariViewModel.detailShown] to clear it. */
    val pendingDetailId: String? = null,
    // Held envelopes newer than this build can decrypt (fail-closed) — the vault list
    // shows them as a one-line "N items need an app update" banner instead of nothing.
    val needsUpdateCount: Int = 0,
    val policy: ClientPolicy? = null,
    // N2 §3 (design 2026-07-10): the last ENROLL-FEEDING policy probe (start / setBaseUrl /
    // retryPolicy) failed — Welcome/Enroll shows the web-parity "couldn't load settings"
    // message + Retry instead of the "no recovery key configured" lie. Deliberately NEVER set
    // by the 5-min background poll: unlike web (which nulls policy on failure), natives keep
    // the last-known policy for the offline gates (cacheAllowed, clipboard windows), so a
    // transient poll failure must not repaint Welcome. Cleared on every fetch success
    // (applyPolicy) and at change time by a deliberate server-URL change (setBaseUrl, which
    // also nulls the old policy → the neutral probe-in-flight state). The lock()/signOut()
    // reset blocks clear it ONLY when a policy is loaded — a null-policy failure is current,
    // not stale, and must keep its Retry affordance on Welcome.
    val policyFetchFailed: Boolean = false,
    // F26 (N2 §6/B6): why the vault locked / the session ended — one quiet secondary line on
    // the Unlock screen (and the sign-in surface for the session-end case). Set fresh by each
    // lock()/session-end path (never carried across events); cleared on successful unlock and
    // sign-in (toVault) and left null by a deliberate, user-initiated sign-out.
    val lockReason: String? = null,
    val busy: Boolean = false,
    // F74: quiet background/periodic sync runs under THIS flag, never `busy` — enable-state
    // of every user affordance (Save, buttons, dialogs) keys off `busy` ONLY, so an offline
    // sync stall can't grey the editor out mid-typing. Not mirrored into the autolock-defer
    // signal either (see the init collector).
    val syncing: Boolean = false,
    // F58: the last login/register response's mustChangePassword — a recovery TEMP password
    // is the live credential. Drives the prominent, NON-dismissable banner (MainActivity)
    // directing the user to change it in the WEB app; persists across nav/lock (backed by
    // SessionStore.mustChangePassword) until a fresh login returns false.
    val mustChangePassword: Boolean = false,
    // P5/A9 (design 2026-07-10): a 426/upgrade_required from ANY server contact (a user op or
    // the 5-min backgroundSync poll) pins this build out. Non-null → AndvariApp swaps the whole
    // app for a blocking "Update required" screen that carries a sign-out escape (A9). Cleared
    // ONLY by signOut() (the escape); never on op/sync success — updating from the devstore +
    // relaunch is the intended exit, so nothing in-session silently dismisses it.
    val upgradeRequired: String? = null,
    val error: String? = null,
    val notice: String? = null,
    val baseUrl: String = BuildConstants.PUBLIC_ORIGIN,
    // Wave-3 endpoint switch (design 2026-07-15 §4.3):
    //  - [trustGate]: non-null while the anti-phishing raw-origin gate is shown before ANY serverUrl
    //    change (manual ServerField, invite repoint, or launch-reconcile Finish).
    //  - [pendingSwitch]: non-null while an invite-driven repoint is committed-to-attempt but
    //    enrollment hasn't SUCCEEDED (B2-6) — Welcome hides sign-in + the ServerField and offers only
    //    "complete enrollment" / "cancel and return to the previous origin".
    //  - [pendingReconcile]: non-null at launch when a persisted [PendingServer] marker survived a
    //    restart uncommitted (B2-9) — Welcome shows "Finish setting up at <origin> / Discard".
    val trustGate: TrustGatePrompt? = null,
    val pendingSwitch: PendingSwitchUi? = null,
    val pendingReconcile: PendingServer? = null,
    val loginTotpRequired: Boolean = false,
    val totpStatus: TotpStatus? = null,
    val totpSetup: TotpSetupResponse? = null,
    val totpMessage: String? = null,
    // CSV import (spec 06) — a preview/plan kept across a retry so an interrupted import
    // replays the SAME itemIds idempotently instead of duplicating.
    val importPlan: CsvImport.ImportPlan? = null,
    val importFormat: CsvImport.ImportFormat? = null,
    val importReport: CsvImport.ImportReport? = null,
    val importError: String? = null,
    // ux-error--1: does [importError] describe a failure a Retry can actually clear? Only the
    // PUSH phase sets it false (a server refusal / weakened-KDF block); every pre-push refusal
    // ends the attempt at the "Couldn't import" dialog, which has no Retry to gate.
    val importRetryable: Boolean = true,
    val importProgress: Pair<Int, Int>? = null,
    val importBusy: Boolean = false,
    val importDone: Boolean = false,
    // S2: the import's DESTINATION vault. Always set in the SAME copy() as importPlan
    // (importParse / importSetVault) and read from one snapshot in importConfirm — the
    // F75 dedupe fingerprints the plan against this vault, so plan and commit must never
    // name different ones. Survives importDone so the summary can name the vault.
    val importVaultId: String? = null,
    // Universal importer (design 2026-07-11): open flag for the ONE import sheet — no
    // source pick exists any more; header detection alone decides how the file is read.
    // The nullable note is the post-parse A10 LastPass HTML-mangle info line, which
    // survives the universal cut because it is content-based, never pick-based (pin 2).
    val importSourceSheet: Boolean = false,
    val importMangleNote: String? = null,
    /** A9: physical file line → 1-based data-row ordinal, so a row error reads "row N
     *  (file line M)" even when a multi-line quoted note shifts the physical lines. */
    val importRowOrdinals: Map<Int, Int> = emptyMap(),
    // Export & backup (spec 07) — preflight dialogs + post-backup summary.
    val backupPreflight: BackupPreflight? = null,
    val backupResult: BackupResult? = null,
    val csvPreflight: CsvPreflight? = null,
    /** H23 (spec 07 intro; web ExportPanel.tsx:329-352 twin): the per-vault lines of the CSV
     *  preflight and the vaults currently opted IN. The personal vault always exports; every
     *  shared vault is on by default with an opt-out, and [csvPreflight] is re-planned over the
     *  selection so its counts and named skips describe the file that will actually be written. */
    val csvVaults: List<ExportVault> = emptyList(),
    val csvSelectedVaults: Set<String> = emptySet(),
    /** A14 review N3: the formula cells the dialog's tick was given for, handed over as the SAF picker
     *  opens (a configuration change while it is up must not drop them); [AndvariViewModel.csvRun]
     *  re-checks them against the docs it actually writes. */
    val csvAcknowledged: List<ExportCsv.FormulaCell>? = null,
    val lastExportAt: Long = 0,
    // Vault lifecycle (spec 03 §11) — notices banner, verified incoming ownership offers,
    // the Sharing screen's members/deleted/held lists, and bulk-copy / move progress.
    val lifecycleNotices: List<LifecycleNotice> = emptyList(),
    val incomingTransfers: List<IncomingTransfer> = emptyList(),
    /** vaultId → current owner displayName (for the consent card), fetched lazily. */
    val transferOwnerNames: Map<String, String> = emptyMap(),
    /** Owned shared vaultId → members (drives the transfer target picker). */
    val sharingMembers: Map<String, List<VaultMemberSummary>> = emptyMap(),
    val deletedVaults: List<DeletedVaultInfo> = emptyList(),
    val heldVaults: List<HeldVaultInfo> = emptyList(),
    /** DN-1: the vault whose per-vault Settings view the Sharing screen shows (null = the
     *  vault list). VM state, not composition state, per the movePicker precedent —
     *  rotation-safe. Nulled by openSharing (A5: a fresh visit lands on the list), by
     *  lock/sign-out, and ACTIVELY in refreshLifecycle when the id stops resolving (A2 —
     *  a later restore must not resurrect the layer). */
    val sharingSettingsVaultId: String? = null,
    /** F20: count of shared vaults granted to this account whose grant can't be OPENED on THIS
     *  device (sealed to a device key we don't hold, or a newer grant format). Such a grant is
     *  swallowed by hydrate/pull (runCatching over addGrant), so the vault is absent from
     *  [items]/vaultInfos(); this drives a persistent, non-dismissable warning on the vault list.
     *  Recomputed every refreshLifecycle; 0 clears the warning (a later sync opened/revoked it). */
    val undecryptableSharedVaultCount: Int = 0,
    /** Bulk "copy items to Personal first" progress + its post-copy note. A4 (DN-1):
     *  [copyVaultId] scopes both to the SOURCE vault — set alongside copyProgress in
     *  copyItemsToPersonal, kept while the note is live (the screen-level status line
     *  names the vault through it), cleared wherever copiedNote/copyProgress both clear.
     *  The in-panel display gates on it, so another vault's panel never claims the copy.
     *  The in-flight OP is guarded by [copyOpVaultId], never by these. */
    val copyProgress: Pair<Int, Int>? = null,
    val copiedNote: String? = null,
    val copyVaultId: String? = null,
    /** A-copyGate: the rescue copy's NON-display OP guard — the vault whose bulk copy is IN
     *  FLIGHT. Set at copy start, cleared ONLY in the copy's finally; navigation NEVER
     *  touches it (unlike the display [copyVaultId]). While non-null: checkIdleLock (and the
     *  autofill idle gate, via the init collector) defers, deleteVault refuses, and the
     *  Delete/rescue-copy buttons disable — `busy` alone is not a gate (any other op
     *  finishing mid-copy clears it). */
    val copyOpVaultId: String? = null,
    /** F19 move/copy attachment re-encryption progress (Detail screen). */
    val moveProgress: Pair<Int, Int>? = null,
    // F57: the account's escrow is sealed to a superseded org recovery key (re-ceremony) — the
    // vault screen offers a re-seal. escrowFingerprint is the CURRENT org fingerprint (the re-seal
    // target + the value the user verifies against the new printed sheet).
    val escrowStale: Boolean = false,
    val escrowFingerprint: String = "",
    // Escrow v2 migration (security review 2026-10, root cause A §8.4): the server hints this account's
    // escrow is still a v1 seal. Raised on a FULL-PASSWORD unlock only (never quick unlock); the same
    // re-seal card asks the member to confirm the household recovery key (32 hex from the sheet), then
    // re-seals v2. Dismissible ("Later"), recurring on the next full-password unlock.
    val escrowNeedsV2: Boolean = false,
    // Shown-once recovery-phrase reveal (design §F.4/§F.7): the base64url display form
    // (MemberRecovery.displayForm) of a self-service recovery secret — a fresh enrollee's, or the
    // fresh piece the §F.9 capture gate committed — held ONLY for the RecoverySetup screen's
    // reveal+confirm gate and nulled the instant the confirm passes. Never persisted (not in
    // SessionStore/DataStore/files), never logged. The RAW secret bytes used for the constant-time
    // confirm live OFF UiState (AndvariViewModel.pendingRecoverySecret) and are zeroed on confirm;
    // only this render-only String reaches the composition.
    val recoveryPhrase: String? = null,
    // §F.4 posture: the enroll sealed NO org escrow (waived) → the phrase is the ONLY recovery
    // path (no admin backstop) and the copy is the stark "gone forever" acknowledgment. Set by
    // enrollOp from the client-derived posture (§F.1 [enrollPosture] — waived unless the member
    // declares a printed sheet). The §F.9 capture gate sets false: the posture is unknowable at
    // unlock (AccountKeys deliberately carries none), and fielded gate accounts enrolled required.
    val recoverySetupWaived: Boolean = false,
    // §F.9 RecoveryCapture screen state (desktop parity): null = the self-setup commit is in
    // flight ("Preparing your recovery phrase…"); non-null = it failed and the gate offers Retry.
    // The gate NEVER proceeds to the vault on failure (a failed commit keeps the gate closed,
    // never leaves a live secret dangling).
    val recoveryCaptureError: String? = null,
    // Piece-binding (design 2026-07-13 §3): a bound confirm was refused 409 recovery_piece_stale —
    // the phrase the user just typed back is DEAD (another device's setup rotated it away
    // mid-gate). Both gate screens render [RECOVERY_PHRASE_REPLACED_NOTICE] while set; cleared on
    // vault landing / lock / sign-out.
    val recoveryReplacedNotice: Boolean = false,
    // Forgot-master-password recovery (Screen.Recover), the two-phase wizard flag (web Recover.tsx
    // step parity): false = phase 1 (email + phrase → verify), true = phase 2 (the phrase checked
    // out — choose a new master password). The verify response + raw secret live OFF UiState
    // (AndvariViewModel.pendingRecover*, §F.7); this render-only flag is all the composition needs.
    val recoverVerified: Boolean = false,
    // Item history (feature): decrypted archived versions of the currently-viewed item, loaded on
    // demand (null = not loaded / loading). Restore a chosen version with saveItem.
    val itemVersions: List<DecryptedItemVersion>? = null,
    // Item undelete (feature): the Trash screen's deleted items (null = not loaded / loading).
    val deletedItems: List<DeletedItemView>? = null,
    // Quick unlock (spec 01 §8.1) — derived, recomputed on unlock / Settings / start:
    //  eligible  = strong biometric present + org allows durable key material + policy < 7d old,
    //  enrolled  = a wrapped-UVK blob exists for this user,
    //  fresh     = enrolled AND within the 30-day periodic-full-password window,
    //  offer     = eligible & not enrolled & offer not dismissed (post-unlock one-time card),
    //  message   = Unlock-screen notice ("it's been 30 days…" / "biometrics changed…").
    val quickUnlockEligible: Boolean = false,
    val quickUnlockEnrolled: Boolean = false,
    val quickUnlockFresh: Boolean = false,
    val quickUnlockOffer: Boolean = false,
    /** This offer is a RE-offer, earned by repeated password unlocks (design §7.1) — the card
     *  says so, because a card the user already dismissed reappearing without explanation reads
     *  as a bug or a nag. */
    val quickUnlockReoffered: Boolean = false,
    val quickUnlockMessage: String? = null,
)

/**
 * The shared session-teardown reset for [lock] and [signOut]. Both used to hand-maintain a
 * near-identical ~25-field `copy()` block, and they had already DRIFTED: signOut never cleared
 * the export preflights (backupPreflight/backupResult/csvPreflight) or the decrypted trash
 * caches (deletedItems/itemVersions), and the inline comments show escrowStale, deletedItems
 * and policyFetchFailed were each retro-fitted after being missed once. One clear-set; each
 * caller applies only its genuinely-different fields (where it lands, busy, quick-unlock
 * state, mustChangePassword, upgradeRequired).
 *
 * [reason] is F26's per-event explanation line — fresh each time, never carried.
 */
internal fun UiState.sessionCleared(reason: String?): UiState = copy(
    items = emptyList(), needsUpdateCount = 0,
    notice = null, loginTotpRequired = false, totpStatus = null, totpSetup = null, totpMessage = null,
    backupPreflight = null, backupResult = null, csvPreflight = null, csvVaults = emptyList(), csvSelectedVaults = emptySet(), csvAcknowledged = null,
    lifecycleNotices = emptyList(), incomingTransfers = emptyList(), transferOwnerNames = emptyMap(),
    sharingMembers = emptyMap(), deletedVaults = emptyList(), heldVaults = emptyList(),
    undecryptableSharedVaultCount = 0, sharingSettingsVaultId = null,
    copyProgress = null, copiedNote = null, copyVaultId = null, copyOpVaultId = null, moveProgress = null,
    // Trash holds DECRYPTED tombstone docs (incl. passwords) + item versions; now that
    // checkIdleLock routinely locks from the Trash screen, they must not outlive the lock.
    deletedItems = null, itemVersions = null,
    // P4: the ReSealCard lives in the GLOBAL AttentionArea (it renders on Unlock and Welcome
    // too), so escrowStale MUST clear here — else a "Later"-deferred re-seal card shows on the
    // lock screen with a dead action (engine torn down). A fresh unlock re-reads it.
    escrowStale = false, escrowFingerprint = "", escrowNeedsV2 = false,
    // §F.7/§F.9: the reveal's display form + gate state die with the session (the raw secret is
    // zeroed by the caller); a fresh unlock re-derives everything.
    recoveryPhrase = null, recoverySetupWaived = false, recoveryCaptureError = null, recoveryReplacedNotice = false,
    recoverVerified = false,
    // Vault health (design 2026-08-23 §8.1): the breach map is derived from decrypted passwords
    // and the usage ledger is a behavioural record of the user's own items. CR-08 / WC-13 §E.4
    // made "gone at the wipe choke point" the rule for the first; this file's deletedItems /
    // itemVersions precedent makes an Android LOCK a wipe point for both. A fresh unlock
    // re-reads the ledger and the next scan re-derives the map — neither is persisted anywhere.
    usage = emptyMap(), breachByItem = null, breachScanRev = emptyMap(), breachScanning = false, breachProgress = 0 to 0,
    breachScanIncomplete = false,
    healthMessage = null, healthOfferDelete = null, healthOfferBad = null, verifyQueue = emptyList(), verifyIndex = 0, verifyRunning = false,
    healthTab = "passwords", showSnoozed = false, pendingDetailId = null,
    // N2 §3/§6 (review MED): clear the probe-failure flag only when a policy is LOADED — then
    // it's stale noise. With policy == null the failure is CURRENT (nothing re-probes on the
    // way to Welcome), and clearing it would strand the enroll tab in the probe-in-flight
    // "Checking the server…" text with no Retry and no probe. Web parity: signOut never clears
    // policyError either.
    policyFetchFailed = policy == null && policyFetchFailed,
    lockReason = reason,
)

/** Human label for a detected format — the preview's "From … export" line. Stays under
 *  the universal importer (pin 6: it is FORMAT-keyed, not pick-keyed). Keyed on the core
 *  enum's NAME with an else-fallback (the only remaining format is 1Password, whatever
 *  WS-CORE spelled its constant). */
internal fun importFormatLabel(format: CsvImport.ImportFormat): String = when (format.name) {
    "CHROME" -> "Chrome/Chromium"
    "FIREFOX" -> "Firefox"
    "BITWARDEN" -> "Bitwarden"
    "LASTPASS" -> "LastPass"
    else -> "1Password"
}

/**
 * Audit F27 — the android-only half of the transport canon. OkHttp refuses a host the network
 * security config bans with [java.net.UnknownServiceException]: an IOException, which
 * [HouseholdCopy] maps to "Can't reach the andvari server — check your connection (and your
 * VPN…)". That sentence is true for a timeout and false here — the connection was never
 * attempted, the OS refused it, and no amount of network fixing will change that. Returns null
 * for everything else so the surface's own mapper decides; [HouseholdCopy.CLEARTEXT_BLOCKED]
 * carries the sentence so the fleet keeps one copy of it.
 */
internal fun cleartextBlockedCopy(t: Throwable): String? =
    if (t is java.net.UnknownServiceException) HouseholdCopy.CLEARTEXT_BLOCKED else null

/**
 * The hosts the SHIPPED network security config permits cleartext to
 * (`src/main/res/xml/network_security_config.xml`).
 *
 * This is the app's own model of a policy the OS enforces, so drift has teeth in both directions:
 * too narrow and the gate warns about a connection Android would have allowed, too wide and it
 * stays quiet about one Android then refuses — which is the two-step dead end this list exists to
 * remove. `NetworkSecurityConfigTest` parses the real XML and holds the two in lockstep rather
 * than trusting this copy.
 */
internal val CLEARTEXT_EXEMPT_HOSTS = setOf("127.0.0.1")

// The two http cautions. Audit F27 (verified on a real device 2026-08-14): entering a non-loopback
// http:// address used to warn only about eavesdropping, let the user tap Connect, and only THEN
// report that Android had refused the connection outright — the fatal fact arrived one step after
// the decision. These say it before the tap instead.
//
// They are mutually exclusive by construction, because on Android plain http has no middle case:
// loopback is permitted and never leaves the device, and every other host is refused before a
// socket is opened. The old single warning ("anyone on the network can read traffic to it") was
// therefore wrong in BOTH directions — untrue of 127.0.0.1, whose traffic never reaches a network,
// and beside the point for anything else, which never connects.
internal const val TRUST_GATE_HTTP_LOOPBACK =
    "This is an unencrypted http:// address on this device. Traffic to it never leaves the phone, so it isn't exposed to the network."
internal const val TRUST_GATE_HTTP_BLOCKED =
    "Android will refuse this connection — it does not allow unencrypted http:// to other devices. Put the server behind https (a reverse proxy, or Tailscale Serve) first; connecting will fail until you do."

/** The Trust Gate render, with the hosts Android permits cleartext to. */
internal fun trustGateRender(origin: String): TrustGateRender = trustGateRender(origin, CLEARTEXT_EXEMPT_HOSTS)

/** The Trust Gate prompt held in UI state while shown. */
data class TrustGatePrompt(
    val render: TrustGateRender,
    val enrollment: Boolean,
    val action: TrustGateAction,
)

/** The in-session pending invite switch (design §4.3 B2-6): while set, Welcome hides sign-in +
 *  the ServerField and offers only "complete enrollment" / "cancel and return to [previousOrigin]". */
data class PendingSwitchUi(val origin: String, val previousOrigin: String)

class AndvariViewModel(
    private val store: SessionStore,
    private val cacheDir: File,
    // Application context — used ONLY for the quick-unlock BiometricManager availability check
    // (never held beyond method scope; the ViewModel outlives Activities, so this must be the
    // application context, which MainActivity's factory passes).
    private val appContext: Context,
) : ViewModel() {
    private val _ui = MutableStateFlow(UiState(baseUrl = store.baseUrl, lastExportAt = store.lastExportAt, mustChangePassword = store.mustChangePassword))
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    /** H08: the deferred-background-lock request (see [DeferredBackgroundLock]). Declared ABOVE
     *  `init`: the collector below runs on Main.immediate and reads it before construction ends. */
    private val deferredBackgroundLock = DeferredBackgroundLock()

    init {
        // Cold-start fallback: arm the last-known auto-lock window BEFORE the first policy
        // fetch lands (offline starts must still enforce it, spec 01 §8).
        VaultSession.setAutoLockSeconds(store.autoLockSeconds)
        // Idle auto-lock watcher (1 s resolution). Deliberately viewModelScope, NOT a
        // lifecycle-gated scope: an unlocked-but-backgrounded app keeps ticking (while the
        // process isn't cached-frozen) and drops its keys when the window passes instead of
        // holding them all night. A frozen process is covered by the ON_RESUME check in
        // MainActivity (checkIdleLock runs before the first frame is shown).
        viewModelScope.launch {
            while (true) {
                kotlinx.coroutines.delay(1_000)
                checkIdleLock()
            }
        }
        // Mirror the in-flight-op signal (busy || importBusy || the A-copyGate) into the
        // process-wide VaultSession so the AUTOFILL entry point's idle-expiry check
        // (getIfFresh) defers the hard lock exactly like checkIdleLock() does here — an
        // onFillRequest must never close the engine under a running import/export.
        // Single choke point: every op helper flips busy/importBusy through _ui, so
        // collecting _ui catches them all (no unpaired begin/end calls to leak).
        // A-copyGate: copyOpVaultId rides along for the same reason it defers
        // checkIdleLock — another op finishing mid-copy clears busy, and NEITHER idle
        // observer may yank the engine mid-rescue.
        // `syncing` (F74) is deliberately EXCLUDED: a quiet background sync — which can
        // stall for tens of seconds offline — must not hold the auto-lock open past the
        // policy window. A lock landing mid-sync is safe: the durable queue survives it,
        // and backgroundSync swallows the resulting teardown error instead of surfacing it.
        // H08: the same choke point is where a background lock deferred under an op re-fires —
        // the op's end is a `busy`/`importBusy`/`copyOp` transition, and this collector sees it.
        viewModelScope.launch {
            _ui.collect {
                val inProgress = it.busy || it.importBusy || it.copyOpVaultId != null
                VaultSession.setOperationInProgress(inProgress)
                if (deferredBackgroundLock.takeIfDue(inProgress)) lock(reason = REASON_BACKGROUND)
            }
        }
    }

    override fun onCleared() {
        // The collector above dies with viewModelScope — never leave a stale
        // "operation in progress" latched, or the autofill idle gate would defer
        // locking forever in a process where only the autofill service remains.
        VaultSession.setOperationInProgress(false)
        super.onCleared()
    }

    private fun deleteCache(originKey: String, userId: String) {
        OfflineData.deleteVaultCache(cacheDir, originKey, userId)
    }

    // The cache rule (the live policy if known, else the persisted last-known value) and the offline copy of
    // the account keys are core's now: PolicyCoordinator.cacheAllowed and SessionBinder.persistAccountKeys.

    /**
     * Enforce offlineCacheAllowed=false (policy flip): drop the vault DB, cached keys AND the
     * quick-unlock blob (A3/A4 shared helper) — the session itself stays valid.
     *
     * §4.2 (design 2026-07-15, B2-3): [originKey] is the namespace of the origin whose POLICY
     * VERDICT is being enforced — captured by the caller beside its probe, BEFORE any await, so
     * a verdict landing after a racing setBaseUrl still purges the origin it came from and a
     * probe of server B can never touch server A's namespace. The rules are core's
     * [PolicyCoordinator.purgeForbidden]; with a live engine the cache file goes when it closes.
     */
    private fun purgeOfflineData(originKey: String, userId: String) {
        coordinator.purgeForbidden(originKey, userId)
    }

    /**
     * Recompute the derived quick-unlock UI flags from disk + the live session. Cheap; called
     * after any unlock, on the Unlock screen (start), and when Settings opens. All reads are
     * scoped to the CURRENT origin's namespace (§4.2).
     */
    /**
     * Record that the user just typed their master password on a device where a fingerprint would
     * have done, and re-open the enrollment offer once that has happened enough times
     * (design §7.1 / [SessionStore.notePasswordUnlockCouldHaveBeenBiometric]).
     *
     * Called from the ONE place a full-password unlock completes with a session bound, so it
     * cannot double-count a single unlock. Quick unlocks never reach here — they are the outcome
     * this is trying to produce.
     */
    private fun notePasswordUnlockForQuickUnlockOffer() {
        val userId = store.load()?.userId ?: return
        if (!QuickUnlock.isEligible(appContext, store)) return // no biometric to offer
        if (QuickUnlock.isEnrolled(cacheDir, store.currentOriginKey(), userId)) return // already on
        if (store.notePasswordUnlockCouldHaveBeenBiometric()) {
            _ui.value = _ui.value.copy(quickUnlockReoffered = true)
        }
    }

    private fun refreshQuickUnlockState() {
        // Survey gap 6: the gates the ladder itself enforces before any prompt ([UnlockLadder.quickStatus]).
        val q = ladder.quickStatus(store.load()?.userId)
        _ui.value = _ui.value.copy(
            quickUnlockEligible = q.eligible,
            quickUnlockEnrolled = q.enrolled,
            quickUnlockFresh = q.fresh,
            // Post-unlock one-time offer card: only while an unlocked session exists.
            quickUnlockOffer = q.eligible && !q.enrolled && !store.quickUnlockOfferDismissed && VaultSession.get() != null,
        )
    }

    /** F61 (spec 01 §7): kick a silent KDF re-key when ONLINE and the org policy raised the cost.
     *  Detached (two Argon2id derivations off the Main thread); best-effort. Never while
     *  `mustChangePassword` (A5) or without a server-fetched policy this session (design §4). */
    private fun runKdfUpgrade(userId: String, password: String, keys: AccountKeys) {
        if (store.mustChangePassword) return
        val policy = _ui.value.policy ?: return // set only from a live fetch — never a stale persisted value
        val a = api ?: return
        val acct = account ?: return
        viewModelScope.launch(Dispatchers.Default) {
            KdfReKey.maybeUpgrade(a, store, userId, password, keys, policy, acct)
        }
    }

    // ---- quick unlock (spec 01 §8.1) ----

    /** Enroll quick unlock for the current user (biometric consent prompt). A5: refused while a
     *  recovery temp password is live. A1: refused from a QUICK session with no surviving
     *  full-password stamp (would reset the 30-day clock with no password ever typed). */
    fun enrollQuickUnlock(activity: FragmentActivity) {
        val userId = store.load()?.userId ?: return
        if (store.mustChangePassword) {
            _ui.value = _ui.value.copy(error = "Change your master password first, then you can turn on quick unlock.")
            return
        }
        if (!QuickUnlock.isEligible(appContext, store)) {
            _ui.value = _ui.value.copy(error = "This device has no usable fingerprint or face, or your org doesn't allow it.")
            return
        }
        val prov = VaultSession.get()?.provenance
        val stamp = store.lastFullPasswordUnlockAt(userId)
        if (prov != VaultSession.UnlockProvenance.PASSWORD && stamp <= 0L) {
            _ui.value = _ui.value.copy(error = "Unlock with your master password first, then turn quick unlock on.")
            return
        }
        val acct = account ?: return
        viewModelScope.launch {
            when (val r = QuickUnlock.enroll(activity, cacheDir, store.currentOriginKey(), userId, acct)) {
                is QuickUnlock.Enroll.Ok -> {
                    store.quickUnlockOfferDismissed = true // the toggle is now the control surface
                    // The offer succeeded, so the evidence that earned it is spent. Without this a
                    // later `disableQuickUnlock()` would inherit a nearly-full counter and re-offer
                    // almost immediately — nagging someone who just made a deliberate choice.
                    store.quickUnlockPasswordUnlocks = 0
                    _ui.value = _ui.value.copy(quickUnlockReoffered = false)
                    refreshQuickUnlockState()
                    _ui.value = _ui.value.copy(notice = "Quick unlock is on for this device.")
                }
                is QuickUnlock.Enroll.Cancelled -> refreshQuickUnlockState()
                is QuickUnlock.Enroll.Failed -> _ui.value = _ui.value.copy(error = r.reason ?: "Couldn't turn on quick unlock.")
            }
        }
    }

    /** Disable quick unlock — wipe the CURRENT origin's blob + key. Never gated (reducing
     *  standing secret material must not require auth, spec 01 §8.1). */
    fun disableQuickUnlock() {
        store.load()?.userId?.let { QuickUnlock.wipe(cacheDir, store.currentOriginKey(), it) }
        refreshQuickUnlockState()
    }

    /** Dismiss the one-time post-unlock enrollment offer card (Settings toggle still available). */
    fun dismissQuickUnlockOffer() {
        store.quickUnlockOfferDismissed = true
        _ui.value = _ui.value.copy(quickUnlockOffer = false, quickUnlockReoffered = false)
    }

    /**
     * Quick unlock from the Unlock screen: the shared ladder ([UnlockLadder.unlockWithQuick]) checks the
     * gates, shows BiometricPrompt and unlocks via the UVK path, with the same mutex and token rules as
     * [unlock] minus the KDF and the stamp (a quick unlock is never a full-password unlock, A1/§7).
     * identityPub verification still runs inside `Account.unlockWithUvk`: a mismatch hard-fails; a stale or
     * foreign UVK wipes the enrollment (§5). This maps what it came to onto the screen.
     */
    fun unlockWithBiometric(activity: FragmentActivity) = op(timeoutMs = null) { // H10: the ladder bounds each server leg, past the prompt, which waits on a person
        val session = store.load() ?: throw IllegalStateException("no session")
        when (val r = ladder.unlockWithQuick(session, ActivityHost(activity), UnlockOptions(firstSync = { syncNow(it) }))) {
            is UnlockResult.Elsewhere -> _ui.value = _ui.value.copy(busy = false, error = sessionElsewhere(r.sessionOrigin)) // A14 (F8)
            // Gap 6: a gate refused it before any prompt (the screen offered the button from older flags).
            is UnlockResult.QuickUnavailable -> { refreshQuickUnlockState(); _ui.value = _ui.value.copy(busy = false) }
            is UnlockResult.QuickFallback -> _ui.value = _ui.value.copy(busy = false, quickUnlockMessage = r.reason)
            is UnlockResult.QuickWiped -> { refreshQuickUnlockState(); _ui.value = _ui.value.copy(busy = false, quickUnlockMessage = r.reason) }
            is UnlockResult.Adopted -> toVault() // another unlock won the mutex: land on its session
            // F26: a definitive rejection is a session-end — explain it on the Unlock surface (B6: a dead
            // token is a plain 401 here; there is no revoked variant). The ladder purged the namespace.
            is UnlockResult.Revoked -> { _ui.value = _ui.value.copy(mustChangePassword = false, lockReason = REASON_SESSION_ENDED); throw r.cause }
            is UnlockResult.Failed -> throw r.cause
            UnlockResult.EndedBeforeLanding -> sessionEndedBeforeLanding()
            UnlockResult.SessionChanged -> sessionChangedWhileWaiting()
            is UnlockResult.Unlocked -> {
                _ui.value = _ui.value.copy(escrowStale = r.keys.escrowStale, escrowFingerprint = r.keys.escrowFingerprint)
                refreshQuickUnlockState()
                toVault()
                showFirstSync(r.firstSync)
            }
        }
    }

    // Security review 2026-10 (A12, row 80 — the desktop shape exists here too): every policy reply
    // must belong to the origin the app dials NOW and to the visit it was started in. A late reply
    // from an abandoned origin used to land in the single in-memory policy and the process-wide
    // auto-lock. [probeFence] tags each probe at launch; [setBaseUrl] advances it and cancels
    // [probeJob].
    private val probeFence = OriginProbeFence()
    private var probeJob: Job? = null

    /** The shared policy and purge rules (see [PolicyCoordinator]). Holds [probeFence] itself so its
     *  checks and the ones this class makes for sign-in and enroll are one fence. */
    private val coordinator = PolicyCoordinator(store, AndroidOfflineArtifacts(cacheDir), VaultSession, AndroidClocks, probeFence) {
        viewModelScope.launch { checkIdleLock() } // the rejection is recorded on VaultSession; land it now rather than at the next tick
    }

    /** The shared session clients and the manual server switch with its policy probe (core). */
    private val clients = SessionClients(AndroidHttpClients, store, coordinator)
    private val serverSwitch = ServerSwitch(store, VaultSession, coordinator, clients, CLEARTEXT_EXEMPT_HOSTS)

    /** The shared bind and the one unlock ladder (core): [unlock] and [unlockWithBiometric] climb it, as the
     *  autofill overlay does; sign-in and enroll bind through [binder]. */
    private val binder = SessionBinder(store, VaultSession, coordinator, AndroidNamespaceStorage(cacheDir), AndroidClocks)
    private val ladder = UnlockLadder(store, VaultSession, coordinator, clients, binder, AndroidQuickUnlockKeys(appContext, cacheDir), AndroidClocks)

    /** Sign-in and same-origin enroll, and the §F.9 recovery capture (core): this maps what they come to onto the screen. */
    private val entry = SessionEntry(store, VaultSession, coordinator, clients, binder)
    private val capture = RecoveryCapture(VaultSession)

    /** A12 (row 80): one policy fetch under a whole-call bound (a timeout reads as unreachable). */
    private suspend fun boundedPolicy(probe: AndvariApi): ClientPolicy = coordinator.boundedPolicy(probe)

    /** A12 (row 80): the probe tagged at launch is still the current origin's current visit. */
    private fun probeIsCurrent(tag: OriginProbeFence.Tag): Boolean = coordinator.probeIsCurrent(tag)

    /** Mirrors the policy (see [PolicyCoordinator.applyPolicy]) and into UI state; false, with NOTHING written, when [tag] is stale — A12 (row 80). */
    private fun applyPolicy(p: ClientPolicy, tag: OriginProbeFence.Tag): Boolean {
        if (!coordinator.applyPolicy(p, tag)) return false
        _ui.value = _ui.value.copy(policy = p, policyFetchFailed = false) // N2 §3: any fetch success clears the failure flag
        return true
    }

    // Unlocked state (api/account/engine) now lives in the process-wide VaultSession, shared
    // with the autofill service. These are read-only snapshots over it — nothing is stored on
    // the ViewModel; moving where they live is the only change (all call sites keep working).
    private val api: AndvariApi? get() = VaultSession.get()?.api
    private val account: Account? get() = VaultSession.get()?.account
    private val engine: SyncEngine? get() = VaultSession.get()?.engine

    // Pending attachment picks (ref + plaintext bytes) for the OPEN editor session. Held
    // here, not in Compose state: the ViewModel survives rotation/fold-posture recreation
    // and the bytes can never go into SavedState. The editor UI adds/removes;
    // [closeEditor] clears it (plaintext must not outlive the editor session).
    val editorPendingUploads = mutableListOf<PendingUpload>()

    // The open editor's SECRET fields (password, TOTP seed, card number, security code; since the
    // A13 review RF5 also the notes, which are the whole payload of a note item, and the attachment
    // list, whose every AttachmentRef carries its file's key) — held here for the same reason as the
    // picks: they must survive rotation/fold recreation, and they must never enter SavedState
    // (system_server keeps that Bundle outside the app's lock and zeroization; security review
    // 2026-10, q27). Seeded from the item on first read, cleared by [openEditor] and [closeEditor]
    // (so also on lock).
    private val editorSecrets = HashMap<String, MutableState<*>>()

    /** The editor session's state for secret [field], seeded by [seed] the first time it is read in this session. Each
     *  field name is used with ONE type, by the editor alone. */
    @Suppress("UNCHECKED_CAST")
    fun <T> editorSecretState(field: String, seed: () -> T): MutableState<T> =
        editorSecrets.getOrPut(field) { mutableStateOf(seed()) } as MutableState<T>

    // The OPEN editor session (open flag + target itemId) also lives HERE, not in the
    // composition: a save completing across an Activity recreation must close the editor
    // the user is actually looking at — a composition-captured close callback died with
    // the old Activity and left the restored editor stuck open. On process death the
    // vault relocks to the Unlock screen, so editor session state is moot there.
    var editorOpen by mutableStateOf(false)
        private set
    var editorItemId by mutableStateOf<String?>(null)
        private set

    /** Doc type for a NEW-item session ([editorItemId] == null): "login" | "card". Part of
     *  the editor session for the same reason the id is — a restored editor after an
     *  Activity recreation must rebuild the SAME kind of blank doc. */
    var editorNewType by mutableStateOf("login")
        private set

    /** F71 (desktop's draftItemId twin): the NEW-item draft id, stable across save retries
     *  within one editor session. A transport-failed first attempt leaves its row durably
     *  QUEUED (core enqueues before sending), so a retry that minted a fresh id would apply
     *  as a SECOND item — and attachments committed by the failed attempt are bound to the
     *  first id. Cleared on success and with the editor session, never by a failed save. */
    private var draftItemId: String? = null

    /**
     * H117 (R15): this editor session was opened by the verification run's "Generate a new
     * password" offer and should land on a freshly generated, revealed password — the web twin's
     * `generateOnOpen` (Vault.tsx). The two offer buttons carry the SAME labels on both clients,
     * so they have to carry the same behaviour: without this flag "Generate a new password"
     * opened an ordinary editor on Android and the member still had to find the generator, which
     * made one label mean two different things across the twins.
     *
     * Part of the editor SESSION, exactly like [editorItemId]/[editorNewType]: cleared by
     * [openEditor] on every fresh session (so an ordinary edit never inherits it) and by
     * [closeEditor]. Deliberately NOT rememberSaveable-equivalent — after an Activity
     * recreation the password has already been generated into the editor session's state, and
     * re-firing would roll a SECOND password over the one the user is reading.
     */
    var editorGenerateOnOpen by mutableStateOf(false)
        private set

    /**
     * INV-EDIT (security review 2026-10, root cause A §5.1; branch A1b): the vault the editor session was bound to when
     * it OPENED on an existing item. The save names it ([saveItem]'s vaultId); a home that changed since refuses the save
     * ("This item changed vaults; reopen it.") instead of re-targeting it. Null for a new item.
     */
    var editorVaultId by mutableStateOf<String?>(null)
        private set

    fun openEditor(itemId: String?, newType: String = "login", generate: Boolean = false) {
        editorPendingUploads.clear() // a fresh editor session never inherits stale picks
        editorSecrets.clear() // …nor another item's secrets
        draftItemId = null // …nor a previous session's draft id (reusing one would OVERWRITE that item)
        editorItemId = itemId
        editorVaultId = itemId?.let { engine?.item(it)?.vaultId }
        editorNewType = newType
        editorGenerateOnOpen = generate
        editorOpen = true
    }

    fun closeEditor() {
        editorOpen = false
        editorItemId = null
        editorVaultId = null
        editorPendingUploads.clear()
        editorSecrets.clear() // the secrets die with the editor session (and so with a lock)
        editorGenerateOnOpen = false
        draftItemId = null // cancel or success: the next editor session starts a fresh draft
    }

    /** The item under edit vanished (deleted on another device, tombstone synced): close
     *  instead of rebasing a blank doc onto the existing id — a Save would resurrect it
     *  empty in the personal vault, destroying history/extras/attachments. */
    fun editorTargetVanished() {
        closeEditor()
        _ui.value = _ui.value.copy(notice = "This item was removed on another device.")
    }

    /** Server-declared role for a vault (mirrors web's account.roleFor) — null when unknown. */
    fun roleFor(vaultId: String): String? = account?.roleFor(vaultId)

    private fun needsUpdate(): Int = engine?.needsUpdateCount() ?: 0

    private fun newApi(tokens: Tokens? = null, origin: String = store.baseUrl, owner: TokenOwner = tokenOwnerFor(tokens, origin)): AndvariApi =
        AndvariApi(origin, androidHttpClient(), tokens, { store.updateTokensFor(owner, it) }, onSessionRejected = coordinator::onRefreshRefused) // platform defaults to "android"

    /** The stored session a client built from [tokens] writes its rotations into: the one holding those
     *  tokens. A tokenless client (a probe, or a sign-in before its commit) writes into none. */
    private fun tokenOwnerFor(tokens: Tokens?, origin: String): TokenOwner =
        TokenOwner(origin, tokens?.let { t -> store.load()?.takeIf { it.tokens() == t }?.userId }, heldRefreshToken = tokens?.refreshToken)

    fun start() {
        viewModelScope.launch {
            // §4.3 B2-9: a persisted pendingServer marker means a prior invite switch was left
            // UNCOMMITTED (enrollment success clears it) — baseUrl may already point at that
            // foreign origin. Reconcile ("Finish setting up at <origin> / Discard") BEFORE trusting
            // it or offering sign-in there; the reconcile drives the next steps.
            store.pendingServer?.let { pending ->
                _ui.value = _ui.value.copy(screen = Screen.Welcome, baseUrl = store.baseUrl, pendingReconcile = pending)
                return@launch
            }
            // If the vault was already unlocked in this process (autofill unlocked it first,
            // or the activity was recreated while the process lived), show it straight away —
            // but through the auto-lock gate: an idle-expired leftover session must land on
            // the unlock screen, never flash vault content (spec 01 §8).
            val bound = VaultSession.getIfFresh() != null
            if (bound) {
                _ui.value = _ui.value.copy(screen = Screen.Vault, items = engine?.items() ?: emptyList(), needsUpdateCount = needsUpdate(), baseUrl = store.baseUrl)
            }
            val session = store.load()
            // The shared probe (core ServerSwitch.probePolicy): tagged before the await, applied only if
            // still current (A12 row 80), and a forbidding answer purges the probed origin's namespace,
            // the live-engine case included (the file goes when the engine closes; spec 02 §8, §4.2).
            when (val probed = serverSwitch.probePolicy()) {
                is PolicyProbe.Applied -> showPolicy(probed.policy)
                // N2 §3: this probe feeds the Welcome/Enroll gate — record the failure
                // honestly (the policy itself stays last-known for the offline gates).
                is PolicyProbe.Failed -> if (probed.current) _ui.value = _ui.value.copy(policyFetchFailed = true)
                PolicyProbe.Stale, PolicyProbe.NoOrigin -> {}
            }
            if (!bound) {
                _ui.value = _ui.value.copy(
                    screen = if (session != null && session.accessToken.isNotEmpty()) Screen.Unlock(session.email) else Screen.Welcome,
                    baseUrl = store.baseUrl,
                )
            }
            // Quick-unlock flags for the Unlock screen (biometric button / stale notice) and the
            // post-unlock offer card. Runs after the policy fetch above so eligibility is current.
            refreshQuickUnlockState()
        }
    }

    fun setBaseUrl(url: String) {
        afterOriginMove(serverSwitch.moveTo(url.trim().removeSuffix("/")))
    }

    /**
     * The UI half of an origin move (core [ServerSwitch.moveTo] did the rest: §4.1 rule 1's session drop,
     * tokens before origin, and the stale fence). A dropped session's in-flight secrets die with it; then
     * the new origin's policy is probed so the recovery fingerprint and the pins update at once.
     */
    private fun afterOriginMove(drop: Boolean) {
        if (drop) {
            // In-flight secret material belongs to the old origin's session — it must not survive
            // into the new one (mirrors lock()/signOut()'s zeroize discipline).
            zeroPendingRecovery(); zeroPendingRecover(); dropCaptureSign()
        }
        // §3/B4(4) (review MED, desktop-twin parity): a deliberate URL change nulls the OLD
        // server's policy and clears the flag AT CHANGE TIME, so Welcome renders the neutral
        // "Checking the server…" state during the probe — never the old server's ceremony
        // (whose stale fingerprint would die in Account.enroll's cross-check) and never a
        // stale failure whose enabled Retry could race this probe and clobber its result.
        _ui.value = _ui.value.copy(
            baseUrl = store.baseUrl, policy = null, policyFetchFailed = false,
            // A dropped session leaves nothing unlockable on the new origin — land on Welcome
            // (never flash the old origin's Unlock) and clear the session-derived F58 banner.
            screen = if (drop) Screen.Welcome else _ui.value.screen,
            mustChangePassword = if (drop) false else _ui.value.mustChangePassword,
        )
        // Re-fetch policy against the new server so the recovery fingerprint / pins update
        // immediately (no app restart needed). §4.2 — THE call site the namespacing exists for: this
        // probes the JUST-SET origin, so a forbidding answer purges the NEW origin's (empty) namespace
        // and can no longer destroy the previous server's offline data + account keys. A12 (row 80):
        // the move made every earlier probe stale; the one still in flight against the origin just
        // left is cancelled too.
        probeJob?.cancel()
        probeJob = viewModelScope.launch {
            when (val probed = serverSwitch.probePolicy()) {
                is PolicyProbe.Applied -> showPolicy(probed.policy)
                // A deliberate URL change invalidates the old server's policy (null stays right) — and
                // the probe against the NEW one failed, so say so (N2 §3); Welcome must never claim the
                // new server has no recovery key.
                is PolicyProbe.Failed -> if (probed.current) _ui.value = _ui.value.copy(policy = null, policyFetchFailed = true)
                PolicyProbe.Stale, PolicyProbe.NoOrigin -> {}
            }
        }
    }

    /** A probe's policy, into UI state (core already applied it where it is enforced). */
    private fun showPolicy(p: ClientPolicy) {
        _ui.value = _ui.value.copy(policy = p, policyFetchFailed = false) // N2 §3: any fetch success clears the failure flag
    }

    // ---- Wave-3 endpoint switch + anti-phishing trust gate (design 2026-07-15 §4) ----

    /** ServerField "Set" (design §4.4 requirement 3): a MANUAL switch shows the Trust Gate
     *  (baseline copy); Connect commits via [setBaseUrl] (the gate IS the gesture). A canonical
     *  no-op is applied straight through — no gate for re-entering your own origin. */
    fun requestManualSwitchGate(url: String) {
        // §4.4 (review 2026-07-16 MEDIUM): reject a userinfo/path-bearing string that would spoof the gate
        // (`https://real.host@evil.example` shows a reassuring host while the HTTP stack dials evil.example
        // → authKey phishing on the next sign-in). canonicalServerOrigin returns the bare canonical origin
        // the gate shows AND dials, or null to refuse.
        when (val address = serverSwitch.prepare(url)) {
            ServerAddress.Invalid ->
                _ui.value = _ui.value.copy(error = "Enter a server address like https://example.org — no username, path, or query.")
            is ServerAddress.Current -> setBaseUrl(address.origin)
            is ServerAddress.NeedsGate -> _ui.value = _ui.value.copy(
                trustGate = TrustGatePrompt(address.render, enrollment = false, action = TrustGateAction.ManualSwitch(address.origin)),
            )
        }
    }

    /** A foreign-origin enroll link was entered (design §4.4): show the Trust Gate (ENROLLMENT
     *  variant, B2-8). Connect enters the PENDING repoint; [email] seeds the crash marker. */
    fun requestInviteTrustGate(origin: String, email: String) {
        if (_ui.value.busy) return // A14 (F8): no re-point under an op holding a client
        _ui.value = _ui.value.copy(
            trustGate = TrustGatePrompt(trustGateRender(origin), enrollment = true, action = TrustGateAction.InviteRepoint(origin, email)),
        )
    }

    /** Trust Gate → Cancel (the safe default, §4.3): dismiss without any server change. A
     *  launch-reconcile Finish gate is special (B2-6): store.baseUrl already points at the uncommitted
     *  marker origin, so Cancel must return to the reconcile CHOICE (Finish/Discard) — landing on a bare
     *  Welcome would re-expose sign-in against the foreign origin. Manual/invite gates never moved
     *  store.baseUrl (commit is on Connect), so their Cancel is a plain dismiss. */
    fun trustGateCancel() {
        _ui.value = _ui.value.copy(
            trustGate = null,
            pendingReconcile = reconcileRestoreOnCancel(_ui.value.trustGate?.action, store.pendingServer),
        )
    }

    /** Trust Gate → Connect: act on the held [TrustGateAction]. */
    fun trustGateConnect() {
        if (_ui.value.busy) return // A14 (F8): every Connect moves the origin; never under a running op
        val gate = _ui.value.trustGate ?: return
        when (val a = gate.action) {
            // Manual switch — PROBE, then commit (the gate is the gesture, but the gesture must
            // not be destructive against an address we have never reached; audit F27).
            is TrustGateAction.ManualSwitch -> commitManualSwitch(a.origin)
            // Invite repoint — enter the PENDING state; commit only on enroll success (§4.1 rule 3).
            is TrustGateAction.InviteRepoint -> beginPendingSwitch(a.origin, a.email)
            // Launch-reconcile Finish (§4.3 B2-9): baseUrl already points at the origin. If register
            // already succeeded (a session survived the crash) commit + go unlock as that email;
            // otherwise re-enter the pending enroll form. Either way the marker's fate is decided here.
            is TrustGateAction.ReconcileFinish -> {
                _ui.value = _ui.value.copy(trustGate = null, pendingReconcile = null)
                val session = store.load()
                if (session != null && session.accessToken.isNotEmpty()) {
                    store.pendingServer = null // register succeeded — commit the switch
                    _ui.value = _ui.value.copy(pendingSwitch = null, screen = Screen.Unlock(session.email))
                } else {
                    val prev = store.pendingServer?.previousOrigin ?: a.origin
                    _ui.value = _ui.value.copy(pendingSwitch = PendingSwitchUi(a.origin, prev), screen = Screen.Welcome)
                }
                retryPolicy() // re-probe the (still-current) origin so the enroll form / unlock reflects it
            }
        }
    }

    /**
     * Audit F27: commit a MANUAL server switch only after proving the target answers.
     *
     * [setBaseUrl] is destructive on a real origin change — it locks the vault and clears the
     * persisted access+refresh tokens (§4.1 rule 1, a HARD MUST) — and it used to do that first
     * and discover the address was unusable second. So the probe runs here, against [target],
     * with NO tokens (nothing may carry a bearer across a baseUrl change, probe included), and
     * store.baseUrl is untouched until it comes back: a target the app can never dial — Android's
     * cleartext ban, a typo'd host, a server that is down — now costs the user nothing at all.
     *
     * Only the MANUAL path gates this way. The invite repoint is already revertible through its
     * pending marker, and the reconcile/cancel paths RESTORE a previous origin, where refusing on
     * an unreachable probe would strand the user at the origin they are trying to leave.
     */
    private fun commitManualSwitch(target: String) {
        _ui.value = _ui.value.copy(trustGate = null, busy = true, error = null)
        viewModelScope.launch {
            // Core ServerSwitch.connect: a tokenless, bounded probe (H10: busy is held across it), and
            // only a target that answered becomes the origin.
            when (val r = serverSwitch.connect(target)) {
                is SwitchResult.Switched -> {
                    _ui.value = _ui.value.copy(busy = false)
                    afterOriginMove(r.droppedSession) // drop tokens, re-probe, land on Welcome
                }
                is SwitchResult.Unreachable -> fail(r.cause) // session, unlock state and old origin all intact
            }
        }
    }

    /**
     * §4.1 rule 3 (B2-6): begin a PENDING invite-driven repoint to [origin]. Writes the uncommitted
     * [PendingServer] marker (BEFORE any enrollment, so a crash reconciles at launch), captures
     * [previousOrigin] for a later revert, then switches origin via [setBaseUrl] — which drops the
     * old origin's tokens (§4.1 rule 1) and probes [origin]'s policy so the enroll form renders its
     * fingerprint. Welcome then hides sign-in + the ServerField (driven by [UiState.pendingSwitch]).
     */
    private fun beginPendingSwitch(origin: String, email: String) {
        // A12 (q06): captured ONCE — a second re-point keeps the first switch's restore point.
        val previous = pendingSwitchRestorePoint(store.pendingServer, store.baseUrl)
        store.pendingServer = PendingServer(origin = origin, previousOrigin = previous, email = email.ifBlank { null }, ts = System.currentTimeMillis())
        _ui.value = _ui.value.copy(trustGate = null, pendingSwitch = PendingSwitchUi(origin, previous))
        setBaseUrl(origin)
    }

    /** §4.3 B2-6: "cancel and return to <previous origin>" — revert the uncommitted repoint,
     *  clear the marker, re-probe the previous origin (which re-enables sign-in). */
    fun cancelPendingSwitch() {
        if (_ui.value.busy) return // A14 (F8): an enroll's register may still land at the pending origin
        val marker = store.pendingServer ?: run { _ui.value = _ui.value.copy(pendingSwitch = null); return }
        store.pendingServer = null
        _ui.value = _ui.value.copy(pendingSwitch = null, trustGate = null)
        setBaseUrl(resolvedDefaultOrigin(marker, enrollSucceeded = false)) // → previousOrigin, drop + re-probe
    }

    /** §4.3 B2-9 launch reconcile → "Finish setting up at <origin>": re-show the raw-origin gate,
     *  then repoint/commit (see [trustGateConnect]'s ReconcileFinish). */
    fun finishReconcile() {
        val marker = store.pendingServer ?: run { _ui.value = _ui.value.copy(pendingReconcile = null); return }
        _ui.value = _ui.value.copy(
            pendingReconcile = null,
            trustGate = TrustGatePrompt(trustGateRender(marker.origin), enrollment = true, action = TrustGateAction.ReconcileFinish(marker.origin)),
        )
    }

    /** §4.3 B2-9 launch reconcile → "Discard": revert to the previous origin + clear the marker. */
    fun discardReconcile() {
        val marker = store.pendingServer
        store.pendingServer = null
        _ui.value = _ui.value.copy(pendingReconcile = null, pendingSwitch = null)
        if (marker != null) setBaseUrl(resolvedDefaultOrigin(marker, enrollSucceeded = false))
        else _ui.value = _ui.value.copy(screen = Screen.Welcome)
    }

    /** N2 §3 (design 2026-07-10): Welcome/Enroll's Retry for a failed policy probe — the same
     *  fetch + enforcement as [setBaseUrl]'s; sets [UiState.policyFetchFailed] on failure and
     *  clears it on success (via [applyPolicy]). Runs under `busy` so the Retry button can
     *  disable and show "Retrying…" like every other affordance on the screen. */
    fun retryPolicy() {
        if (_ui.value.busy) return
        _ui.value = _ui.value.copy(busy = true)
        viewModelScope.launch {
            try {
                when (val probed = serverSwitch.probePolicy()) { // core: tagged, fenced, purges a forbidding origin
                    is PolicyProbe.Applied -> showPolicy(probed.policy)
                    is PolicyProbe.Failed -> if (probed.current) _ui.value = _ui.value.copy(policyFetchFailed = true)
                    PolicyProbe.Stale, PolicyProbe.NoOrigin -> {}
                }
            } finally {
                _ui.value = _ui.value.copy(busy = false)
            }
        }
    }

    /** #23: every op-failure surfaces through the shared household canon ([HouseholdCopy] —
     *  the Kotlin twin of web errors.ts), NEVER an exception's raw message. The old
     *  android-local friendlyError map is deleted: its ten §11 vault-lifecycle rows + 429
     *  live byte-identical inside [HouseholdCopy.forError]'s code map (that hand-synced
     *  duplication was the finding), and its `t.message ?: …` fallback was the defect.
     *  Context-aware call sites pass the matching mapper ([op]'s parameter). */
    /** F27: the platform's own cleartext refusal is named before any surface mapper runs — it is
     *  a transport verdict no context can improve on, and every mapper would otherwise call it
     *  "check your connection". Everything else is the caller's [map] exactly as before. */
    private fun fail(t: Throwable, map: (Throwable) -> String = HouseholdCopy::forError) {
        _ui.value = _ui.value.copy(busy = false, error = cleartextBlockedCopy(t) ?: map(t))
    }

    /** #23 carve-out for the spec 07 export paths: their [IllegalStateException]s are OUR
     *  curated, user-facing sentences minted app-side ("backup verification failed — …",
     *  openTruncated's destination failure) — never wire text — so they surface verbatim;
     *  everything else routes through the shared canon like any other op. */
    private fun exportError(t: Throwable): String =
        if (t is IllegalStateException && !t.message.isNullOrBlank()) t.message!! else HouseholdCopy.forError(t)

    fun clearError() { _ui.value = _ui.value.copy(error = null) }

    fun clearNotice() { _ui.value = _ui.value.copy(notice = null) }

    /**
     * F57: re-seal this account's UVK to the CURRENT org recovery key after a re-ceremony. The user
     * must have TYPED the new recovery fingerprint's short form from their PRINTED sheet (spec 04
     * §2(3)); we re-check that, then [Account.resealEscrowFor] binds the server-fetched recovery
     * pubkey to that verified fingerprint (refusing on mismatch) so a hostile server can't redirect
     * the escrow. Non-blocking: on success the banner clears; a failure surfaces as an error.
     */
    fun resealEscrow(shortFormEntry: String) = op {
        val fp = _ui.value.escrowFingerprint
        val a = api ?: throw IllegalStateException("not connected")
        val acct = account ?: throw IllegalStateException("locked")
        if (!Escrow.shortFormMatches(shortFormEntry, fp)) {
            _ui.value = _ui.value.copy(busy = false, error = "That doesn't match this server's recovery key — check your printed recovery sheet.")
            return@op
        }
        val pub = withContext(Dispatchers.Default) { a.recoveryPubkey() }
        val upload = withContext(Dispatchers.Default) { acct.resealEscrowFor(pub, fp) }
        a.escrowSelf(upload)
        _ui.value = _ui.value.copy(busy = false, escrowStale = false, escrowNeedsV2 = false, notice = "Account re-protected — your recovery is up to date.")
    }

    /** Item history (feature): load + decrypt the currently-viewed item's archived versions. */
    fun loadItemVersions(itemId: String, vaultId: String) = op {
        _ui.value = _ui.value.copy(itemVersions = null)
        val versions = engine!!.itemVersions(itemId, vaultId)
        _ui.value = _ui.value.copy(itemVersions = versions, busy = false)
    }

    fun clearItemVersions() { _ui.value = _ui.value.copy(itemVersions = null) }

    /** Item undelete (feature): open the Trash screen and load the deleted items. */
    fun openTrash() {
        _ui.value = _ui.value.copy(screen = Screen.Trash, deletedItems = null)
        loadDeletedItems()
    }

    fun loadDeletedItems() = op {
        _ui.value = _ui.value.copy(deletedItems = engine!!.deletedItems(), busy = false)
    }

    /** Item undelete (feature): restore a deleted item, then refresh the trash list + the vault. */
    fun restoreDeleted(itemId: String, vaultId: String, doc: ItemDoc) = op {
        engine!!.restoreDeleted(itemId, vaultId, doc)
        _ui.value = _ui.value.copy(deletedItems = engine!!.deletedItems(), items = engine!!.items(), busy = false, notice = "Item restored.")
    }

    /** Item undelete (F49): "Delete forever" a tombstoned item, then refresh the trash list. */
    fun purgeDeleted(itemId: String) = op {
        engine!!.purgeDeleted(itemId)
        _ui.value = _ui.value.copy(deletedItems = engine!!.deletedItems(), busy = false, notice = "Item deleted for good.")
    }

    fun closeTrash() { _ui.value = _ui.value.copy(screen = Screen.Vault, deletedItems = null) }

    // H10: no whole-op bound. Each call that waits on the server is bounded on its own up to the bind (core
    // [SessionEntry.signIn]), the KDF runs to completion either way, and past the bind the session is live, so the
    // user lands whatever happens.
    fun signIn(email: String, password: String, totp: String? = null) = op(mapError = { HouseholdCopy.forSignInError(it, totpTried = totp != null) }, timeoutMs = null) {
        val r = when (val outcome = entry.signIn(email, password, totp, firstSync = { syncNow(it) })) {
            is SignInResult.SignedIn -> outcome
            // §4.3 B2-6 (sink guard): an uncommitted pendingServer marker means the app is OPTIMISTICALLY pointed at
            // an unverified invite origin. The UI hides sign-in in the pending/reconcile states, but this backstops
            // ANY path that leaves the marker set with the controls re-exposed (e.g. reconcile Finish→Cancel) — route
            // back to the reconcile choice instead of signing in against the foreign origin.
            is SignInResult.PendingSwitch -> { _ui.value = _ui.value.copy(busy = false, pendingReconcile = outcome.pending, error = null); return@op }
            is SignInResult.TotpRequired -> {
                _ui.value = _ui.value.copy(
                    busy = false,
                    loginTotpRequired = true,
                    // ux-copy--7: the wrong-code half references the canon constant that exists to unify it (see
                    // HouseholdCopy.BAD_TOTP_CODE's own KDoc). The FIRST line stays surface-local: this is the
                    // control-flow reveal of the code field, not the error slot TOTP_CODE_NEEDED is the fallback for.
                    error = if (outcome.codeWasWrong) HouseholdCopy.BAD_TOTP_CODE else "Enter the 6-digit code from your authenticator.",
                )
                return@op
            }
            // A14 review N4: the app moved while login and the KDF ran; the session was revoked where it was issued.
            is SignInResult.OriginMoved -> { _ui.value = _ui.value.copy(busy = false, error = signInOriginMoved(outcome.origin)); return@op }
            SignInResult.EndedBeforeLanding -> { sessionEndedBeforeLanding(); return@op }
            // #23: public_login_requires_totp needs no re-minted message — op's forSignInError mapper carries the
            // canonical break-glass sentence.
            is SignInResult.Failed -> throw outcome.cause
        }
        // §7.1: the evidence for re-offering quick unlock (a full-password sign-in with a session bound).
        notePasswordUnlockForQuickUnlockOffer()
        // F58: a recovery TEMP password raises the blocking banner (core persisted the flag).
        _ui.value = _ui.value.copy(escrowStale = r.keys.escrowStale, escrowNeedsV2 = r.keys.escrowNeedsV2, escrowFingerprint = r.keys.escrowFingerprint, mustChangePassword = r.mustChangePassword)
        // §F.9: the account's recovery piece was never durably CONFIRMED (an interrupted reveal or a migration
        // account) when core hands over the capture proof — the login authKey, the fresh reauth PUT
        // /recovery/self-setup requires.
        val proof = r.captureProof
        // F61 re-key NEVER under a pending capture gate: the detached re-key rotates the login verifier, which would
        // strand the gate's stashed reauth proof in a permanent 401 Retry loop. The rare upgrade defers to the next
        // (confirmed) sign-in/unlock, like the quick-unlock defer (§F.3).
        if (proof == null) runKdfUpgrade(r.unlocked.account.userId, password, r.keys)
        // §F.9 vault-entry capture gate (desktop signIn / web SignIn parity): route into the capture flow INSTEAD of
        // the vault.
        if (proof != null) startRecoveryCapture(proof) else toVault()
        showFirstSync(r.firstSync)
    }

    // H10: no whole-op bound, as for signIn: the ladder bounds each server call, and past the bind the user lands.
    fun unlock(email: String, password: String) = op(mapError = HouseholdCopy::forUnlockError, timeoutMs = null) {
        val session = store.load() ?: throw IllegalStateException("no session")
        // The shared ladder ([UnlockLadder.unlockWithPassword]): the A14 origin check, the unlock mutex shared with
        // the autofill unlock (both reuse this session's refresh token; a concurrent refresh would consume it twice
        // and revoke the whole device), adopting a winner, the offline fallback to cached keys, the purge on a
        // definitive rejection, the bind, the A1 stamp, and the bounded first sync outside the mutex.
        val r = when (val climbed = ladder.unlockWithPassword(session, password, UnlockOptions(firstSync = { syncNow(it) }))) {
            is UnlockResult.Unlocked -> climbed
            is UnlockResult.Elsewhere -> { _ui.value = _ui.value.copy(busy = false, error = sessionElsewhere(climbed.sessionOrigin)); return@op }
            is UnlockResult.Adopted -> { toVault(); return@op } // autofill (or another tap) unlocked while we waited
            // Definitive rejection: this device's session is dead (e.g. the web password change revoked every
            // other session, spec 03 §3); the ladder purged it, including the persisted F58 flag. Mirror the clear
            // into UI state, and say WHY on the Unlock/sign-in surface (F26 session-end reason).
            is UnlockResult.Revoked -> { _ui.value = _ui.value.copy(mustChangePassword = false, lockReason = REASON_SESSION_ENDED); throw climbed.cause }
            is UnlockResult.Failed -> throw climbed.cause
            UnlockResult.EndedBeforeLanding -> { sessionEndedBeforeLanding(); return@op }
            UnlockResult.SessionChanged -> { sessionChangedWhileWaiting(); return@op }
            is UnlockResult.QuickUnavailable, is UnlockResult.QuickFallback, is UnlockResult.QuickWiped -> error("not a password unlock outcome")
        }
        val keys = r.keys
        _ui.value = _ui.value.copy(escrowStale = keys.escrowStale, escrowNeedsV2 = keys.escrowNeedsV2, escrowFingerprint = keys.escrowFingerprint)
        // §7.1: the evidence for re-offering quick unlock (a full-password unlock with a session bound).
        notePasswordUnlockForQuickUnlockOffer()
        // §F.9 gate decision (desktop unlock parity): only FRESH keys may gate — an offline unlock (cached keys)
        // deliberately skips it rather than stranding offline vault access behind an unreachable server (the
        // self-setup PUT needs the network anyway); the flag re-gates the next online unlock.
        val gate = r.online && keys.recoveryConfirmed != true
        // A6/§7: F61 re-key only when this unlock actually reached the server — and NEVER under a pending capture
        // gate: the detached re-key rotates the login verifier, which would strand the gate's stashed reauth proof
        // (self-setup re-verifies it) in a permanent 401 Retry loop. It defers to the next (confirmed) unlock.
        if (r.online && !gate) runKdfUpgrade(session.userId, password, keys)
        // §F.9 vault-entry capture gate — see signIn. Unlock never derived a login authKey (it opens the UVK
        // locally), so derive one ONLY when the gate actually fires: accountKeys' kdfSalt/kdfParams are the same
        // user-row values prelogin serves, so this authKey verifies against the same server-side login verifier.
        // One extra argon2id pass (off the Main thread), paid only on the rare unconfirmed path.
        if (gate) {
            // A9 (M-1): the gate's proof goes through the one fenced in-session derivation (the unlock KDF fence, and
            // only the salt this session just unlocked with — these ARE that session's keys).
            val sign = withContext(Dispatchers.Default) { requireNotNull(account) { "locked" }.reauthSignSecret(password, keys) }
            startRecoveryCapture(sign)
        } else toVault()
        showFirstSync(r.firstSync)
    }

    // internal (A5c): the raw in-person evidence names the module-private [InviteProvenance]; the form is the only caller.
    internal fun enroll(
        invite: String,
        email: String,
        name: String,
        password: String,
        waived: Boolean,
        typedShortFp: String,
        // A5: the required-affirm leg — the link's FULL rfp.
        affirmedRfp: String? = null,
        // A5c: the in-person evidence, RAW — the link, the code the human typed, their first-person affirmation
        // and the field's provenance. enrollOp derives the verdict itself ([inPersonVerdict]); no UI boolean.
        linkPayload: EnrollPayload? = null,
        inPersonEntry: String = "",
        inPersonAffirmed: Boolean = false,
        inviteProvenance: InviteProvenance = InviteProvenance.Typed,
    ) {
        // State-layer re-assert (the S2-review race class: a Compose enabled flag lags a
        // frame while onClick reads live fields). Busy first — op() sets busy but never
        // checks it, so a same-frame double-tap would run two registers (second dies
        // invite_used and clobbers the error). Then the F60 floor: a sub-floor master
        // password is the one irreversible outcome of this screen.
        if (_ui.value.busy) return
        if (!Strength.meetsMasterPasswordFloor(password)) {
            _ui.value = _ui.value.copy(error = WEAK_MASTER_PASSWORD)
            return
        }
        // CR-06 / spec 04 §2(3) / TM-T10: capture the policy the UI gate just validated the typed
        // sheet against, and thread THIS exact instance into enrollOp. op() schedules enrollOp as a
        // coroutine, so a re-read of _ui.value.policy inside it could see a mid-form policy swap
        // (setBaseUrl re-probe, Activity-recreation re-probe under the rememberSaveable-preserved
        // form). Threading the gate-time snapshot makes the typed-fingerprint re-assert and the
        // escrow seal bind to the SAME policy — the desktop DesktopState.enrollOp guarantee.
        enrollOp(invite, email, name, password, waived, typedShortFp, _ui.value.policy, affirmedRfp, linkPayload, inPersonEntry, inPersonAffirmed, inviteProvenance)
    }

    // F26: the enroll surface's mapper, NOT op()'s default. Register is the one call whose
    // refusals are all invite/posture verdicts — "that invite has already been used", "this
    // invite needs the admin backstop" — and android was the only client that mapped none of
    // them: every one fell through to the general 400 and told a family member setting up their
    // first device to "try again, and update andvari if it keeps happening", which is false twice
    // over and leaves them permanently stuck. The rows themselves live in the shared canon
    // ([HouseholdCopy.forEnrollError]) so this can't fork from web/desktop a second time.
    private fun enrollOp(
        invite: String,
        email: String,
        name: String,
        password: String,
        waived: Boolean,
        typedShortFp: String,
        gatePolicy: ClientPolicy?,
        affirmedRfp: String? = null,
        linkPayload: EnrollPayload? = null,
        inPersonEntry: String = "",
        inPersonAffirmed: Boolean = false,
        inviteProvenance: InviteProvenance = InviteProvenance.Typed,
    ) = op(mapError = HouseholdCopy::forEnrollError, timeoutMs = null) { // H10: as signIn — per-call bounds, then always the reveal
        // Core [SessionEntry.enroll]: CR-06's gate-time policy snapshot (threaded from enroll(), never a fresh
        // re-read) backs both the typed-sheet re-assert and the escrow seal; A5c's in-person verdict is re-derived
        // there from the raw inputs; the per-member recovery piece is generated, committed inside register(), and
        // held for the shown-once reveal below.
        val request = EnrollRequest(invite, email, name, password, waived, typedShortFp, gatePolicy, affirmedRfp, linkPayload, inPersonEntry, inPersonAffirmed, inviteProvenance)
        val r = when (val outcome = entry.enroll(request, firstSync = { syncNow(it) })) {
            is EnrollOutcome.Enrolled -> outcome
            EnrollOutcome.WeakPassword -> { _ui.value = _ui.value.copy(busy = false, error = WEAK_MASTER_PASSWORD); return@op }
            // An explicit curated error write (not check()) so the sentence reaches the user itself, never via a
            // generic mapper.
            EnrollOutcome.AnchorMismatch -> { _ui.value = _ui.value.copy(busy = false, error = "The recovery-sheet check no longer matches this server — re-verify the printed sheet's first 32 characters."); return@op }
            is EnrollOutcome.OriginMoved -> { _ui.value = _ui.value.copy(busy = false, error = enrollOriginMoved(outcome.origin)); return@op }
            // The session (and the pending switch commit with it) happened; the phrase died with the session.
            EnrollOutcome.EndedBeforeLanding -> { _ui.value = _ui.value.copy(pendingSwitch = null); sessionEndedBeforeLanding(); return@op }
            is EnrollOutcome.Failed -> throw outcome.cause
        }
        // §4.1 rule 3 (B2-6): enrollment SUCCEEDED and core committed a pending invite switch; leave the pending
        // Welcome state. A same-origin enroll has no pendingSwitch — a no-op.
        _ui.value = _ui.value.copy(pendingSwitch = null)
        notePasswordUnlockForQuickUnlockOffer() // §7.1, as for every full-password session
        _ui.value = _ui.value.copy(escrowStale = r.keys.escrowStale, escrowFingerprint = r.keys.escrowFingerprint, mustChangePassword = r.mustChangePassword)
        // No breach check on the new master password (security review 2026-10, root cause C): its SHA-1 prefix
        // would go to this server, which also receives the login authKey.
        // §F.4/§F.7: the recovery piece is MANDATORY and already committed in register(), but a member who never
        // SEES it is silently unrecoverable. Hold it transiently and route to the shown-once reveal+confirm gate
        // (RecoverySetup) instead of the vault; the gate zeroes it once the user types it back.
        pendingRecoverySecret = r.recoverySecret
        pendingRecoveryPieceId = r.pieceId
        _ui.value = _ui.value.copy(
            screen = Screen.RecoverySetup,
            recoveryPhrase = MemberRecovery.displayForm(r.recoverySecret),
            recoverySetupWaived = waived, // §F.4 posture copy: stark "gone forever" when waived
            busy = false, error = null,
        )
        showFirstSync(r.firstSync)
    }

    // Shown-once recovery secret (design §F.7): the RAW 32 bytes of a recovery piece — a fresh
    // enrollee's, or the fresh one the §F.9 capture gate committed — held transiently between the
    // commit and the confirm gate ONLY for the constant-time confirmMatches. NEVER persisted,
    // NEVER logged; zeroed + dropped the instant the confirm resolves ([zeroPendingRecovery]) and
    // on lock/sign-out. The user-visible base64url form lives in UiState.recoveryPhrase (also
    // transient) so Compose can render it.
    private var pendingRecoverySecret: ByteArray? = null
    // Piece-binding (design 2026-07-13): the opaque server-minted id of the piece
    // [pendingRecoverySecret] holds — register's recoveryPieceId on the enroll path, the self-setup
    // response's pieceId on the capture-gate path. Presented by the BOUND confirm so it can only
    // ever attest the piece THIS device revealed. Not a secret (it rides an authenticated channel
    // and grants nothing a session couldn't get by calling setup itself), but it lives and dies
    // WITH the secret ([zeroPendingRecovery]) — a dangling id must never outlive its phrase.
    private var pendingRecoveryPieceId: String? = null
    // §F.9 (desktop v2 #15 parity): the login authKey (base64url, password-equivalent — treat like
    // the typed master password) held ONLY while the RecoveryCapture gate is unresolved: PUT
    // /recovery/self-setup requires a fresh master-password reauth, and BOTH the gate's Retry and
    // the 409-stale re-run must not re-prompt. Piece-binding §3: held until the BOUND CONFIRM
    // resolves (not just the commit) — a stale confirm re-runs the setup, which needs it. Cleared
    // on the confirm's terminal paths, lock and sign-out. Never persisted, never logged. Doubles
    // as the confirm-route discriminator in [confirmRecoverySaved] (non-null ⇒ capture-gate path).
    private var pendingCaptureSign: ByteArray? = null

    private fun dropCaptureSign() {
        pendingCaptureSign?.fill(0)
        pendingCaptureSign = null
    }

    /** §F.7 + piece-binding: the raw secret and its pieceId live and die TOGETHER (a dangling id
     *  could bind a confirm to a phrase no longer on screen). The display form is the callers'
     *  (toVault / the explicit screen swaps clear UiState.recoveryPhrase). */
    private fun zeroPendingRecovery() {
        pendingRecoverySecret?.fill(0) // best-effort zeroization before dropping the reference
        pendingRecoverySecret = null
        pendingRecoveryPieceId = null
    }

    /**
     * The un-skippable "I saved my recovery phrase" gate (design §F.7). Does [typedBack] re-decode
     * to the SAME secret we committed (register / self-setup)? Constant-time (core
     * [MemberRecovery.confirmMatches]). A mistype returns false and the screen shows a STATIC error
     * (never the secret); this is NEVER a KDF source — the piece is already committed, this only
     * proves the user saved it. On a match the two reveal paths diverge (piece-binding design
     * 2026-07-13 §3):
     *  - ENROLL (no capture gate in progress): fire the BOUND confirm (register's recoveryPieceId)
     *    without blocking navigation, ZERO + DROP the raw secret + id, open the vault — a 409
     *    surfaces the static replaced-phrase notice and proceeds unconfirmed (the vault-entry gate
     *    re-fires at the next entry and heals).
     *  - CAPTURE GATE ([pendingCaptureSign] held): the bound confirm is AWAITED before the
     *    vault opens — see [confirmCaptureGate].
     */
    fun confirmRecoverySaved(typedBack: String): Boolean {
        val secret = pendingRecoverySecret ?: return false
        if (!MemberRecovery.confirmMatches(secret, typedBack)) return false
        if (pendingCaptureSign != null) {
            // §F.9 capture-gate path: bound + AWAITED (contract §3) — the vault must not open on a
            // phrase the server no longer holds. Runs under `busy` (the reveal's button spins).
            confirmCaptureGate()
            return true
        }
        // ENROLL path. §F.9: tell the server this enrollee saved the register-committed phrase, so
        // the vault-entry gates (web's, desktop's and this app's) never re-nudge the account. Fire
        // this BEFORE we touch the secret: it captures the pieceId and launches asynchronously, so
        // a slow confirm can never delay or block the zeroize + navigate below — best-effort
        // NAVIGATION, but the outcome IS handled (409 ⇒ static notice; markRecoveryConfirmed).
        markRecoveryConfirmed(pendingRecoveryPieceId)
        zeroPendingRecovery()
        toVault() // clears recoveryPhrase too (the display form must not survive landing)
        return true
    }

    /**
     * §F.9 ENROLL-path "recovery confirmed" call, BOUND per the piece-binding contract (design
     * 2026-07-13 §3): presents [pieceId] — register's recoveryPieceId — so the confirm can only
     * ever attest the piece THIS device revealed. Rides the live session's shared
     * [AndvariApi.recoverySelfConfirm] (step-0; the old hand-rolled POST bypassed the shared
     * refresh/error path). Deliberately never blocks navigation ([confirmRecoverySaved] zeroes +
     * lands the vault regardless), but the outcome is handled, not dropped:
     * `409 recovery_piece_stale` ⇒ the static replaced-phrase notice + proceed unconfirmed (the
     * flag stays 0/cleared, so the vault-entry gate re-fires at the next entry and heals); any
     * other failure ⇒ proceed unconfirmed (today's polarity — the flag can be re-set later).
     */
    private fun markRecoveryConfirmed(pieceId: String?) {
        val a = api ?: return
        viewModelScope.launch {
            // Core [RecoveryCapture.confirmEnrolled]; any other failure proceeds unconfirmed — the vault-entry gate
            // re-fires later and heals.
            if (capture.confirmEnrolled(a, pieceId) == CaptureConfirm.Stale) {
                // Static copy only (§F.7) — the phrase this enrollee just saved is already dead (a concurrent setup
                // rotated it). toVault deliberately keeps `notice`.
                _ui.value = _ui.value.copy(notice = RECOVERY_PHRASE_REPLACED_NOTICE)
            }
        }
    }

    /**
     * §F.9 (desktop v2 #15 parity): enter the vault-entry capture gate. [currentAuthKey] is the
     * login authKey derived from the master password the user JUST typed (the fresh-reauth proof
     * the server demands before storing a new recovery block); held until the gate resolves —
     * including across a 409-stale re-run (piece-binding §3). Kicks the commit immediately — the
     * screen renders "Preparing…" until it lands or fails.
     */
    private fun startRecoveryCapture(sign: ByteArray) {
        dropCaptureSign()
        pendingCaptureSign = sign
        // The op() that routed here is done; the commit runs under its own busy in runRecoveryCapture.
        _ui.value = _ui.value.copy(screen = Screen.RecoveryCapture, recoveryCaptureError = null, recoveryReplacedNotice = false, busy = false, error = null)
        runRecoveryCapture()
    }

    /** §F.9: the gate screen's Retry — same commit, same stashed reauth proof. */
    fun retryRecoveryCapture() {
        if (_ui.value.busy) return
        if (_ui.value.screen != Screen.RecoveryCapture) return // stale tap after a lock swapped screens
        runRecoveryCapture()
    }

    /**
     * §F.9: the capture gate's commit half (desktop runRecoveryCapture / web setupAndCommitRecovery
     * parity): generate a FRESH per-member piece over the in-memory UVK
     * ([Account.setupMemberRecovery]) and PUT it via the shared [AndvariApi.recoverySelfSetup] —
     * which stores/rotates the block but deliberately does NOT flip recoveryConfirmed (the flag
     * means "user demonstrably captured" and only the type-back confirm may set it). Piece-binding:
     * the response's pieceId is stashed beside the secret — the eventual bound confirm presents it.
     * On success the fresh secret feeds the SAME un-skippable RecoverySetup reveal the enroll path
     * uses; on any failure the secret is zeroed and the gate stays closed with Retry — never the
     * vault, never a dangling live secret. Runs under `busy` so the idle lock defers while key
     * material is in flight (checkIdleLock's busy gate). A rotation invalidates any
     * previously-written-but-unconfirmed phrase — the screen copy says so.
     */
    private fun runRecoveryCapture() {
        val live = VaultSession.get() ?: return
        val sign = pendingCaptureSign ?: return
        _ui.value = _ui.value.copy(recoveryCaptureError = null, busy = true)
        viewModelScope.launch {
            // Core [RecoveryCapture.setup]: bounded per call (busy is held across the PUT, and busy defers the idle
            // lock); a failed commit zeroes the secret; the B1 identity gate keeps a torn-down session's phrase out
            // of whatever session renders next.
            when (val r = capture.setup(live, sign)) {
                is CaptureSetup.Ready -> {
                    pendingRecoverySecret = r.secret
                    pendingRecoveryPieceId = r.pieceId // null on a pre-binding server rollback ⇒ legacy device-scoped confirm
                    _ui.value = _ui.value.copy(
                        busy = false,
                        screen = Screen.RecoverySetup,
                        recoveryPhrase = MemberRecovery.displayForm(r.secret),
                        // Fielded gate accounts enrolled under `required` (or migration-era with org escrow), and
                        // AccountKeys deliberately carries no posture — the required copy ("admin can also help")
                        // is the honest default here (desktop parity).
                        recoverySetupWaived = false,
                    )
                }
                CaptureSetup.SessionEnded -> _ui.value = _ui.value.copy(busy = false) // torn down mid-flight — nothing to report
                // A8 parity: a 426 mid-gate must raise the blocking upgrade screen — a static Retry loop against a
                // version-pinned server is a dead end.
                CaptureSetup.UpgradeRequired -> _ui.value = _ui.value.copy(busy = false, upgradeRequired = UPGRADE_REQUIRED_MSG)
                // Static copy only — NEVER interpolate anything near secret material (§F.7).
                is CaptureSetup.Failed -> _ui.value = _ui.value.copy(
                    busy = false,
                    recoveryCaptureError = if (r.offline) {
                        "Can't reach the server right now — check your connection and try again."
                    } else {
                        "Couldn't set up your recovery phrase just now — try again in a moment."
                    },
                )
            }
        }
    }

    /**
     * Piece-binding (design 2026-07-13 §3): the capture gate's BOUND + AWAITED confirm — the
     * type-back matched, so present the pieceId this gate's setup minted and only open the vault
     * once the server answers (core [RecoveryCapture.confirm]). Outcomes:
     *  - 200 → captured: zero the secret+pieceId, drop the reauth proof, land the vault.
     *  - 409 recovery_piece_stale → the phrase JUST typed is DEAD (another device's setup rotated
     *    it away mid-gate). Zero it, raise the static replaced-phrase notice, and re-run
     *    setup + reveal — the stashed [pendingCaptureSign] signs the reauth proof, which is exactly
     *    why it survives the commit. NEVER mark captured, never present the typed phrase as saved.
     *  - anything else (network / server trouble) → proceed to the vault UNCONFIRMED (today's
     *    polarity): the flag stays 0, so the gate re-fires at the next entry and heals — the user
     *    DID type the phrase back, and keeping them out over a blip helps nobody.
     * Runs under `busy` (the reveal's confirm button spins; the idle lock defers).
     */
    private fun confirmCaptureGate() {
        if (_ui.value.busy) return // in-flight confirm; the reveal's button is busy-gated too
        // Session torn down under the reveal (autofill hard-lock): the next checkIdleLock tick locks this screen
        // (zeroing the secret); never navigate a dead session into the vault.
        val live = VaultSession.get() ?: return
        val pieceId = pendingRecoveryPieceId
        _ui.value = _ui.value.copy(busy = true)
        viewModelScope.launch {
            when (capture.confirm(live, pieceId)) {
                // B1 identity gate: torn down mid-confirm — lock()/signOut() own the cleanup.
                CaptureConfirm.SessionEnded -> _ui.value = _ui.value.copy(busy = false)
                CaptureConfirm.Stale -> {
                    // §3 stale rule: zero the dead phrase together with its id, say so (statically),
                    // and re-run setup + reveal under the held reauth proof.
                    zeroPendingRecovery()
                    _ui.value = _ui.value.copy(busy = false, screen = Screen.RecoveryCapture, recoveryPhrase = null, recoveryReplacedNotice = true)
                    runRecoveryCapture()
                }
                CaptureConfirm.Confirmed, CaptureConfirm.Failed -> {
                    zeroPendingRecovery()
                    dropCaptureSign() // the gate is resolved — the reauth sign key dies here
                    toVault()
                }
            }
        }
    }

    // ---- forgot-master-password self-recovery (design §F.3; web Recover.tsx twin) ----

    // §F.7: the raw 32 recovery-secret bytes parsed from the typed phrase, held ONLY between a
    // successful verify and the commit (Account.recover consumes them). NEVER persisted, NEVER
    // logged; zeroed + dropped on commit success, cancel, lock and sign-out (web's secretRef +
    // unmount-clear discipline). The verify response beside it is server-public material (ticket +
    // wrapped blobs) but composes nothing, so it stays off UiState with the secret.
    private var pendingRecoverSecret: ByteArray? = null
    private var pendingRecoverVerify: RecoveryVerifyResponse? = null
    // The email the verify proved — decides whether a commit invalidated THIS device's stored
    // session (the commit revokes every session of the recovered account, spec 03 §12).
    private var pendingRecoverEmail: String? = null

    /** The §F.7 zeroize for the recover flow: secret + verify ticket + email die together. */
    private fun zeroPendingRecover() {
        pendingRecoverSecret?.fill(0)
        pendingRecoverSecret = null
        pendingRecoverVerify = null
        pendingRecoverEmail = null
    }

    /** Enter the recover wizard from the Unlock screen's "Forgot your master password?" signpost. */
    fun openRecover() {
        if (_ui.value.busy) return
        zeroPendingRecover() // a fresh entry never inherits a previous attempt's material
        _ui.value = _ui.value.copy(
            screen = Screen.Recover(store.load()?.email ?: ""),
            recoverVerified = false, error = null, notice = null,
        )
    }

    /** Back out of the wizard (either phase): zero the held material, land where start() would.
     *  System back is NOT busy-gated (only the Cancel buttons are), so this can win an in-flight
     *  verify/commit — `busy` resets HERE (the op no longer owns the screen; nothing else can be
     *  busy on Recover), and the screen swap is what the §F.7 cancel fences inside those
     *  continuations key on: they zero their material and die instead of landing. */
    fun cancelRecover() {
        zeroPendingRecover()
        val session = store.load()
        _ui.value = _ui.value.copy(
            screen = if (session != null && session.accessToken.isNotEmpty()) Screen.Unlock(session.email) else Screen.Welcome,
            recoverVerified = false, error = null, busy = false,
        )
    }

    /**
     * H12: the CR-02 idle cap fired (or the app was backgrounded, [lockFromBackground]) while the
     * reset step held the raw recovery secret — zero everything the wizard holds and land where
     * [cancelRecover] lands, with web's exact notice on the Unlock/Welcome screen. Like
     * cancelRecover it is not busy-gated: the §F.7 cancel fences inside an in-flight verify/commit
     * key on the screen swap and zero their own material instead of landing.
     */
    fun recoverTimedOut() {
        zeroPendingRecover()
        val session = store.load()
        _ui.value = _ui.value.copy(
            screen = if (session != null && session.accessToken.isNotEmpty()) Screen.Unlock(session.email) else Screen.Welcome,
            recoverVerified = false, error = null, busy = false, notice = RECOVER_TIMEOUT_NOTICE,
        )
    }

    /**
     * Phase 1 of the old kit road, which proved the kit by its old key. No client sends that key any
     * more, so the road refuses here: before the phrase is read or any key derived, with no client
     * built, nothing sent and nothing stored changed.
     */
    fun recoverVerify(email: String, phrase: String) {
        if (_ui.value.busy) return
        _ui.value.screen as? Screen.Recover ?: return // stale tap after a screen swap
        recoveryLockout(store.pendingServer)?.let { _ui.value = _ui.value.copy(error = it); return } // A12 review LOW-1
    }

    /** Phase 2 of the old kit road: refused like phase 1, before anything is derived or sent. */
    fun recoverCommit(newPassword: String) {
        if (_ui.value.busy) return
        _ui.value.screen as? Screen.Recover ?: return
        recoveryLockout(store.pendingServer)?.let { _ui.value = _ui.value.copy(error = it); return } // A12 review LOW-1
    }

    /**
     * Phase-1 (verify) copy — the native twin of web Recover.tsx `verifyErrorMessage`, pinned
     * sentence-for-sentence. Uniform copy on 401 — the server is anti-enumeration (§F.5); never
     * reveal which of email / phrase / no-recovery-row was wrong. Static strings only, never
     * interpolating anything near secret material (§F.7).
     */
    private fun recoverVerifyError(t: Throwable): String = when {
        // H15 (recheck R21): a native-crypto load failure is permanent and local — never the
        // "Please try again." terminal (the ladder used to bypass HouseholdCopy.forError's row).
        t is CryptoUnavailableException -> HouseholdCopy.CRYPTO_UNAVAILABLE
        t is KdfPolicyViolationException -> HouseholdCopy.WEAK_KDF_ACTION // H1 (spec 05 T1)
        t is ApiException -> when {
            t.status == 401 -> "We couldn't verify that email and recovery phrase."
            t.code == "recovery_public_disabled" -> "Account recovery isn't available from this public address — connect from inside (VPN/LAN) and try again."
            else -> HouseholdCopy.SERVER_PROBLEM
        }
        t is IOException -> HouseholdCopy.UNREACHABLE
        else -> "Recovery failed. Please try again."
    }

    /**
     * Phase-2 (reset/commit) copy — web `resetErrorMessage` twin. The identity mismatch is a
     * DISTINCT tampering signal (spec 01 §5) — never softened into "wrong phrase"; an expired/
     * consumed ticket is `invalid_ticket` (the server value, pinned by RecoveryTest.kt).
     */
    private fun recoverResetError(t: Throwable): String = when {
        t is CryptoUnavailableException -> HouseholdCopy.CRYPTO_UNAVAILABLE // H15 / R21, as above
        t is KdfPolicyViolationException -> HouseholdCopy.WEAK_KDF_ACTION // H1 (spec 05 T1)
        t is CryptoException && t.message?.contains("identity key mismatch") == true -> HouseholdCopy.IDENTITY_MISMATCH
        t is ApiException -> when {
            t.code == "invalid_ticket" || t.status == 401 -> "Your recovery session expired — start again."
            t.code == "recovery_account_not_active" -> "This account is disabled — self-recovery isn't available. Ask your admin to recover it."
            else -> HouseholdCopy.SERVER_PROBLEM
        }
        t is IOException -> HouseholdCopy.UNREACHABLE
        else -> "Recovery failed. Please try again."
    }

    /**
     * INV-EDIT for the Health / duplicates writes (A1b): the vault of the planned item in the SAME `_ui.value.items`
     * snapshot the plan's doc was drawn from (that doc was decrypted from that envelope). Never a lookup at save time;
     * core refuses the write if the item's home has changed since.
     */
    private fun boundVault(itemId: String): String? = _ui.value.items.firstOrNull { it.itemId == itemId }?.vaultId

    fun saveItem(itemId: String?, doc: ItemDoc, uploads: List<PendingUpload> = emptyList(), vaultId: String? = null, onSaved: () -> Unit = {}) = op(mapError = HouseholdCopy::forSaveError, timeoutMs = BoundedOps.attachmentMs(uploads.sumOf { it.data.size.toLong() })) { // H10: scaled to the bytes
        // F18 + INV-EDIT (root cause A §5.1, A1b): for a NEW item [vaultId] is the vault picker's
        // choice (null = personal). For an EXISTING item it is REQUIRED and must be the vault the
        // editor was bound to when it opened ([editorVaultId], or the planned item's vault for the
        // health / autofill writes): core seals the edit under exactly that vault, refuses it with
        // "This item changed vaults; reopen it." when the item's home differs now, and throws on a
        // null (UNBOUND) — an edit is never re-targeted by a lookup, and never passes null.
        // F71: a NEW-item save mints its draft id ONCE per editor session — a retry after a
        // transport failure reuses it, so the durably queued first attempt and the retry apply
        // as the SAME item instead of a duplicate (desktop's draftItemId pattern).
        if (itemId == null && draftItemId == null) draftItemId = account?.newItemId()
        // Named: a trailing lambda binds to the LAST parameter (the runGesture rule).
        val outcome = engine!!.saveWithUploads(itemId, doc, uploads, vaultId, newItemId = if (itemId == null) draftItemId else null)
        draftItemId = null
        refreshItems()
        onSaved()
        // H18 (G23 finished): QUEUED means the row sits in the DURABLE queue and the list
        // already shows it with its "pending sync" mark — the editor closed exactly like the
        // online path, so the only thing left to say is the calm queued sentence. An offline
        // save on a NON-durable cache never gets here: the engine throws, forSaveError renders
        // the honest "couldn't be saved" line (H17) and the editor stays open.
        if (outcome == SaveOutcome.QUEUED) _ui.value = _ui.value.copy(notice = HouseholdCopy.SAVE_OFFLINE)
    }

    /** Item history restore (H03): an ordinary save of the archived doc with every attachment
     *  ref the live item no longer carries stripped — see [SyncEngine.versionDocForRestore]. */
    fun restoreVersion(itemId: String, vaultId: String, version: ItemDoc, onSaved: () -> Unit = {}) =
        saveItem(itemId, engine?.versionDocForRestore(itemId, version) ?: version, vaultId = vaultId, onSaved = onSaved) // bound to the item's vault (INV-EDIT)

    fun deleteItem(itemId: String) = op {
        val outcome = engine!!.remove(itemId)
        refreshItems()
        if (outcome == SaveOutcome.QUEUED) _ui.value = _ui.value.copy(notice = HouseholdCopy.SAVE_OFFLINE)
    }

    /** Manual sync (the top-bar refresh icon). #24: lands a brief "Synced." notice — the
     *  tap previously gave zero feedback (ui.syncing renders only for the background poll,
     *  and this op's `busy` showed nothing moving on the vault list). */
    fun refresh() = op(mapError = HouseholdCopy::forSyncError) {
        syncNow(engine!!)
        refreshItems()
        _ui.value = _ui.value.copy(notice = "Synced.")
    }

    fun item(itemId: String): VaultItem? = engine?.item(itemId)

    // ---- vault lifecycle (spec 03 §11): sharing screen + notices + F19 move/copy ----

    /** Vaults whose key we hold (personal first) — pickers, badges, the Sharing screen. */
    fun vaultInfos(): List<VaultInfo> = engine?.vaultInfos() ?: emptyList()

    /** The pending offer on a vault (owner's "Ownership offer to …" chip), or null. */
    fun pendingTransferFor(vaultId: String): PendingTransfer? = engine?.pendingTransferFor(vaultId)

    /** Whether that offer is this account's own: its proof checks and it is on record (sharing review 2026-11, item 5). */
    fun pendingTransferIsOwn(vaultId: String): Boolean = runCatching { engine?.pendingTransferIsOwn(vaultId) }.getOrNull() == true

    /**
     * The address, else the name, recorded when this device verified [userId], when it did and the server still serves
     * that key ([identityPub]); null otherwise. Only such a member can be made a vault's owner (sharing review 2026-11,
     * item 4; the engine checks again).
     */
    fun verifiedNameFor(userId: String, identityPub: String): String? {
        val e = engine ?: return null
        if (runCatching { e.memberPinState(userId, identityPub) }.getOrNull() != SyncEngine.MemberPinState.PINNED) return null
        return e.accountState.currentPin(userId)?.let { it.email ?: it.label }
    }

    fun dismissNotice(id: String) {
        engine?.dismissNotice(id)
        refreshLifecycle()
    }

    /**
     * F20: count of shared vaults whose grant this device can't OPEN — a grant blob WAS delivered
     * (it's in the engine's grant rows) but addGrant() failed (sealed to an identity we don't
     * hold, or a newer grant format), so [Account.hasVault] is false and the vault is silently
     * absent from vaultInfos()/[items]. Computed app-side from the engine's read surface (F82)
     * because the Kotlin SyncEngine — unlike web's store — tracks no undecryptable-grant set.
     * Removed/held/deleted vaults are dropVault()'d out of the vault rows, so they never count
     * here; a grant that later opens flips hasVault true and drops out. Mirrors web's
     * undecryptableGrants set.
     */
    private fun undecryptableSharedCount(): Int {
        val current = VaultSession.get() ?: return 0
        val acct = current.account
        val grantedIds = current.engine.grants().mapTo(HashSet()) { it.vaultId }
        return current.engine.vaultRows().count {
            // A damaged UVK wrap is the separate "key unreadable" notice (root cause A §3.1), not
            // this "sealed to another device" warning, whose advice would send the member the wrong way.
            it.type == "shared" && it.vaultId in grantedIds && !acct.hasVault(it.vaultId) && !acct.keyUnreadable(it.vaultId)
        }
    }

    /** Mirror the engine's lifecycle read-surfaces into UI state (cheap in-memory reads),
     *  and lazily resolve the owner display name behind any verified incoming offer (a
     *  SEPARATE launch under the B1 epoch guard). */
    private fun refreshLifecycle() {
        val e = engine ?: return
        val incoming = e.incomingTransfers()
        _ui.value = _ui.value.copy(
            lifecycleNotices = e.notices(),
            incomingTransfers = incoming,
            heldVaults = e.heldVaultInfos(),
            undecryptableSharedVaultCount = undecryptableSharedCount(),
            // A2 (DN-1): every sync/refresh funnels through here (reloadSharing after ops,
            // backgroundSync pulls) — a settings id whose vault vanished (deleted/revoked
            // elsewhere) is ACTIVELY cleared, so a later restore/re-grant can't resurrect
            // the settings layer. The screen's null-safe lookup covers the same-frame gap.
            sharingSettingsVaultId = _ui.value.sharingSettingsVaultId?.takeIf { id -> e.vaultInfos().any { it.vaultId == id } },
        )
        val missing = incoming.filter { it.vaultId !in _ui.value.transferOwnerNames }
        if (missing.isNotEmpty()) {
            val a = api ?: return
            viewModelScope.launch {
                val names = _ui.value.transferOwnerNames.toMutableMap()
                for (t in missing) {
                    runCatching { a.vaultMembers(t.vaultId).find { it.role == "owner" } }.getOrNull()
                        ?.let { names[t.vaultId] = it.displayName }
                }
                // B1: identity, not null — after a sign-out→sign-in a null check would
                // pass against the NEW engine and leak the old session's owner names.
                if (engine !== e) return@launch // locked/rebound while fetching — publish nothing stale
                _ui.value = _ui.value.copy(transferOwnerNames = names)
            }
        }
    }

    fun openSharing() {
        // A5 (DN-1): a fresh Sharing visit always lands on the LIST — never inside a
        // stale settings layer left over from the previous visit.
        _ui.value = _ui.value.copy(screen = Screen.Sharing, sharingSettingsVaultId = null, copiedNote = null, copyProgress = null, copyVaultId = null)
        reloadSharing()
    }

    fun closeSharing() {
        _ui.value = _ui.value.copy(screen = Screen.Vault, copiedNote = null, copyProgress = null, copyVaultId = null)
    }

    /** DN-1: open one vault's Settings view inside the Sharing screen. VM state, not
     *  composition state (the movePicker precedent) — rotation-safe. Clears the copy
     *  progress/note per the openSharing convention (A4); an in-flight copy itself is
     *  untouched — its next progress tick republishes, and the screen-level status line
     *  keeps it visible from either branch. */
    fun openVaultSettings(vaultId: String) {
        _ui.value = _ui.value.copy(sharingSettingsVaultId = vaultId, copiedNote = null, copyProgress = null, copyVaultId = null)
    }

    fun closeVaultSettings() {
        _ui.value = _ui.value.copy(sharingSettingsVaultId = null, copiedNote = null, copyProgress = null, copyVaultId = null)
    }

    /** Fetch the Sharing screen's server-side lists: members per owned shared vault (the
     *  transfer target picker) and the caller's restorable Recently-deleted vaults. Runs
     *  WITHOUT busy (a slow members fetch must not grey the screen out). B1: `e`/`a` are
     *  the launch-time epoch — every enumeration step is runCatching-wrapped (a mid-flight
     *  lock closes the sqlite cache under `e`) and the state write is identity-gated, so a
     *  continuation resuming after a sign-out→sign-in can neither crash the app nor leak
     *  account A's member emails / deleted vaults into account B's session. */
    fun reloadSharing() {
        val e = engine ?: return
        refreshLifecycle()
        val a = api ?: return
        viewModelScope.launch {
            val members = mutableMapOf<String, List<VaultMemberSummary>>()
            val owned = runCatching { e.vaultInfos().filter { it.type == "shared" && it.role == "owner" } }
                .getOrDefault(emptyList())
            for (v in owned) {
                runCatching { members[v.vaultId] = a.vaultMembers(v.vaultId) }
            }
            val deleted = runCatching { e.listDeleted() }.getOrDefault(emptyList())
            if (engine !== e) return@launch // B1: locked/rebound while fetching — publish nothing stale
            _ui.value = _ui.value.copy(sharingMembers = members, deletedVaults = deleted)
        }
    }

    /** RENAME (owner). stale_meta auto-retries once inside the engine. */
    fun renameVault(vaultId: String, newName: String) = op {
        engine!!.renameVault(vaultId, newName)
        refreshItems(); reloadSharing()
    }

    /** DELETE (soft, 7d grace). The §11 owner toast lands in [UiState.notice]. A-copyGate:
     *  REFUSED while the rescue copy runs — `busy` alone is not a gate (any other op
     *  finishing mid-copy clears it), and deleting the source out from under its own
     *  rescue is the one irreversible interleaving. */
    fun deleteVault(vaultId: String, vaultName: String) {
        if (_ui.value.copyOpVaultId != null) return
        op {
            val purgeAt = engine!!.deleteSharedVault(vaultId)
            refreshItems(); reloadSharing()
            _ui.value = _ui.value.copy(
                notice = "“$vaultName” is deleted. Members lost access immediately. You can restore it until ${fmtDay(purgeAt)} (Sharing → the trash icon, top right).",
            )
        }
    }

    /** Bulk "Copy items to my Personal vault first…" (F19 rider — copy legs ONLY). NOT op{}:
     *  busy is set manually and HELD for the whole copy, and the A-copyGate op guard
     *  [UiState.copyOpVaultId] — set here, cleared ONLY in this finally, never by
     *  navigation — is what fences deleteVault + the idle lock for the duration.
     *  Deliberately NO epoch guard here (design: manual Lock mid-copy stays unguarded —
     *  cross-platform parity; it degrades to an error). */
    fun copyItemsToPersonal(vaultId: String) {
        // Single-flight (review MED): copyOpVaultId is a single slot and the finally below
        // clears it unconditionally — an overlapping second copy would let the FIRST one's
        // finish disarm the gate (delete + idle lock re-enabled) while the second still
        // runs. One rescue at a time; the button mirrors this in its enabled gate.
        if (_ui.value.copyOpVaultId != null) return
        val e = engine ?: return
        _ui.value = _ui.value.copy(busy = true, error = null, copiedNote = null, copyProgress = 0 to 0, copyVaultId = vaultId, copyOpVaultId = vaultId)
        viewModelScope.launch {
            try {
                // Audit H10: the rescue copy re-uploads every attachment of every item in the vault
                // under busy + the copy gate (both defer the idle lock). Scaled over the bytes plus
                // one flat window per item, capped; a timeout surfaces as the canon's unreachable
                // copy, and the memoized gestures make a re-run converge rather than duplicate.
                val bytes = e.items().filter { it.vaultId == vaultId }.sumOf { i -> i.doc.attachments.sumOf { it.size } }
                val count = e.items().count { it.vaultId == vaultId }
                val copied = runBounded(BoundedOps.rescueCopyMs(bytes, count)) {
                    e.copyAllToPersonal(vaultId) { done, total ->
                        _ui.value = _ui.value.copy(copyProgress = done to total)
                    }
                }
                // A4: copyVaultId stays — the surviving note is named through it.
                _ui.value = _ui.value.copy(
                    busy = false, copyProgress = null, items = e.items(),
                    copiedNote = "Copied $copied ${if (copied == 1) "item" else "items"} to your Personal vault. You can still change your mind — deleting won't remove those copies.",
                )
            } catch (t: Throwable) {
                _ui.value = _ui.value.copy(copyProgress = null, copyVaultId = null)
                fail(t)
            } finally {
                // Ownership check (belt on the single-flight guard): only this call's own
                // marker may be cleared — a future re-entry path can never disarm a live copy.
                if (_ui.value.copyOpVaultId == vaultId) _ui.value = _ui.value.copy(copyOpVaultId = null)
            }
        }
    }

    fun offerTransfer(vaultId: String, toUserId: String) = op {
        engine!!.offerTransfer(vaultId, toUserId)
        refreshItems(); reloadSharing()
    }

    /** Owner cancel or target decline. */
    fun cancelTransfer(vaultId: String) = op {
        engine!!.cancelTransfer(vaultId)
        refreshItems(); reloadSharing()
    }

    /** Accept the ownership offer [offerId] shown — the engine re-verifies the proof, and that it is that offer, before
     *  acting (sharing review 2026-11, item 2). */
    fun acceptTransfer(vaultId: String, offerId: String) = op {
        engine!!.acceptTransfer(vaultId, offerId)
        refreshItems(); reloadSharing()
    }

    fun leaveVault(vaultId: String) = op {
        engine!!.leaveSharedVault(vaultId)
        refreshItems(); reloadSharing()
    }

    fun restoreVault(vaultId: String, deleteId: String) = op {
        engine!!.restoreSharedVault(vaultId, deleteId)
        refreshItems(); reloadSharing()
    }

    fun clearCopiedNote() { _ui.value = _ui.value.copy(copiedNote = null, copyVaultId = null) }

    // F19 moves and copies: the ONE implementation the iOS controller uses too (round-6 review L6,
    // core VaultMoves). A RETRY of a transiently-failed move/copy reuses the SAME gesture (fresh ids
    // were minted ONCE) so the server's mutation dedup converges instead of duplicating; a rev change
    // remints (#5), unless the earlier try's copy is already in the target (L5: then nothing new is
    // minted and the message says so). Kept until done or cancelled (Cancel/dismiss discards); across
    // a lock it is kept sealed to the account in app-private storage (noBackupFilesDir), never in
    // memory, and a sign-out or an ended session drops it.
    private val moves = VaultMoves(VaultMoves.Store.Sealed(AppPrivateFile(File(cacheDir, "move-memos.bin"))) { account })

    /** The vaults a new item, an import or a move/copy may write to (VaultMoves.writableVaults: the key held, L6). */
    fun writableVaults(): List<VaultInfo> = VaultMoves.writableVaults(vaultInfos()) { account?.canSealUnder(it) == true }

    /** Where [item] can be copied (and moved, when [canMoveOut]): the writable vaults but its own. */
    fun moveTargets(item: VaultItem): List<VaultInfo> = VaultMoves.targets(item.vaultId, vaultInfos()) { account?.canSealUnder(it) == true }

    /** Whether [item] can leave its vault (a move deletes it there); an item in a vault this account reads can only be copied. */
    fun canMoveOut(item: VaultItem): Boolean = VaultMoves.canTakeOut(item.vaultId, vaultInfos())

    // The move/copy picker session lives HERE, not in the composition (#7, same convention
    // as editorOpen): completion across an Activity recreation must close the picker the
    // user is actually looking at, never a dead composition-captured callback.
    var movePickerMode by mutableStateOf<String?>(null) // "move" | "copy"
        private set
    var movePickerItemId by mutableStateOf<String?>(null)
        private set

    fun openMovePicker(itemId: String, mode: String) {
        movePickerItemId = itemId
        movePickerMode = mode
    }

    /** Picker cancel/dismiss: close it and discard the item's memoized gestures (#5). */
    fun closeMovePicker() {
        movePickerItemId?.let(moves::cancelled)
        movePickerMode = null
        movePickerItemId = null
    }

    /** Move (copy + delete source) or copy [itemId] into [targetVaultId] (design §8). */
    fun moveOrCopyItem(itemId: String, targetVaultId: String, move: Boolean) {
        val e = engine ?: return
        _ui.value = _ui.value.copy(busy = true, error = null, moveProgress = null)
        viewModelScope.launch {
            var names: Triple<String, String, String>? = null // item, target vault, source vault
            try {
                val current = e.item(itemId)
                    ?: throw ApiException(409, "vault_state_changed", "This item is no longer here — it may have been removed or its vault deleted.")
                // L6: the shared rules — a move needs the source writable; the target must be one this account can
                // write and seal for (the key held).
                if (move && !canMoveOut(current)) throw ApiException(403, "read_only", "You can only read this vault, so the item can be copied out, not moved.")
                if (moveTargets(current).none { it.vaultId == targetVaultId }) throw CopyDeniedException()
                val infos = e.vaultInfos()
                names = Triple(current.doc.name.ifBlank { "This item" }, infos.find { it.vaultId == targetVaultId }?.name ?: "the other vault", infos.find { it.vaultId == current.vaultId }?.name ?: "its vault")
                // #5 / L5: the memo is reused ONLY while the source content is unchanged; a changed item whose earlier
                // try already made the copy mints nothing new.
                val g = when (val prepared = moves.prepare(e, current, targetVaultId, move) { runBounded(BoundedOps.FLAT_MS) { e.sync() } }) {
                    is VaultMoves.Prepared.AlreadyCopied -> {
                        // Also a gesture an earlier version kept (round-10 review 3): its copy is in the target, so no
                        // second copy is made, and its ids are never replayed.
                        _ui.value = _ui.value.copy(busy = false, error = VaultMoves.alreadyCopiedLine(names.first, names.second, prepared.changedSince))
                        return@launch
                    }
                    is VaultMoves.Prepared.Run -> prepared.gesture
                }
                // Audit H10: the gesture re-uploads the item's attachments under busy; scaled to their
                // bytes. A timeout lands in the transient branch below: the memoized gesture
                // survives, so Retry replays the same ids instead of duplicating.
                runBounded(BoundedOps.attachmentMs(current.doc.attachments.sumOf { it.size })) {
                    e.runGesture(g, { done, total -> _ui.value = _ui.value.copy(moveProgress = done to total) })
                }
                moves.finished(itemId, targetVaultId, move)
                val target = e.vaultInfos().find { it.vaultId == targetVaultId }?.name ?: "the other vault"
                // Completion is VM state (#7): close the picker + notice, whatever
                // composition is alive. A MOVE also empties the detail view via the item
                // list refresh (the source item is gone).
                movePickerMode = null
                movePickerItemId = null
                refreshItems()
                _ui.value = _ui.value.copy(moveProgress = null, notice = if (move) "Moved to “$target”." else "Copied to “$target”.")
            } catch (t: Throwable) {
                _ui.value = _ui.value.copy(moveProgress = null)
                if (t is kotlinx.coroutines.CancellationException) throw t
                when (val failed = moves.failed(itemId, targetVaultId, move, t)) {
                    VaultMoves.Failure.COPY_DENIED ->
                        _ui.value = _ui.value.copy(busy = false, error = "You don't have permission to add items to that vault — nothing was moved.")
                    VaultMoves.Failure.CHANGED_AFTER_COPY, VaultMoves.Failure.ORIGINAL_KEPT -> {
                        // L5: the copy is there; the list shows it and the message names where both are.
                        refreshItems()
                        val (item, target, source) = names ?: Triple("This item", "the other vault", "its vault")
                        _ui.value = _ui.value.copy(busy = false, error = VaultMoves.bothVaultsLine(failed, item, target, source))
                    }
                    VaultMoves.Failure.FORBIDDEN -> fail(t)
                    // Transient — the gesture is KEPT so Retry replays the same ids.
                    VaultMoves.Failure.TRANSIENT ->
                        _ui.value = _ui.value.copy(busy = false, error = "That didn't finish. Press Retry — it won't create a duplicate.")
                }
            }
        }
    }

    // ---- inactivity auto-lock + foreground sync cadence (spec 01 §8 / spec 03 §6) ----

    /**
     * Lock if the inactivity window elapsed — or if another holder (the autofill gate in
     * [VaultSession.getIfFresh]) already dropped the session while this UI still shows the
     * vault. Never yanks the engine under an in-flight op ([UiState.busy]/import): the
     * durable queue would survive it, but the op would surface a spurious error — the
     * next 1 s tick re-checks, so the lock is deferred, not skipped.
     */
    fun checkIdleLock() {
        val s = _ui.value
        // H12: the forgot-password reset step is PRE-session — VaultSession is null, so every
        // check below would skip it. Its secret gets web's 300 s idle cap on the same clock.
        if (recoverSecretIdleExpired(s.screen is Screen.Recover, s.recoverVerified, VaultSession.idleSeconds())) {
            recoverTimedOut()
            return
        }
        // §F.7 (desktop v2 #15 parity): a lock that lands mid-reveal destroys the shown-once
        // phrase — the honest reason says so, and that the §F.9 gate re-issues at the next unlock.
        // Mid-reveal gets NO grace: leaving a secret on an unattended screen is the wrong trade.
        val idleReason = if (pendingRecoverySecret != null) REASON_IDLE_RECOVERY else REASON_IDLE
        if (VaultSession.get() == null) {
            // A definitive rejection ended the session, whichever client heard it (the autofill unlock binds
            // sessions this screen adopts). It is over, not idle: the sign-in surface, with the reason.
            if (VaultSession.takeRejected()) {
                endRejectedSession()
                return
            }
            // Locked underneath us (autofill gate) — reflect it in the UI. Trash was missing
            // from this list (IA audit): a Trash screen left open must kick to lock like
            // every other unlocked view. Idle-class reason (F26): the autofill gate only
            // drops a session because its idle window expired. The two §F.9 recovery screens
            // are unlocked views too — a reveal over a dead session must die with it.
            // Security review 2026-10 (wave-6 LOW): Health was missing — it renders item names,
            // usernames, URIs and breach/reuse verdicts, all decrypted state that must die with the lock.
            if (s.screen is Screen.Vault || s.screen is Screen.Sharing || s.screen is Screen.Settings || s.screen is Screen.AutofillStatus || s.screen is Screen.Trash || s.screen is Screen.RecoverySetup || s.screen is Screen.RecoveryCapture || s.screen is Screen.Health) lock(idleReason)
            return
        }
        // A-copyGate: the rescue copy holds `busy`, but any OTHER op finishing mid-copy
        // clears it — the op guard is what actually keeps the idle lock off the engine
        // for the whole copy (never yank the engine mid-rescue).
        if (s.busy || s.importBusy || s.copyOpVaultId != null) return
        if (VaultSession.idleExpired()) lock(idleReason)
    }

    /**
     * Quiet poll sync (spec 03 §6: on foreground + every 5 min while foregrounded and
     * unlocked): refresh policy first (so autoLock/clipboard windows track admin changes
     * made mid-session), then push-queue + pull. Runs under [UiState.syncing], NEVER
     * [UiState.busy] (F74): busy greys out Save/buttons, and an offline sync can stall for
     * tens of seconds — the user must keep typing/saving through it. Both flags guard the
     * overlap (read and set on the main thread, so they can't interleave with a
     * user-initiated op), and `syncing` deliberately does NOT defer the auto-lock (see the
     * init collector): a mid-sync lock closes the engine under us, which the catch below
     * treats as an expected teardown, not a user-facing error. Transient network failures
     * stay silent (this runs unattended); anything else (rev regression, denied writes)
     * surfaces like a manual sync.
     */
    fun backgroundSync() {
        val current = VaultSession.get() ?: return
        if (_ui.value.busy || _ui.value.importBusy || _ui.value.syncing) return
        _ui.value = _ui.value.copy(syncing = true)
        // §4.2: the poll rides the LIVE session's api, whose origin is the baseUrl the session
        // was unlocked against — unchanged for the session's lifetime today (the ServerField
        // only renders signed-out; the switch flow tears the session down first).
        val originKey = store.currentOriginKey()
        val tag = probeFence.tag(originKey) // A12 (row 80): tagged before the await
        viewModelScope.launch {
            // N2 §3/B4: deliberately NO onFailure — the poll must never flip policyFetchFailed
            // (that flag belongs to the enroll-feeding fetches; the last-known policy stays
            // live here for the offline gates). Success still clears it via applyPolicy.
            runCatching { current.api.clientPolicy() }.onSuccess { p ->
                // Spec 02 §8 / spec 01 §8.1: a forbidding policy is enforced on every successful fetch,
                // this poll included. The session keeps running, on a cache whose file goes at its close.
                if (applyPolicy(p, tag) && !p.offlineCacheAllowed) purgeOfflineData(originKey, current.account.userId)
            }
            try {
                syncNow(current.engine)
                if (VaultSession.get() !== current) { // locked/rebound mid-sync — publish nothing stale
                    _ui.value = _ui.value.copy(syncing = false)
                    return@launch
                }
                _ui.value = _ui.value.copy(items = current.engine.items(), needsUpdateCount = current.engine.needsUpdateCount(), syncing = false)
                refreshLifecycle() // a background pull may have delivered notices/offers
            } catch (t: Throwable) {
                // A8: the 5-min foreground poll is the MOST FREQUENT server contact, so a
                // minVersion pin is most likely to surface here first — a 426 must raise the
                // blocking upgrade screen, never get swallowed into the silent background slot
                // below (its whole point is that transient poll failures stay quiet).
                if (t is UpgradeRequiredException) {
                    _ui.value = _ui.value.copy(syncing = false, upgradeRequired = UPGRADE_REQUIRED_MSG)
                    return@launch
                }
                // Locked/rebound mid-sync (auto-lock is NOT deferred for `syncing`): the
                // engine was closed under us — expected teardown, swallow it. #23: what DOES
                // surface (rev regression, denied writes) maps through the sync canon —
                // never `t.message`. IO stays silent here (unattended poll), so forSyncError's
                // SYNC_OFFLINE branch is deliberately unreachable on this path.
                val torn = VaultSession.get() !== current
                _ui.value = _ui.value.copy(syncing = false, error = if (t is IOException || torn) _ui.value.error else HouseholdCopy.forSyncError(t))
                if (!torn) refreshLifecycle() // even a denied/park cycle leaves notices to show
            }
        }
    }

    /** ON_RESUME hook: enforce the idle window FIRST, then catch up if still unlocked. */
    fun onForeground() {
        checkIdleLock()
        backgroundSync()
    }

    // ---- CSV import (spec 06 + universal importer, design 2026-07-11) ----

    // S2: the parsed file, retained ONLY while the preview is open — importSetVault
    // re-plans from it against another vault's projections. Plaintext (exactly like
    // importPlan.items, which outlives it anyway); dropped in importDismiss. Not in
    // UiState: nothing composes off it.
    private var importParsed: CsvImport.Parsed? = null

    /** Open the universal import sheet (the step BEFORE the system file picker). */
    fun importBegin() { _ui.value = _ui.value.copy(importSourceSheet = true) }

    /** "Choose file…" tapped; the UI launches the system file picker. The sheet closes
     *  FIRST, so a bad pick's error dialog renders context-free — which is why
     *  friendlyImport's unrecognized_header copy stays self-contained (A-androidError). */
    fun importChooseFile() { _ui.value = _ui.value.copy(importSourceSheet = false) }

    fun importSheetDismiss() { _ui.value = _ui.value.copy(importSourceSheet = false) }

    /**
     * Parse + plan a browser/manager CSV entirely on-device (no upload). [bytes] is read by
     * the UI. The plan is VAULT-AWARE (F75): `existing` = the personal vault's light
     * projections from the engine's working set, built by the core-owned builder (A8 —
     * never raw item lists mapped at the call site). If the working set is locked or the
     * personal vault isn't hydrated/synced yet, REFUSE with honest copy — never plan
     * against an empty `existing` (that would silently disable the dedupe).
     */
    fun importParse(bytes: ByteArray) {
        try {
            // The pre-flight runs INSIDE the catch: vaultInfos() is a live DB read, and a
            // binder-thread autofill hard-lock can close the cache between the null-check
            // and the query — outside the try that's an uncaught main-thread crash.
            val acct = account
            val eng = engine
            if (acct == null || eng == null || eng.vaultInfos().none { it.vaultId == acct.personalVaultId }) {
                importReject("Couldn’t check your vault for items you already have — unlock and sync first, then try the import again.")
                return
            }
            val parsed = CsvImport.parse(bytes)
            // S2: default destination = personal; ONE variable feeds the projections here
            // and (as importVaultId, set in the same copy) the eventual importAll.
            val dest = acct.personalVaultId
            importParsed = parsed
            _ui.value = _ui.value.copy(
                importFormat = parsed.format,
                importPlan = CsvImport.plan(parsed, eng.importProjections(dest)) { acct.newItemId() },
                importVaultId = dest,
                // A10 LastPass mangle heuristic: multiple HTML-entity hits across values.
                importMangleNote = if (looksHtmlMangled(parsed))
                    "This file looks HTML-mangled — re-export via Advanced → Export and choose the file download." else null,
                importRowOrdinals = CsvImport.rowOrdinalsByLine(bytes), // A9, same reader as parse
                importReport = null, importError = null, importProgress = null, importBusy = false, importDone = false,
            )
        } catch (e: CsvImport.ImportException) {
            _ui.value = _ui.value.copy(importError = friendlyImport(e.code), importPlan = null, importDone = false)
        } catch (t: Throwable) {
            // #23: the bytes never left the device — forImportError says "couldn't read that
            // file", never network copy and never the exception's own message.
            _ui.value = _ui.value.copy(importError = HouseholdCopy.forImportError(t), importPlan = null, importDone = false)
        }
    }

    /** Reject a file without parsing (e.g. the UI's bounded read hit the size cap). */
    fun importReject(message: String) {
        _ui.value = _ui.value.copy(importError = message, importPlan = null, importDone = false)
    }

    /**
     * S2: switch the import's destination vault — RE-PLANS the parsed file against that
     * vault's projections (the F75 dedupe is per-vault; a plan fingerprinted against one
     * vault must never commit into another). The fresh plan and importVaultId land in ONE
     * copy(), so importConfirm's single snapshot can never pair them mismatched.
     * importBusy covers the re-plan: Confirm disables and a second tap here no-ops.
     */
    fun importSetVault(vaultId: String) {
        val acct = account
        val eng = engine
        val parsed = importParsed
        if (acct == null || eng == null || parsed == null) return
        // Web importLocked parity: after an import ATTEMPT (error = partial, done = landed)
        // a re-plan would mint new ids — breaking Retry's idempotent replay and duplicating
        // the already-landed rows into the new destination. Only Retry or Dismiss remain.
        val st = _ui.value
        if (st.importBusy || st.importError != null || st.importDone || vaultId == st.importVaultId) return
        // Refuse-not-degrade (A8), now gating the CHOSEN vault: the picker only offers
        // held vaults, but a sync-time removal can race the tap — never re-plan against
        // a vault we no longer hold (it would plan as if the vault were empty).
        if (eng.vaultInfos().none { it.vaultId == vaultId }) {
            importReject("That vault isn’t available anymore — sync and try the import again.")
            return
        }
        _ui.value = _ui.value.copy(importBusy = true, importError = null)
        viewModelScope.launch {
            try {
                val plan = withContext(Dispatchers.Default) {
                    CsvImport.plan(parsed, eng.importProjections(vaultId)) { acct.newItemId() }
                }
                _ui.value = _ui.value.copy(importPlan = plan, importVaultId = vaultId, importBusy = false, importProgress = null)
            } catch (t: Throwable) {
                // plan/vault left unchanged — still a matched pair, so Confirm stays safe.
                // #23: a local re-plan failure is a read failure, never raw exception text.
                _ui.value = _ui.value.copy(importBusy = false, importError = HouseholdCopy.forImportError(t))
            }
        }
    }

    /**
     * Encrypt-and-push the planned items. Reuses plan.items on every call so a mid-import
     * failure is fixed with Retry (idempotent replay of the same itemIds), NOT a re-parse.
     */
    fun importConfirm() {
        // S2: plan + destination from ONE snapshot — they were set together, and reading
        // them together is what keeps the F75 invariant (never re-read the picker).
        val snap = _ui.value
        if (snap.importBusy) return // state-level: the button's enabled flag lags a frame behind a re-plan
        val plan = snap.importPlan ?: return
        val dest = snap.importVaultId
        _ui.value = _ui.value.copy(importBusy = true, importError = null, importRetryable = true, importProgress = 0 to plan.items.size)
        viewModelScope.launch {
            try {
                // Audit H10: bounded per pushed batch, so importBusy (which defers the idle lock) has an
                // end. A timeout is an IOException → the retryable branch: the same plan replays idempotently.
                runBounded(BoundedOps.importMs(plan.items.size)) {
                    engine!!.importAll(plan.items, onProgress = { done, total -> _ui.value = _ui.value.copy(importProgress = done to total) }, vaultId = dest)
                }
                // The destination can be deleted INTO GRACE mid-import: denials park (F21) and
                // importAll returns normally — success copy telling the user to delete the CSV
                // would then be a lie. A held/gone destination is not a success.
                if (dest != null && engine?.vaultInfos()?.none { it.vaultId == dest } == true) {
                    _ui.value = _ui.value.copy(importBusy = false, importError = "The destination vault was removed while importing — the rows are parked and will land only if it is restored. KEEP the CSV file.")
                    return@launch
                }
                _ui.value = _ui.value.copy(importBusy = false, importDone = true, importReport = plan.report, items = engine?.items() ?: emptyList())
            } catch (t: Throwable) {
                // A8: a 426 mid-import is not a per-import error — this build is too old for the
                // server's pin, so every replay of this push is refused identically. The blocking
                // upgrade screen owns it (op()/backgroundSync parity); the old catch-all swallowed
                // it into a Retry prompt instead, the exact ux-error--1 defect.
                if (t is UpgradeRequiredException) {
                    _ui.value = _ui.value.copy(importBusy = false, upgradeRequired = UPGRADE_REQUIRED_MSG)
                    return@launch
                }
                _ui.value = _ui.value.copy(
                    importBusy = false,
                    importError = importPushError(t),
                    importRetryable = importPushRetryable(t),
                )
            }
        }
    }

    fun importDismiss() {
        importParsed = null
        _ui.value = _ui.value.copy(
            importPlan = null, importFormat = null, importReport = null, importError = null,
            importRetryable = true, importProgress = null, importBusy = false, importDone = false,
            importVaultId = null, importSourceSheet = false, importMangleNote = null,
        )
    }

    private fun friendlyImport(code: String): String = when (code) {
        "too_large" -> "That file is larger than 10 MiB — far bigger than any real password export."
        "too_many_rows" -> "That file has more than 10,000 rows. Split it into smaller files and import each."
        // A-androidError (universal importer, design 2026-07-11): the sheet closes BEFORE the
        // SAF picker, so this dialog renders context-free — the recognized-source enumeration
        // must live in the message itself, never lean on the sheet's honest line being visible.
        "unrecognized_header" ->
            "This file isn't a recognized password export — andvari reads CSVs from Chrome and other Chromium browsers, Firefox, Bitwarden, 1Password 8 or newer, LastPass, and Safari. Make sure you exported a CSV (not JSON or a zip)."
        else -> "That file could not be read ($code)."
    }

    /** A10 heuristic: a LastPass export copied from the in-page text arrives HTML-escaped.
     *  Fires when MULTIPLE values contain an HTML entity. Never auto-decoded — info only. */
    private fun looksHtmlMangled(parsed: CsvImport.Parsed): Boolean {
        var hits = 0
        for (r in parsed.rows) {
            for (v in listOf(r.name, r.url, r.username, r.password, r.notes, r.totp ?: "")) {
                if (HTML_ENTITY.containsMatchIn(v) && ++hits >= 2) return true
            }
        }
        return false
    }

    private companion object {
        val HTML_ENTITY = Regex("""&(amp|lt|gt|quot|#\d+);""")
    }

    /** Seed-derived identity short code (spec 01 §5, 32 hex) — read out during sharing verification. */
    fun identityCode(): String? = account?.identityFingerprintShort()

    // ---- household verification + personal vault (security review 2026-10, root cause A §4, §7.2; A5) ----
    // Thin seams over the shared core (SyncEngine): no pin and no personal-vault decision is made here.

    /** A6 review MED-1: a pin is current only when a human confirmed it on THIS device; a synced one needs
     *  "verify again on this device" before it can skip the add-member check or auto-adopt a grant. */
    fun householdContactConfirmedHere(c: io.silencelen.andvari.core.client.Contact): Boolean = engine?.accountState?.isCurrent(c) == true

    /** The verified household members (pairwise pins, owner decision Q4). */
    fun householdContacts(): List<io.silencelen.andvari.core.client.Contact> = engine?.accountState?.contacts().orEmpty()

    /** Rollback / unreadable anomaly from the last account-state read (display once). */
    fun householdAnomaly(): io.silencelen.andvari.core.client.AccountStateSync.Anomaly? = engine?.accountState?.anomaly

    suspend fun refreshHousehold() {
        runCatching { engine?.accountState?.refresh() }
    }

    /** My identity QR payload over the seed-derived key. */
    fun identityQrPayload(): String? = engine?.identityQrPayload()

    suspend fun lookupHouseholdMember(email: String): io.silencelen.andvari.core.model.UserLookupResponse =
        requireNotNull(engine) { "locked" }.lookupMember(email)

    /** Pins ONLY when the typed 32 hex match the served key; null = mismatch, nothing pinned. [lookedUpEmail] (A11, q00)
     *  is the address the human typed to find them, recorded on the pin for the add-member identity check. */
    suspend fun verifyHouseholdMember(served: io.silencelen.andvari.core.model.UserLookupResponse, typed: String, lookedUpEmail: String? = null): io.silencelen.andvari.core.client.Contact? =
        requireNotNull(engine) { "locked" }.verifyMemberTyped(served, typed, lookedUpEmail)

    suspend fun unpinHouseholdMember(userId: String) {
        requireNotNull(engine) { "locked" }.unpinMember(userId)
    }

    fun personalStatus(): Account.PersonalStatus? = account?.personalStatus

    fun personalVaultChoices(): List<io.silencelen.andvari.core.client.PersonalVaultMigration.Candidate>? = engine?.personalVaultChoices

    fun personalRedesignationChoices(): List<io.silencelen.andvari.core.client.VaultInfo> = engine?.redesignationChoices().orEmpty()

    fun personalVaultId(): String = account?.personalVaultId.orEmpty()

    // A5b (M-2): every designation is propose -> confirm. Proposing mints nothing; only the confirmation the
    // human gave after reading the vault's name and co-holders does.
    fun personalChoiceInfo(vaultId: String): io.silencelen.andvari.core.client.PersonalChoiceInfo? = engine?.personalChoiceInfo(vaultId)

    suspend fun refreshPersonalChoiceDetails(vaultIds: Collection<String>) {
        engine?.refreshPersonalChoiceDetails(vaultIds)
    }

    suspend fun proposePersonalVault(vaultId: String): io.silencelen.andvari.core.client.PersonalVaultProposal =
        requireNotNull(engine) { "locked" }.proposePersonalVault(vaultId)

    fun cancelPersonalProposal() { engine?.cancelPersonalProposal() }

    /** The §8.5 answer, confirmed (first designation; no reauth needed while no wrap is stored). */
    suspend fun confirmPersonalVault(proposal: io.silencelen.andvari.core.client.PersonalVaultProposal) {
        requireNotNull(engine) { "locked" }.confirmPersonalVault(proposal, null)
    }

    /** Settings re-designation (Q9), confirmed: replaces the stored wrap with a fresh master-password reauth. */
    suspend fun redesignatePersonalVault(proposal: io.silencelen.andvari.core.client.PersonalVaultProposal, password: String) {
        requireNotNull(engine) { "locked" }.redesignatePersonalVault(proposal, password)
    }

    fun personalChange(): io.silencelen.andvari.core.client.PersonalChange? = engine?.personalChange()

    // ---- grant re-issue authority (security review 2026-10, root cause A, branch A6b) ----

    /** The server reports this account as [vaultId]'s owner but this account has no evidence of it ("You own <vault>?"). */
    fun ownershipNeedsConfirmation(vaultId: String): Boolean = engine?.ownershipNeedsConfirmation(vaultId) == true

    /** "You own <vault>?" step 1 (A6b review MEDIUM-1): load what the dialog shows (server-reported owner, transfer,
     *  co-holders; this device's member provenance). Mints nothing. */
    suspend fun describeVaultOwnership(vaultId: String): io.silencelen.andvari.core.client.OwnershipClaim =
        requireNotNull(engine) { "locked" }.describeOwnership(vaultId)

    fun cancelOwnershipClaim() { engine?.cancelOwnershipClaim() }

    /** Step 2: confirmed with a fresh master-password reauth (checked on this device) and, for a vault received as a
     *  member, the explicit "This vault's owner transferred it to me". */
    suspend fun confirmVaultOwnership(claim: io.silencelen.andvari.core.client.OwnershipClaim, password: String, transferredToMe: Boolean) {
        requireNotNull(engine) { "locked" }.confirmOwnership(claim, password, transferredToMe)
    }

    /** The "Legacy grants" list for an owned vault (server-listed; each row needs the owner's confirmation). */
    suspend fun loadLegacyGrants(vaultId: String): List<io.silencelen.andvari.core.client.LegacyGrantRow> =
        requireNotNull(engine) { "locked" }.loadLegacyGrants(vaultId)

    fun legacyGrantRows(vaultId: String): List<io.silencelen.andvari.core.client.LegacyGrantRow> = engine?.legacyGrantRows(vaultId).orEmpty()

    /** The owner confirmed "Re-share <vault> with <member>?" on [row]: only now is the grant signed. */
    suspend fun confirmReissue(row: io.silencelen.andvari.core.client.LegacyGrantRow) {
        requireNotNull(engine) { "locked" }.confirmReissue(row)
    }

    fun acceptPersonalChange() {
        requireNotNull(engine) { "locked" }.acceptPersonalChange()
    }

    /** A5b review LOW-1 (closed in A6): load the NEW vault's co-holders; "Use new" is offered only after this
     *  succeeds (and the engine refuses the switch otherwise). */
    suspend fun describePersonalChange(): io.silencelen.andvari.core.client.PersonalChangeDetails =
        requireNotNull(engine) { "locked" }.describePersonalChange()

    // ---- signed grants (security review 2026-10, root cause A §1.6, §8.2; branch A6) ----
    // Thin seams over core SyncEngine: no key is adopted and no self-wrap is minted here.

    /** §1.6 invitations from someone not verified on this device (the vault is not adopted). */
    fun pendingInvitations(): List<io.silencelen.andvari.core.client.PendingInvitation> = engine?.pendingInvitations().orEmpty()

    /** Who the SERVER says sent [inv] (untrusted until the human compares codes). */
    suspend fun invitationSender(inv: io.silencelen.andvari.core.client.PendingInvitation): io.silencelen.andvari.core.model.UserLookupResponse =
        requireNotNull(engine) { "locked" }.invitationSender(inv)

    /** Verify the sender (their 32 hex, typed from THEIR screen), then re-run the grant check. */
    suspend fun acceptInvitation(inv: io.silencelen.andvari.core.client.PendingInvitation, typed: String): Boolean =
        requireNotNull(engine) { "locked" }.acceptInvitation(inv, typed)

    fun declineInvitation(inv: io.silencelen.andvari.core.client.PendingInvitation) {
        engine?.declineInvitation(inv)
    }

    /** §8.2 "Review your shared vaults": readable only through a legacy grant nobody vouched for yet. */
    fun legacyReviewVaults(): List<io.silencelen.andvari.core.client.LegacyVaultReview> = engine?.legacyReviewVaults().orEmpty()

    /** The owner the server reports for [vaultId] (labelled as server-reported). Null when unavailable. */
    suspend fun reportedOwner(vaultId: String): io.silencelen.andvari.core.client.CoHolder? =
        runCatching { engine?.reportedOwner(vaultId) }.getOrNull()

    /** Q7 "Accept" (trust on first use): this device vouches for the legacy key and posts the self-wrap. */
    suspend fun acceptLegacyVault(vaultId: String) {
        requireNotNull(engine) { "locked" }.acceptLegacyVault(vaultId)
    }

    /** What tells [vaultId] from another vault of the same name (item count, dates, id tail), from this device's copy. */
    fun vaultFacts(vaultId: String): String = engine?.let { io.silencelen.andvari.core.client.PersonalVaultCopy.facts(it, vaultId) }.orEmpty()

    /** A vault's display name for the personal-vault notices. */
    fun vaultDisplayName(vaultId: String): String =
        engine?.vaultInfos()?.firstOrNull { it.vaultId == vaultId }?.name ?: engine?.personalChoiceInfo(vaultId)?.name ?: "another vault"

    /** Seed-derived identity FULL fingerprint (spec 01 §5, 64 hex) — printed on the recovery sheet
     *  (spec 04 §6) beside the short form as the recovery CLI's identity anchor. */
    fun identityCodeFull(): String? = account?.identityFingerprintFull()

    /** Mint the ref for a newly picked file: random id + random per-file key (never logged). */
    fun newAttachmentRef(name: String, size: Long): AttachmentRef? = account?.let {
        AttachmentRef(id = it.newItemId(), name = name, size = size, fileKey = Bytes.toB64(it.newFileKey()))
    }

    /** Download + decrypt [ref], hand the plaintext straight to [write] (no cache, no log), then wipe it. */
    fun saveAttachmentTo(ref: AttachmentRef, write: (ByteArray) -> Unit) {
        _ui.value = _ui.value.copy(busy = true, error = null, notice = null)
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val plain = runBounded(BoundedOps.attachmentMs(ref.size)) { engine!!.downloadAttachment(ref) } // H10
                    try { write(plain) } finally { plain.fill(0) }
                }
                _ui.value = _ui.value.copy(busy = false, notice = "Saved ${io.silencelen.andvari.core.app.AttachmentRules.safeFileName(ref.name)}")
            } catch (t: Throwable) {
                fail(t)
            }
        }
    }

    // ---- export & backup (spec 07) ----

    /**
     * "Back up vault…" step 1: sync first (spec 07 — clients MUST sync before
     * snapshotting; offline → proceed with a "vault as of last sync <time>" note), then
     * open the preflight dialog. Runs under [UiState.busy], which the 1 s idle-check
     * defers on (checkIdleLock) — the auto-lock cannot yank the engine mid-flow.
     */
    fun backupBegin() {
        val e = engine ?: return
        _ui.value = _ui.value.copy(busy = true, error = null, notice = null)
        viewModelScope.launch {
            val offline = try {
                // H10: bounded — this sync runs under busy; a stall reads as offline (IOException, below).
                runBounded(BoundedOps.FLAT_MS) { syncNow(e) }; false
            } catch (t: IOException) {
                true // offline is fine — export the cached snapshot, visibly dated
            } catch (t: Throwable) {
                fail(t); return@launch // rev regression / denied writes: surface, don't export
            }
            val current = VaultSession.get() ?: run { _ui.value = _ui.value.copy(busy = false); return@launch }
            _ui.value = _ui.value.copy(
                busy = false,
                items = current.engine.items(),
                backupPreflight = BackupPreflight(ExportPlanner.vaultLines(current.engine, current.account), offlineNote(offline)),
            )
        }
    }

    fun backupDismiss() { _ui.value = _ui.value.copy(backupPreflight = null) }
    fun backupResultDismiss() { _ui.value = _ui.value.copy(backupResult = null) }

    // Pending backup request across the SAF round-trip. Lives HERE (not `remember`) so a
    // configuration change while the picker is foreground doesn't drop it — see
    // [BackupRequest]. Cleared on lock()/signOut(): a stash must never survive into a
    // different (re)unlock — its vault ids and passphrase belong to the session that
    // created it.
    private var pendingBackupRequest: BackupRequest? = null

    /** Preflight confirmed; hold the request until the SAF picker returns. */
    fun backupRequestStash(req: BackupRequest) { pendingBackupRequest = req }

    /** Consume (and clear) the pending request when the SAF picker returns. */
    fun backupRequestTake(): BackupRequest? = pendingBackupRequest.also { pendingBackupRequest = null }

    /**
     * The SAF picker returned a destination but the request is gone — process death while
     * the picker was foreground (the passphrase is deliberately never saved to SavedState,
     * so this cannot resume), or a lock/sign-out cleared the stash. Discard the created
     * document (best-effort, empty-only — see MainActivity.discardExportDoc) and explain;
     * never leave a silent 0-byte file.
     */
    fun backupRequestMissing(discard: () -> Unit) {
        runCatching { discard() }
        _ui.value = _ui.value.copy(
            busy = false,
            error = "That backup was interrupted (the app restarted or locked) — nothing was saved. Please start the backup again.",
        )
    }

    /** Live §2.5 attachment plan for the preflight dialog's current vault selection
     *  (pure in-memory reads — cheap enough for recomposition). */
    fun attachmentPlan(selected: Set<String>): AttachmentPlan {
        val current = VaultSession.get() ?: return AttachmentPlan(emptyList(), 0L, emptyList())
        val order = _ui.value.backupPreflight?.vaults?.map { it.vaultId }?.filter { it in selected }
            ?: return AttachmentPlan(emptyList(), 0L, emptyList())
        return ExportPlanner.planAttachments(ExportPlanner.orderedItems(current.engine, order))
    }

    /**
     * "Back up vault…" step 2: build → verify → hand bytes to [write] (the SAF stream)
     * → re-read via [readBack] and verify the ON-DISK bytes, all off the UI thread.
     * [discard] removes the destination on failure, but ONLY what this run may own:
     * it receives writeBegan=true iff [write] started (destination opened/truncated) —
     * a failure before that must not delete a pre-existing document the user chose to
     * overwrite (spec 07 §2.6 forbids a partial file, not a preserved old one).
     * Success records lastExportAt locally (never server-side) and counts as user
     * activity for the auto-lock.
     */
    fun backupRun(
        selectedVaults: Set<String>,
        includeAttachments: Boolean,
        passphrase: String,
        write: (ByteArray) -> Unit,
        readBack: () -> ByteArray?,
        discard: (writeBegan: Boolean) -> Unit,
    ) {
        val current = VaultSession.get() ?: run {
            // The idle auto-lock can expire while the user is in the SAF picker: the
            // picker is another app, so no dispatch*Event reaches MainActivity and the
            // 1 s ticker keeps counting (the export hasn't set busy yet). Treat it as a
            // cleanly ABORTED export — nothing was written, so remove the just-created
            // document (empty-only guard inside discard) and say so. Never the old
            // silent return that left a 0-byte file behind. Deliberately NOT fixed by
            // suppressing the idle lock across the picker round-trip: the user is in
            // another app for an unbounded time, and holding keys unlocked past the
            // policy window there would defeat spec 01 §8.
            runCatching { discard(false) }
            _ui.value = _ui.value.copy(
                busy = false, backupPreflight = null,
                error = "The vault locked while choosing where to save — nothing was exported.",
            )
            return
        }
        _ui.value = _ui.value.copy(busy = true, error = null, backupPreflight = null)
        viewModelScope.launch {
            var writeBegan = false
            try {
                val result = withContext(Dispatchers.IO) {
                    buildAndWriteBackup(
                        current, selectedVaults, includeAttachments, passphrase,
                        write = { bytes -> writeBegan = true; write(bytes) },
                        readBack = readBack,
                    )
                }
                store.lastExportAt = System.currentTimeMillis()
                VaultSession.touch() // export counts as user activity (spec 07 §2.6 / 01 §8)
                _ui.value = _ui.value.copy(busy = false, backupResult = result, lastExportAt = store.lastExportAt)
            } catch (t: Throwable) {
                // Failure BEFORE write began (build/fetch/in-memory verify threw): the
                // destination was never touched — discard(false) deletes it only if it
                // is a fresh empty doc, never a pre-existing backup. Failure DURING/
                // AFTER write: content is partial or failed on-disk verification —
                // delete it (§2.6). The success path above never reaches here, so a
                // completed backup is never discarded.
                runCatching { discard(writeBegan) }
                fail(t, ::exportError)
            }
        }
    }

    private suspend fun buildAndWriteBackup(
        current: VaultSession.Unlocked,
        selectedVaults: Set<String>,
        includeAttachments: Boolean,
        passphrase: String,
        write: (ByteArray) -> Unit,
        readBack: () -> ByteArray?,
    ): BackupResult {
        val account = current.account
        val engine = current.engine
        val crypto = account.cryptoProvider()

        // Snapshot every input up front (cheap in-memory reads): a concurrent manual lock
        // can close the engine's cache underneath a long build, and reads-then-crypto keeps
        // that window to "attachment downloads fail → named skips", never a torn payload.
        val allLines = ExportPlanner.vaultLines(engine, account)
        val lines = allLines.filter { it.vaultId in selectedVaults }
        val items = ExportPlanner.orderedItems(engine, lines.map { it.vaultId })
        // Enumerate undecryptable envelopes (missing VK / newer formatVersion) — but not
        // those of a VK-held vault the user explicitly deselected.
        val deselected = allLines.map { it.vaultId }.toSet() - selectedVaults
        val undecryptable = ExportPlanner.undecryptable(engine).filter { it.vaultId !in deselected }
        val formatVersions = engine.envelopes().associate { it.itemId to it.formatVersion }

        // §2.5: fetch each opted-in attachment plaintext one at a time through the normal
        // client path; ONE retry, then skip BY NAME — never silently, never fatal. The
        // buffers are held until Backup.build consumes (and zeroes) them; the 64 MiB
        // total-plaintext cap keeps the whole set far below the Android heap.
        val plan = if (includeAttachments) ExportPlanner.planAttachments(items) else AttachmentPlan(emptyList(), 0L, emptyList())
        val fetched = ArrayList<Pair<PlannedAttachment, ByteArray>>()
        val fetchFailed = ArrayList<String>()
        for (p in plan.included) {
            var bytes: ByteArray? = null
            for (attempt in 0 until 2) {
                // H10: under busy, so bounded per attachment; a timeout falls into the skip-by-name path below.
                bytes = runCatching { runBounded(BoundedOps.attachmentMs(p.ref.size)) { current.engine.downloadAttachment(p.ref) } }.getOrNull()
                if (bytes != null) break
            }
            if (bytes == null) fetchFailed.add(p.ref.name) else fetched.add(p to bytes)
        }

        try {
            // Manifest fileKeys are FRESH per-section keys (spec 07 §2.4); the docs keep
            // their original server-blob fileKeys verbatim inside the payload.
            val freshKeys = fetched.map { account.newFileKey() }
            val manifest = fetched.mapIndexed { i, (p, bytes) ->
                BackupAttachmentEntry(
                    section = i + 1, attachmentId = p.ref.id, itemId = p.item.itemId,
                    name = p.ref.name, size = bytes.size.toLong(), fileKey = Bytes.toB64(freshKeys[i]),
                )
            }
            val payload = BackupPayload(
                exportedAt = System.currentTimeMillis(), // call-site clock; core takes it as data
                origin = store.baseUrl,
                userId = account.userId,
                identityFingerprint = account.identityFingerprintShort(),
                vaults = lines.map { BackupVault(it.vaultId, it.type, it.name, it.role) },
                items = items.map { BackupItem(it.itemId, it.vaultId, formatVersions[it.itemId] ?: 1, it.updatedAt, it.doc) },
                attachments = manifest,
                skipped = BackupSkipped(undecryptable, plan.overCap, fetchFailed),
            )

            // spec 01 §1 production KDF params (live policy when known), clamped to the
            // §2.2 open() ceilings so the file we produce is always re-openable.
            val policyParams = _ui.value.policy?.kdfParams ?: KdfParams.DEFAULT
            val kdfParams =
                if (policyParams.ops <= Backup.MAX_KDF_OPS && policyParams.memBytes <= Backup.MAX_KDF_MEM_BYTES) policyParams
                else KdfParams.DEFAULT

            // Build to an in-memory buffer, verify, THEN stream to the destination (spec
            // 07 §2.6 write-discipline: verify before declaring success, and a failure
            // must never leave a partial file). In-memory is deliberate: the §2.5 64 MiB
            // attachment-plaintext cap + items keeps the whole container comfortably
            // below the heap on any supported device, and it lets us verify the EXACT
            // bytes we are about to persist before the SAF document sees a single one.
            val out = java.io.ByteArrayOutputStream()
            val sections = fetched.mapIndexed { i, (_, bytes) -> Backup.AttachmentSection(freshKeys[i]) { bytes } }
            Backup.build(
                crypto = crypto, passphrase = passphrase,
                fileId = account.newItemId(), kdfSalt = crypto.randomBytes(KdfParams.SALT_BYTES),
                kdfParams = kdfParams, payload = payload, attachments = sections,
            ) { out.write(it) }
            val file = out.toByteArray()

            // Verify from the produced bytes: re-open section 0 under the same passphrase
            // and decrypt every attachment section's final tag — single pass (§2.6).
            val opened = Backup.open(crypto, passphrase, file)
            if (opened.payload != payload) throw IllegalStateException("backup verification failed — the written payload does not round-trip")
            for (entry in opened.payload.attachments) {
                val plain = opened.readAttachment(entry)
                val ok = plain.size.toLong() == entry.size
                plain.fill(0)
                if (!ok) throw IllegalStateException("backup verification failed — attachment \"${entry.name}\" does not round-trip")
            }

            write(file)

            // §2.6 strongest form: verify the ON-DISK bytes, not just our buffer. Re-read
            // the document and require byte-equality with the container we just verified
            // via Backup.open — equality transfers that verification to the persisted
            // bytes without re-running the Argon2id KDF. This is also the safety net for
            // providers that ignore/reject the "wt" truncate mode (stale trailing bytes
            // from a longer pre-existing file fail this check; readBack returns null when
            // the on-disk doc exceeds the spec §2.2 256 MiB cap, which also fails it).
            // Cost: one extra read of ≤ ~70 MiB ciphertext (§2.5 cap) — cheap next to the
            // KDF we already ran for the verify-open.
            val onDisk = readBack()
            if (onDisk == null || !onDisk.contentEquals(file)) {
                throw IllegalStateException("backup verification failed — the saved file does not match the verified backup")
            }
            return BackupResult(items.size, lines.size, manifest.size, plan.overCap, fetchFailed)
        } finally {
            // Backup.build zeroes each plaintext it consumed; a throw before/during build
            // leaves stragglers — zero them all (idempotent).
            fetched.forEach { it.second.fill(0) }
        }
    }

    /** "Export for another password manager…" step 1: sync (same offline posture as the
     *  backup), then the warning-gated preflight — by NAME, never counts (spec 07 §1). */
    fun csvBegin() {
        val e = engine ?: return
        _ui.value = _ui.value.copy(busy = true, error = null, notice = null)
        viewModelScope.launch {
            val offline = try {
                runBounded(BoundedOps.FLAT_MS) { syncNow(e) }; false // H10, as backupBegin
            } catch (t: IOException) {
                true
            } catch (t: Throwable) {
                fail(t); return@launch
            }
            val current = VaultSession.get() ?: run { _ui.value = _ui.value.copy(busy = false); return@launch }
            // H23: every VK-held vault is listed and opted in by default (the backup preflight's
            // rule) — a member exporting "for another password manager" sees which household
            // vaults the plaintext file spans and can leave the shared ones out.
            val vaults = ExportPlanner.vaultLines(current.engine, current.account)
            val selected = vaults.map { it.vaultId }.toSet()
            _ui.value = _ui.value.copy(
                busy = false,
                items = current.engine.items(),
                csvVaults = vaults,
                csvSelectedVaults = selected,
                csvPreflight = csvPreflightFor(current, selected, offlineNote(offline)),
            )
        }
    }

    /** H23: the preflight for a vault selection — counts and named skips over exactly the docs
     *  [csvRun] will write for it (web recomputes `preflight` on every toggle the same way). */
    private fun csvPreflightFor(current: VaultSession.Unlocked, selected: Set<String>, offlineNote: String?): CsvPreflight {
        val docs = orderedDocs(current, selected)
        return CsvPreflight(ExportCsv.warnings(docs), docs.count { it.type == "login" }, offlineNote)
    }

    /** H23: opt a shared vault in or out of the CSV. The personal vault always exports
     *  ([ExportVault.type] "personal" rows carry no toggle), so it is never removed here. */
    fun csvToggleVault(vaultId: String) {
        val u = _ui.value
        val pre = u.csvPreflight ?: return
        if (u.csvVaults.firstOrNull { it.vaultId == vaultId }?.type == "personal") return
        val current = VaultSession.get() ?: return
        val selected = if (vaultId in u.csvSelectedVaults) u.csvSelectedVaults - vaultId else u.csvSelectedVaults + vaultId
        _ui.value = u.copy(csvSelectedVaults = selected, csvPreflight = csvPreflightFor(current, selected, pre.offlineNote))
    }

    fun csvDismiss() { _ui.value = _ui.value.copy(csvPreflight = null, csvVaults = emptyList(), csvSelectedVaults = emptySet(), csvAcknowledged = null) }

    /** A14 review N3: the cells the user ticked the acknowledgement for, as the save picker opens. */
    fun csvAcknowledge(cells: List<ExportCsv.FormulaCell>?) { _ui.value = _ui.value.copy(csvAcknowledged = cells) }

    /** CSV step 2: write the spec 07 §1 bytes (UTF-8, no BOM) through [write], then
     *  verify the on-disk bytes via [readBack] (backstops providers that ignore the
     *  "wt" truncate mode — a stale tail from a longer pre-existing file must fail
     *  here, not surface as garbage rows in another manager's import). [discard]
     *  follows the same writeBegan discipline as [backupRun]: never delete a
     *  pre-existing document this run hasn't touched. */
    fun csvRun(write: (ByteArray) -> Unit, readBack: () -> ByteArray?, discard: (writeBegan: Boolean) -> Unit) {
        val current = VaultSession.get() ?: run {
            // Same lock-during-SAF-picker abort as backupRun: discard the just-created
            // (empty-only) document and surface the abort — never a silent 0-byte file.
            runCatching { discard(false) }
            _ui.value = _ui.value.copy(
                busy = false, csvPreflight = null, csvVaults = emptyList(), csvSelectedVaults = emptySet(), csvAcknowledged = null,
                error = "The vault locked while choosing where to save — nothing was exported.",
            )
            return
        }
        // H23: the selection the preflight was confirmed with — read BEFORE the state is cleared.
        // It lives in UiState, not Compose `remember`, for the same reason BackupRequest does: a
        // configuration change while the SAF picker is up must not drop it.
        val selected = _ui.value.csvSelectedVaults
        // A14 review N3: the cells the tick was given for — re-checked below against the docs written.
        val acknowledged = _ui.value.csvAcknowledged
        val vaults = _ui.value.csvVaults
        val offline = _ui.value.csvPreflight?.offlineNote
        _ui.value = _ui.value.copy(busy = true, error = null, csvPreflight = null, csvVaults = emptyList(), csvSelectedVaults = emptySet(), csvAcknowledged = null)
        viewModelScope.launch {
            var writeBegan = false
            try {
                val outcome = withContext(Dispatchers.IO) {
                    val docs = orderedDocs(current, selected)
                    // The RESUMED sync loop can land while the SAF picker is up: the cells are recomputed
                    // from exactly these docs, and a mismatch writes nothing.
                    when (val gated = ExportCsv.gatedWrite(docs, acknowledged)) {
                        is ExportCsv.GatedWrite.NeedsAcknowledgement -> gated
                        is ExportCsv.GatedWrite.Ready -> {
                            val bytes = gated.csv.encodeToByteArray()
                            try {
                                writeBegan = true
                                write(bytes)
                                val onDisk = readBack()
                                val ok = onDisk != null && onDisk.contentEquals(bytes)
                                onDisk?.fill(0) // plaintext passwords — wipe the read-back copy too
                                if (!ok) throw IllegalStateException("export verification failed — the saved file does not match what was written")
                            } finally {
                                bytes.fill(0) // plaintext passwords — wipe our copy
                            }
                            gated
                        }
                    }
                }
                when (outcome) {
                    is ExportCsv.GatedWrite.NeedsAcknowledgement -> {
                        // Nothing was written: drop the empty document the picker created, and show the
                        // dialog again for the same selection with the new list and an empty tick.
                        runCatching { discard(false) }
                        _ui.value = _ui.value.copy(
                            busy = false,
                            csvVaults = vaults,
                            csvSelectedVaults = selected,
                            csvPreflight = CsvPreflight(outcome.warnings, outcome.loginCount, offline, selection = selected, notice = CSV_CHANGED_NOTICE),
                        )
                        return@launch
                    }
                    is ExportCsv.GatedWrite.Ready -> {
                        VaultSession.touch()
                        _ui.value = _ui.value.copy(busy = false, notice = "Exported ${outcome.loginCount} logins. Delete the CSV once the other manager has imported it.")
                    }
                }
            } catch (t: Throwable) {
                runCatching { discard(writeBegan) }
                fail(t, ::exportError)
            }
        }
    }

    /** The docs of the SELECTED VK-held vaults in the pinned export order (vault order, then
     *  updatedAt) — H23: filtered by the preflight's opt-in set exactly as [buildAndWriteBackup]
     *  filters `allLines`, so a deselected shared vault's passwords never reach the CSV. */
    private fun orderedDocs(current: VaultSession.Unlocked, selected: Set<String>): List<ItemDoc> {
        val order = ExportPlanner.vaultLines(current.engine, current.account).filter { it.vaultId in selected }.map { it.vaultId }
        return ExportPlanner.orderedItems(current.engine, order).map { it.doc }
    }

    private fun offlineNote(offline: Boolean): String? {
        if (!offline) return null
        val at = store.lastSyncAt
        val stamp = if (at > 0) java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(at)) else "(unknown)"
        return "Offline — this exports the vault as of last sync $stamp."
    }

    /** F26: [reason] names WHY for the Unlock screen — [REASON_LOCKED] (manual, the default)
     *  or [REASON_IDLE] from the idle paths. Set fresh per lock event, never carried. */
    fun lock(reason: String = REASON_LOCKED) {
        // Close the engine (and its cache DB handle) but KEEP the file — the ciphertext
        // cache is retained on lock (spec 05 T3); a relaunch hydrates it.
        VaultSession.lock()
        pendingBackupRequest = null // a stashed export must not survive a lock (see stash docs)
        // §F.7: an interrupted reveal dies with the lock — zero the raw secret + its pieceId; the
        // §F.9 capture gate re-issues a fresh phrase at the next unlock (recoveryConfirmed is
        // still false server-side). The capture reauth proof is password-equivalent — dies too,
        // and so does any half-finished forgot-password attempt's material.
        zeroPendingRecovery()
        zeroPendingRecover()
        dropCaptureSign()
        closeEditor() // the editor session (and its picked plaintext bytes) dies with the lock
        importDismiss() // the parsed CSV + plan hold every password in the file — never outlive the lock
        moves.forget() // L5: an unfinished move is kept sealed for the next unlock, never in memory while locked
        movePickerMode = null
        movePickerItemId = null
        // Everything a dead session must stop showing lives in ONE place (see sessionCleared);
        // lock() adds only what is genuinely its own — where it lands.
        _ui.value = _ui.value.sessionCleared(reason).copy(screen = Screen.Unlock(store.load()?.email ?: ""))
        // Survey gap 6: the Unlock screen's quick-unlock flags are recomputed for the screen it lands on, not
        // carried from the session that just ended (a purge or a lapsed window may have changed them).
        refreshQuickUnlockState()
    }

    /** F26: [reason] is non-null only when a dead session FORCES a sign-out (no such caller
     *  exists today — the unlock-time 401 paths set [REASON_SESSION_ENDED] directly instead);
     *  both live call sites are USER-initiated (Unlock screen, upgrade-screen escape) and take
     *  the default — a deliberate sign-out needs no explanation line on Welcome. */
    fun signOut(reason: String? = null) {
        if (_ui.value.busy) return
        val session = store.load()
        val current = VaultSession.get()
        _ui.value = _ui.value.copy(busy = true, error = null)
        viewModelScope.launch {
            // Audit G03 → H33: the usage flush gets the awaited-logout treatment too — AWAIT it
            // (bounded) BEFORE the revocation. logout() revokes the very session the flush's
            // GET+PUT ride on, and VaultSession.lock()'s teardown flush below used to run against
            // that revoked pair: 401, dropped, and nothing re-armed (the catch is session-gated),
            // so the last debounce window of uses — the copy made right before "Sign out" — was
            // lost every time. The desktop is the sibling that had this right (DesktopState.signOut);
            // this is its exact shape and bound. lock()'s flush still runs afterwards, finds an
            // empty buffer, and only closes the transport.
            if (current != null) runCatching { withTimeoutOrNull(UsageRecorder.LOCK_FLUSH_TIMEOUT_MS) { UsageRecorder.flush() } }
            // AWAIT the server-side revocation (bounded) BEFORE tearing the session down.
            // The old fire-and-forget launch raced VaultSession.lock() → api.close(), which
            // cancelled the in-flight logout and left the refresh token valid for ~30 days.
            if (current != null) {
                runCatching { withTimeoutOrNull(5_000) { current.api.logout() } }
            } else if (session != null && session.accessToken.isNotEmpty()) {
                // LOCKED sign-out (the Unlock screen's "Sign out / use a different
                // account"): no live token-holder exists, but the persisted refresh token
                // is still valid server-side — store.clear() alone would leave it live for
                // ~30 days. Build a short-lived holder from the persisted session (same
                // shape as newApi(): updateTokens wired so any rotation persists) purely
                // to revoke it — at the session's OWN origin (A14, F8), never at whatever
                // the app dials now.
                val a = newApi(session.tokens(), origin = session.baseUrl)
                runCatching { withTimeoutOrNull(5_000) { a.logout() } }
                a.close()
            }
            // VaultSession.lock() closes the engine BEFORE we delete the DB (holders), then the api.
            VaultSession.lock()
            // A14 (F7): the apps this member confirmed for package-only fills are their judgement,
            // not the device's — the next account on this phone confirms its own.
            runCatching { io.silencelen.andvari.app.autofill.AppSignerBindings.clearAll(appContext) }
            pendingBackupRequest = null // never carry a stashed export into a different account
            zeroPendingRecovery() // §F.7: the raw secret + its pieceId never outlive the account
            zeroPendingRecover() // …nor a forgot-password attempt's parsed phrase/ticket
            dropCaptureSign() // password-equivalent — dies with the session
            closeEditor()
            importDismiss() // account A's plaintext CSV/plan must never resurface in account B's session
            moves.drop() // the account is going: an unfinished move goes with it
            movePickerMode = null
            movePickerItemId = null
            session?.userId?.let {
                // §4.2: a sign-out clears the CURRENT origin's namespace — the session being
                // ended lived there; other origins' material is bounded by their own staleness
                // ceilings and policy flips, never collaterally wiped.
                val originKey = store.currentOriginKey()
                deleteCache(originKey, it)
                // Sign-out always clears the quick-unlock secret + freshness stamp (spec 01 §8.1).
                QuickUnlock.wipe(cacheDir, originKey, it)
                store.clearFullPasswordStamp(originKey, it)
            }
            store.clear()
            // A refusal heard during this sign-out (its logout's refresh) was this sign-out ending: not a
            // second event to report once the user is already on Welcome.
            VaultSession.takeRejected()
            // The shared clear-set (sessionCleared) plus sign-out's OWN fields: it lands on
            // Welcome rather than Unlock, ends the busy op, and drops the account-scoped state a
            // lock deliberately keeps.
            _ui.value = _ui.value.sessionCleared(reason).copy(
                screen = Screen.Welcome, busy = false,
                quickUnlockEnrolled = false, quickUnlockFresh = false, quickUnlockOffer = false, quickUnlockMessage = null,
                mustChangePassword = false, // store.clear() dropped the persisted F58 flag with the account
                upgradeRequired = null, // A9 escape: sign-out must LIFT the 426 block — copy() would otherwise carry it forward and re-brick over Welcome
            )
        }
    }

    /**
     * A definitive in-session rejection (spec 01 §8.1, spec 02 §8): the server refused this session's
     * refresh. [PolicyCoordinator.onRefreshRefused] has already locked it, purged its data and recorded
     * the rejection on [VaultSession]; [checkIdleLock] consumes that here, whichever client heard it.
     * The in-flight secrets die as on a sign-out, and the user lands on the sign-in surface with the F26
     * session-end reason, never on an Unlock screen for a session that no longer exists.
     */
    private fun endRejectedSession() {
        pendingBackupRequest = null
        zeroPendingRecovery()
        zeroPendingRecover()
        dropCaptureSign()
        closeEditor()
        importDismiss()
        moves.drop()
        movePickerMode = null
        movePickerItemId = null
        _ui.value = _ui.value.sessionCleared(REASON_SESSION_ENDED).copy(
            screen = Screen.Welcome, busy = false,
            quickUnlockEnrolled = false, quickUnlockFresh = false, quickUnlockOffer = false, quickUnlockMessage = null,
            mustChangePassword = false, // the purge dropped the persisted F58 flag with the session
        )
    }

    // ---- settings / server TOTP ----

    fun openSettings() {
        _ui.value = _ui.value.copy(
            screen = Screen.Settings, totpStatus = null, totpSetup = null, totpMessage = null,
            backupPreflight = null, backupResult = null, csvPreflight = null, csvVaults = emptyList(), csvSelectedVaults = emptySet(), csvAcknowledged = null, lastExportAt = store.lastExportAt,
        )
        refreshQuickUnlockState() // the quick-unlock toggle reflects current enrollment/eligibility
        viewModelScope.launch {
            try {
                _ui.value = _ui.value.copy(totpStatus = api!!.totpStatus())
            } catch (t: Throwable) {
                _ui.value = _ui.value.copy(totpMessage = HouseholdCopy.forTotpError(t)) // #23: never raw wire text
            }
        }
    }

    fun closeSettings() {
        _ui.value = _ui.value.copy(screen = Screen.Vault, totpSetup = null, totpMessage = null)
    }

    // ---- autofill status (diagnostic surface; reached from Settings) ----

    // ---------------------------------------------------------------------------------
    // Vault health (design 2026-08-23). Every RULE lives in core — [VaultHealth], [Duplicates]
    // and [Staleness] are the same pure modules the web client decides with, graded against it
    // by spec/test-vectors/vaulthealth.json. This block only renders their decisions and
    // performs their planned writes; nothing here re-derives a ranking or invents a refusal.
    // ---------------------------------------------------------------------------------

    /**
     * Lock because the app went to the background (design 2026-08-23 §7).
     *
     * Until this shipped, `MainActivity` overrode only `onCreate` — nothing locked on `onStop` or
     * `onPause`, so closing the app did NOT lock the vault and neither did locking the phone.
     * Both merely stopped refreshing `lastInteractionElapsedMs`, leaving the vault unlocked in
     * memory for up to [ClientPolicyClamps.AUTO_LOCK_MAX_SECONDS]. The toolbar lock button was
     * the only on-demand lock the app had, which is why it could not be removed before this.
     *
     * Silent: [REASON_LOCKED]'s banner explains a lock the user did not ask for, and this one is
     * a direct consequence of an action they took (leaving), so it needs no explanation on return.
     *
     * **Stated cost:** [VaultSession] is shared with the autofill service, so the service will
     * re-prompt for unlock materially more often than before. That is the correct trade for a
     * password manager, but it is a daily-feel change and it is deliberate, not a regression.
     */
    fun lockFromBackground() {
        deferredBackgroundLock.left()
        // H12: a half-finished forgot-password attempt holds a UVK-equivalent secret PRE-session,
        // where VaultSession is null and the early return below would skip it. Leaving the app
        // ends it (web's CR-02 bounds the same window by idle time; lock-on-background is the
        // stricter Android posture for anything secret-bearing on screen).
        if (_ui.value.screen is Screen.Recover && _ui.value.recoverVerified) recoverTimedOut()
        if (VaultSession.get() == null) return // already locked, or never unlocked — nothing to do
        // H09: an autofill overlay closing is not "leaving the app" — the exemption the 0.26.0
        // design ratified (see [InProcessOverlays]). Checked BEFORE the excursion arm so an
        // overlay's stop never burns an arm meant for a Custom Tab / picker launch.
        if (InProcessOverlays.lastStopWasOverlay()) return
        if (ExternalExcursion.consume()) return // the user asked to leave and means to come back
        // The VaultSession.kt invariant: an expiry-driven lock must NEVER close the engine/api
        // while a mutation/import/copy coroutine is running — REGARDLESS of which entry point
        // observes it. Same deferral as [checkIdleLock] — but unlike the idle lock, whose
        // predicate stays true on every later tick, this one's trigger was a one-time event, so
        // the request is RECORDED (H08): the `_ui` collector in init fires it the moment the op
        // signal drops while the app is still in the background, and ON_START voids it.
        val s = _ui.value
        if (s.busy || s.importBusy || s.copyOpVaultId != null) { deferredBackgroundLock.defer(); return }
        lock(reason = REASON_BACKGROUND)
    }

    /** Process ON_START (H08): the user is back — a deferred background lock is void. Unless
     *  (R12) the process was woken by one of the autofill OVERLAYS, which H09 already ruled is
     *  not "the app": the user is in a browser, not back here, and the lock they earned by
     *  leaving must still fire when the op ends. */
    fun onProcessStart() = deferredBackgroundLock.returned(startedByOverlay = InProcessOverlays.lastStartWasOverlay())

    /**
     * The hosting activity is FINISHING — Back out of the vault list, a Recents swipe (H54).
     *
     * Lock-on-background rides ProcessLifecycleOwner's ON_STOP, which is dispatched 700 ms after
     * the last activity pauses; on API 29/30 a finishing activity's onPause → onStop → onDestroy
     * transaction commonly completes inside that window, disposing the composition (and with it
     * the observer) before the event is delivered. See MainActivity.onDestroy for the full trace.
     *
     * UNCONDITIONAL, unlike [lockFromBackground]:
     *  - the in-flight-op deferral exists so a background lock cannot close the engine under a
     *    running save/import/copy — but this ViewModel's scope is cancelled milliseconds from
     *    now, so that coroutine is dying regardless, and nothing would ever re-fire a deferred
     *    request (the `_ui` collector that consumes [DeferredBackgroundLock] dies with it too);
     *  - [ExternalExcursion] and the [InProcessOverlays] exemption both describe flows that leave
     *    this activity ALIVE in the background. None of them finishes it, so neither may excuse
     *    a lock here — an exemption that fired on a finishing activity would be the whole hole
     *    reopened.
     *
     * Locking twice is free (the second call sees a null session), so on API 31+ — where ON_STOP
     * arrives first — this changes nothing.
     */
    fun lockOnExit() {
        if (VaultSession.get() == null) return // already locked, or never unlocked
        lock(reason = REASON_BACKGROUND)
    }

    fun openHealth() {
        _ui.value = _ui.value.copy(screen = Screen.Health, healthMessage = null)
        loadUsage()
    }

    fun closeHealth() {
        _ui.value = _ui.value.copy(
            screen = Screen.Vault,
            healthMessage = null,
            healthOfferDelete = null,
            healthOfferBad = null,
            verifyRunning = false,
            verifyQueue = emptyList(),
            verifyIndex = 0,
        )
    }

    fun setHealthTab(tab: String) { _ui.value = _ui.value.copy(healthTab = tab, healthMessage = null) }

    fun setShowSnoozed(show: Boolean) { _ui.value = _ui.value.copy(showSnoozed = show) }

    fun dismissHealthMessage() { _ui.value = _ui.value.copy(healthMessage = null) }

    /** Surface a refusal the SCREEN obtained from a plan* probe (the keep-refusal preview),
     *  so every refusal reaches the user through one path. */
    fun showHealthMessage(message: String) { _ui.value = _ui.value.copy(healthMessage = message) }

    /** Health's row tap: back to the vault list, with that item's detail opening. */
    fun openItemFromHealth(itemId: String) {
        _ui.value = _ui.value.copy(screen = Screen.Vault, pendingDetailId = itemId, healthMessage = null)
    }

    fun detailShown() { _ui.value = _ui.value.copy(pendingDetailId = null) }

    /** The server-declared clipboard window, clamped — the copy buttons on the health screens
     *  take the same window every other copy site does. */
    fun healthClipboardSeconds(): Int =
        (_ui.value.policy?.clipboardClearSeconds ?: 30).coerceIn(1, ClientPolicyClamps.CLIPBOARD_CLEAR_MAX_SECONDS)

    /** The shown items whole, each opened through the engine's opening point, for health's checks and plans. */
    private fun openedItems(): List<VaultItem> = engine?.let { e -> _ui.value.items.mapNotNull { e.open(it.itemId) } } ?: _ui.value.items

    fun healthRows(): List<VaultHealth.HealthRow> = VaultHealth.healthRows(openedItems())

    /** H26: the breach map the SCREEN renders — only verdicts whose item is unchanged since the
     *  scan. null keeps its "never scanned" meaning; a scanned-then-edited item is simply absent. */
    fun freshBreachByItem(): Map<String, Long>? {
        val u = _ui.value
        val live = u.items.associate { it.itemId to it.rev }
        return freshBreachVerdicts(u.breachByItem, u.breachScanRev, u.pendingSyncIds) { live[it] }
    }

    fun duplicateClusters(): List<Duplicates.DuplicateCluster> =
        Duplicates.duplicateClusters(openedItems(), ::roleFor)

    /** [includeSnoozed] defaults to the Show-snoozed toggle (the LIST's semantics); the tiles
     *  pass false explicitly — they pin to snoozed-excluded rows (web Health.tsx's twin), so
     *  the toggle can never change the Failing/Unchecked counts. */
    fun stalenessRows(includeSnoozed: Boolean = _ui.value.showSnoozed): List<Staleness.StalenessRow> = Staleness.stalenessRows(
        _ui.value.items,
        Staleness.StalenessOptions(
            now = System.currentTimeMillis(),
            includeSnoozed = includeSnoozed,
            // Injected, never read inside core: the ranking is identical on an install with no
            // ledger, which is what keeps the "—" rule honest.
            lastUsedAt = { id -> _ui.value.usage[id]?.lastUsedAt },
        ),
    )

    /**
     * Read the usage ledger for display. The phone has WRITTEN this blob since 0.25.0 and never
     * once read it back — this is the call that closes that.
     *
     * Merged with [UsageRecorder]'s un-flushed buffer so a copy made seconds ago is already
     * reflected: the flush is debounced 15 s by design (spec 03 §3 — one PUT per copy would turn
     * the blob's own updatedAt into a keystroke-grade trace), and a user who copies a password
     * then opens Health must not be told the login is unused.
     *
     * Silent on failure. This is a ranking hint; it must never surface an error over a vault.
     */
    fun loadUsage() {
        val session = VaultSession.get() ?: return
        viewModelScope.launch {
            val loaded = runCatching {
                session.api.usage().sealedUsage?.let { sealed ->
                    UsageLedger.parse(session.account.openUsage(sealed).decodeToString())
                } ?: emptyMap()
            }.getOrNull() ?: return@launch
            // Still the same session? A lock between launch and here must not repopulate.
            if (VaultSession.get() == null) return@launch
            _ui.value = _ui.value.copy(usage = UsageLedger.merge(loaded, UsageRecorder.peek()))
        }
    }

    /**
     * Vault-wide breach scan (spec 03 §8). k-anonymity: hash every UNIQUE password, fetch each
     * 5-hex prefix range once, map the suffix counts back — sequential, gentle on the relay, and
     * only the prefix ever leaves the device.
     *
     * The result is keyed by itemId, never by the plaintext password that was merely the lookup
     * key, and it lives only in [UiState.breachByItem] — see that field for why nothing is
     * written at rest.
     */
    fun scanBreaches() {
        val a = api ?: return
        val rows = healthRows()
        if (rows.isEmpty() || _ui.value.breachScanning) return
        val crypto = createCryptoProvider()
        // H26: the rev each verdict will be ABOUT, snapshotted with the rows — an applied sync
        // mid-scan must not pair a pre-scan password's count with a post-scan rev.
        val revs = _ui.value.items.associate { it.itemId to it.rev }
        _ui.value = _ui.value.copy(breachScanning = true, healthMessage = null, breachProgress = 0 to 0)
        viewModelScope.launch {
            try {
                // Hash every UNIQUE password, then group by 5-hex prefix so each RANGE is fetched
                // exactly once — web's rule. Two passwords sharing a prefix must not cost two
                // requests; the relay is a courtesy and this is the whole vault at once.
                val unique = rows.map { it.password }.distinct()
                val hashes = withContext(Dispatchers.Default) {
                    unique.associateWith { Hibp.sha1UpperHex(crypto, it) }
                }
                val byPrefix = hashes.entries.groupBy({ Hibp.prefix(it.value) }, { it.key })
                val byPassword = HashMap<String, Long>()
                var done = 0
                var failedRanges = 0
                for ((prefix, passwords) in byPrefix) {
                    // FAIL OPEN, per range: "couldn't check" is not "clean", so a failed range
                    // leaves its passwords OUT of the map (rendering "—") rather than scoring
                    // them 0 (rendering "none"). Those are different statements.
                    val body = runCatching { a.hibpRange(prefix) }.getOrNull()
                    if (body == null) failedRanges++
                    else for (pw in passwords) byPassword[pw] = Hibp.countInRange(body, hashes.getValue(pw))
                    done++
                    _ui.value = _ui.value.copy(breachProgress = done to byPrefix.size)
                }
                if (VaultSession.get() == null) return@launch // locked mid-scan: drop the results
                if (failedRanges == byPrefix.size) {
                    // EVERY range failed — that is no scan at all, not an empty result. Keep
                    // breachByItem exactly as it was (publishing an empty non-null map flipped
                    // the tile to a good-tone "Breached 0" fully offline) and say so.
                    _ui.value = _ui.value.copy(
                        breachScanning = false,
                        healthMessage = "Breach scan failed — the service is unavailable. Partial results were discarded.",
                    )
                    return@launch
                }
                // Keyed by itemId — NEVER by the plaintext password, which was only the lookup key.
                val byItem = rows.mapNotNull { r -> byPassword[r.password]?.let { r.itemId to it } }.toMap()
                val breachedLogins = rows.count { (byItem[it.itemId] ?: 0L) > 0L }
                // H26: remember which revision each verdict is ABOUT (snapshotted above with the
                // rows) — a later edit changes the rev and retires the verdict.
                _ui.value = _ui.value.copy(
                    breachByItem = byItem,
                    breachScanRev = byItem.keys.mapNotNull { id -> revs[id]?.let { id to it } }.toMap(),
                    breachScanning = false,
                    // Some ranges failed: their logins render "—" and the Breached tile must
                    // not claim a clean verdict it doesn't have.
                    breachScanIncomplete = failedRanges > 0,
                    // A long, user-initiated, progress-counted operation states its verdict
                    // (web's twin sentence rides the NoticeBar's polite liveRegion).
                    healthMessage = if (failedRanges > 0) {
                        "Breach scan incomplete — some passwords couldn't be checked and show “—”. Rescan to cover them."
                    } else {
                        "Breach scan finished — $breachedLogins login${if (breachedLogins == 1) "" else "s"} found in known breaches."
                    },
                )
            } catch (_: Throwable) {
                _ui.value = _ui.value.copy(
                    breachScanning = false,
                    healthMessage = "Breach scan failed — the service is unavailable. Partial results were discarded.",
                )
            }
        }
    }

    // ---- the check ledger ----

    /** Record one verdict. [snoozeMs] is non-null only for "couldn't complete". */
    fun recordCheck(itemId: String, result: String, snoozeMs: Long? = null, onDone: () -> Unit = {}) {
        val plan = Staleness.planCheck(
            openedItems(), itemId, result, System.currentTimeMillis(), ::roleFor, snoozeMs,
        )
        val write = plan.write ?: run {
            // A refusal does NOT advance the run (web Staleness.tsx twin): calling onDone()
            // here moved the run to the next item, so a reader-role login looked recorded
            // when nothing was written — and verifyAdvance wiped the refusal it just stored.
            _ui.value = _ui.value.copy(healthMessage = plan.refusal)
            return
        }
        _ui.value = _ui.value.copy(healthMessage = null) // a new verdict clears the last refusal (web's setMsg(null))
        saveItem(write.itemId, write.doc, vaultId = boundVault(write.itemId)) {
            // H27 (web Staleness.tsx:137 twin): "gone" records the verdict and then OFFERS a
            // delete, once the save has landed; any other verdict withdraws a standing offer.
            // H117 (design §4's verdict→follow-up table, the other half): "bad" offers the two
            // repairs the design names, exactly as "gone" offers the delete. Every other verdict
            // withdraws BOTH — one verdict, one standing offer, never a stale one from two logins ago.
            _ui.value = _ui.value.copy(
                healthOfferDelete = if (result == "gone") itemId else null,
                healthOfferBad = if (result == "bad") itemId else null,
            )
            onDone()
        }
    }

    /** H27: the offer accepted — the ordinary delete (30-day Trash), then web's exact sentence. */
    fun removeGoneItem(itemId: String) = op {
        engine!!.remove(itemId)
        refreshItems()
        _ui.value = _ui.value.copy(
            healthOfferDelete = null,
            healthMessage = "Moved to Deleted items — it stays restorable there for 30 days.",
        )
    }

    /** H27: "Keep it" — the verdict stays recorded; only the offer goes away. */
    fun keepGoneItem() { _ui.value = _ui.value.copy(healthOfferDelete = null) }

    /**
     * H117: the post-"bad" offer, accepted — leave health for the item itself. The run ENDS here
     * rather than waiting in the background: the offer's whole point is that the user is going to
     * change a password now, and a run that silently resumed over a vault list the user has since
     * edited would put them back in a queue they had left. The verdict is already written; nothing
     * about this navigation records or un-records anything.
     *
     * [edit] opens the editor with a freshly generated, revealed password ([openEditor]'s
     * `generate` flag, web's `generateOnOpen` twin) instead of the read-only detail. Nothing is
     * saved and nothing is changed on the site: the value sits in an unsaved field behind the
     * editor's own Save, which is the whole reason the offer lands the user HERE rather than
     * rotating a credential off the back of a verdict.
     */
    fun repairBadItem(itemId: String, edit: Boolean) {
        stopVerifyRun()
        _ui.value = _ui.value.copy(
            screen = Screen.Vault,
            pendingDetailId = itemId,
            healthMessage = null,
            healthOfferBad = null,
            healthOfferDelete = null,
        )
        if (edit) openEditor(itemId, generate = true)
    }

    /** H117: "Not now" — the verdict stays recorded; only the offer goes away (keepGoneItem's twin). */
    fun keepBadOffer() { _ui.value = _ui.value.copy(healthOfferBad = null) }

    fun unsnooze(itemId: String) {
        val plan = Staleness.planUnsnooze(openedItems(), itemId, ::roleFor)
        val write = plan.write ?: run {
            plan.refusal?.let { _ui.value = _ui.value.copy(healthMessage = it) }
            return
        }
        // H72: the row leaves the snoozed list and re-enters the ranking — an outcome the user
        // cannot see when "Show snoozed" is off, because the row simply disappears. Web's twin
        // sentence (Staleness.tsx), stated on the save actually landing, never before it.
        saveItem(write.itemId, write.doc, vaultId = boundVault(write.itemId)) { _ui.value = _ui.value.copy(healthMessage = BACK_ON_THE_LIST) }
    }

    // ---- the verification run ----

    /** Start a run over [queue] — by default the CURRENT ranking, worst first. The queue is
     *  itemIds, not rows: the list re-derives itself on every applied sync, and a run must follow
     *  the item rather than a stale snapshot's index. H29 (web Staleness.tsx:303-307/346 twin):
     *  the screen also starts it over the never-checked subset and over a single row, so one
     *  login can be checked without skipping through everything. Starting withdraws a standing
     *  gone-offer (web's startRun clears offerDelete). */
    fun startVerifyRun(queue: List<String> = stalenessRows().map { it.itemId }) {
        if (queue.isEmpty()) return
        _ui.value = _ui.value.copy(verifyQueue = queue, verifyIndex = 0, verifyRunning = true, healthMessage = null, healthOfferDelete = null, healthOfferBad = null)
    }

    fun stopVerifyRun() {
        _ui.value = _ui.value.copy(verifyRunning = false, verifyQueue = emptyList(), verifyIndex = 0)
    }

    /** Skip writes NOTHING, by design — "I did not check this" is not a verdict.
     *  Deliberately does NOT clear [UiState.healthMessage]: a refusal recordCheck just stored
     *  must survive until the next verdict clears it (web's twin never clears on advance). */
    fun verifyAdvance() {
        val next = _ui.value.verifyIndex + 1
        if (next >= _ui.value.verifyQueue.size) {
            stopVerifyRun()
            // The run's completion is stated, not implied by a closing dialog (web's twin
            // sentence) — TalkBack otherwise gets a window change with no verdict at all.
            _ui.value = _ui.value.copy(healthMessage = "Run finished — every login in the list has been looked at.")
        } else {
            _ui.value = _ui.value.copy(verifyIndex = next)
        }
    }

    /** The item the run is currently on, looked up FRESH (never a snapshot row). */
    fun verifyCurrent(): Staleness.StalenessRow? {
        val u = _ui.value
        if (!u.verifyRunning) return null
        val id = u.verifyQueue.getOrNull(u.verifyIndex) ?: return null
        // Include snoozed: a verdict recorded DURING the run (e.g. "couldn't complete") snoozes
        // the row, and the run must still be able to show the item it is standing on.
        return Staleness.stalenessRows(
            u.items,
            Staleness.StalenessOptions(
                now = System.currentTimeMillis(),
                includeSnoozed = true,
                lastUsedAt = { i -> u.usage[i]?.lastUsedAt },
            ),
        ).firstOrNull { it.itemId == id }
    }

    /** Record a use — the run's "open site" leg, matching web. */
    fun recordUse(itemId: String) = UsageRecorder.record(itemId)

    // ---- duplicates ----

    /** The guided merge for an EXACT cluster: save the composed survivor, then remove the losers.
     *  Removal is the ordinary delete, so the copies land in Deleted items (30-day Trash) rather
     *  than oblivion — which is what the confirm sentence promises. */
    fun mergeDuplicates(plan: Duplicates.MergePlan) = runMergePlan(
        plan,
        success = { n -> "Merged — ${if (n == 1) "the duplicate copy" else "$n duplicate copies"} moved to Deleted items (kept 30 days)." },
        partial = MERGE_DIDNT_FINISH,
    )

    /**
     * The survivor-then-losers write both duplicate actions share, and the three sentences that
     * outcome can have (audit 2026-09-13 H72; web Health.tsx runMerge/runKeep are the twins).
     *
     * Every one of these actions used to complete in SILENCE: the confirm dialog closed, the
     * cluster vanished on the refresh, and the user was left to infer from an empty list that
     * several logins had just been moved to the Trash. Web states each outcome; the phone said
     * nothing, which is the worst version of a destructive-looking action.
     *
     * The PARTIAL state is why this is a helper and not two notices. The survivor is saved
     * first (deliberately: nothing is deleted before the merged history has landed), so a throw
     * in the loser loop leaves a real half-done state — survivor saved, some copies already in
     * Deleted items. Routing that through the generic save-error mapper reported "Could not save
     * — try again", which is false twice over: the save DID happen, and a blind retry re-merges
     * whatever is left. Web's sentence names the state instead, and so does this.
     *
     * The outcome goes to [UiState.healthMessage], not [UiState.notice]: it is the health
     * surface's own channel, it renders in the health NoticeBar where the action was taken, and
     * it is the string the always-composed live region announces (H31) — a `notice` set behind
     * the health screen would be both silent to TalkBack and, on the vault list, unexplained.
     */
    private fun runMergePlan(plan: Duplicates.MergePlan, success: (Int) -> String, partial: String, vaultId: String? = boundVault(plan.survivorId)) =
        op(mapError = HouseholdCopy::forSaveError) {
            engine!!.saveWithUploads(plan.survivorId, plan.doc, emptyList(), vaultId) // INV-EDIT: the planned item's vault
            // Past this line a failure is PARTIAL, never "nothing happened" — hence the local
            // catch rather than letting op()'s mapper claim the save didn't land.
            try {
                for (id in plan.loserIds) engine!!.remove(id)
            } catch (t: Throwable) {
                refreshItems() // busy=false; the cluster re-derives to whatever actually survived
                _ui.value = _ui.value.copy(healthMessage = partial)
                return@op
            }
            refreshItems()
            _ui.value = _ui.value.copy(healthMessage = success(plan.loserIds.size))
        }

    /** "Keep this one" for a DIFFERS cluster. The losers' passwords ride into the survivor's
     *  passwordHistory (planKeep is that field's first and only writer) BEFORE the losers go to
     *  the Trash, so even a wrong pick outlives the 30-day purge. */
    fun keepDuplicate(memberIds: List<String>, keepId: String) {
        val plan = Duplicates.planKeep(openedItems(), memberIds, keepId, ::roleFor, System.currentTimeMillis())
        val keep = plan.keep ?: run {
            _ui.value = _ui.value.copy(healthMessage = plan.keepRefusal)
            return
        }
        // H72: the same write as a merge, a DIFFERENT outcome sentence — this one has to say where
        // the losers' passwords went (into the kept item's history), because that is the whole
        // reason picking the wrong survivor is recoverable. Web's runKeep twin.
        runMergePlan(
            keep,
            success = { n ->
                "Kept one copy — ${if (n == 1) "the other copy" else "$n other copies"} moved to Deleted items (kept 30 days); " +
                    "the passwords they carried stay in the kept item's password history."
            },
            partial = "The clean-up didn't finish — any removed copy is in Deleted items. Check the cluster and try again.",
        )
    }

    /** Refusal PREVIEW at first tap (retiredAt 0 — the probe never writes), so a cluster that
     *  cannot be cleaned up says why immediately instead of after a confirm. Web's idiom. */
    fun keepRefusalFor(memberIds: List<String>, keepId: String): String? =
        Duplicates.planKeep(openedItems(), memberIds, keepId, ::roleFor, 0).keepRefusal

    /** "Not duplicates — keep both" (and its undo: an empty signature clears the key). */
    fun dismissDuplicates(memberIds: List<String>, signature: String) {
        val plan = Duplicates.planDismiss(openedItems(), memberIds, signature, ::roleFor)
        val writes = plan.writes ?: run {
            _ui.value = _ui.value.copy(healthMessage = plan.dismissRefusal)
            return
        }
        // An empty signature is the UNDO direction (Restore), so the two directions get the two
        // sentences web gives them (H72) — "Back on the list." is the same string Unsnooze uses,
        // because it is the same statement.
        val restoring = signature.isEmpty()
        val bound = writes.associate { it.itemId to boundVault(it.itemId) } // INV-EDIT: the planned items' vaults
        op(mapError = HouseholdCopy::forSaveError) {
            var written = 0
            try {
                for (w in writes) { engine!!.saveWithUploads(w.itemId, w.doc, emptyList(), bound[w.itemId]); written++ }
            } catch (t: Throwable) {
                // A per-copy write: some members may already carry the acknowledgment, so the
                // group can come back until a retry lands. Web's sentence says exactly that.
                if (written == 0) throw t // nothing landed — the ordinary save failure is honest
                refreshItems()
                _ui.value = _ui.value.copy(
                    healthMessage = "Couldn't update every copy — the group may reappear until a retry lands. Try again.",
                )
                return@op
            }
            refreshItems()
            _ui.value = _ui.value.copy(
                healthMessage = if (restoring) BACK_ON_THE_LIST else "Marked as not duplicates — this group stays quiet unless its copies change.",
            )
        }
    }

    fun openAutofillStatus() {
        _ui.value = _ui.value.copy(screen = Screen.AutofillStatus)
    }

    fun closeAutofillStatus() {
        _ui.value = _ui.value.copy(screen = Screen.Settings)
    }

    fun totpBegin(password: String) = totpOp {
        // Security review 2026-10: a first enrollment proves the master password (the server refuses
        // a bare setup outside its fresh-login window). One argon2id pass — off the Main thread.
        val setup = withContext(Dispatchers.Default) { api!!.totpSetupWithPassword(password, requireNotNull(account) { "locked" }) }
        _ui.value = _ui.value.copy(totpSetup = setup, busy = false)
    }

    fun totpConfirm(code: String) = totpOp {
        _ui.value = _ui.value.copy(totpStatus = api!!.totpConfirm(code), totpSetup = null, busy = false)
    }

    private fun totpOp(block: suspend () -> Unit) {
        _ui.value = _ui.value.copy(busy = true, totpMessage = null)
        viewModelScope.launch {
            try {
                runBounded(BoundedOps.FLAT_MS) { block() } // H10
            } catch (t: Throwable) {
                // #23: the shared canon covers bad_totp_code (its authenticator-hint wording
                // deliberately unifies android's old shorter variant) and never leaks raw text.
                _ui.value = _ui.value.copy(busy = false, totpMessage = HouseholdCopy.forTotpError(t))
            }
        }
    }

    // ---- helpers ----
    /** Sync + record the wall-clock time of the last SUCCESS — the timestamp the spec 07
     *  offline-export note shows ("vault as of last sync <time>"). */
    private suspend fun syncNow(e: SyncEngine) {
        e.sync()
        store.lastSyncAt = System.currentTimeMillis()
        // G04: a completed sync is the ONLY moment the engine's envelope set is provably the
        // complete live set, so it is the only safe place to prune the ever-growing usage blob
        // (pruning a pre-sync view would drop other devices' entries). Guard on the session still
        // owning THIS engine — a mid-sync lock/rebind must not prune one account's ids against
        // another's blob. Flush stays batched; the prune only writes when it drops something.
        // H36: the keep-set is `liveItemIds()` — every live ENVELOPE, readable or not — never
        // `items()`, the decrypted working set: that omits newer-formatVersion envelopes and
        // vaults whose key has not arrived, so pruning against it erased those live items' usage
        // on every poll of this device (web and the extension already fold those ids in).
        VaultSession.get()?.let { s ->
            if (s.engine === e) UsageRecorder.flushWithPrune(s, e.liveItemIds())
        }
    }

    /**
     * The session this op bound ended during its first sync — most likely a definitive
     * rejection (an unlock on cached keys by a device revoked since). There is nothing to land on: the
     * idle check routes a rejection to the sign-in surface (unless the policy code's own post already
     * did), and any other end to wherever a lock lands. Never the vault, the gate or a reveal.
     */
    private fun sessionEndedBeforeLanding() {
        _ui.value = _ui.value.copy(busy = false)
        checkIdleLock()
    }

    /**
     * Review 3: the stored session ended, or stopped being this account's, while the unlock waited for another one
     * (nothing was sent). A rejection that ended it is reported as one; otherwise the screen follows the stored state.
     */
    private fun sessionChangedWhileWaiting() {
        _ui.value = _ui.value.copy(busy = false)
        if (VaultSession.takeRejected()) {
            endRejectedSession()
            return
        }
        val now = store.load()
        _ui.value = _ui.value.copy(screen = if (now != null && now.accessToken.isNotEmpty()) Screen.Unlock(now.email) else Screen.Welcome)
        refreshQuickUnlockState()
    }

    /** What the landing screen also says about its first sync. After the landing, which clears `error`. */
    private fun showFirstSync(first: FirstSync) {
        when (first) {
            FirstSync.Done -> {}
            FirstSync.Offline -> _ui.value = _ui.value.copy(notice = "Offline — showing cached data")
            FirstSync.UpgradeRequired -> _ui.value = _ui.value.copy(busy = false, upgradeRequired = UPGRADE_REQUIRED_MSG)
            is FirstSync.Failed -> _ui.value = _ui.value.copy(error = first.message)
        }
    }

    private fun refreshItems() {
        _ui.value = _ui.value.copy(items = engine?.items() ?: emptyList(), pendingSyncIds = engine?.pendingSyncItemIds() ?: emptySet(), needsUpdateCount = needsUpdate(), busy = false, error = null)
        refreshLifecycle()
    }

    private fun toVault() {
        // lockReason clears HERE — the one success landing shared by unlock, sign-in, quick
        // unlock, and enroll (F26: the explanation must not outlive the event it explains).
        // §F.9 gate state clears with it (recoveryPhrase always did; the capture error and the
        // replaced-phrase notice are meaningless once the vault is open).
        _ui.value = _ui.value.copy(screen = Screen.Vault, items = engine?.items() ?: emptyList(), pendingSyncIds = engine?.pendingSyncItemIds() ?: emptySet(), needsUpdateCount = needsUpdate(), busy = false, error = null, loginTotpRequired = false, quickUnlockMessage = null, lockReason = null, recoveryPhrase = null, recoveryCaptureError = null, recoveryReplacedNotice = false)
        refreshLifecycle()
        refreshQuickUnlockState() // may surface the one-time enrollment offer card
    }

    /** [mapError] is the #23 context seam: sign-in/unlock/save/sync ops pass their
     *  [HouseholdCopy] mapper so a failure reads right for ITS surface; everything else
     *  takes the general [HouseholdCopy.forError].
     *
     *  Audit H10 (the desktop fix): every op runs under a whole-call bound, because [UiState.busy]
     *  defers the idle lock and a server that accepts the connection and then never answers must
     *  not hold the vault unlocked past the policy window. A timeout surfaces as an IOException,
     *  so the callers' "can't reach the server" mappings apply. [timeoutMs] defaults to
     *  [BoundedOps.FLAT_MS]; byte-carrying legs scale it, and a null is reserved for an op that
     *  waits on a person (the biometric prompt) and bounds its own server legs instead. */
    private fun op(
        mapError: (Throwable) -> String = HouseholdCopy::forError,
        timeoutMs: Long? = BoundedOps.FLAT_MS,
        block: suspend () -> Unit,
    ) {
        _ui.value = _ui.value.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                if (timeoutMs != null) runBounded(timeoutMs) { block() } else block()
            } catch (e: UpgradeRequiredException) {
                // A8: a 426 is not a per-action error — this build is too old for the server's
                // minVersion pin. Raise the blocking upgrade screen (A9), not a dismissable toast.
                _ui.value = _ui.value.copy(busy = false, upgradeRequired = UPGRADE_REQUIRED_MSG)
            } catch (t: Throwable) {
                fail(t, mapError)
            }
        }
    }
}

/**
 * The two vault-health outcome sentences that are said in more than one place (audit 2026-09-13
 * H72). "Back on the list." is the SAME statement for an unsnoozed login and for a restored
 * "not duplicates" group, so it is one string rather than two that can drift apart; the partial
 * merge sentence is named because it is the one outcome a reader is most likely to re-word into
 * something untrue ("the merge failed" — it half-succeeded, and the copies are recoverable).
 *
 * Web is the reference for both (Health.tsx / Staleness.tsx); `SurfaceCopyPinsTest` pins that the
 * screens render these constants instead of re-typing the sentence at the call site.
 */
internal const val BACK_ON_THE_LIST = "Back on the list."

/** F60: the master-password floor's sentence, said before enroll starts and on core's [EnrollOutcome.WeakPassword]. */
internal const val WEAK_MASTER_PASSWORD = "Choose a stronger master password — mix length with upper/lower case, digits, or symbols."
internal const val MERGE_DIDNT_FINISH =
    "The merge didn't finish — any removed copy is in Deleted items. Check the cluster and try again."

/** ux-error--1: the import PUSH phase's retryable sentence — kept verbatim from the old catch-all,
 *  because for a TRANSIENT failure its promise is true (the plan's itemIds double as push
 *  mutationIds, so SyncEngine.importAll replays idempotently). Desktop's twin. */
internal const val IMPORT_INTERRUPTED = "Import interrupted — press Retry to finish (no duplicates will be created)."

/**
 * ux-error--1 (polish audit 2026-07-27): is a mid-push import failure worth the Retry affordance?
 * The old catch-all answered "always" and promised every failure would finish — so a 403, a
 * weakened-KDF block or a version pin replayed the same doomed push forever under a sentence that
 * said it would work. The split follows the canon's own taxonomy (HouseholdCopy's house rules):
 * "can't reach the server" is transport and replays fine; "the server said no" is a refusal of THIS
 * request and replays as the same refusal — except the two verdicts whose OWN canon sentences
 * invite a retry ([HouseholdCopy.TOO_MANY_REQUESTS] "wait a bit and try again",
 * [HouseholdCopy.SERVER_PROBLEM] "try again in a moment").
 *
 * [UpgradeRequiredException] never reaches here — importConfirm catches it first for the blocking
 * upgrade screen, exactly like op()/backgroundSync (A8). Top-level (the desktop trustGateModel
 * idiom) so PureGatesTest can pin it without a ViewModel. Desktop's twin.
 */
internal fun importPushRetryable(t: Throwable): Boolean = when {
    // H1 (spec 05 T1): a security block, not a hiccup — the identical push is blocked identically.
    t is KdfPolicyViolationException -> false
    t is ApiException -> t.code == "rate_limited" || t.status == 429 || t.status >= 500
    // Transport blip, a cancelled scope, an unclassified throw: the idempotent replay converges.
    else -> true
}

/** ux-error--1: import-push copy. A terminal failure says what the server actually refused
 *  ([HouseholdCopy.forError] — the mapper forImportError's KDoc already names for the PUSH phase)
 *  and the UI drops the Retry button; a transient one keeps [IMPORT_INTERRUPTED]'s honest promise. */
internal fun importPushError(t: Throwable): String =
    if (importPushRetryable(t)) IMPORT_INTERRUPTED else HouseholdCopy.forError(t)

