package io.silencelen.andvari.backup

import io.silencelen.andvari.core.client.Backup
import io.silencelen.andvari.core.client.BackupException
import io.silencelen.andvari.core.client.FileBackupSource
import io.silencelen.andvari.core.crypto.createCryptoProvider
import java.io.File

/**
 * andvari backup-cli — OFFLINE reader of record for `.andvari` backup files
 * (spec 07 §3): until client restore ships, this is how a backup is proven restorable
 * and how its contents come back out. Same discipline as recovery-cli: no network I/O
 * anywhere (verified by test: no HTTP classes on the classpath); the decrypted vault
 * exists only in memory during a command — and on disk only where `extract` was
 * explicitly pointed.
 *
 * Commands:
 *   verify  <file.andvari> [--show-names]
 *                                       open the container + check EVERY attachment
 *                                       section's tag; summary table; exit 0 iff all good,
 *                                       1 with the spec error code otherwise. By default the
 *                                       table gives counts, ids, sizes and states only;
 *                                       --show-names adds vault names, the origin and file names
 *   dump    <file.andvari> [--secrets]  authenticated payload as pretty JSON on stdout.
 *                                       by default only ids, item types, vault kinds and
 *                                       roles, timestamps, counts, sizes, format versions and
 *                                       section numbers print; every other value is REDACTED
 *                                       to a word that says only whether it is set (see Redact);
 *                                       --secrets prints the whole payload IN THE CLEAR
 *   extract <file.andvari> <outDir>     write each embedded attachment to
 *                                       outDir/<itemName>-<attachmentName> (never overwrites)
 *
 * The passphrase is prompted: no-echo via the console when attached to a terminal,
 * else a plaintext line from stdin (piped use — same posture as recovery-cli's prompts).
 */

private val crypto = createCryptoProvider()

/** Help for verify's `--show-names`, printed after the flag in the usage: says the output then holds private names. */
internal const val SHOW_NAMES_HELP = "makes verify print private names: vault names, the server's address, and item and file names. Without it, verify names vaults and files only by id. Don't share output made with it."

/** A command's file argument (the first argument that is not [flag]) and whether [flag] was given. */
internal fun fileAndFlag(rest: List<String>, flag: String): Pair<String?, Boolean> =
    rest.firstOrNull { it != flag } to (flag in rest)

fun main(args: Array<String>) {
    try {
        when (args.getOrNull(0)) {
            "verify" -> {
                val (file, showNames) = fileAndFlag(args.drop(1), "--show-names")
                verify(file ?: die("missing argument: file.andvari"), showNames)
            }
            "dump" -> {
                val (file, secrets) = fileAndFlag(args.drop(1), "--secrets")
                dump(file ?: die("missing argument: file.andvari"), secrets)
            }
            "extract" -> extract(argOrDie(args, 1, "file.andvari"), argOrDie(args, 2, "outDir"))
            else -> die(
                """
                andvari backup-cli (OFFLINE — reader of record for .andvari backups, spec 07 §3)
                  verify  <file.andvari> [--show-names]  open + check every section; exit 0 iff all good
                  dump    <file.andvari> [--secrets]     the backup as JSON: only ids, types, roles, dates, counts, sizes, format versions and section numbers show; everything else shows as ••• or (empty)
                  extract <file.andvari> <outDir>        write embedded attachments out (never overwrites)

                --show-names $SHOW_NAMES_HELP

                --secrets prints every item and vault in full, as plain text on stdout: passwords,
                passkeys, card details, notes, names and web addresses. Use it only on a trusted
                machine, and only to recover a value. Without it, dump shows no titles, names,
                web addresses or secrets.
                """.trimIndent(),
            )
        }
    } catch (e: BackupException) {
        die(BackupInspect.errorLine(e.code, e.message))
    } catch (e: Exception) {
        die(BackupInspect.errorLine(null, e.message))
    }
}

private fun verify(path: String, showNames: Boolean) {
    val file = readBackupFile(path)
    val report = BackupInspect.verify(crypto, readPassphrase(), file)
    // The renderer escapes every payload-authored string before it reaches the terminal.
    print(BackupInspect.renderVerify(path, report, showNames))
    println()

    if (report.pass) {
        println("VERIFY PASS — header valid, payload authenticated, every attachment section's tag checked.")
    } else {
        die("VERIFY FAILED — see FAIL rows above; this file will not fully restore.")
    }
}

private fun dump(path: String, secrets: Boolean) {
    val file = readBackupFile(path)
    val opened = Backup.open(crypto, readPassphrase(), file)
    // Banner on stderr so stdout stays pure JSON (pipeable to jq/less).
    if (secrets) {
        System.err.println("WARNING: what follows is every item and vault in full, as plain text (--secrets).")
    } else {
        System.err.println("(Only ids, types, roles, dates, counts, sizes, format versions and section numbers show; everything else is ${Redact.MASK} or ${Redact.EMPTY}.)")
    }
    println(BackupInspect.dumpJson(opened.payload, secrets))
}

private fun extract(path: String, outDirPath: String) {
    val file = readBackupFile(path)
    val opened = Backup.open(crypto, readPassphrase(), file)
    val written = BackupInspect.extract(opened, File(outDirPath))
    if (written.isEmpty()) {
        println("no attachments embedded in this file (items-only backup)")
        return
    }
    for (w in written) println("wrote ${w.file} (${w.bytes} bytes)")
    println("${written.size} attachment(s) extracted to $outDirPath — plaintext now on disk; delete when done.")
}

/**
 * The file read part by part, never whole: one part in memory at a time, so a backup of any size is read. Its header and
 * its parts' lengths are read before the passphrase is asked, so a file too large for any backup (its items part, or
 * one file in it) is refused first, unread past them.
 */
private fun readBackupFile(path: String): FileBackupSource {
    val f = File(path)
    if (!f.isFile) die("no such file: $path")
    val source = FileBackupSource(f)
    try {
        Backup.frame(source, partsCutShort = true)
    } catch (e: BackupException) {
        if (e.code == Backup.ERR_TOO_LARGE) throw e
    }
    return source
}

/**
 * No-echo when a real console is attached to BOTH stdin and stdout; otherwise (piped stdin —
 * scripts/drills — OR, on JDK 17 where `System.console()` is null unless both streams are ttys,
 * a redirected stdout) a plaintext line from stdin, with the prompt on stderr so `dump ... >
 * payload.json` never captures the prompt. Caveat: TYPING the passphrase while stdout is
 * redirected takes this fallback and the terminal echoes it — we warn loudly (parity with
 * recovery-cli's readSecret).
 */
private fun readPassphrase(): String {
    System.console()?.let { console ->
        val chars = console.readPassword("Backup passphrase: ") ?: die("no input")
        return String(chars).also { chars.fill(' ') }
    }
    System.err.println(
        "WARNING: no secure console (stdout is redirected or not a terminal). If you TYPE the " +
            "passphrase here it WILL appear in your terminal scrollback. Pipe it via stdin instead, " +
            "or re-run without redirecting stdout.",
    )
    System.err.print("Backup passphrase: ")
    System.err.flush()
    return readlnOrNull() ?: die("no input")
}

private fun argOrDie(args: Array<String>, i: Int, name: String): String =
    args.getOrNull(i) ?: die("missing argument: $name")

private fun die(message: String): Nothing {
    System.err.println(message)
    kotlin.system.exitProcess(1)
}
