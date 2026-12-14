package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.MutationStatus
import io.silencelen.andvari.server.WipeOldAccountsSeam.Listed
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.sql.Connection
import java.sql.ResultSet
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The support of the tests of the host command that deletes named accounts still in the old sign-in form
 * (`Wipe*Test.kt`). Everything is the product's own: the server folder and its settings file made by
 * `andvari setup --test --stop-at-setup` ([BackupFixture.server]); accounts, devices, vaults, members, items and attached
 * files made through the server's routes; the host command line run in this process ([run]). The few rows the routes
 * cannot make here (a handover of the operator role, recovery requests) are written as the server writes them. Every
 * name the change brings is in [WipeOldAccountsSeam].
 *
 * The world, at [startMs] (the host's clock, read from the folder's test clock file):
 *  - [cardZero]: the account card 0 names; after a handover to [operator] it is a plain member. Old form.
 *  - [operator]: the operator account now (card 1 names it). Old form.
 *  - [oldOne]: old form, two devices; a personal vault with an item and a file ([oneHomeFile]); a shared vault it owns
 *    alone ([oneVault]) with an item and a file ([oneOwnFile]); a writer in [keepVault], where it wrote an item with a
 *    file ([oneInKeepFile]); two recovery requests (one verified, one waiting for its code).
 *  - [oldTwo]: old form, one device, a personal vault with an item, a writer in [keepVault].
 *  - [keep]: old form and NEVER named: owns [keepVault] (with an item and a file, [keepFile]), a personal vault with an
 *    item and a file ([keepHomeFile]), a verified recovery request, and a file uploaded and never named ([strayFile]).
 *  - [newOne]: an account in the new sign-in form, a personal vault with an item.
 *  - [oldThree]: old form, owns [threeVault] with [keep] as a member, an item and a file there ([threeFile]).
 *  - [oldFour] and [oldFive]: old form; [oldFour] owns [fourVault] with [oldFive] as its only other member, an item and a
 *    file there ([fourFile]).
 * Every attached file's time on disk is set to [startMs]. The host's clock is then set to [wipeMs], two days later, where every
 * run of the command happens.
 */
internal class WipeWorld private constructor(val server: BackupFixture.Server, val startMs: Long) {
    class Person(val email: String, val userId: String, val authKey: String, val devices: List<String>, val personalVaultId: String)

    /** What one run of the host command line answered. */
    class Ran(val code: Int, val out: String, val err: String) {
        val text: String get() = out + "\n" + err
        override fun toString() = "exit $code\n--- out\n$out\n--- err\n$err"
    }

    val wipeMs: Long = startMs + 2 * Clock.DAY_MS

    lateinit var cardZero: Person
    lateinit var operator: Person
    lateinit var oldOne: Person
    lateinit var oldTwo: Person
    lateinit var keep: Person
    lateinit var newOne: Person
    lateinit var oldThree: Person
    lateinit var oldFour: Person
    lateinit var oldFive: Person

    lateinit var oneVault: String
    lateinit var keepVault: String
    lateinit var threeVault: String
    lateinit var fourVault: String

    lateinit var oneHomeFile: String
    lateinit var oneOwnFile: String
    lateinit var oneInKeepFile: String
    lateinit var keepFile: String
    lateinit var keepHomeFile: String
    lateinit var threeFile: String
    lateinit var fourFile: String
    lateinit var strayFile: String

    lateinit var oneVerifiedRequest: String
    lateinit var oneWaitingRequest: String
    lateinit var keepRequest: String

    val config: Config get() = HostCli.configFrom(server.env)
    val blobs: File get() = File(config.blobDir)

    val everyone: List<Person> get() = listOf(cardZero, operator, oldOne, oldTwo, keep, newOne, oldThree, oldFour, oldFive)
    val everyVault: List<String> get() = everyone.map { it.personalVaultId } + listOf(oneVault, keepVault, threeVault, fourVault)
    val everyFile: List<String> get() = listOf(oneHomeFile, oneOwnFile, oneInKeepFile, keepFile, keepHomeFile, threeFile, fourFile, strayFile)
    val everyDevice: List<String> get() = everyone.flatMap { it.devices }

