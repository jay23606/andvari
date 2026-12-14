package io.silencelen.andvari.server

import java.io.File
import java.io.PrintStream
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.time.Instant

/**
 * `andvari admin restored`: the first start of a server whose database was put back from a
 * backup. The operator runs it once, with the server stopped, after putting the files back and before starting the
 * server. In ONE transaction it:
 *
 * - ends every session of every account, the operator's included (`sessions.revokedAt`, as `/auth/logout` does per
 *   device): every access token and refresh token a device holds is refused from then on, so a device revoked after
 *   the snapshot, which the restored database shows as live again, cannot sync or renew with what it holds;
 * - marks every device that is not revoked as signed out (`devices.signedOutAt`), keeping every row: they are the
 *   accounts' devices lists, and a known row lets the next sign-in reuse it;
 * - closes the links in progress (`links` open or answered become `revoked`) and the device links in progress (their
 *   rows go, as the server's own cancel of a device link removes its row: there is no closed state);
 * - closes the requests for the operator's help in progress, for every account (as a password change cancels them): one
 *   past its mailed code, waiting or already answered, is ended as refused (`vetoed`) with its answer dropped, so that
 *   nobody can finish it; one before its code is marked cancelled; a decoy is left as it was. A restore brings a request
 *   back as the snapshot held it, so one the account refused after the snapshot would be waiting again, and one the
 *   operator had answered would be ready to finish with no further act of anyone;
 * - raises the change counter far ahead: it adds one row of `changes` at the new number
 *   ([target]), the higher of the highest number the database holds or has handed out raised by [JUMP_STEP], and
 *   [JUMP_PER_MS] for every millisecond of this host's clock since [JUMP_EPOCH_MS] (2026-01-01T00:00:00Z; a clock
 *   before that instant counts as that instant). A device whose cursor lies far below the number it is then served can
 *   tell that the server was put back. It is refused, with nothing changed, where the new number would be above
 *   [MAX_REV], with a line that names the cause: the database's own counter, the host's clock, or both;
 * - writes one record into the server's own settings ([RECORD_KEY] in `meta`: the time and the counts), which no route
 *   serves and `andvari admin status` shows.
 *
 * It removes no account, vault, item, log entry, device row, audit row or blob; changes no password, key, policy or
 * quota; changes no row of `changes` but adds the jump's own; never moves the retention fence; and writes nothing a
 * device is told about the restore: no flag in any answer, no audit row (the kinds of audit rows are served to the
 * operator's devices), no change to the card chain. What a device can work out is that the counter jumped.
 *
 * **Nothing is opened while a file lies beside the database.** SQLite applies a write-ahead file (`-wal`) or a hot
 * rollback journal (`-journal`) it finds beside a database to it when the file is opened, and nothing in either ties it
 * to that database file: a put-back snapshot with the replaced database's write-ahead file beside it is corrupted for
 * good by its first opening. So the command refuses before it opens anything when a `-wal`, a `-shm` or a `-journal` lies
 * there, names the files it found, and, where the database's header does not say write-ahead mode or a `-journal` is
 * among them (a put-back nightly snapshot is in rollback mode), gives one way out that is right whatever left them: move
 * them out of the folder and keep them, copy the backup's file into place again, run the command again. (A journal of a
 * stopped run of this command is the put-back file's own; the same act of moving it out would damage that file, unless
 * the backup's file is copied into place again.) Where the header says write-ahead mode and no `-journal` lies there, the
 * server has run on the database since the restore (or a copy of a live database was put back), and the command gives
 * its own line instead ([ranOnBeside]). A running server always has its write-ahead file beside the database, so a `-wal` is also
 * the first sign that the server runs. A run that finds the database unreadable says so and to copy the backup's file
 * into place again. The server's start and every other command of the tool refuse a `-wal` beside a database whose header
 * does not say write-ahead mode with the same words ([Db.refuseForeignWriteAhead]).
 *
 * **The put-back file is checked before anything changes it**. After those refusals the
 * command runs SQLite's integrity check, the one the snapshot command runs on a new snapshot ([IntegrityCheck]), on the
 * put-back file opened read only and immutable, which leaves its folder byte for byte as it was. A file that is empty, is
 * no database, cannot be read or names a fault is refused with nothing changed and the way back: the backup's file copied
 * into place again, the newest snapshot that passes the check. A sound file whose marker is not this build's (another
 * program's database, or one of another build) is refused in the same opening, with the same way back, before anything
 * opens it for writing. No flag, setting or variable skips the check. Once the
 * exclusive lock below is held, the file must still be the one the check read (the same file, length and time), or the run
 * stops before its first change.
 *
 * **The server must be stopped.** The command opens the database in SQLite's exclusive locking mode with no wait and
 * begins an exclusive transaction: a process holding the file open is refused at once (SQLite's "busy" or "locked"),
 * and only those two are reported as the database being open in another process; any other failure says what it was.
 * "Nothing was changed" is said only where it is so: after a refusal before opening, after an opening failure that left
 * the file and its folder as they were, and after a rollback that follows no move of a file; a rollback after the
 * set-aside moved files says how many stay in the set-aside folder instead ([rolledBackAfterSetAside]). It is safe to run twice (the second run finds nothing
 * live to end and raises the counter again), and a run stopped part-way leaves its journal, which the next opening
 * of the database rolls back.
 */
object RestoredStart {
    /** The key of the command's record in `meta`: the time of the last run and its counts. Read by `andvari admin status` only. */
    const val RECORD_KEY = "restoredStart"

    /**
     * The key in `meta` of the number the last run moved the counter to, which every sync answer and the policy's answer
     * (`GET /client-policy`) serve as `lastJumpRev`, both through [lastJump].
     */
    const val LAST_JUMP_KEY = "lastJumpRev"

