package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.client.account.OperatorAcceptResult
import io.silencelen.andvari.core.client.pin.CardPin
import io.silencelen.andvari.core.client.pin.CardStatus
import io.silencelen.andvari.core.client.pin.PinRoot
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The incoming operator's acceptance at the command line, against a real server: `account operator-accept` prints the
 * acceptance alone on standard output and says on standard error what it is for, the card it names and until when it is
 * good; a refusal names what the shared step found, never a class name; `operator hand-over` without `--accept` stops
 * before the confirmation and the password, with nothing sent.
 */
class OperatorAcceptCommandTest {
    @Test fun theAcceptanceIsPrintedAloneAndItsCardAndEndAreSaidBesideIt() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val bob = w.account("bob@example.org")
            val made = w.run(bob, "account", "operator-accept")
            assertEquals(0, made.code, made.err)
            val frame = made.out.trim()
            assertTrue(frame.isNotEmpty() && frame.lines().size == 1 && frame.all { it.isLetterOrDigit() || it == '-' || it == '_' }, made.out)
            val all = made.err.lines()
            val first = all.indexOfFirst { it.startsWith("This is your acceptance") }
            assertTrue(first >= 0 && first + 2 < all.size, made.err)
            val err = all.subList(first, first + 3)
            assertTrue(err[0].contains("(${s.origin}) at card 1."), err[0])
            // The end is the acceptance's own, written in UTC to the whole second as Instant.toString writes it.
            val end = Regex("good until (\\S+), and only").find(err[0])!!.groupValues[1]
            assertEquals(Instant.parse(end).toString(), end)
            assertTrue(Regex("\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\dZ").matches(end), end)
            assertTrue(err[1].startsWith("Once they sign that card"), err[1])
            assertTrue(err[2].contains("Only me") && err[2].contains("andvari-cli recovery private"), err[2])