    // ---- running the command ------------------------------------------------------------------------------------------

    /** `andvari <argv>` as the host's command line runs it, in this process, with nothing from this process's environment. */
    fun tool(argv: List<String>): Ran {
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val before = System.err
        val code = synchronized(System::class.java) {
            System.setErr(PrintStream(err, true))
            try {
                HostCli.run(argv, PrintStream(out, true)) { null }
            } finally {
                System.setErr(before)
            }
        }
        return Ran(code, out.toString(), err.toString())
    }

    /** The command naming [names] exactly as given, acting only when [act], at the host clock's [at]. */
    fun wipe(names: List<String>, act: Boolean, at: Long = wipeMs): Ran {
        server.at(at)
        return tool(WipeOldAccountsSeam.argv(server.env, names, act))
    }

    /** The name the command takes for [p]. */
    fun name(p: Person): String = WipeOldAccountsSeam.nameOf(p.email, p.userId)

    /**
     * Precondition of every refusal test: the command exists, and its listing of one plain old-form account exits 0,
     * names that account, and changes nothing. Without it, a refusal test would pass on a command that does not exist.
     */
    fun commandIsThere() {
        val before = state()
        val r = wipe(listOf(name(oldTwo)), act = false)
        assertEquals(0, r.code, "precondition: the command lists a plain old-form account\n$r")
        assertTrue(WipeOldAccountsSeam.lists(r.out, Listed.ACCOUNT, oldTwo.email), "precondition: the listing names the account\n$r")
        assertEquals(before, state(), "precondition: a listing changes nothing")
    }

    // ---- what the folder holds ----------------------------------------------------------------------------------------

    /**
     * Everything "nothing changed" compares: every definition and every row of every table of the database (read on a
     * copy, so reading changes nothing), and every file of the attached-file folder and the mail folder with its bytes.
     */
    fun state(): List<String> {
        val db = BackupFixture.rows(BackupFixture.copyAside(server.db))
        val files = BackupFixture.tree(blobs).map { (k, v) -> "blobs/$k $v" }.sorted()
        val mail = BackupFixture.tree(File(server.data, "mail-sink")).map { (k, v) -> "mail/$k $v" }.sorted()
        return db + files + mail
    }

    /** [block] on a read-only look at a copy of the database as it is now. */
    fun <T> look(block: (Connection) -> T): T = BackupFixture.connect(BackupFixture.copyAside(server.db)).use(block)

    /** Every audit row of [kind] with an id above [afterId], as text: type, userId, deviceId, ip, meta. */
    fun auditRows(kind: String, afterId: Long = 0): List<String> = look { c ->
        c.queryAll("SELECT type,userId,deviceId,ip,meta FROM audit WHERE type=? AND id>? ORDER BY id", kind, afterId) { rs ->
            (1..5).joinToString(" ") { rs.getString(it) ?: "-" }
        }
    }

    /** Every audit row with an id above [afterId], as text. */
    fun auditRowsAfter(afterId: Long): List<String> = look { c ->
        c.queryAll("SELECT type,userId,deviceId,ip,meta FROM audit WHERE id>? ORDER BY id", afterId) { rs ->
            (1..5).joinToString(" ") { rs.getString(it) ?: "-" }
        }
    }

    fun lastAuditId(): Long = look { c -> c.count("SELECT COALESCE(MAX(id),0) FROM audit") }