    /**
     * The number the last run moved the counter to, as the server's own settings hold it, 0 where the command never ran on
     * this database: the one read of [LAST_JUMP_KEY] for every answer that serves `lastJumpRev`, inside the caller's read.
     */
    fun lastJump(c: Connection): Long = c.queryOne("SELECT value FROM meta WHERE key=?", LAST_JUMP_KEY) { it.getString(1).toLong() } ?: 0L

    /** The least the counter moves ahead of the highest number the database holds or has handed out: a billion. */
    const val JUMP_STEP = 1_000_000_000L

    /** How much the clock's term of the new number grows for every millisecond of the host's clock: 4,000. */
    const val JUMP_PER_MS = 4_000L

    /** The instant from which the clock's term counts, in milliseconds: 2026-01-01T00:00:00Z. */
    const val JUMP_EPOCH_MS = 1_767_225_600_000L

    /** The highest number the counter may be moved to: 2^52, below the 2^53 the server's `since` parser and the web client's numbers allow. */
    const val MAX_REV = 1L shl 52

    /** The counter's new value, or the terms that would take it above [MAX_REV]. */
    sealed interface Target {
        data class To(val rev: Long) : Target

        /** [counter]: the database's own counter raised by [JUMP_STEP] is above the cap; [clock]: the clock's term is. */
        data class AboveTheCap(val counter: Boolean, val clock: Boolean) : Target
    }

    /**
     * The counter's new value for a database whose highest number held or handed out is [from] (nothing, or a negative
     * number, counts as 0), at the host's clock [nowMs]: the higher of `from + JUMP_STEP` and
     * `JUMP_PER_MS × (nowMs − JUMP_EPOCH_MS)`, where a clock before [JUMP_EPOCH_MS] counts as that instant. Nothing else
     * enters the number. A term above [MAX_REV], or one whose arithmetic overflows, is named in [Target.AboveTheCap];
     * exactly [MAX_REV] is taken.
     */
    fun target(from: Long, nowMs: Long): Target {
        val counterTerm = try {
            Math.addExact(maxOf(from, 0L), JUMP_STEP)
        } catch (_: ArithmeticException) {
            null
        }
        val clockTerm = try {
            Math.multiplyExact(maxOf(nowMs, JUMP_EPOCH_MS) - JUMP_EPOCH_MS, JUMP_PER_MS)
        } catch (_: ArithmeticException) {
            null
        }
        val counterAbove = counterTerm == null || counterTerm > MAX_REV
        val clockAbove = clockTerm == null || clockTerm > MAX_REV
        if (counterAbove || clockAbove) return Target.AboveTheCap(counterAbove, clockAbove)
        return Target.To(maxOf(counterTerm!!, clockTerm!!))
    }

    /** The refusal when [target] names [above]: the cause in the operator's words, the database's counter [from] and the host's clock [nowMs]. */
    fun aboveTheCap(above: Target.AboveTheCap, from: Long, nowMs: Long): String {
        val counter = "the database's own change counter ($from) is too high"
        val clock = "this host's clock (${Instant.ofEpochMilli(nowMs)}) is too far ahead"
        val range = "to raise the change counter within its range (at most $MAX_REV)"
        return when {
            above.counter && above.clock -> "$counter, and $clock, $range; if the clock is wrong, set it right and run this again; nothing was changed"
            above.counter -> "$counter $range; nothing was changed"
            else -> "$clock $range: set the clock right, then run this again; nothing was changed"
        }
    }

    /** What one run did. */
    class Done(
        val sessions: Int, val devices: Int, val links: Int, val deviceLinks: Int,
        /** Requests for the operator's help closed: ended as refused past the mailed code, cancelled before it. */
        val requests: Int,
        val record: String,
        /** What the start-up step did first to a database an earlier development build of this baseline made; empty when nothing. */
        val caughtUp: List<String>,
        /** The change counter before and after the jump. */
        val revFrom: Long, val revTo: Long,
        /** The attachment ids the database's attachment rows name, read inside the run's transaction. */
        val named: Set<String> = emptySet(),
    ) {
        /** The line [InstanceTie.keep] gave when it moved the tie to this server's new origin; null when it did not. */
        var moved: String? = null

        /** What the set-aside of the files no row names did, before the commit; null until it ran. */
        internal var unclaimed: SetAside? = null
    }

    const val RUNNING =
        "the database is open in another process: stop the server (and anything else that has the database open), then run " +
            "`andvari admin restored` again. Nothing was changed."

    /**
     * The refusal when the leftover files [found] (of `-wal`, `-shm`, `-journal`) lie beside the database named [name]: one
     * way out, right whatever left them there, so the operator is never asked where a file came from. Every caller gives
     * it: the server's start, every command of the tool, and `andvari admin restored` except where [ranOnBeside] is its
     * line. When the database's
     * path is a link, [link] is (the path, the file it leads to): the refusal says so first, since the files lie beside that
     * file and not beside the path the operator gave.
     */
    fun leftoverBeside(name: String, found: List<String>, link: Pair<String, String>? = null): String {
        val files = found.joinToString(" and ")
        val them = if (found.size == 1) "it" else "them"
        return linkSaid(link) +
            "Left over beside the database: $files. " +
            (if ("$name-wal" in found) "If the server is running, stop the server (and anything else that has the database open) first. " else "") +
            "Whatever left $them there: move $files out of this folder and keep $them; copy the backup's $name into place again " +
            "(copy it, never move it, and keep the backup until the restore has worked); then run `andvari admin restored` again. " +
            "If you no longer have the backup's $name, move nothing and do not start the server" +
            (if ("$name-journal" in found) {
                ": a journal left by a run that was stopped holds the way back for that database, and opening the database once " +
                    "takes that run back (run `andvari admin status` once, then `andvari admin restored` again)"
            } else "") +
            ". Nothing was changed."
    }

