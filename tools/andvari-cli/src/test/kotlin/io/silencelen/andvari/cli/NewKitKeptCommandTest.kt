package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `account kit` against the real server behind a proxy that changes its answer: once the server has taken the new kit,
 * the kit is written to the `--kit-out` file (the tool's hand-over) whatever is wrong with the rest of the answer, and
 * the tool never says that nothing changed; an answer lost after the request left writes it too; a refusal offers none
 * as a kit that works (none is written, or the one written before the request is marked as not confirmed) and the old
 * kit still works.
 */
class NewKitKeptCommandTest {
    private val me = "me@example.com"
    private val next = Steps.PASSWORD.reversed()
    private fun pw(p: String): (String) -> String? = { if (it == "ANDVARI_PASSWORD") p else null }

    /** The kit in [file] is the account's kit in force: a recovery with it goes through (and sets [next]). */
    private fun CliWorld.recoversWith(file: File, tag: String) {
        s.advance(61_000)
        run(File(tmp, "recover-$tag"), "recover", "kit", "--kit-file", file.path, "--kit-out", File(tmp, "after-$tag.txt").path,
            origin = null, env = pw(next)).ok()
    }

    @Test fun anAcceptedAnswerWithAMalformedIdStillWritesTheNewKit() {
        TestServer().use { s ->
            LyingProxy(s).use { p ->
                val w = CliWorld(s)
                val home = w.account(me)
                val kit = File(w.tmp, "new-kit.txt")
                // Every field of the server's success answer replaced by a value that is no id.
                p.lie = mapOf(WireRoute.RECOVERY_SELF_SETUP to { j -> JsonObject(j.jsonObject.mapValues { JsonPrimitive("no") }) })
                val r = w.run(home, "account", "kit", "--kit-out", kit.path, dial = p.address)
                p.lie = emptyMap()
                assertTrue(kit.exists(), "the server took the new kit, so it is written: ${r.out}${r.err}")
                assertFalse((r.out + r.err).lowercase().contains("nothing changed"), "never told as nothing changed: ${r.out}${r.err}")
                w.recoversWith(kit, "new")
            }
        }
    }

    @Test fun aLostAnswerAfterTheServerTookTheKitStillWritesTheNewKit() {
        TestServer().use { s ->
            LyingProxy(s).use { p ->
                val w = CliWorld(s)
                val home = w.account(me)
                val kit = File(w.tmp, "new-kit.txt")
                // The server takes the kit; its answer is replaced by a body that does not read.
                p.answer = mapOf(WireRoute.RECOVERY_SELF_SETUP to { _, forward ->
                    val (status, _) = forward()
                    assertEquals(200, status, "the server took the kit (rig check)")
                    200 to "{"
                })
                val r = w.run(home, "account", "kit", "--kit-out", kit.path, dial = p.address)
                p.answer = emptyMap()
                assertTrue(kit.exists(), "the server may have taken the new kit, so it is written: ${r.out}${r.err}")
                assertFalse((r.out + r.err).lowercase().contains("nothing changed"), "never told as nothing changed: ${r.out}${r.err}")
                w.recoversWith(kit, "new")
            }
        }
    }

    @Test fun aRefusalOffersNoNewKitAndTheOldKitStillWorks() {
        TestServer().use { s ->
            LyingProxy(s).use { p ->
                val w = CliWorld(s)
                val home = w.account(me)
                val kit = File(w.tmp, "new-kit.txt")
                // Answered by the proxy, never sent on: the server keeps the old kit.
                p.answer = mapOf(WireRoute.RECOVERY_SELF_SETUP to { _, _ ->
                    429 to WireJson.json.encodeToString(WireError.serializer(), WireError(WireErrors.RATE_LIMITED, "m"))
                })
                val r = w.run(home, "account", "kit", "--kit-out", kit.path, dial = p.address)
                p.answer = emptyMap()
                assertTrue(r.code != 0, "refused: ${r.out}${r.err}")
                // No kit is offered as one that works: none is written, or the one written before the request is marked.
                assertTrue(!kit.exists() || kit.readLines().firstOrNull() == KIT_NOT_IN_FORCE_MARK,
                    "a kit written before a refused request is marked as not confirmed")
                assertTrue(r.err.lowercase().contains("nothing changed"), r.err)
                w.recoversWith(w.kit(me), "old")
            }
        }
    }
}
