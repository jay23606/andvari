package io.silencelen.andvari.core.client.autofill

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The private section of the vendored public suffix list ([PslPrivateData], generated with [PslData] from the same
 * snapshot) and [Psl.underPrivateSuffix], which tells a host whose suffix rule is a company's own (`github.io`) from one
 * under a public registry's (`co.uk`).
 */
class PslPrivateSectionTest {
    private val privateRules = PslPrivateData.joined.split('\n').filter { it.isNotEmpty() }

    @Test
    fun everyPrivateRuleIsARuleOfTheWholeList() {
        val all = PslData.joined.split('\n').toSet()
        assertEquals(PslPrivateData.PRIVATE_RULES, privateRules.size, "the count the file states")
        assertEquals(privateRules.sorted(), privateRules, "sorted, as generated")
        assertEquals(privateRules.size, privateRules.toSet().size, "each rule once")
        assertEquals(emptyList(), privateRules.filter { it !in all }, "private rules the whole list does not hold")
    }

    @Test
    fun hostsUnderACompanysOwnSuffixAreToldApart() {
        for (host in listOf("alice.github.io", "github.io", "myshop.myshopify.com", "x.netlify.app")) {
            assertTrue(Psl.underPrivateSuffix(host), host)
        }
        for (host in listOf("login.example.co.uk", "co.uk", "example.com", "a.example.net", "acme.bank", "nas.local", "router.lan", "192.168.1.20", "2001:db8::5", "")) {
            assertFalse(Psl.underPrivateSuffix(host), host)
        }
    }

    @Test
    fun resolveAnswersAsBeforeBesideIt() {
        assertEquals(PslResult.Registrable("alice.github.io"), Psl.resolve("alice.github.io"))
        assertEquals(PslResult.PublicSuffix, Psl.resolve("github.io"))
        assertEquals(PslResult.Registrable("example.co.uk"), Psl.resolve("login.example.co.uk"))
        assertEquals(PslResult.PublicSuffix, Psl.resolve("co.uk"))
        assertEquals(PslResult.Unknown, Psl.resolve("nas.local"))
        assertEquals(PslResult.Unknown, Psl.resolve("192.168.1.20"))
    }
}