    /**
     * The refusal of `andvari admin restored`, and of no other caller, when the leftover files [found] lie beside the
     * database named [name] and its header says write-ahead mode, with no rollback journal among them. A put-back nightly snapshot is in rollback mode, so such a database is either one the
     * server has run on since the restore, whose files hold its last changes, or a copy of a live database put back with
     * the replaced database's files beside it, which the guide forbids. Nothing in the files tells those two apart, so
     * the line names the second case first and keeps it away from `andvari admin status` (which would take the replaced
     * database's files into the copy), and sends the first to it, which loses nothing. [link] as for [leftoverBeside].
     */
    fun ranOnBeside(name: String, found: List<String>, link: Pair<String, String>? = null): String {
        val files = found.joinToString(" and ")
        return linkSaid(link) +
            "Left over beside the database: $files. " +
            "If the server is running, stop the server (and anything else that has the database open) first. " +
            "If you have just put a copy of $name back and the server has not run on it since, that copy is one of a live " +
            "$name, not a nightly snapshot, and these files are the replaced database's: do not run `andvari admin status`; " +
            "move $files out of this folder and keep them, copy the nightly snapshot into place as $name (copy it, never " +
            "move it, and keep it until the restore has worked), then run `andvari admin restored` again. Otherwise the " +
            "server has run on this database and these files hold its last changes: move nothing and copy nothing; run " +
            "`andvari admin status` once, which takes them into the database, then run `andvari admin restored` again. " +
            "Nothing was changed."
    }

    private fun linkSaid(link: Pair<String, String>?): String =
        link?.let { (path, file) -> "$path is a link to $file: the files named here lie beside that file. " } ?: ""

    /**
     * Whether [file]'s header says write-ahead mode ([Db.headerSaysWriteAhead]). A header that cannot be read does not
     * say so: the run then gives the line every caller gives, as before, and still opens nothing.
     */
    private fun headerSaysWriteAhead(file: File): Boolean = try {
        Db.headerSaysWriteAhead(file)
    } catch (e: java.io.IOException) {
        false
    }

    fun run(config: Config, clock: Clock, out: PrintStream) {
        // Before anything is looked at or opened: a path that is not plain is refused (Db.isPlainPath).
        Db.plainPathRefusal(config.dbPath)?.let { throw HostCli.Refused(it) }
        val given = File(config.dbPath)
        val noDatabase = "no database at ${config.dbPath} (put the backup's andvari.db back there first)"
        // The file the path stands for, links followed (also a link whose target does not exist yet): SQLite opens that
        // file and uses the files beside it, so the command looks there, and works on that file from here on.
        val file = Db.resolved(given) ?: throw HostCli.Refused(HostCli.cannotOpen(config.dbPath, Db.UNRESOLVED_LINKS))
        if (file.exists() && !file.isFile) throw HostCli.Refused(noDatabase)
        // Before anything opens the file: SQLite would apply what lies beside it. Said also where the file is missing, so
        // that files left beside a missing database are named before a backup's file is put back beside them.
        val found = LEFTOVERS.filter { File(file.path + it).exists() }.map { file.name + it }
        if (found.isNotEmpty()) {
            val link = Db.linkOf(given, file)
            throw HostCli.Refused(
                if ("${file.name}-journal" !in found && headerSaysWriteAhead(file)) ranOnBeside(file.name, found, link)
                else leftoverBeside(file.name, found, link),
            )
        }
        if (!file.isFile) throw HostCli.Refused(noDatabase)
        // SQLite's integrity check, the one the snapshot command runs on a new snapshot, on the put-back file before
        // anything changes it, opened so that nothing in its folder changes; a file that fails is refused as it lies.
        val checked = Identity.of(file)
        checkFailure(file, IntegrityCheck.onFileAsItIs(file))?.let { throw HostCli.Refused(it) }
        betweenCheckAndLock()
        val seen = Seen.of(file)

        val c = try {
            // Opened by its URI ([Db.address]), as the integrity check opens it: the file the links led to, whose own name
            // may hold a `?` or end in a space, so the file checked is the file opened.
            DriverManager.getConnection(Db.address(file.path), Db.byUri())
        } catch (e: SQLException) {
            throw HostCli.Refused(openFailed(e, file, seen))
        }
        val (nowMs, done) = try {
            val failure = try {
                // The first statement that reads the file takes its lock in this mode: refused at once when another
                // process has the file open.
                c.createStatement().use { st ->
                    st.execute("PRAGMA busy_timeout=0")
                    st.execute("PRAGMA locking_mode=EXCLUSIVE")
                    st.execute("PRAGMA foreign_keys=ON")
                    st.execute("PRAGMA synchronous=FULL")
                    st.execute("PRAGMA secure_delete=ON")
                    st.execute("BEGIN EXCLUSIVE")
                }
                c.count("SELECT COUNT(*) FROM sqlite_master")
                null
            } catch (e: SQLException) {
                e
            }
            if (failure != null) {
                runCatching { c.close() }
                throw HostCli.Refused(openFailed(failure, file, seen))
            }
            // The lock is held from here to the commit. The file it holds must be the one the check read: the same file,
            // of the same length and time, or the run stops before its first change.
            if (Identity.of(file) != checked) {
                runCatching { c.createStatement().use { it.execute("ROLLBACK") } }
                runCatching { c.close() }
                throw HostCli.Refused(
                    "the database ${file.path} changed between its integrity check and this run (another process wrote to it or " +
                        "replaced it); this run changed nothing in it: run `andvari admin restored` again",
                )
            }
            // The one reading of the host's clock for this run, under the lock: the number is worked out from it, and the
            // run prints it.
            val nowMs = clock.now()
            nowMs to inTransaction(c, nowMs, file, config)
        } finally {
            runCatching { c.close() }
        }
        val unclaimed = done.unclaimed ?: error("the files were not set aside")

        out.println("Set for the first start after a restore; nothing was removed:")
        if (done.caughtUp.isNotEmpty()) out.println("  ${Db.broughtUp(done.caughtUp)} (as the server's start does)")
        out.println("  sessions ended: ${done.sessions} (of every account, the operator's included)")
        out.println("  devices marked signed out: ${done.devices}")
        out.println("  links in progress closed: ${done.links}")
        out.println("  device links in progress closed: ${done.deviceLinks}")
        out.println("  requests for the operator's help closed: ${done.requests}")
        done.moved?.let { out.println("  $it") }
        out.println("  $UNCLAIMED_LINE ${unclaimed.folder.path}: ${unclaimed.moved}")
        if (unclaimed.renamed > 0) out.println("  ${renamedLine(unclaimed.renamed, unclaimed.folder)}")
        if (unclaimed.earlier > 0) out.println("  ${earlierLine(unclaimed.earlier, unclaimed.folder)}")
        out.println("  change counter raised from ${done.revFrom} to ${done.revTo}")
        // The time this host's clock read at this run, the reading the
        // new number was worked out from, as the record line writes its time (an ISO-8601 instant in UTC), so that an
        // operator can see a wrong clock.
        out.println("  this host's clock at this run: ${Instant.ofEpochMilli(nowMs)} (UTC)")
        out.println("Recorded in the server's own settings (`andvari admin status` shows it):")
        out.println(done.record)
        out.println(
            "Start the server. Then, before you tell your members to sign in again, look at every account's devices list and revoke " +
                "again every device revoked after the backup (see the self-hosting guide).",
        )
    }