            // The operator's own account is the operator already: refused, nothing printed.
            val own = w.run(w.op, "account", "operator-accept")
            assertEquals(1, own.code, own.err)
            assertEquals("", own.out)
            assertTrue(own.err.contains(CardChanges.acceptRefused(OperatorAcceptResult.AlreadyOperator)), own.err)
        }
    }

    @Test fun aHandOverWithoutAnAcceptanceStopsBeforeTheConfirmationAndThePasswordAndSendsNothing() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val bob = w.account("bob@example.org")
            val o = Json.parseToJsonElement(w.run(bob, "account", "signing-key", "--json").ok()).jsonObject
            val bobId = o.getValue("userId").jsonPrimitive.content
            val bobKey = o.getValue("signingKey").jsonPrimitive.content
            // The password the operator's command reads to open its session, counted on a command that signs nothing.
            var reads = 0
            val counting: (String) -> String? = { if (it == "ANDVARI_PASSWORD") Steps.PASSWORD.also { reads++ } else null }
            w.run(w.op, "account", "signing-key", env = counting).ok()
            val opening = reads
            reads = 0
            val mark = s.record.mark()
            val r = w.run(w.op, "operator", "hand-over", "--to-user", bobId, "--to-key", bobKey, "--confirm", "HAND OVER ${bobId.take(8)}", env = counting)
            assertEquals(2, r.code, r.out + r.err)
            assertTrue(r.err.contains(CardChanges.ACCEPT_MISSING), r.err)
            assertEquals(opening, reads, "no password was asked for the card")
            assertFalse(r.err.contains("Master password") || r.err.contains("Type HAND OVER"), r.err)
            assertTrue(s.record.latest().none { it.seq >= mark && it.method == "PUT" }, s.record.text(since = mark))
            assertTrue(s.record.latest().none { it.seq >= mark && it.path.contains("/instance/") }, s.record.text(since = mark))
        }
    }

    /**
     * An empty `--accept` (as `--accept=` and as `--accept ""`) is a missing one, and text that is not base64url is no
     * acceptance: each stops before the confirmation, the notes and the password, with nothing sent. No `--confirm` is
     * given, so a run that reached the confirmation would stop there with its own line instead.
     */
    @Test fun anEmptyOrGarbledAcceptanceStopsBeforeTheConfirmationAndThePasswordAndSendsNothing() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val bob = w.account("bob@example.org")
            val o = Json.parseToJsonElement(w.run(bob, "account", "signing-key", "--json").ok()).jsonObject
            val bobId = o.getValue("userId").jsonPrimitive.content
            val bobKey = o.getValue("signingKey").jsonPrimitive.content
            var reads = 0
            val counting: (String) -> String? = { if (it == "ANDVARI_PASSWORD") Steps.PASSWORD.also { reads++ } else null }
            w.run(w.op, "account", "signing-key", env = counting).ok()
            val opening = reads
            val cases = listOf(
                listOf("--accept=") to CardChanges.ACCEPT_MISSING,
                listOf("--accept", "") to CardChanges.ACCEPT_MISSING,
                listOf("--accept=not an acceptance!") to CardChanges.ACCEPT_DOES_NOT_FIT,
                listOf("--accept", "abc+/def=") to CardChanges.ACCEPT_DOES_NOT_FIT,
            )
            for ((accept, line) in cases) {
                reads = 0
                val mark = s.record.mark()
                val r = w.run(w.op, "operator", "hand-over", "--to-user", bobId, "--to-key", bobKey, *accept.toTypedArray(), env = counting)
                assertEquals(2, r.code, "$accept: " + r.out + r.err)
                assertTrue(r.err.contains(line), "$accept: ${r.err}")
                assertEquals(opening, reads, "$accept: no password was asked for the card")
                assertFalse(r.err.contains("type the confirmation") || r.err.contains(CardChanges.ACCEPT_NOTE), "$accept: ${r.err}")
                assertTrue(s.record.latest().none { it.seq >= mark && it.method == "PUT" }, s.record.text(since = mark))
                assertTrue(s.record.latest().none { it.seq >= mark && it.path.contains("/instance/") }, s.record.text(since = mark))
            }
        }
    }

    @Test fun aMoveNotFollowedYetIsSaidWithItsNewAddressAndNothingIsMade() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val bob = w.account("bob@example.org")
            val moved = "http://localhost:${s.originPort}"
            assertTrue(w.run(w.op, "card", "sign", "--move-to", moved).ok().contains("card 1 stored"))
            val r = w.run(bob, "account", "operator-accept")
            assertEquals(1, r.code, r.err)
            assertEquals("", r.out)
            assertTrue(r.err.contains("this server moved to $moved,") && r.err.contains("andvari-cli card follow"), r.err)
            assertFalse(r.err.contains("Moved"), r.err)
        }
    }

    private fun pin(kind: String = "private", origin: String = "https://vault.example.org"): CardPin = CardPin(
        instanceId = "00000000-0000-4000-8000-000000000001", seq = 3, hash = "ab".repeat(32), origin = origin, name = "Home",
        kind = kind, operator = "00000000-0000-4000-8000-000000000002", operatorSignKey = "A".repeat(43), recoveryFp = "", root = PinRoot.SETUP,
        card0Hash = "cd".repeat(32),
    )

    /**
     * Each answer of the step that the shared code lets a caller build gets its own line, which ends saying nothing was
     * signed or sent and names no class. A move, a pin conflict and a kind change are built only inside the shared code;
     * the move is driven against the server above.
     */
    @Test fun eachRefusalOfTheStepHasItsOwnLineAndNoneNamesAClass() {
        val lines = linkedMapOf(
            "fork" to CardChanges.acceptRefused(OperatorAcceptResult.NotCurrent(CardStatus.Fork(pin()))),
            "withheld" to CardChanges.acceptRefused(OperatorAcceptResult.NotCurrent(CardStatus.Withheld(pin(), servedSeq = 1))),
            "refused" to CardChanges.acceptRefused(OperatorAcceptResult.NotCurrent(CardStatus.Refused(pin(), "bad_signature"))),
            "unreachable" to CardChanges.acceptRefused(OperatorAcceptResult.NotCurrent(CardStatus.Unreachable)),
            "already" to CardChanges.acceptRefused(OperatorAcceptResult.AlreadyOperator),
            "owns" to CardChanges.acceptRefused(OperatorAcceptResult.OwnsSharedVaults),
        )
        assertEquals(lines.size, lines.values.toSet().size, "each its own line: $lines")
        for ((what, line) in lines) {
            assertTrue(line.endsWith("Nothing was signed or sent.") || line.endsWith("nothing was signed or sent."), "$what: $line")
            for (name in listOf("Fork", "Withheld", "Refused", "Unreachable", "NotCurrent", "AlreadyOperator", "OwnsSharedVaults", "bad_signature", "_")) {
                assertFalse(line.contains(name), "$what names $name: $line")
            }
        }
        assertTrue(lines.getValue("fork").contains("identity changed"))
        assertTrue(lines.getValue("withheld").contains("older version"))
        assertTrue(lines.getValue("refused").contains("didn't pass"))
        assertTrue(lines.getValue("unreachable").contains("didn't answer"))
        assertTrue(lines.getValue("owns").contains("owns shared vaults"))
    }
}
