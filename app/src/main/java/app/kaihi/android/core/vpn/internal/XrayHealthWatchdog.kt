package app.kaihi.android.core.vpn.internal

import app.kaihi.android.core.vpn.SocksEndpoint
import app.kaihi.android.platform.di.IoDispatcher
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import timber.log.Timber

@Singleton
internal class XrayHealthWatchdog internal constructor(
    private val ioDispatcher: CoroutineDispatcher,
    private val probeRound: suspend (SocksEndpoint) -> Boolean,
) {
    @Inject
    constructor(
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        tunnelProbe: SocksTunnelProbe,
    ) : this(ioDispatcher, tunnelProbe::probe)

    private var job: Job? = null

    fun start(scope: CoroutineScope, socksEndpoint: SocksEndpoint, onDegraded: suspend () -> Unit) {
        stop()
        job = scope.launch(ioDispatcher) {
            var consecutiveFailures = 0
            while (isActive) {
                // Jittered, so the tunnel does not emit a probe on the same beat forever.
                delay((PROBE_INTERVAL_MS + Random.nextLong(PROBE_JITTER_MS)).milliseconds)
                val healthy = probeRound(socksEndpoint)
                consecutiveFailures = if (healthy) 0 else consecutiveFailures + 1
                if (consecutiveFailures >= CONSECUTIVE_FAILURES_THRESHOLD) {
                    Timber.w(
                        "XrayHealthWatchdog: %d consecutive failed probes, reporting degraded",
                        consecutiveFailures,
                    )
                    onDegraded()
                    break
                }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    private companion object {
        const val PROBE_INTERVAL_MS = 15_000L
        const val PROBE_JITTER_MS = 5_000L
        const val CONSECUTIVE_FAILURES_THRESHOLD = 2
    }
}