    /** The whole act in the exclusive transaction begun on [c], committed; rolled back on any failure, and said so. */
    private fun inTransaction(c: Connection, nowMs: Long, file: File, config: Config): Done {
        // What the set-aside did, kept outside the act: its moves stay when the act is rolled back.
        var setAsideDone: SetAside? = null
        val d = try {
            // The database must belong to this server (InstanceTie), decided by reading only before anything in it
            // changes; what was accepted is kept with the act: one without a tie yet is tied to this server, one tied to
            // this server's earlier origin (see InstanceTie.judge) has its tie moved.
            var verdict: InstanceTie.Verdict? = null
            val d = apply(c, nowMs) { tx ->
                verdict = InstanceTie.judge(tx, config, CoreTrust()).also { v -> v.refusal?.let { throw HostCli.Refused(it) } }
            }
            d.moved = InstanceTie.keep(c, config, Audit(Clock { nowMs }, config.auditLogIds), verdict ?: error("the database was not judged"))
            // Before the act is kept: every file in the blobs folder that no attachment row of the put-back database
            // names (one attached after the backup was taken) is set aside, out of the sweep's reach. Where that fails,
            // the act is rolled back and the database stays as it was, still refused, so no sweep runs on those files.
            d.unclaimed = setAside(config, d.named).also { setAsideDone = it }
            c.createStatement().use { it.execute("COMMIT") }
            d
        } catch (t: Throwable) {
            val rolledBack = runCatching { c.createStatement().use { it.execute("ROLLBACK") } }
            // A database that cannot be read: said so, and the way back is the backup's file, whatever the rollback did.
            if (unreadable(t)) {
                throw HostCli.Refused("the database ${file.path} could not be read (${t.message}): do not start the server; ${copyBack(file)}")
            }
            // SQLite ends a transaction itself on some failures; then there is nothing left to roll back.
            val back = rolledBack.isSuccess || rolledBack.exceptionOrNull()?.message?.contains("no transaction is active") == true
            if (!back) {
                throw HostCli.Refused(
                    "the run failed (${t.message}) and could not be rolled back (${rolledBack.exceptionOrNull()?.message}): do not start " +
                        "the server; run `andvari admin restored` again and do what it says",
                )
            }
            if (t is HostCli.Refused) throw t
            // A failure after the set-aside moved files (the COMMIT): the database is as it was, but the moved files stay
            // in the folder, so "nothing was changed" would be untrue there.
            val kept = setAsideDone
            if (kept != null && kept.moved > 0) throw HostCli.Refused(rolledBackAfterSetAside(kept.moved, kept.folder, t.message ?: t.javaClass.name))
            throw HostCli.Refused("the run failed (${t.message}) and was rolled back: nothing was changed")
        }
        // Every check passed and the act is kept: the database is switched to write-ahead mode, as the server leaves it,
        // and so is no longer refused as a put-back backup (Db). A failed check above left it as it was, still refused.
        val mode = runCatching { c.createStatement().use { st -> st.executeQuery("PRAGMA journal_mode=WAL").use { rs -> if (rs.next()) rs.getString(1) else null } } }
        if (!mode.getOrNull().equals("wal", ignoreCase = true)) {
            throw HostCli.Refused(
                "the restore was recorded, but the database ${file.path} couldn't be switched to write-ahead mode " +
                    "(${mode.exceptionOrNull()?.message ?: mode.getOrNull()}): run `andvari admin restored` again",
            )
        }
        return d
    }

    /**
     * What [setAside] did: the folder; [moved], the files this run moved into it; [earlier], the files in it before this
     * run that no attachment row of the put-back database names (those an earlier run moved, a run that was rolled back
     * or a restore of another backup included); and [renamed], the files this run kept there under a new name because
     * their own was taken.
     */
    internal class SetAside(val folder: File, val moved: Int, val earlier: Int, val renamed: Int)

    /**
     * The refusal when files could not be set aside, for several files: `<n>` the files not set aside, `<folder>` the
     * folder, `<reason>` the first failure's cause ([setAsideFailed], [reasonOf]).
     */
    const val SET_ASIDE_FAILED_MANY =
        "could not set aside <n> files that aren't attached to anything in the snapshot into <folder> (<reason>). The restore isn't finished, so the server still won't start: make <folder> a folder andvari can write to, with room on the disk, then run `andvari admin restored` again (it's safe to run again)"

