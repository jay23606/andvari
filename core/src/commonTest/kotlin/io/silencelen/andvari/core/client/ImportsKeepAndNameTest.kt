package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.client.ImportsKeepAndNameSeam.REASONS
import io.silencelen.andvari.core.client.ImportsKeepAndNameSeam.Skip
import io.silencelen.andvari.core.client.ImportsKeepAndNameSeam.skipped
import io.silencelen.andvari.core.readVector
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Spec 06, the shared importer that Android, the computer and the iPhone all run (every app hands the file's raw bytes
 * to [CsvImport.parse]):
 * - a row is skipped only when every field the import carries is blank after the pinned trim, and every row that is
 *   not imported as an item of its own is named in the result by line and reason;
 * - a file that is not valid UTF-8 (after one optional BOM) is refused whole, with nothing imported and the code
 *   `not_utf8`; a valid file, with or without a BOM, imports unchanged.
 * The cases come from spec/test-vectors/import-foreign.json (the same file the web twin grades); the rest are written
 * here so the vectors are not the only witness.
 */
class ImportsKeepAndNameTest {
    private val v: JsonObject = Json.parseToJsonElement(readVector("import-foreign.json")).jsonObject

    private fun JsonObject.s(k: String) = getValue(k).jsonPrimitive.content
    private fun JsonObject.sOrNull(k: String) = this[k].let { if (it == null || it is JsonNull) null else it.jsonPrimitive.content }
    private fun JsonObject.arr(k: String) = getValue(k).jsonArray.map { it.jsonObject }
    private fun JsonObject.strings(k: String) = getValue(k).jsonArray.map { it.jsonPrimitive.content }

