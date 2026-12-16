package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.test.assertNotNull

/**
 * THE WRITTEN LIST of every road by which the public surface of core hands out a value that can carry a secret.
 * These entries pin required behaviour: an entry is added, moved or removed only with a written security review.
 *
 * Every public member of the scanned surface ([PlaintextSurfaceTest] in jvmTest lists what is scanned) whose
 * answer, or whose callback's argument, can carry text, bytes or an item, must be named here exactly once:
 *  - [GATED]: it goes through the ask. [PlaintextRoadsTest] runs each one: outside the grace it hands out nothing
 *    (it either says null at once, or puts the ask on show and waits, and then a cancel, a lock or the lock after five
 *    wrong answers ends it with nothing); a grace that ended (30 s, or a lock) is outside again.
 *  - [GATED_ELSEWHERE]: it goes through the ask, pinned by the named test.
 *  - [NOT_A_SECRET]: what it hands out is not a secret's value.
 *  - [OUTSIDE_THE_ASK]: it hands out something secret that the ask rule (show, copy, phone fill of an item's
 *    secret field) does not cover, or that lives in another process. Each says why; each is an open question in the
 *    README until a written security review settles it.
 * A member found on the surface and named nowhere fails the scan: a NEW road to plaintext must be put through the gate
 * and listed, never just added.
 */
internal object PlaintextRoads {
    val GATED: Map<String, String> = linkedMapOf(
        "VaultContent.revealSecret" to "show and copy of every secret field: the screens' old road",
        "VaultContent.previousPassword" to "an earlier password of a login (asked like any show)",
        "VaultContent.oneTimeCode" to "the shown one-time code (asked like any show)",
        "VaultContent.historyPassword" to "the history's Show of an earlier version's password",
        "VaultContent.csvFile" to "the CSV export: every login in plain text. Decided: the export asks at openExport, even " +
            "inside another ask's grace; that one yes covers this export only, until closeExport, a lock, a sign-out, an account " +
            "switch or 10 minutes, and opens no grace",
        "VaultContent.backupFile" to "the backup export: the whole vault under a passphrase the holder of the device picks; asked as csvFile",
        "VaultContent.backupFileChars" to "as backupFile",
        "VaultContent.pendingSavePassword" to "the password of a login an extension caught, shown before saving it",
        "VaultContent.readAttachment" to "a file of an item. Decided: opening or saving a file is a SHOW and is asked, as notes are",
        "VaultContent.fillCredential" to "a fill on a phone (FILL counts on the phones)",
        "VaultContent.fillCardField" to "a card fill on a phone",
        "VaultContent.fillCredentialUnrecorded" to "the values a phone's fill rows carry before a pick",
        "VaultContent.fillCardFieldUnrecorded" to "as fillCredentialUnrecorded, for cards",
        "AskAgainApi.requestSecret" to "the one road: it IS the gate",
        "AskAgainApi.requestOneTimeCode" to "the ask's call for the current one-time code: the gate for the code, as requestSecret is for a field",
        "AskAgainApi.requestHistoryPassword" to "the ask's call for an earlier version's password (the history's Show)",
        "AskAgainApi.requestPendingSavePassword" to "the ask's call for the password of a login an extension caught",
    )

    val GATED_ELSEWHERE: Map<String, String> = linkedMapOf(
        "KitApi.kitDocument" to "readable only while a kit is on show at its reveal; a held kit comes back on show only " +
            "through the ask or the unlock: HeldKitAskTest",
        "AutofillVault.credential" to "the iPhone AutoFill extension and the Safari handler, another process with no grace " +
            "of the app: the AutoFill extension's fill is asked inside that extension (the iPhone's own change and tests); " +
            "the Safari handler leaves fills unasked within the fill rules, and asks for a popup's show or copy with a fresh " +
            "Face ID per release and a 30 s grace, pinned by SafariPopupAskTest",
        "AutofillVault.cardField" to "as AutofillVault.credential",
        "AutofillVault.oneTimeCode" to "as AutofillVault.credential",
        "ExtensionFill.credential" to "as AutofillVault.credential (its wrapper)",
        "ExtensionFill.cardField" to "as AutofillVault.credential (its wrapper)",
        "ExtensionFill.oneTimeCode" to "as AutofillVault.credential (its wrapper)",
    )

    val NOT_A_SECRET: Map<String, String> = linkedMapOf(
        "VaultContent.generatePassword" to "a new random password, not a stored one",
        "VaultContent.cardNumberWarning" to "a line about a number the person is typing",
        "VaultContent.cardBrandOf" to "the brand of a number the person is typing",
        "VaultContent.vaultName" to "a vault's name",
        "VaultContent.passkeyExcludes" to "credential ids of passkeys, which a page may know",
        "LinksApi.ownName" to "the account's own display name",
        "BiometricAnswer.useKey" to "a signature over the engine's challenge",
    )