    /** The refusal when one file could not be set aside ([SET_ASIDE_FAILED_MANY] for one). */
    const val SET_ASIDE_FAILED_ONE =
        "could not set aside 1 file that isn't attached to anything in the snapshot into <folder> (<reason>). The restore isn't finished, so the server still won't start: make <folder> a folder andvari can write to, with room on the disk, then run `andvari admin restored` again (it's safe to run again)"

    /**
     * The refusal when the run failed after the set-aside moved several files (its COMMIT failed) and was rolled back:
     * `<reason>` the failure, `<n>` the files moved, `<folder>` where they stay ([rolledBackAfterSetAside]). The database
     * is as it was and still refused; a run again counts those files as set aside by an earlier run ([EARLIER_MANY]).
     */
    const val ROLLED_BACK_SET_ASIDE_MANY =
        "the run failed (<reason>), and the database is back as it was, so the server still won't start. <n> files that aren't attached to anything in the snapshot were already moved to <folder> and stay there. Run `andvari admin restored` again (it's safe to run again)"

    /** The refusal when the run failed after the set-aside moved one file ([ROLLED_BACK_SET_ASIDE_MANY] for one). */
    const val ROLLED_BACK_SET_ASIDE_ONE =
        "the run failed (<reason>), and the database is back as it was, so the server still won't start. 1 file that isn't attached to anything in the snapshot was already moved to <folder> and stays there. Run `andvari admin restored` again (it's safe to run again)"

    /** The refusal for a rolled-back run after [n] files were moved into [folder], with [reason]; each mark filled once. */
    fun rolledBackAfterSetAside(n: Int, folder: File, reason: String): String {
        val fill = mapOf("n" to n.toString(), "folder" to folder.path, "reason" to reason)
        return Regex("<(n|folder|reason)>").replace(if (n == 1) ROLLED_BACK_SET_ASIDE_ONE else ROLLED_BACK_SET_ASIDE_MANY) {
            fill.getValue(it.groupValues[1])
        }
    }

    /** The cause in the refusal when the command may not write: a permission is missing. */
    const val REASON_NOT_ALLOWED = "andvari isn't allowed to write there"

    /** The cause in the refusal when something that is not a folder stands where the folder should be. */
    const val REASON_NOT_A_FOLDER = "it's a file, not a folder"

    /** The cause in the refusal when the disk is full. */
    const val REASON_NO_SPACE = "no space left on the disk"

    /** The line under [UNCLAIMED_LINE] when several files were kept under a new name: `<n>` how many, `<folder>` where. */
    const val RENAMED_MANY =
        "<n> of them had the same name as a file already in <folder>, so they were kept under new names ending in .1, .2 and so on"

    /** The line under [UNCLAIMED_LINE] when one file was kept under a new name. */
    const val RENAMED_ONE =
        "1 of them had the same name as a file already in <folder>, so it was kept under a new name ending in .1 or the next free number"

    /** The refusal for [n] files not set aside into [folder], the first failure's [reason] given last, so nothing in it is replaced. */
    fun setAsideFailed(n: Int, folder: File, reason: String): String =
        (if (n == 1) SET_ASIDE_FAILED_ONE else SET_ASIDE_FAILED_MANY.replace("<n>", n.toString()))
            .replace("<folder>", folder.path).replace("<reason>", reason)

    /** The line that says [n] files were kept under a new name in [folder]. */
    fun renamedLine(n: Int, folder: File): String =
        (if (n == 1) RENAMED_ONE else RENAMED_MANY.replace("<n>", n.toString())).replace("<folder>", folder.path)

    /**
     * The refusal when a file in the blobs folder could not be moved out of it because of that file itself (it cannot be
     * read, or cannot be removed once its new name holds it): `<file>` the file's name, `<blobs>` the blobs folder,
     * `<reason>` the cause ([sourceReasonOf]).
     */
    const val SOURCE_FAILED =
        "could not move <file> out of <blobs> (<reason>). The restore isn't finished, so the server still won't start: make sure andvari can read and remove the files in <blobs>, then run `andvari admin restored` again (it's safe to run again)"

    /** The cause in [SOURCE_FAILED] when a permission on the file in the blobs folder is missing. */
    const val REASON_SOURCE_NOT_ALLOWED = "andvari isn't allowed to read or remove it"

    /** The refusal [SOURCE_FAILED] for the file [name] in the blobs folder [blobs], with [reason]; each mark filled once. */
    fun sourceFailed(name: String, blobs: File, reason: String): String {
        val fill = mapOf("file" to name, "blobs" to blobs.path, "reason" to reason)
        return Regex("<(file|blobs|reason)>").replace(SOURCE_FAILED) { fill.getValue(it.groupValues[1]) }
    }

    /** The line under [UNCLAIMED_LINE] when the folder already held several files no row names before this run. */
    const val EARLIER_MANY = "<m> more files in <folder> were set aside by an earlier run, perhaps of another backup"

    /** The line under [UNCLAIMED_LINE] when the folder already held one such file. */
    const val EARLIER_ONE = "1 more file in <folder> was set aside by an earlier run, perhaps of another backup"

    /** The line that says [m] files no row names were in [folder] before this run. */
    fun earlierLine(m: Int, folder: File): String =
        (if (m == 1) EARLIER_ONE else EARLIER_MANY.replace("<m>", m.toString())).replace("<folder>", folder.path)

    /** The path [p] made whole, for comparing where a failure was. */
    private fun whole(p: String): java.nio.file.Path = java.nio.file.Path.of(p).toAbsolutePath().normalize()

    /** Whether the system's words of [e] say the disk is full. */
    private fun noSpace(e: Throwable): Boolean =
        listOfNotNull(e.message, (e as? java.nio.file.FileSystemException)?.reason)
            .any { it.contains("No space left on device", ignoreCase = true) }