    private fun hex(s: String): ByteArray {
        require(s.length % 2 == 0) { "odd hex" }
        return ByteArray(s.length / 2) { i -> s.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
    }

    private fun projections(el: JsonObject?): CsvImport.ImportProjections {
        if (el == null) return CsvImport.ImportProjections()
        return CsvImport.ImportProjections(
            logins = el.arr("logins").map {
                CsvImport.LoginProjection(it.s("name"), it.strings("uris"), it.s("username"), it.s("password"), it.sOrNull("totp"))
            },
            notes = el.arr("notes").map { CsvImport.NoteProjection(it.s("name"), it.s("notes")) },
            names = el.strings("names"),
        )
    }

    private fun planOf(bytes: ByteArray, existing: CsvImport.ImportProjections = CsvImport.ImportProjections()): CsvImport.ImportPlan {
        var seq = 0
        return CsvImport.plan(CsvImport.parse(bytes), existing) { "id-${seq++}" }
    }

    private fun assertItems(label: String, expected: List<JsonObject>, plan: CsvImport.ImportPlan) {
        assertEquals(expected.size, plan.items.size, "$label: item count")
        expected.forEachIndexed { i, e ->
            val d = plan.items[i].doc
            assertEquals(e.s("type"), d.type, "$label item$i type")
            assertEquals(e.s("name"), d.name, "$label item$i name")
            assertEquals(e.sOrNull("notes"), d.notes, "$label item$i notes")
            assertEquals(e.getValue("favorite").jsonPrimitive.content.toBoolean(), d.favorite, "$label item$i favorite")
            val el = e.getValue("login").let { if (it is JsonNull) null else it.jsonObject }
            if (el == null) {
                assertEquals(null, d.login, "$label item$i login")
            } else {
                assertEquals(el.s("username"), d.login?.username, "$label item$i username")
                assertEquals(el.s("password"), d.login?.password, "$label item$i password")
                assertEquals(el.strings("uris"), d.login?.uris, "$label item$i uris")
                assertEquals(el.sOrNull("totp"), d.login?.totp, "$label item$i totp")
            }
        }
    }

    private val order = compareBy<Skip>({ it.line }, { it.reason })

    // ---- keep every row that holds data, and name every row that is not imported ----

    @Test
    fun everyRowNotImportedIsNamedByLineAndReason() {
        val cases = v.arr("cases").filter { it.getValue("expect").jsonObject.containsKey("skipped") }
        assertTrue(cases.size >= 15, "the bed: the keep-and-name cases are in the vector file (${cases.size})")
        for (case in cases) {
            val label = case.s("name")
            val bytes = case.s("csv").encodeToByteArray()
            val existing = case.getValue("existing").let { if (it is JsonNull) null else it.jsonObject }
            val plan = planOf(bytes, projections(existing))
            val expect = case.getValue("expect").jsonObject
            val want = expect.arr("skipped").map { Skip(it.getValue("line").jsonPrimitive.int, it.s("reason")) }.sortedWith(order)
            val got = assertNotNull(skipped(plan), "$label: the result names the rows it did not import, by line and reason")
            assertTrue(got.all { it.reason in REASONS }, "$label: every reason is one of the named ones: $got")
            assertEquals(want, got.sortedWith(order), "$label: the rows not imported")
            assertEquals(got.size, got.map { it.line }.toSet().size, "$label: each row is named once")
            assertEquals(
                CsvImport.rowOrdinalsByLine(bytes).size, plan.items.size + got.size,
                "$label: every data row of the file is imported as an item or named as not imported",
            )
        }
    }

    @Test
    fun rowsHoldingDataBeyondUsernameAndPasswordAreImportedWithExactlyThatData() {
        val cases = v.arr("cases").filter { it.s("name").startsWith("keep-") }
        assertTrue(cases.size >= 12, "the bed: the keep cases are in the vector file (${cases.size})")
        for (case in cases) {
            val label = case.s("name")
            val plan = planOf(case.s("csv").encodeToByteArray())
            assertItems(label, case.getValue("expect").jsonObject.arr("items"), plan)
        }
    }

    @Test
    fun aBitwardenLoginHoldingOnlyATwoStepKeyIsKept() {
        val plan = planOf((BW + ",,login,Bank 2FA,,,0,https://bank.example,,,JBSWY3DPEHPK3PXP\n").encodeToByteArray())
        val doc = plan.items.singleOrNull()?.doc
        assertNotNull(doc, "the row holding a two-step key and an address is imported")
        assertEquals("otpauth://totp/andvari?secret=JBSWY3DPEHPK3PXP", doc.login?.totp)
        assertEquals(listOf("https://bank.example"), doc.login?.uris)
        assertEquals(0, plan.report.skippedEmpty, "nothing was skipped as empty")
    }

    /** Controls: a row with every carried field blank is still skipped, in every format, and ordinary rows import as before. */
    @Test
    fun control_aFullyBlankRowIsStillSkippedAndOrdinaryRowsImportAsBefore() {
        val files = listOf(
            "chrome" to "name,url,username,password,note\nShop,https://shop.example,ana,pw1,hi\n,,,,\n",
            "firefox" to "url,username,password,httpRealm,formActionOrigin,guid,timeCreated,timeLastUsed,timePasswordChanged\n" +
                "https://shop.example,ana,pw1,,https://shop.example,{g1},1,1,1\n,,,,,,,,\n",
            "bitwarden login" to BW + ",,login,Shop,hi,,0,https://shop.example,ana,pw1,\n,,login,,,,0,,,,\n",
            "bitwarden note" to BW + ",,login,Shop,hi,,0,https://shop.example,ana,pw1,\n,,note,,,,0,,,,\n",
            "lastpass login" to "url,username,password,totp,extra,name,grouping,fav\nhttps://shop.example,ana,pw1,,hi,Shop,,0\n,,,,,,,0\n",
            "lastpass secure note" to "url,username,password,totp,extra,name,grouping,fav\nhttps://shop.example,ana,pw1,,hi,Shop,,0\nhttp://sn,,,,,,,0\n",
            "1password" to "title,url,username,password,otpauth,favorite,archived,tags,notes\nShop,https://shop.example,ana,pw1,,,,,hi\n,,,,,,,,\n",
        )
        for ((label, csv) in files) {
            val plan = planOf(csv.encodeToByteArray())
            assertEquals(1, plan.items.size, "$label: one item")
            assertEquals(1, plan.report.skippedEmpty, "$label: the fully blank row is skipped")
            val d = plan.items.single().doc
            assertEquals("login", d.type, label)
            assertEquals(if (label == "firefox") "shop.example" else "Shop", d.name, label)
            assertEquals("ana", d.login?.username, label)
            assertEquals("pw1", d.login?.password, label)
            assertEquals(listOf("https://shop.example"), d.login?.uris, label)
            assertEquals(if (label == "firefox") null else "hi", d.notes, label)
        }
    }

    // ---- a file that is not valid UTF-8 is refused whole ----

    @Test
    fun aFileThatIsNotValidUtf8IsRefusedWholeWithItsOwnCode() {
        val rejects = v.arr("rejectBytes")
        assertTrue(rejects.size >= 8, "the bed: the byte rejects are in the vector file")
        for (r in rejects) {
            val e = assertFailsWith<CsvImport.ImportException>("${r.s("name")}: the file is refused, nothing is planned") {
                CsvImport.parse(hex(r.s("csvHex")))
            }
            assertEquals(r.s("error"), e.code, r.s("name"))
        }
    }

    @Test
    fun aWindows1252FileWithAnAccentedPasswordIsRefused() {
        // "Gr" + u-umlaut + sharp s + "e-2024", as Excel's "CSV (Comma delimited)" writes it (0xFC 0xDF).
        val bytes = "name,url,username,password,note\nMail,https://mail.example,bo,plain-ascii,\nBank,https://bank.example,anna,Gr".encodeToByteArray() +
            byteArrayOf(0xFC.toByte(), 0xDF.toByte()) + "e-2024,\n".encodeToByteArray()
        val e = assertFailsWith<CsvImport.ImportException>("a Windows-1252 file is refused, never imported with a changed password") {
            CsvImport.parse(bytes)
        }
        assertEquals("not_utf8", e.code)
    }

    @Test
    fun oneBadByteDeepInTheFileRefusesTheWholeFile() {
        val sb = StringBuilder("name,url,username,password,note\n")
        for (i in 1..500) sb.append("Site $i,https://s$i.example,user$i,pw$i,\n")
        val bytes = sb.toString().encodeToByteArray() + "Last,https://last.example,me,caf".encodeToByteArray() +
            byteArrayOf(0xE9.toByte()) + ",\n".encodeToByteArray()
        val e = assertFailsWith<CsvImport.ImportException>("the 500 good rows are not imported without the last one") { CsvImport.parse(bytes) }
        assertEquals("not_utf8", e.code)
    }

    @Test
    fun theUtf8CheckComesBeforeHeaderDetection() {
        val e = assertFailsWith<CsvImport.ImportException> { CsvImport.parse(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x6E, 0x00)) }
        assertEquals("not_utf8", e.code, "a file that is not UTF-8 is named as such, not as an unknown export")
    }

