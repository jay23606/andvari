package io.silencelen.andvari.server

import java.io.PrintStream
import java.sql.Connection

/** What goes with one named account: its devices, the vaults it owns that go with it, its shares and their files. */
internal class WipeTarget(
    val email: String,
    val userId: String,
    val devices: List<String>,
    val vaults: List<String>,
    val shares: List<String>,
    val files: List<String>,
)

internal const val WIPE_USAGE = "andvari admin wipe-old-accounts <email> [<email> ...] [--yes]"

/**
 * The host's deletion, at once and with no thirty-day wait, of named accounts that still sign in with the old form.
 * Without [act] it only lists what would go and changes nothing. With [act] it deletes every named account in one
 * transaction, or none: any refused name refuses the whole list, with every refused name and its reason in the message.
 *
 * Refused: a name that is no account's address after the server's own normalisation (matched by `=` only), the
 * operator account, the account card 0 names, any account whose stored sign-in check is not in the old form (the new
 * form and any other text alike), and an account that owns a vault a person who is not named still has access to.
 * A vault whose other members are all named goes with them. The files of the vaults that go are released with the
 * server's clock and left to the hourly file sweep, which removes them after its grace; nothing here removes a file.
 * Each deleted account gets one `account_wipe` audit row under its deletion's pseudonym. No mail is sent.
 */
fun wipeOldAccounts(s: Services, names: List<String>, act: Boolean, out: PrintStream) {
    if (names.isEmpty()) throw HostCli.Usage(WIPE_USAGE)
    if (!act) {
        val targets = s.db.read { c -> wipePlan(c, names) }
        printWipeList(out, targets)
        out.println("listed only, no change made: run the same command with --yes to delete these accounts")
        return
    }
    val nowMs = s.clock.now()
    val done = s.db.tx { c ->
        val targets = wipePlan(c, names)
        val named = targets.map { it.userId }.toSet()
        val goes = targets.flatMap { it.vaults }.toSet()
        for (t in targets) for (v in t.vaults) {
            // The log rows stay when a person who is not named was a member when the vault was deleted (as in AccountDeletion).
            val keepLog = c.queryAll("SELECT userId FROM grants WHERE vaultId=? AND userId<>? AND revokedReason='vault_delete'", v, t.userId) {
                it.getString(1)
            }.any { it !in named }
            check(Purge.vault(s, c, v, nowMs, keepLog, releaseFiles = true).isEmpty()) { "a released file was handed back for removal" }
        }
        val outcomes = targets.map { t ->
            val o = AccountDeletion.deleteRows(s, c, t.userId, null, null, nowMs, alsoPurged = goes, purgedOwn = t.vaults.size)
            check(o.files.isEmpty()) { "the deletion handed back files for removal" }
            s.audit.pseudonymOn(c, "account_wipe", o.pseudonym, null, null, "vaults=${t.vaults.size}")
            t to o
        }
        // A vault the wipe purged takes no further entry, so its cached log state goes. A kept vault's cached state is the
        // replay of its signed log, which keeps a former member's id by its signatures: the wipe leaves it as it is.
        for (v in goes) c.exec("UPDATE vaults SET logState=NULL WHERE vaultId=? AND purgedAt IS NOT NULL", v)
        outcomes
    }
    for ((t, o) in done) finishDeletion(s, t.userId, o)
    printWipeList(out, done.map { it.first })
    out.println("deleted ${done.size} account(s)")
    if (done.any { it.first.files.isNotEmpty() }) {
        val hours = s.attachments.orphanTtlMs / 3_600_000
        out.println("their attached files are removed by the running server's hourly file sweep, once $hours hours have passed")
    }
}

/** The named accounts and what goes with each, or [HostCli.Refused] naming every refused name and why. */
private fun wipePlan(c: Connection, names: List<String>): List<WipeTarget> {
    val refusals = ArrayList<String>()
    val found = LinkedHashMap<String, String>()
    val cardZero = c.queryOne("SELECT operatorId FROM instance_cards WHERE seq=0") { it.getString(1) }
    for (typed in names) {
        val email = Grammar.emailOrNull(typed)
        val row = email?.let { e ->
            c.queryOne("SELECT userId, role, verifier FROM users WHERE email=?", e) { Triple(it.getString(1), it.getString(2), it.getString(3)) }
        }
        if (email == null || row == null) {
            refusals += "${shownName(typed)}: no account has this address"
            continue
        }
        if (email in found) continue
        val (userId, role, verifier) = row
        val form = verifier?.let { VerifierForm.of(it) } ?: VerifierForm.NEVER
        when {
            role == "operator" -> refusals += "$email: the operator account is never deleted by this command"
            userId == cardZero -> refusals += "$email: the account card 0 names is never deleted by this command"
            form == VerifierForm.SIGNING -> refusals += "$email: this account already signs in with the new form"
            form != VerifierForm.LEGACY -> refusals += "$email: this account's sign-in check is not in the old form"
            else -> found[email] = userId
        }
    }
    val named = found.values.toSet()
    val owned = LinkedHashMap<String, List<String>>()
    for ((email, userId) in found) {
        val goes = ArrayList<String>()
        val vaults = c.queryAll(
            """SELECT g.vaultId, g.revokedAt IS NULL FROM grants g JOIN vaults v ON v.vaultId=g.vaultId
               WHERE g.userId=? AND g.role='owner' AND v.purgedAt IS NULL AND (g.revokedAt IS NULL OR g.revokedReason='vault_delete')
               ORDER BY g.vaultId""",
            userId,
        ) { it.getString(1) to it.getBoolean(2) }
        for ((vaultId, active) in vaults) {
            val others = c.queryAll("SELECT userId FROM grants WHERE vaultId=? AND userId<>? AND revokedAt IS NULL", vaultId, userId) { it.getString(1) }
            when {
                others.all { it in named } -> goes += vaultId
                active -> refusals += "$email: owns the vault $vaultId, and a member who is not named still has access to it"
            }
        }
        owned[userId] = goes
    }
    if (refusals.isNotEmpty()) throw HostCli.Refused((refusals + "the whole list was refused and no change was made").joinToString("\n"))
    val going = owned.values.flatten().toSet()
    return found.map { (email, userId) ->
        val vaults = owned.getValue(userId)
        WipeTarget(
            email = email,
            userId = userId,
            devices = c.queryAll("SELECT deviceId FROM devices WHERE userId=? ORDER BY deviceId", userId) { it.getString(1) },
            vaults = vaults,
            shares = AccountDeletion.leftGrants(c, userId).filter { it !in going }.distinct().sorted(),
            files = vaults.flatMap { v -> c.queryAll("SELECT attachmentId FROM attachments WHERE vaultId=? ORDER BY attachmentId", v) { it.getString(1) } },
        )
    }
}

/** A name that is no address, shown with every character outside printable ASCII written as its code. */
private fun shownName(typed: String): String =
    typed.map { ch -> if (ch.code in 0x21..0x7e) ch.toString() else "\\" + "u" + ch.code.toString(16).padStart(4, '0') }.joinToString("")

private fun printWipeList(out: PrintStream, targets: List<WipeTarget>) {
    for (t in targets) {
        out.println("account ${t.email}")
        t.devices.forEach { out.println("  device $it") }
        t.vaults.forEach { out.println("  vault $it") }
        t.shares.forEach { out.println("  share $it") }
        t.files.forEach { out.println("  file $it") }
    }
}
