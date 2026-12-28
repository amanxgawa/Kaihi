package app.kaihi.android.core.vpn.internal

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal class TunnelRecoveryCoordinator(
    private val debounceMillis: Long = 1_500L,
) {
    private val isRecovering = AtomicBoolean(false)
    @Volatile
    private var activeNetworkId: Long? = null
    private var debounceJob: Job? = null

    suspend fun recover(
        softReconnect: suspend () -> Unit,
        hardRestart: suspend () -> Unit,
    ) {
        if (!isRecovering.compareAndSet(false, true)) return
        try {
            softReconnect()
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            hardRestart()
        } finally {
            isRecovering.set(false)
        }
    }

    @Synchronized
    fun onNetworkAvailable(
        scope: CoroutineScope,
        networkId: Long,
        probe: suspend () -> Boolean,
        onUnhealthy: suspend () -> Unit,
    ) {
        val previousNetworkId = activeNetworkId
        if (previousNetworkId == networkId) return
        activeNetworkId = networkId
        if (previousNetworkId == null) return

        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(debounceMillis)
            if (!probe()) onUnhealthy()
        }
    }

    @Synchronized
    fun reset() {
        activeNetworkId = null
        debounceJob?.cancel()
        debounceJob = null
    }
}