    val OUTSIDE_THE_ASK: Map<String, String> = linkedMapOf(
        "VaultContent.passkeyForSigning" to "a passkey's private key, used inside the platform's passkey flow, which asks " +
            "for the person's own verification; never shown or copied. Decided: outside the ask",
        "DevicesApi.deviceLinkToShow" to "the device link's secret (an account secret, not an item's). Decided: outside the ask; it is shown only by the person's own act and lives minutes",
        "LinksApi.linkToShare" to "an invitation link's secret (an account secret, not an item's). Decided: outside the ask, as the device link",
    )

    /** Every name, whatever its class: what the scan compares the surface with. */
    val ALL: Set<String> get() = GATED.keys + GATED_ELSEWHERE.keys + NOT_A_SECRET.keys + OUTSIDE_THE_ASK.keys

    /** The item engine's openers, from the change that keeps items closed in memory: the only members that open an item whole. */
    val ITEM_ENGINE_OPENERS: Set<String> = setOf(
        "open", "openRefusedChanges", "openKeptRefusedChanges", "openHeldItem", "openItemVersion", "deletedItemDoc",
        // a waiting conflict copy opened whole for one use, as openRefusedChanges; no product caller today, and any
        // caller is held by OPENER_CALLERS
        "openWaitingConflictCopies",
    )

    /**
     * The product files that may call an opener, each with what it opens for. A new file that calls one fails the scan:
     * a written security review reads the new caller first. A file leaving this list is never a failure.
     */
    val OPENER_CALLERS: Map<String, String> = linkedMapOf(
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/app/content/ContentController.kt" to "the content's opening point: the gated roads live here",
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/app/content/ContentSource.kt" to "forwards to the item engine",
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/app/content/ContentHealth.kt" to "health checks: keyed hashes, nothing leaves",
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/app/content/ContentNoteWords.kt" to "the keyed note-word index: nothing leaves",
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/app/content/ContentPorts.kt" to "exports: gated at csvFile / backupFile",
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/app/content/ContentSaves.kt" to "the save queue: compares and merges, nothing shown",
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/client/ExportPlanner.kt" to "export planning: gated at csvFile / backupFile",
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/app/AutofillVault.kt" to "the iPhone AutoFill extension and the Safari handler: " +
            "GATED_ELSEWHERE (the AutoFill extension's fill is asked inside that extension; the Safari popup's show and copy " +
            "are asked by the handler: SafariPopupAskTest)",
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/app/SaveImporter.kt" to "the OLD session's save importer: OPEN QUESTION (retire or gate)",
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/app/SessionController.kt" to "the OLD session controller (iOS bridge): OPEN QUESTION (retire or gate)",
        "app-android/src/main/kotlin/io/silencelen/andvari/app/AndvariViewModel.kt" to "the OLD Android view model: OPEN QUESTION (retire or gate)",
        "app-android/src/main/kotlin/io/silencelen/andvari/app/autofill/SaveConfirmActivity.kt" to "the OLD save confirm (saving runs on the new code): OPEN QUESTION",
    )
}

/**
 * One gated road, run against the real engine. [hand] calls it once and returns what it handed out (null for nothing);
 * any value that is not null counts as handed out. [platforms]: where it is gated (the fill roads only on the phones).
 * [opens]: for a road that is reached through a screen that asks on its own when it opens (an export, at openExport,
 * even inside another ask's grace), that opening, run just before [hand]; null for every other road.
 */
internal class GatedRoad(
    val name: String,
    val platforms: Set<AppPlatform> = setOf(AppPlatform.ANDROID, AppPlatform.LINUX),
    val opens: (suspend AskWorld.() -> Unit)? = null,
    val hand: suspend AskWorld.(AskWorld.Seeded) -> Any?,
)

/** A road that answers through a callback: what it handed out, its first answer, waiting until it comes. */
internal suspend fun heardOnce(call: ((Any?) -> Unit) -> Unit): Any? = suspendCoroutine { k ->
    var answered = false
    call { v ->
        if (!answered) {
            answered = true
            k.resume(v)
        }
    }
}

/** The text of the file [fileTheLogin] puts on the login: unique, so finding it means the file was handed out. */
internal const val ROAD_FILE_CANARY = "road-file-canary-R6d2Pw9K kept in a file"

