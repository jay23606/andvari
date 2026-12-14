package io.silencelen.andvari.server

import io.ktor.server.application.Application
import io.ktor.server.application.plugin
import io.ktor.server.routing.RoutingRoot
import io.ktor.server.routing.getAllRoutes
import java.io.File
import java.util.Base64

/**
 * The one file the change aligns: every name that the host command deleting named accounts still in the old sign-in
 * form brings with it. The tests name these only through this object.
 *
 * Replace the body of an entry with the product's real name or call, and keep what its comment says it MEANS. An entry
 * never filters, retries or repairs anything. An entry marked "placeholder" names nothing that exists yet.
 */
internal object WipeOldAccountsSeam {

    // ---- the command ------------------------------------------------------------------------------------------------

    /**
     * The word after `andvari admin` that runs the command. Placeholder. Means: the one host command that deletes
     * named accounts still in the old sign-in form, at once (no thirty-day wait).
     */
    const val COMMAND = "wipe-old-accounts"

    /**
     * The switch that makes the command act. Without it the command only lists what would go and changes nothing.
     * Placeholder (`--yes`); the host command line already reads `yes` as a switch.
     */
    const val ACT = "--yes"

    /**
     * The whole command line for the server folder whose settings file is [envFile], naming [names] (each one
     * argument, passed exactly as typed, spaces included), acting only when [act]. Means: `andvari admin <COMMAND>`
     * with the names as the command reads them. Keep `--env-file` first and the switch last.
     */
    fun argv(envFile: File, names: List<String>, act: Boolean): List<String> =
        listOf("admin", COMMAND, "--env-file", envFile.path) + names + (if (act) listOf(ACT) else emptyList())

    /**
     * How the command is told which account to delete. Means: the account's address as it was registered (the
     * command normalises it as the server does). Placeholder: the address. If the command takes the account id
     * instead, return [userId] here, and say so: the name matching tests are then about ids.
     */
    @Suppress("UNUSED_PARAMETER")
    fun nameOf(email: String, userId: String): String = email

    // ---- what the command prints --------------------------------------------------------------------------------------

    /** One kind of thing the listing names for a named account. [word] is the placeholder first word of its line. */
    enum class Listed(val word: String) {
        /** The named account itself, by its normalised address (or its id, see [lists]). */
        ACCOUNT("account"),

        /** One of the account's devices, by device id. */
        DEVICE("device"),

        /** One of the vaults the account owns that goes with it (its personal vault included), by vault id. */
        VAULT("vault"),

        /** Another person's shared vault the account is a member of, whose access row goes, by vault id. */
        SHARE("share"),

        /** One attached file of the account's own vaults, by attachment id. */
        FILE("file"),
    }

    /**
     * True when [printed] (what the command printed) lists [id] as a thing of the kind [what]. Placeholder: some line
     * whose first word, after leading spaces and in lower case, is [Listed.word] and which holds [id]. Means: the
     * listing names that thing as one that goes, and a thing of another kind is never read as this kind. For ACCOUNT
     * the tests pass the normalised address; a listing that names accounts by id instead must match the id here,
     * which the change can look up, not drop the check.
     */
    fun lists(printed: String, what: Listed, id: String): Boolean =
        printed.lines().any { line -> val t = line.trim(); t.lowercase().startsWith(what.word) && id in t }

    /** Why the command refused a name. */
    enum class Reason {
        /** The account is the instance's operator account. */
        OPERATOR,

        /** The account is the one card 0 names as operator (it may be a member now). */
        CARD_ZERO,

        /** The account already signs in with the new form. */
        NEW_FORM,

        /** No account has that name. */
        UNKNOWN,
    }

