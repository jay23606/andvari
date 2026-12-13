package io.silencelen.andvari.server

import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The roll-back tests ([VersionSizesRollBackTest], [SessionChainsRollBackTest], [FileKeepRollBackTest]) show that the build
 * before starts on a database this build has run on by running this build's own start-up check against the build
 * before's schema. That check stands for the build before's only while its source is the one both builds shipped, so
 * its source is held here: a change to it fails this test until every roll-back test is read again against the changed
 * check, and this test's value is changed with them.
 */
class RollBackCheckSourceTest {
    @Test
    fun theStartUpCheckTheRollBackTestsRun_isTheSourceTheBuildBeforeShipped() {
        val source = listOf("src/main/kotlin/io/silencelen/andvari/server/BaselineCatchUp.kt", "server/src/main/kotlin/io/silencelen/andvari/server/BaselineCatchUp.kt")
            .map { File(it) }.first { it.isFile }
        val sha = MessageDigest.getInstance("SHA-256").digest(source.readBytes()).joinToString("") { "%02x".format(it) }
        assertEquals(
            "d0664cfc169900c45e67c9cde44d9bb43d4703b4b3c87b0b8e1fa534c8fdf45d",
            sha,
            "the start-up check changed: read every roll-back test again against it before changing this value",
        )
    }
}