/** The roads' vault also holds one file, on the login, so that [VaultContent.readAttachment] has something to hand out. */
internal suspend fun AskWorld.fileTheLogin(s: AskWorld.Seeded) {
    val c = content
    c.openAttachmentDraft(s.loginId)
    kotlin.test.assertEquals(io.silencelen.andvari.core.app.ActionResult.Ok, c.addAttachment("plan.txt", ROAD_FILE_CANARY.encodeToByteArray()), "the rig: the file is added")
    val full = io.silencelen.andvari.core.app.LoginInput("Bank", "me", AskCanary.PASSWORD, listOf("https://bank.test"), AskCanary.NOTES, AskCanary.TOTP, false)
    kotlin.test.assertEquals(io.silencelen.andvari.core.app.ActionResult.Ok, c.saveLogin(s.loginId, full, null), "the rig: the login is saved with its file")
    kotlin.test.assertEquals(io.silencelen.andvari.core.app.ActionResult.Ok, c.syncQuietly())
}

/** The probe of every [PlaintextRoads.GATED] entry (one or more per name). */
internal val gatedRoads: List<GatedRoad> = buildList {
    for (f in SecretField.entries) {
        add(GatedRoad("VaultContent.revealSecret") { s -> content.revealSecret(if (f == SecretField.CARD_NUMBER || f == SecretField.CARD_CODE) s.cardId else s.loginId, f) })
    }
    add(GatedRoad("VaultContent.previousPassword") { s -> content.previousPassword(s.loginId, 0) })
    add(GatedRoad("VaultContent.oneTimeCode") { s -> content.oneTimeCode(s.loginId) })
    add(GatedRoad("VaultContent.historyPassword") { s ->
        content.openItemHistory(s.loginId)
        content.historyPassword(s.loginId, s.oldRev).also { content.closeItemHistory() }
    })
    // An export asks when it opens (openExport); its file calls hand out only under that export's own yes.
    add(GatedRoad("VaultContent.csvFile", opens = { content.openExport(ExportKind.CSV) }) { _ ->
        content.csvFile(acknowledged = true, plaintextAcknowledged = true).also { content.closeExport() }
    })
    add(GatedRoad("VaultContent.backupFile", opens = { content.openExport(ExportKind.BACKUP) }) { _ ->
        content.backupFile(AskWorld.BACKUP_PASSPHRASE, AskWorld.BACKUP_PASSPHRASE).also { content.closeExport() }
    })
    add(GatedRoad("VaultContent.backupFileChars", opens = { content.openExport(ExportKind.BACKUP) }) { _ ->
        content.backupFileChars(AskWorld.BACKUP_PASSPHRASE.toCharArray(), AskWorld.BACKUP_PASSPHRASE.toCharArray()).also { content.closeExport() }
    })
    add(GatedRoad("VaultContent.pendingSavePassword") { _ -> content.pendingSavePassword(catchALogin()) })
    add(GatedRoad("VaultContent.readAttachment") { s ->
        val file = assertNotNull(content.itemDetail(s.loginId)?.attachments?.singleOrNull(), "the rig: the login holds one file")
        content.readAttachment(s.loginId, file.id).bytes
    })
    // The ask's further calls: each answers through a callback, once.
    add(GatedRoad("AskAgainApi.requestOneTimeCode") { s ->
        val ask = gate
        heardOnce { AskTestSeam.requestOneTimeCode(ask, s.loginId, SecretUse.SHOW, it) }
    })
    add(GatedRoad("AskAgainApi.requestHistoryPassword") { s ->
        val ask = gate
        content.openItemHistory(s.loginId)
        heardOnce { AskTestSeam.requestHistoryPassword(ask, s.loginId, s.oldRev, SecretUse.SHOW, it) }.also { content.closeItemHistory() }
    })
    add(GatedRoad("AskAgainApi.requestPendingSavePassword") { _ ->
        val ask = gate
        val saveId = catchALogin()
        heardOnce { AskTestSeam.requestPendingSavePassword(ask, saveId, SecretUse.SHOW, it) }
    })
    val phone = setOf(AppPlatform.ANDROID)
    add(GatedRoad("VaultContent.fillCredential", phone) { s -> content.fillCredential(s.loginId) })
    add(GatedRoad("VaultContent.fillCredentialUnrecorded", phone) { s -> content.fillCredentialUnrecorded(s.loginId) })
    for (field in listOf("number", "cvv")) {
        add(GatedRoad("VaultContent.fillCardField", phone) { s -> content.fillCardField(s.cardId, field) })
        add(GatedRoad("VaultContent.fillCardFieldUnrecorded", phone) { s -> content.fillCardFieldUnrecorded(s.cardId, field) })
    }
}
