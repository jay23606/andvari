package io.silencelen.andvari.core.crypto

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A recovery copy whose seal is the hybrid seal but whose statement is the version-2 form, which names no address
 * (spec 04 section 4 steps 3, 7 and 8; spec 01 section 5.1: the opener of 0x02 accepts both templates, each under its own
 * `v`). The shared opener reads it; the tools (`assist`'s whole check and the fleet check) refuse it as `no_address`,
 * because it does not say whose it is, and they say so before they compare any typed address. What was opened is wiped.
 *
 * A hybrid copy that holds the pre-signed JSON form is `unknown_format` at every opener: only the signed statement is read.
 *
 * Every wrong input is a harmless value made from genuine parts; nothing in the product is changed.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */
class RecoveryCopyV2StatementTest {
    private val plain = createCryptoProvider()
    private val seam = RecoveryCopyTestSeam
    private val gaps = RecoveryGapsSeam
    private val sheet = Sheet(plain)
    private val ann = CopyAccount(plain, "ann@example.com")

    private fun hybridCopyOf(frame: ByteArray): ByteArray = CopyBytes.hybrid(plain, HybridPurpose.RECOVERY_COPY, sheet.pub, sheet.ek, frame)

    private val v3Copy = hybridCopyOf(ann.frame(plain, sheet.fp))
    private val v2Copy = hybridCopyOf(ann.frame(plain, sheet.fp, email = null))

    @Test
    fun theVersion3CopyOpensEverywhere_control() {
        for ((layer, r) in listOf(
            "shared opener" to seam.open(plain, sheet.keys(), v3Copy, ann.userId, ann.anchor, ann.identity),
            "assist" to seam.openForAssist(plain, sheet.keys(), v3Copy, ann.userId, ann.emailNorm, ann.anchor, ann.identity),
            "fleet" to seam.openForFleet(plain, sheet.keys(), v3Copy, ann.userId, ann.identity),
        )) {
            val o = assertIs<CopyOpen.Opened>(r, layer).opened
            assertEquals("v3", gaps.formatOf(o), layer)
            o.wipe()
        }
    }

    @Test
    fun theSharedOpenerReadsAVersion2StatementInsideTheHybridSeal() {
        val spy = CopySpy(plain)
        val o = assertIs<CopyOpen.Opened>(seam.open(spy, sheet.keys(), v2Copy, ann.userId, ann.anchor, ann.identity), "the shared opener reads it").opened
        assertEquals("v2", gaps.formatOf(o), "the form it accepted")
        assertNull(o.email, "a version-2 statement names no address")
        assertContentEquals(ann.uvk, o.uvk, "the account's vault key")
        assertEquals(ann.userId, o.userId)
        o.wipe()
        assertTrue(RecoverySpec.allZero(o.uvk), "wipe() zeroes the opened key")
        assertTrue(spy.plaintextsWiped(), "the opened statement is wiped")
        assertEquals(emptyList(), spy.h.unwiped(), "no secret of the open is left")
    }

    @Test
    fun theToolsRefuseItAsNoAddress_andWipeWhatTheyOpened() {
        for ((layer, open) in listOf<Pair<String, (CryptoProvider) -> CopyOpen>>(
            "assist" to { c -> seam.openForAssist(c, sheet.keys(), v2Copy, ann.userId, ann.emailNorm, ann.anchor, ann.identity) },
            "assist, another typed address" to { c -> seam.openForAssist(c, sheet.keys(), v2Copy, ann.userId, "someone@example.com", ann.anchor, ann.identity) },
            "fleet" to { c -> seam.openForFleet(c, sheet.keys(), v2Copy, ann.userId, ann.identity) },
        )) {
            val spy = CopySpy(plain)
            assertEquals("no_address", assertIs<CopyOpen.Refused>(open(spy), layer).code, layer)
            assertTrue(spy.openedPlaintexts.isNotEmpty(), "$layer: the seal did open")
            assertTrue(spy.plaintextsWiped(), "$layer: what it opened is wiped")
            assertEquals(emptyList(), spy.h.unwiped(), "$layer: no secret left")
        }
    }

    @Test
    fun aHybridCopyOfThePreSignedJsonFormIsUnknownFormatEverywhere() {
        val json = Escrow.canonicalPayload(ann.userId, Escrow.KEY_TYPE_UVK, ann.uvk, plain)
        val copy = hybridCopyOf(json)
        for ((layer, r) in listOf(
            "shared opener" to seam.open(plain, sheet.keys(), copy, ann.userId, ann.anchor, ann.identity),
            "assist" to seam.openForAssist(plain, sheet.keys(), copy, ann.userId, ann.emailNorm, ann.anchor, ann.identity),
            "fleet" to seam.openForFleet(plain, sheet.keys(), copy, ann.userId, ann.identity),
        )) {
            assertEquals("unknown_format", assertIs<CopyOpen.Refused>(r, layer).code, layer)
        }
    }
}
