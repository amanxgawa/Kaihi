package app.kaihi.android.core.vpn

import app.kaihi.android.core.vpn.internal.TunnelRecoveryCoordinator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TunnelRecoveryCoordinatorTest {

    @Test
    fun `soft reconnect succeeds without invoking hard restart`() = runTest {
        val coordinator = TunnelRecoveryCoordinator()
        var softReconnects = 0
        var hardRestarts = 0

        repeat(2) {
            coordinator.recover(
                softReconnect = { softReconnects++ },
                hardRestart = { hardRestarts++ },
            )
        }

        assertEquals(2, softReconnects)
        assertEquals(0, hardRestarts)
    }

    @Test
    fun `soft reconnect failure falls back to hard restart`() = runTest {
        val coordinator = TunnelRecoveryCoordinator()
        val events = mutableListOf<String>()

        repeat(2) {
            coordinator.recover(
                softReconnect = {
                    events += "soft"
                    throw IllegalStateException("Tunnel stalled")
                },
                hardRestart = { events += "hard" },
            )
        }

        assertEquals(listOf("soft", "hard", "soft", "hard"), events)
    }

    @Test
    fun `cancellation during soft reconnect is rethrown without hard restart`() = runTest {
        val coordinator = TunnelRecoveryCoordinator()
        val cancellation = CancellationException("User disconnected")
        var hardRestarts = 0

        try {
            coordinator.recover(
                softReconnect = { throw cancellation },
                hardRestart = { hardRestarts++ },
            )
            fail("Cancellation must propagate")
        } catch (error: CancellationException) {
            assertSame(cancellation, error)
        }

        assertEquals(0, hardRestarts)
        var recovered = false
        coordinator.recover(
            softReconnect = { recovered = true },
            hardRestart = { fail("The next reconnect should succeed") },
        )
        assertTrue("cancellation must release the recovery guard", recovered)
    }

    @Test
    fun `concurrent recover calls are coalesced while a recovery is in progress`() = runTest {
        val coordinator = TunnelRecoveryCoordinator()
        val releaseReconnect = CompletableDeferred<Unit>()
        var softReconnects = 0
        var hardRestarts = 0
        val recovery = launch {
            coordinator.recover(
                softReconnect = {
                    softReconnects++
                    releaseReconnect.await()
                },
                hardRestart = { hardRestarts++ },
            )
        }
        runCurrent()
        assertEquals(1, softReconnects)

        val triggers = List(3) {
            launch {
                coordinator.recover(
                    softReconnect = { softReconnects++ },
                    hardRestart = { hardRestarts++ },
                )
            }
        }
        runCurrent()

        assertTrue("overlapping triggers must return immediately", triggers.all { it.isCompleted })
        assertEquals(1, softReconnects)
        assertEquals(0, hardRestarts)

        releaseReconnect.complete(Unit)
        recovery.join()
        coordinator.recover(
            softReconnect = { softReconnects++ },
            hardRestart = { hardRestarts++ },
        )
        assertEquals(2, softReconnects)
        assertEquals(0, hardRestarts)
    }

    @Test
    fun `initial network callback does not probe, switching network debounces and triggers onUnhealthy when probe fails`() = runTest {
        val coordinator = TunnelRecoveryCoordinator()
        var probes = 0
        var unhealthy = 0
        val probe: suspend () -> Boolean = { probes++; false }
        val onUnhealthy: suspend () -> Unit = { unhealthy++ }

        coordinator.onNetworkAvailable(this, 1L, probe, onUnhealthy)
        advanceUntilIdle()
        assertEquals(0, probes)
        assertEquals(0, unhealthy)

        coordinator.onNetworkAvailable(this, 1L, probe, onUnhealthy)
        advanceUntilIdle()
        assertEquals(0, probes)

        coordinator.onNetworkAvailable(this, 2L, probe, onUnhealthy)
        advanceTimeBy(1_499L)
        runCurrent()
        assertEquals(0, probes)
        assertEquals(0, unhealthy)

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(1, probes)
        assertEquals(1, unhealthy)
    }

    @Test
    fun `rapid network switches cancel earlier debounce and probe only once`() = runTest {
        val coordinator = TunnelRecoveryCoordinator()
        var probes = 0
        var unhealthy = 0
        val probe: suspend () -> Boolean = { probes++; false }
        val onUnhealthy: suspend () -> Unit = { unhealthy++ }

        coordinator.onNetworkAvailable(this, 1L, probe, onUnhealthy)
        coordinator.onNetworkAvailable(this, 2L, probe, onUnhealthy)
        advanceTimeBy(1_000L)
        coordinator.onNetworkAvailable(this, 3L, probe, onUnhealthy)
        advanceTimeBy(1_000L)
        coordinator.onNetworkAvailable(this, 4L, probe, onUnhealthy)
        advanceTimeBy(1_499L)
        runCurrent()
        assertEquals("earlier network switches must not probe", 0, probes)

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(1, probes)
        assertEquals(1, unhealthy)
        advanceUntilIdle()
        assertEquals(1, probes)
    }

    @Test
    fun `switching network with healthy probe does not trigger onUnhealthy`() = runTest {
        val coordinator = TunnelRecoveryCoordinator()
        var probes = 0
        var unhealthy = 0
        val probe: suspend () -> Boolean = { probes++; true }
        val onUnhealthy: suspend () -> Unit = { unhealthy++ }

        coordinator.onNetworkAvailable(this, 1L, probe, onUnhealthy)
        coordinator.onNetworkAvailable(this, 2L, probe, onUnhealthy)
        advanceUntilIdle()

        assertEquals(1, probes)
        assertEquals(0, unhealthy)
    }

    @Test
    fun `reset cancels pending probe and treats the next network as initial`() = runTest {
        val coordinator = TunnelRecoveryCoordinator()
        var probes = 0
        var unhealthy = 0
        val probe: suspend () -> Boolean = { probes++; false }
        val onUnhealthy: suspend () -> Unit = { unhealthy++ }

        coordinator.onNetworkAvailable(this, 1L, probe, onUnhealthy)
        coordinator.onNetworkAvailable(this, 2L, probe, onUnhealthy)
        advanceTimeBy(1_000L)
        coordinator.reset()
        advanceUntilIdle()
        assertEquals(0, probes)
        assertEquals(0, unhealthy)

        coordinator.onNetworkAvailable(this, 3L, probe, onUnhealthy)
        advanceUntilIdle()
        assertEquals(0, probes)

        coordinator.onNetworkAvailable(this, 4L, probe, onUnhealthy)
        advanceUntilIdle()
        assertEquals(1, probes)
        assertEquals(1, unhealthy)
    }
}
