package app.kaihi.android.core.vpn

import app.kaihi.android.core.vpn.internal.SocksTunnelProbe
import app.kaihi.android.core.vpn.internal.XrayHealthWatchdog
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.net.ServerSocket
import java.net.Socket

/**
 * Cadence and streak tests inject round results on the virtual clock. The loopback regression
 * test exercises the production constructor and [SocksTunnelProbe], including the TLS handshake.
 */
class XrayHealthWatchdogTest {

    private var server: FakeSocksServer? = null
    private val endpoint = SocksEndpoint(host = "127.0.0.1", port = 1080)

    @After
    fun tearDown() {
        server?.close()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `does not report degraded while probes keep succeeding`() = runTest {
        var probeCount = 0
        val watchdog = XrayHealthWatchdog(StandardTestDispatcher(testScheduler), probeRound = {
            probeCount++
            true
        })
        var degradedCount = 0

        watchdog.start(this, endpoint) { degradedCount++ }

        // Three probe intervals' worth of healthy probes.
        advanceTimeBy(3 * PROBE_CYCLE_MS)
        runCurrent()

        assertEquals(0, degradedCount)
        assertTrue("healthy rounds must keep running", probeCount >= 3)
        watchdog.stop()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `reports degraded once after two consecutive failed probes`() = runTest {
        var probeCount = 0
        val watchdog = XrayHealthWatchdog(StandardTestDispatcher(testScheduler), probeRound = {
            probeCount++
            false
        })
        var degradedCount = 0

        watchdog.start(this, endpoint) { degradedCount++ }

        // First failed probe alone must not trip it.
        advanceTimeBy(PROBE_CYCLE_MS)
        runCurrent()
        assertEquals(0, degradedCount)
        assertEquals(1, probeCount)

        // Second consecutive failure crosses the threshold.
        advanceTimeBy(PROBE_CYCLE_MS)
        runCurrent()
        assertEquals(1, degradedCount)
        assertEquals(2, probeCount)

        // The watchdog stops probing itself once degraded is reported, so no further calls.
        advanceTimeBy(5 * PROBE_CYCLE_MS)
        runCurrent()
        assertEquals(1, degradedCount)
        assertEquals(2, probeCount)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a healthy probe resets the failure streak`() = runTest {
        var healthy = false
        var lastProbeTime = 0L
        val watchdog = XrayHealthWatchdog(StandardTestDispatcher(testScheduler), probeRound = {
            lastProbeTime = currentTime
            healthy
        })
        var degradedCount = 0

        fun advanceRound() {
            // Anchor to the previous probe so jitter cannot accumulate into an extra round.
            advanceTimeBy(PROBE_CYCLE_MS - (currentTime - lastProbeTime))
            runCurrent()
        }

        watchdog.start(this, endpoint) { degradedCount++ }

        advanceRound()
        assertEquals(0, degradedCount)

        healthy = true
        advanceRound()
        assertEquals(0, degradedCount)

        healthy = false
        advanceRound()
        assertEquals(0, degradedCount) // one failure after a reset streak still isn't two in a row

        advanceRound()
        assertEquals(1, degradedCount)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `bare socks5 connect without tls handshake counts as degraded`() = runTest {
        val socksServer = FakeSocksServer().also { server = it }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val watchdog = XrayHealthWatchdog(dispatcher, SocksTunnelProbe(dispatcher))
        var degradedCount = 0

        watchdog.start(this, socksServer.endpoint()) { degradedCount++ }
        advanceTimeBy(PROBE_CYCLE_MS)
        runCurrent()

        assertEquals("one failed round must cost two probes", 2, socksServer.connectionCount())
        assertEquals(0, degradedCount)

        advanceTimeBy(PROBE_CYCLE_MS)
        runCurrent()

        assertEquals(1, degradedCount)
        assertEquals("two failed rounds must cost four probes", 4, socksServer.connectionCount())

        advanceTimeBy(5 * PROBE_CYCLE_MS)
        runCurrent()
        assertEquals(1, degradedCount)
        assertEquals(4, socksServer.connectionCount())
        watchdog.stop()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `stop cancels further probe rounds`() = runTest {
        var probeCount = 0
        val watchdog = XrayHealthWatchdog(StandardTestDispatcher(testScheduler), probeRound = {
            probeCount++
            false
        })
        var degradedCount = 0

        watchdog.start(this, endpoint) { degradedCount++ }
        advanceTimeBy(14_999L)
        runCurrent()
        assertEquals("the first interval must elapse before probing", 0, probeCount)

        advanceTimeBy(PROBE_CYCLE_MS - currentTime)
        runCurrent()
        assertEquals(1, probeCount)
        watchdog.stop()

        advanceTimeBy(5 * PROBE_CYCLE_MS)
        runCurrent()
        assertEquals(1, probeCount)
        assertEquals(0, degradedCount)
    }

    private companion object {
        /**
         * The longest a single jittered interval can take (15s base + 5s jitter), taken from
         * XrayHealthWatchdog's own constants. At most two rounds fit in two cycles (40s), since
         * three rounds would need at least 45s.
         */
        const val PROBE_CYCLE_MS = 20_000L
    }
}

/**
 * Completes no-auth SOCKS5 negotiation and replies CONNECT success, then closes without TLS.
 * This models Xray's lazy dial accepting CONNECT even when its upstream is dead.
 */
private class FakeSocksServer {
    private val serverSocket = ServerSocket(0, 50, java.net.InetAddress.getLoopbackAddress())
    private val accepted = java.util.concurrent.atomic.AtomicInteger(0)
    private val thread = Thread({
        try {
            while (!serverSocket.isClosed) {
                val client = serverSocket.accept()
                accepted.incrementAndGet()
                Thread({ handle(client) }, "fake-socks-handler").apply { isDaemon = true }.start()
            }
        } catch (_: Exception) {
            // Expected once close() tears down the listening socket.
        }
    }, "fake-socks-server").apply { isDaemon = true; start() }

    private fun handle(client: Socket) {
        client.use {
            val input = DataInputStream(client.getInputStream())
            val output = client.getOutputStream()

            val greeting = ByteArray(3)
            input.readFully(greeting) // version, nmethods, no-auth method
            output.write(byteArrayOf(0x05, 0x00))
            output.flush()

            val header = ByteArray(4)
            input.readFully(header) // version, CONNECT, reserved, address type
            if (header[3].toInt() == 0x03) {
                val addressLength = input.readUnsignedByte()
                input.readFully(ByteArray(addressLength))
            }
            input.readFully(ByteArray(2)) // port
            output.write(byteArrayOf(0x05, 0x00, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
            output.flush()
        }
    }

    fun endpoint() = SocksEndpoint(
        host = serverSocket.inetAddress.hostAddress ?: "127.0.0.1",
        port = serverSocket.localPort,
    )

    fun connectionCount() = accepted.get()

    fun close() {
        runCatching { serverSocket.close() }
        thread.interrupt()
    }
}