    /**
     * The rows about the people [people] and the vaults [vaults] that a deletion of the accounts [gone] must leave as
     * they are: each person's account row, devices, sessions and their chains, recovery rows, kit, copies, own grants,
     * connections to anyone not gone; each vault's row (all but its change counter, which a removed member moves), items,
     * kept versions, attachment rows, log, and the grants of everyone not gone; and each of [files] on disk with its bytes.
     */
    fun untouched(people: List<Person>, vaults: List<String>, files: List<String>, gone: Set<String>): List<String> = look { c ->
        val out = ArrayList<String>()
        fun rows(label: String, sql: String, vararg args: Any?, drop: Set<String> = emptySet()) {
            out += c.queryAll(sql, *args) { rs -> "$label: " + text(rs, drop) }.filter { row -> gone.none { it in row } }.sorted()
        }
        for (p in people) {
            val u = p.userId
            rows("users", "SELECT * FROM users WHERE userId=?", u)
            rows("devices", "SELECT * FROM devices WHERE userId=?", u)
            rows("sessions", "SELECT * FROM sessions WHERE userId=?", u)
            rows("session_chains", "SELECT * FROM session_chains WHERE sessionId IN (SELECT sessionId FROM sessions WHERE userId=?)", u)
            for (t in listOf("member_recovery", "escrow", "personal_wrap", "account_state", "usage_ledger", "recovery_requests", "grants")) {
                rows(t, "SELECT * FROM $t WHERE userId=?", u)
            }
            rows("connections", "SELECT * FROM connections WHERE a=? OR b=?", u, u)
        }
        for (v in vaults) {
            rows("vaults", "SELECT * FROM vaults WHERE vaultId=?", v, drop = setOf("rev"))
            rows("items", "SELECT * FROM items WHERE vaultId=?", v)
            rows("item_versions", "SELECT * FROM item_versions WHERE itemId IN (SELECT itemId FROM items WHERE vaultId=?)", v)
            rows("attachments", "SELECT * FROM attachments WHERE vaultId=?", v)
            rows("vault_log", "SELECT * FROM vault_log WHERE vaultId=?", v)
            rows("grants", "SELECT * FROM grants WHERE vaultId=?", v)
        }
        for (f in files) out += "file $f " + File(blobs, f).let { if (it.isFile) "${it.length()} ${it.readBytes().contentHashCode()}" else "missing" }
        out
    }

    /**
     * Every place in the database whose text holds [needle]: `table.column`, once per cell. One cell is not counted: the
     * cached log state (`vaults.logState`) of a vault that is not purged. It is the replayed state of that vault's signed
     * log, which keeps a former member's id by its signatures; the server cannot rewrite it, and clearing the cache would
     * only last until the next entry caches the same state again. Everything else holding the id must be gone.
     */
    fun cellsHolding(needle: String): List<String> = look { c ->
        val tables = c.queryAll("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY name") { it.getString(1) }
        tables.flatMap { t ->
            c.queryAll("SELECT * FROM \"$t\"") { rs ->
                val md = rs.metaData
                val columns = (1..md.columnCount).associateBy { md.getColumnName(it) }
                val signedHistory = t == "vaults" && columns["purgedAt"]?.let { rs.getObject(it) } == null
                (1..md.columnCount).mapNotNull { i ->
                    val name = md.getColumnName(i)
                    if (signedHistory && name == "logState") return@mapNotNull null
                    (rs.getObject(i) as? String)?.takeIf { needle in it }?.let { "$t.$name" }
                }
            }.flatten()
        }
    }

    /** True when the attached file [aid] is on disk. */
    fun onDisk(aid: String): Boolean = File(blobs, aid).isFile

    /**
     * The server's own services over this folder with the clock at [at], as the server opens them, with no background
     * job: the hourly sweep is run by hand ([WipeOldAccountsSeam.sweep]). Closed after [block].
     */
    fun <T> servicesAt(at: Long, block: (Services) -> T): T {
        val s = Services(config, MutableClock(at), Db(config.dbPath), CoreTrust()).also { it.backgroundWorkers = false }
        try {
            return block(s)
        } finally {
            s.close()
        }
    }