    /** Control: the size limit is still checked before anything is decoded. */
    @Test
    fun control_theSizeLimitStillComesFirst() {
        val e = assertFailsWith<CsvImport.ImportException> { CsvImport.parse(ByteArray(CsvImport.MAX_BYTES + 1) { 0xFF.toByte() }) }
        assertEquals("too_large", e.code)
    }

    /** Controls: valid UTF-8, with or without a BOM, imports unchanged, a literal U+FFFD in the file included. */
    @Test
    fun control_aValidUtf8FileImportsUnchanged() {
        val accepts = v.arr("acceptBytes")
        assertTrue(accepts.size >= 3, "the bed: the byte accepts are in the vector file")
        for (a in accepts) {
            val label = a.s("name")
            val bytes = hex(a.s("csvHex"))
            val expect = a.getValue("expect").jsonObject
            assertEquals(expect.s("format"), CsvImport.parse(bytes).format.wire, "$label format")
            assertItems(label, expect.arr("items"), planOf(bytes))
        }
        // The main control, written out: a BOM, then "Gr" + U+00FC + U+00DF + "e-2024" in UTF-8.
        val pw = "Gr\u00fc\u00dfe-2024"
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "name,url,username,password,note\nBank,https://bank.example,anna,$pw,\n".encodeToByteArray()
        val d = planOf(bytes).items.single().doc
        assertEquals("Bank", d.name, "the BOM is not part of the first header or cell")
        assertEquals(pw, d.login?.password)
        assertFalse(d.login!!.password!!.contains('\uFFFD'))
    }

    private companion object {
        const val BW = "folder,favorite,type,name,notes,fields,reprompt,login_uri,login_username,login_password,login_totp\n"
    }
}