    /**
     * The cause of the failure [e] in plain words: a missing permission on [folder] or on a path inside it, something
     * that is not a folder at [folder]'s path, a full disk; any other failure in the system's own words.
     */
    internal fun reasonOf(e: Throwable, folder: File): String {
        val failed = (e as? java.nio.file.FileSystemException)?.file
        val onFolder = failed == folder.path
        val inFolder = failed != null && whole(failed).startsWith(whole(folder.path))
        return when {
            e is java.nio.file.AccessDeniedException && inFolder -> REASON_NOT_ALLOWED
            (e is java.nio.file.NotDirectoryException || e is java.nio.file.FileAlreadyExistsException) && onFolder -> REASON_NOT_A_FOLDER
            noSpace(e) -> REASON_NO_SPACE
            else -> e.message ?: e.javaClass.name
        }
    }

    /** The cause of a failure [e] on a file in the blobs folder: a missing permission; else the system's own words. */
    internal fun sourceReasonOf(e: Throwable): String =
        if (e is java.nio.file.AccessDeniedException) REASON_SOURCE_NOT_ALLOWED else e.message ?: e.javaClass.name

    /**
     * The refusal for [n] files not set aside into [folder] from [blobs], after the first failure [e]. A failure on
     * [folder] or inside it, a full disk (the copy writes into [folder]) and any failure on another path give
     * [setAsideFailed]; so does a failure whose other file is [folder] or inside it, whatever its file is (a copy that
     * cannot write, for a quota or a size limit, names the source as its file and the target as its other file). A
     * failure on a file in [blobs] itself (it cannot be read, or cannot be removed after its new name holds it) gives
     * [sourceFailed] for that file. A name loop that found no free name is not a failure on a path, so it gives
     * [setAsideFailed] with its own message.
     */
    internal fun stopOf(e: Throwable, n: Int, folder: File, blobs: File): String {
        val failed = (e as? java.nio.file.FileSystemException)?.file?.let(::whole)
        val other = (e as? java.nio.file.FileSystemException)?.otherFile?.let(::whole)
        val inFolder = listOfNotNull(failed, other).any { it.startsWith(whole(folder.path)) }
        val inBlobs = failed != null && failed.parent == whole(blobs.path)
        return if (failed != null && inBlobs && !inFolder && !noSpace(e)) {
            sourceFailed(failed.fileName.toString(), blobs, sourceReasonOf(e))
        } else {
            setAsideFailed(n, folder, reasonOf(e, folder))
        }
    }

    /** The folder beside the blobs folder that files no attachment row names are moved into. */
    fun unclaimedFolder(config: Config): File = File(File(config.blobDir).absoluteFile.parentFile, UNCLAIMED_FOLDER)

    /** The name of [unclaimedFolder]. */
    const val UNCLAIMED_FOLDER = "blobs-unclaimed"

    /** The start of the line that says how many files were moved into [unclaimedFolder]; the folder and the count follow. */
    const val UNCLAIMED_LINE = "files not attached to anything in the snapshot, moved to"

    /** The attachment id a file in the blobs folder stands for: its name up to the first dot, as the sweep reads it. */
    private fun idOf(f: File): String = f.name.substringBefore('.')

    /**
     * Moves every file in the blobs folder whose attachment id ([idOf]) is not in [named] into [unclaimedFolder],
     * unchanged. A file goes under its own name, or, where that name is taken there, under the first free one of
     * `<name>.1`, `<name>.2`, and so on; no file is written over and none is deleted. The sweep lists the blobs folder
     * only, so it never reaches them.
     *
     * Each name is taken by an act that fails when the name exists ([moveUnder]), and a taken name moves on to the next,
     * so no file can be written over between a look and the move. Where the folder cannot be made, or a file cannot be
     * moved for another cause, it throws the refusal for the files not moved that the first failure gives ([stopOf]),
     * after it tried every one: the caller then keeps nothing, so the database stays refused and no sweep runs on a file
     * left in the blobs folder. A run after the cause is fixed moves the files still there: running the command again is
     * safe. It counts the files it moved apart from those the folder held before it, which an earlier run moved.
     */
    private fun setAside(config: Config, named: Set<String>): SetAside {
        val folder = unclaimedFolder(config)
        val blobs = File(config.blobDir).absoluteFile
        val files = blobs.listFiles()?.filter { it.isFile && idOf(it) !in named }.orEmpty()
        // Those an earlier run set aside, counted before this run moves any.
        val earlier = (folder.listFiles() ?: emptyArray()).count { it.isFile && idOf(it) !in named }
        if (files.isEmpty()) return SetAside(folder, 0, earlier, 0)
        try {
            makeFolder(folder)
        } catch (e: Exception) {
            throw HostCli.Refused(stopOf(e, files.size, folder, blobs))
        }
        var moved = 0
        var renamed = 0
        var firstFailure: Throwable? = null
        for (f in files.sortedBy { it.name }) {
            // One name more than the folder holds is always free, so the names tried end.
            val bound = (folder.list()?.size ?: 0) + 1
            var k = 0
            while (true) {
                val target = File(folder, if (k == 0) f.name else "${f.name}.$k")
                val taken = try {
                    moveUnder(f, target)
                } catch (e: Exception) {
                    if (firstFailure == null) firstFailure = e
                    break
                }
                if (!taken) {
                    moved++
                    if (k > 0) renamed++
                    break
                }
                k++
                if (k > bound) {
                    if (firstFailure == null) firstFailure = java.io.IOException("no free name for ${f.name} in ${folder.path}")
                    break
                }
            }
        }
        firstFailure?.let { throw HostCli.Refused(stopOf(it, files.size - moved, folder, blobs)) }
        return SetAside(folder, moved, earlier, renamed)
    }