    /**
     * True when [text] (standard output and standard error together) refuses [name] for [why]. Placeholder: a line
     * holding the name (compared in lower case, spaces trimmed) and the placeholder words of the reason. Means: the
     * refusal says which name and why, so the person at the host can fix the list.
     */
    fun refuses(text: String, name: String, why: Reason): Boolean {
        val words = when (why) {
            Reason.OPERATOR -> listOf("operator")
            Reason.CARD_ZERO -> listOf("card 0")
            Reason.NEW_FORM -> listOf("new")
            Reason.UNKNOWN -> listOf("no account")
        }
        val n = name.trim().lowercase()
        return text.lines().any { line -> val l = line.lowercase(); n in l && words.all { it in l } }
    }

    /**
     * True when [text] refuses because the named account owns the shared vault [vaultId] and a member of it is not
     * named. Placeholder: a line holding the vault id and the word "member". Means: the refusal names the vault and
     * says that another person still has access to it.
     */
    fun refusesOwnedVaultWithOthers(text: String, vaultId: String): Boolean =
        text.lines().any { vaultId in it && "member" in it.lowercase() }

    /**
     * True when [printed] says there is nothing to delete (the answer allowed, with exit 0, on a second run naming
     * accounts that are gone). Placeholder: the word "nothing".
     */
    fun saysNothingToDo(printed: String): Boolean = "nothing" in printed.lowercase()

    // ---- the audit ----------------------------------------------------------------------------------------------------

    /**
     * The kind of the one audit row written for each deleted account. Placeholder. Means: a kind of its own, listed in
     * `AuditKinds.ALL`, written once per account the command deleted and never on a listing or a refusal.
     */
    const val AUDIT_KIND = "account_wipe"

    // ---- the sign-in forms --------------------------------------------------------------------------------------------

    /**
     * Puts the stored sign-in check of [userId] in the OLD form, as an account made before the new form has it:
     * only `users.verifier` changes, to the old form for [authKey]. Placeholder: the server's own old-form hash.
     */
    fun oldForm(s: Services, userId: String, authKey: String) {
        val stored = ServerCrypto.hashVerifier(authKey)
        s.db.tx { c -> check(c.exec("UPDATE users SET verifier=? WHERE userId=?", stored, userId) == 1) }
    }

    /**
     * The stored text of the NEW form for a fresh sign-in key. Placeholder: the new form's prefix and the key in
     * unpadded base64url. Means: exactly what the server stores for an account that signs in with the new form (the
     * product's own maker of that text, once it exists).
     */
    fun newFormVerifier(): String =
        StoredKeys.signingForm(Base64.getUrlEncoder().withoutPadding().encodeToString(TestKit.Identity().edPub))!!

    /** Puts the stored sign-in check of [userId] in the NEW form: only `users.verifier` changes. */
    fun newForm(s: Services, userId: String) {
        val stored = newFormVerifier()
        s.db.tx { c -> check(c.exec("UPDATE users SET verifier=? WHERE userId=?", stored, userId) == 1) }
    }

    // ---- the file sweep -----------------------------------------------------------------------------------------------

    /** The hourly file sweep the server schedules, run once on [s]. Real today. */
    fun sweep(s: Services): Int = s.attachments.sweepOrphans()

    /** How long the sweep keeps a file that nothing names any more. Real today (one day). */
    fun graceMs(s: Services): Long = s.attachments.orphanTtlMs

    // ---- where the command lives ----------------------------------------------------------------------------------------

    /**
     * The name of the server function that carries out the deletion (the one the host command calls). Placeholder.
     * Means: a function defined once in the server's main sources, called only from the host command files.
     */
    const val ENTRY_NAME = "wipeOldAccounts"

    /** The server's main source files that make up the host command line. Real today. */
    val HOST_COMMAND_FILES: Set<String> = setOf("AdminCommands.kt", "HostCli.kt")

    /**
     * Every route the running server's routing serves, one text per route as the routing names it (its path and
     * method). Real today (Ktor's own list of the routes that have a handler).
     */
    fun servedRoutes(app: Application): List<String> = app.plugin(RoutingRoot).getAllRoutes().map { it.toString() }
}
