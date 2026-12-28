package app.kaihi.android.core.vpn

import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProbeTargetsTest {

    @Test
    fun `every probe target uses https and matches its host`() {
        val targets = ProbeTargets.allTargets()
        val hosts = targets.map { it.host }

        assertTrue("The pool must support two distinct probe hosts", targets.size >= 2)
        assertEquals("Probe hosts must be distinct", hosts.size, hosts.toSet().size)
        assertFalse("The HTTP-only endpoint must stay excluded", "www.msftconnecttest.com" in hosts)
        targets.forEach { target ->
            assertTrue("Blank probe host: $target", target.host.isNotBlank())
            assertTrue("Probe URL must use https://: $target", target.url.startsWith("https://"))
            val uri = URI(target.url)
            assertEquals("Probe URL must use HTTPS: $target", "https", uri.scheme)
            assertEquals("Probe URL host must match: $target", target.host, uri.host)
        }
    }

    @Test
    fun `secondOpinionHosts returns two distinct hosts from the pool`() {
        val hosts = ProbeTargets.allTargets().map { it.host }.toSet()

        repeat(100) {
            val (first, second) = ProbeTargets.secondOpinionHosts()

            assertNotEquals("A round must probe distinct hosts", first, second)
            assertTrue("First probe host must belong to the pool: $first", first in hosts)
            assertTrue("Second probe host must belong to the pool: $second", second in hosts)
        }
    }
}