    companion object {
        private fun text(rs: ResultSet, drop: Set<String>): String =
            (1..rs.metaData.columnCount).filter { rs.metaData.getColumnName(it) !in drop }.joinToString("|") { i ->
                rs.metaData.getColumnName(i) + "=" + when (val v = rs.getObject(i)) {
                    null -> "NULL"
                    is ByteArray -> v.joinToString("") { b -> "%02x".format(b) }
                    else -> v.toString()
                }
            }

        /** Uploads a file into [vaultId] for a new item of [me] there, then saves the item naming it. The file's id. */
        private suspend fun itemWithFile(c: HttpClient, me: Me, vaultId: String): String {
            val aid = uuid()
            val item = uuid()
            assertEquals(200, c.upload(me.token, aid, vaultId, item).status.value)
            assertEquals(MutationStatus.APPLIED, c.putItem(me, vaultId, item, listOf(aid)).status)
            return aid
        }

        private fun person(me: Me, vararg more: String): Person = Person(me.email, me.userId, me.authKey, listOf(me.deviceId) + more, me.personalVaultId)

        /** The world described above, in a new server folder. */
        fun build(): WipeWorld {
            val folder = BackupFixture.server()
            // Test accounts hash with fast figures: the folder's own floor is lowered to none, as the server tests run.
            HostCli.editEnvFile(folder.env, mapOf("ANDVARI_MIN_KDF_OPS" to "0", "ANDVARI_MIN_KDF_MEM" to "0"))
            val startMs = System.currentTimeMillis() / 60_000 * 60_000
            folder.at(startMs)
            val w = WipeWorld(folder, startMs)
            val config = HostCli.configFrom(folder.env)
            val svc = Services(config, clockFor(config), Db(config.dbPath), CoreTrust()).also { it.backgroundWorkers = false }
            try {
                svc.db.tx { c ->
                    if (c.queryOne("SELECT 1 FROM policies WHERE id=1") { 1 } == null) svc.policy.storeOn(c, svc.policy.defaults().copy(kdfParams = TestKit.FAST_KDF))
                }
                lateinit var op: Me
                lateinit var opNow: Me
                lateinit var one: Me
                lateinit var two: Me
                lateinit var kept: Me
                lateinit var fresh: Me
                lateinit var three: Me
                lateinit var four: Me
                lateinit var five: Me
                lateinit var oneSecondDevice: String
                testApplication {
                    application { andvariModule(svc) }
                    val c = client
                    op = Flow.finishSetup(c, svc)
                    opNow = Flow.member(c, svc, "operator.now@example.com")
                    one = Flow.member(c, svc, "old.one@example.com")
                    oneSecondDevice = c.login(one).deviceId
                    two = Flow.member(c, svc, "old.two@example.com")
                    kept = Flow.member(c, svc, "keep@example.com")
                    fresh = Flow.member(c, svc, "new.one@example.com")
                    three = Flow.member(c, svc, "old.three@example.com")
                    four = Flow.member(c, svc, "old.four@example.com")
                    five = Flow.member(c, svc, "old.five@example.com")

                    val kv = SharedVault(c, svc, kept).create()
                    kv.add(one)
                    kv.add(two)
                    w.keepVault = kv.vaultId
                    w.keepFile = itemWithFile(c, kept, kv.vaultId)
                    w.oneInKeepFile = itemWithFile(c, one, kv.vaultId)
                    w.keepHomeFile = itemWithFile(c, kept, kept.personalVaultId)
                    w.strayFile = uuid().also { assertEquals(200, c.upload(kept.token, it, kept.personalVaultId, uuid()).status.value) }

                    w.oneHomeFile = itemWithFile(c, one, one.personalVaultId)
                    val ov = SharedVault(c, svc, one).create()
                    w.oneVault = ov.vaultId
                    w.oneOwnFile = itemWithFile(c, one, ov.vaultId)

                    assertEquals(MutationStatus.APPLIED, c.putItem(two, two.personalVaultId).status)
                    assertEquals(MutationStatus.APPLIED, c.putItem(fresh, fresh.personalVaultId).status)

                    val tv = SharedVault(c, svc, three).create()
                    tv.add(kept)
                    w.threeVault = tv.vaultId
                    w.threeFile = itemWithFile(c, three, tv.vaultId)

                    val fv = SharedVault(c, svc, four).create()
                    fv.add(five)
                    w.fourVault = fv.vaultId
                    w.fourFile = itemWithFile(c, four, fv.vaultId)
                }

                // A handover of the operator role, as `PUT /instance/card` stores one: card 1, signed by the operator
                // card 0 names, names another account, and the roles switch.
                svc.db.tx { c ->
                    val setup = svc.instance.setupOn(c)!!
                    val card0 = svc.instance.card0Hash(c)!!
                    val fp = svc.config.recoveryFpOrNone
                    val frame = op.identity.frame(
                        4,
                        TestKit.cardStatement(
                            setup.instanceId, 1, card0, svc.config.canonicalOrigin, setup.name, svc.config.instanceKind,
                            opNow.userId, opNow.identity.edPub, fp, startMs,
                        ),
                    )
                    c.exec(
                        "INSERT INTO instance_cards(seq,hash,frame,operatorId,name,recoveryFp,storedAt) VALUES(1,?,?,?,?,?,?)",
                        sha256Hex(frame), Bytes.toB64(frame), opNow.userId, setup.name, fp, startMs,
                    )
                    c.exec("UPDATE users SET role='member' WHERE role='operator'")
                    c.exec("UPDATE users SET role='operator' WHERE userId=?", opNow.userId)
                }

                // Recovery requests, as the request route stores them.
                fun request(me: Me, state: String): String = uuid().also { id ->
                    svc.db.tx { c ->
                        c.exec(
                            "INSERT INTO recovery_requests(requestId,userId,emailHash,rPub,pollHash,platform,state,createdAt) VALUES(?,?,?,?,?,?,?,?)",
                            id, me.userId, svc.config.addressHash(me.email), uuid(), uuid(), "linux", state, startMs,
                        )
                    }
                }
                w.oneVerifiedRequest = request(one, "verified")
                w.oneWaitingRequest = request(one, "unverified")
                w.keepRequest = request(kept, "verified")

                // The sign-in forms.
                for (me in listOf(op, opNow, one, two, kept, three, four, five)) WipeOldAccountsSeam.oldForm(svc, me.userId, me.authKey)
                WipeOldAccountsSeam.newForm(svc, fresh.userId)

                w.cardZero = person(op)
                w.operator = person(opNow)
                w.oldOne = person(one, oneSecondDevice)
                w.oldTwo = person(two)
                w.keep = person(kept)
                w.newOne = person(fresh)
                w.oldThree = person(three)
                w.oldFour = person(four)
                w.oldFive = person(five)
            } finally {
                svc.close()
            }
            for (f in w.everyFile) check(File(w.blobs, f).setLastModified(startMs)) { "the file $f is on disk" }
            folder.at(w.wipeMs)
            // Preconditions the tests read the world by.
            w.look { c ->
                assertEquals(w.operator.userId, c.queryOne("SELECT userId FROM users WHERE role='operator'") { it.getString(1) })
                assertEquals(w.cardZero.userId, c.queryOne("SELECT operatorId FROM instance_cards WHERE seq=0") { it.getString(1) })
                assertEquals("member", c.queryOne("SELECT role FROM users WHERE userId=?", w.cardZero.userId) { it.getString(1) })
                assertEquals(WipeOldAccountsSeam.newFormVerifier().substringBefore(':'), c.queryOne("SELECT verifier FROM users WHERE userId=?", w.newOne.userId) { it.getString(1) }!!.substringBefore(':'))
                assertEquals(2L, c.count("SELECT COUNT(*) FROM devices WHERE userId=?", w.oldOne.userId))
            }
            assertTrue(w.everyFile.all { w.onDisk(it) }, "every file is on disk")
            return w
        }
    }
}