    /** Makes [folder] where it is missing, open to its owner only; one that is there already is kept as it is. */
    private fun makeFolder(folder: File) {
        val p = folder.toPath()
        if (java.nio.file.Files.isDirectory(p)) return
        val own = java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
            java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"),
        )
        try {
            java.nio.file.Files.createDirectory(p, own)
        } catch (e: UnsupportedOperationException) {
            java.nio.file.Files.createDirectory(p)
        }
    }

    /**
     * Moves [f] to [target] only where no file has that name: true when the name was taken (nothing moved, nothing
     * changed), false when [f] is now at [target]. The name is taken by a hard link, which fails when the name exists;
     * where no link can be made (another file system), by a copy that creates the file only where none exists. Then [f]
     * is let go from the blobs folder, only once the new name holds it. Where that fails, the new name made here is let go
     * again, so the file stays where it was, and the failure is thrown, as is any other; a copy that fails leaves [f]
     * where it was.
     *
     * A copy is forced to the disk before [f] is removed ([forceToDisk]): its bytes, and the entry of its name in the
     * folder. Without that, a power cut soon after the removal could leave only an empty copy, or no copy, of a file whose
     * original is gone: the system may write the removal to the disk before the copy's bytes. Where the copy cannot be
     * forced, it is let go again and [f] stays where it was.
     */
    private fun moveUnder(f: File, target: File): Boolean {
        val from = f.toPath()
        val to = target.toPath()
        var copied = false
        try {
            java.nio.file.Files.createLink(to, from)
        } catch (e: java.nio.file.FileAlreadyExistsException) {
            return true
        } catch (e: Exception) {
            try {
                java.nio.file.Files.copy(from, to, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES)
            } catch (e: java.nio.file.FileAlreadyExistsException) {
                return true
            }
            copied = true
        }
        if (copied) {
            try {
                forceToDisk(to)
            } catch (e: Exception) {
                runCatching { java.nio.file.Files.delete(to) }
                throw e
            }
        }
        try {
            java.nio.file.Files.delete(from)
        } catch (e: Exception) {
            runCatching { java.nio.file.Files.delete(to) }
            throw e
        }
        return false
    }

    /**
     * Forces the [copy]'s bytes to the disk, then the entry of its name in its folder. A platform that cannot open or force
     * a folder (Windows gives an IOException for it) skips the folder's part only; a failure to force the copy itself is
     * thrown.
     */
    private fun forceToDisk(copy: java.nio.file.Path) {
        java.nio.channels.FileChannel.open(copy, java.nio.file.StandardOpenOption.READ).use { it.force(true) }
        try {
            java.nio.channels.FileChannel.open(copy.parent, java.nio.file.StandardOpenOption.READ).use { it.force(true) }
        } catch (e: java.io.IOException) {
            // The platform's answer for a folder's fsync; the copy's own bytes are already on the disk.
        }
    }

    /** The length and time of the database file, and whether anything lies beside it: what "left as it was" compares. */
    private data class Seen(val length: Long, val modified: Long, val beside: Boolean) {
        companion object {
            fun of(f: File) = Seen(f.length(), f.lastModified(), LEFTOVERS.any { File(f.path + it).exists() })
        }
    }

    /**
     * Called once the integrity check has passed and before the opening that takes the lock. Only the tests set it, to
     * change the file in that instant; the server's program never does, and no setting, variable of the environment or
     * option of a command reaches it.
     */
    @Volatile
    internal var betweenCheckAndLock: () -> Unit = {}

    /** Which file the database is (its file key), its length and its time: what the check read and the lock must hold. */
    private data class Identity(val key: Any?, val length: Long, val modified: Long) {
        companion object {
            fun of(f: File): Identity {
                val a = java.nio.file.Files.readAttributes(f.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java)
                return Identity(a.fileKey(), a.size(), a.lastModifiedTime().toMillis())
            }
        }
    }

    /** At most this many characters of what SQLite said go into a refusal's line. */
    private const val SAID_AT_MOST = 300

    private fun cut(s: String): String = if (s.length <= SAID_AT_MOST) s else s.take(SAID_AT_MOST) + "…"

    /**
     * The refusal for a put-back file that did not pass the integrity check ([IntegrityCheck.onFileAsItIs]), null when it
     * passed. Each says what was found, in SQLite's own first words, that nothing was changed, and the way back.
     */
    private fun checkFailure(file: File, result: IntegrityCheck.Result): String? {
        val nothing = "nothing was changed: do not start the server; ${copyBack(file)}"
        val wayBack = "$nothing; the backup to take is the newest snapshot that passes `PRAGMA integrity_check`"
        return when (result) {
            // Read in the check's own opening, before anything opens the file for writing.
            // Such a file passes the integrity check, so the way back names a snapshot this refusal would not refuse again. A
            // database with another build's marker has a second way: the version that made it (after a failed update, no
            // snapshot of this build may exist).
            is IntegrityCheck.Result.Passed -> if (result.baseline == Db.BASELINE) null else
                "the database ${file.path} is not a database of this build (baseline ${result.baseline?.let { "'$it'" } ?: "none"}, " +
                    "this build expects '${Db.BASELINE}'); $nothing; the backup to take is the newest snapshot that a server of this " +
                    "build made and that passes `PRAGMA integrity_check`" +
                    (if (result.baseline != null) ", or run the version of andvari that made this database" else "")
            IntegrityCheck.Result.Empty -> "the database ${file.path} is empty (0 bytes), so it is no database to restore; $wayBack"
            is IntegrityCheck.Result.Faults ->
                "the database ${file.path} did not pass SQLite's integrity check, which found faults in it (it answered: " +
                    "${cut(result.answers.joinToString("; "))}); $wayBack"
            is IntegrityCheck.Result.Unreadable -> when (result.code) {
                SQLITE_NOTADB -> "${file.path} is not an SQLite database (${cut(result.message)}); $wayBack"
                SQLITE_CORRUPT ->
                    "the database ${file.path} could not be read: it did not pass SQLite's integrity check (${cut(result.message)}); $wayBack"
                else -> "could not open the database ${file.path} for its integrity check (${cut(result.message)}); nothing was changed"
            }
        }
    }

    /** The files SQLite leaves beside a database: none may lie there when the command begins. */
    internal val LEFTOVERS = listOf("-wal", "-shm", "-journal")

    /** What an opening failure is reported as: busy or locked is another process; anything else says what it was. */
    private fun openFailed(e: SQLException, file: File, seen: Seen): String {
        val code = e.errorCode and 0xff
        if (code == SQLITE_BUSY || code == SQLITE_LOCKED) return "$RUNNING (${e.message})"
        val asItWas = Seen.of(file) == seen
        val changed = if (asItWas) "; nothing was changed" else "; the database file or its folder changed while it was opened: keep this copy apart and put the backup's file back again"
        val copyBack = if (asItWas && (code == SQLITE_NOTADB || code == SQLITE_CORRUPT)) ": ${copyBack(file)}" else ""
        return when (code) {
            SQLITE_NOTADB -> "${file.path} is not an SQLite database (${e.message})$changed$copyBack"
            SQLITE_CORRUPT -> "the database ${file.path} could not be read (${e.message})$changed$copyBack"
            else -> "could not open the database ${file.path} (${e.message})$changed"
        }
    }

    private fun copyBack(file: File) = "copy the backup's ${file.name} into place again, then run `andvari admin restored` again"

    /** The failure of a run that could not read the database: [t] or one of its causes is SQLite's "corrupt" or "not a database". */
    private fun unreadable(t: Throwable): Boolean = generateSequence(t) { it.cause }.filterIsInstance<SQLException>()
        .any { (it.errorCode and 0xff) in setOf(SQLITE_CORRUPT, SQLITE_NOTADB) }

    private const val SQLITE_BUSY = 5
    private const val SQLITE_LOCKED = 6
    private const val SQLITE_CORRUPT = 11
    private const val SQLITE_NOTADB = 26

    /** The whole act, inside the caller's exclusive transaction on [c]. */
    internal fun apply(c: Connection, nowMs: Long, belongs: (Connection) -> Unit = {}): Done {
        // "Baseline none" only for a database with no settings table: one whose settings table cannot be read fails here
        // with SQLite's own error, which the caller says as "could not be read", with the way back.
        val hasMeta = c.count("SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='meta'") > 0
        val baseline = if (hasMeta) c.queryOne("SELECT value FROM meta WHERE key='baseline'") { it.getString(1) } else null
        if (baseline != Db.BASELINE) {
            throw HostCli.Refused(
                "this is not a database of this build (baseline ${baseline ?: "none"}, this build expects ${Db.BASELINE}); nothing was changed",
            )
        }
        // Whose database it is, checked before anything in it changes ([belongs] throws to refuse it).
        belongs(c)
        // A database an earlier development build of this baseline made is brought up to it first, as the server's start does.
        val caughtUp = SessionChains.carryFromRetiredColumn(c) + BaselineCatchUp.run(c) + Assisted.returnOldFormAnswers(c)

        val sessions = c.exec("UPDATE sessions SET revokedAt=? WHERE revokedAt IS NULL", nowMs)
        val devices = c.exec("UPDATE devices SET signedOutAt=? WHERE signedOutAt IS NULL AND revokedAt IS NULL", nowMs)
        val links = c.exec("UPDATE links SET state='revoked', stateChangedAt=? WHERE state IN ('open','answered')", nowMs)
        c.exec("DELETE FROM device_link_kems")
        val deviceLinks = c.exec("DELETE FROM device_links")
        // Requests for the operator's help, as a password change cancels them but for every account, counted once: one past
        // its mailed code (waiting or answered) is ended as refused, its answer dropped, so no commit can succeed; one before
        // it is marked cancelled. A decoy (no account) is left as it was.
        val requests =
            c.exec("UPDATE recovery_requests SET state='vetoed', codeMac=NULL, sealed=NULL, commitHash=NULL WHERE userId IS NOT NULL AND state IN ('verified','fulfilled')") +
                c.exec("UPDATE recovery_requests SET cancelledAt=? WHERE userId IS NOT NULL AND state='unverified' AND cancelledAt IS NULL", nowMs)

        // The counter: from the highest number the database holds or its AUTOINCREMENT sequence has handed out (0 where
        // there is none), to the number [target] works out, as one row of `changes` whose time is 0, not the host's clock.
        // The housekeeping counts on a row's time never being later than that of a row numbered after it, and a host clock
        // that was ahead at the command and is put right later would break that for a row stamped with it; the time of the
        // command is kept in its record in `meta`. The refusal is thrown inside the transaction, which the caller rolls
        // back: nothing above is kept.
        val sequence = if (c.count("SELECT COUNT(*) FROM sqlite_master WHERE name='sqlite_sequence'") == 0L) 0L
        else c.queryOne("SELECT seq FROM sqlite_sequence WHERE name='changes'") { it.getLong(1) } ?: 0L
        val from = maxOf(currentRev(c), sequence, 0L)
        val to = when (val t = target(from, nowMs)) {
            is Target.To -> t.rev
            is Target.AboveTheCap -> throw HostCli.Refused(aboveTheCap(t, from, nowMs))
        }
        c.exec("INSERT INTO changes(rev,kind,entityId,vaultId,at) VALUES(?,'counter','jump',NULL,0)", to)
        // The jump's number, kept for every sync answer to serve; a later run replaces it with its own.
        c.exec("INSERT INTO meta(key,value) VALUES(?,?) ON CONFLICT(key) DO UPDATE SET value=excluded.value", LAST_JUMP_KEY, to.toString())

        val record = "${Instant.ofEpochMilli(nowMs)} sessions=$sessions devices=$devices links=$links deviceLinks=$deviceLinks requests=$requests"
        c.exec("INSERT INTO meta(key,value) VALUES(?,?) ON CONFLICT(key) DO UPDATE SET value=excluded.value", RECORD_KEY, record)
        val named = c.queryAll("SELECT attachmentId FROM attachments") { it.getString(1) }.toSet()
        return Done(sessions, devices, links, deviceLinks, requests, record, caughtUp, from, to, named)
    }
}
