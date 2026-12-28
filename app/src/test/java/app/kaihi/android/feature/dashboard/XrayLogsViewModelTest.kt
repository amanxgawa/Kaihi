package app.kaihi.android.feature.dashboard

import androidx.lifecycle.viewModelScope
import app.kaihi.android.core.mode.AppModeRepository
import app.kaihi.android.core.storage.InMemoryAppStorage
import app.kaihi.android.core.vpn.TunnelSettingsSource
import app.kaihi.android.core.vpn.VpnPreferences
import app.kaihi.android.core.vpn.XrayControl
import app.kaihi.android.core.vpn.XrayEngineState
import app.kaihi.android.core.vpn.XrayFailure
import app.kaihi.android.core.vpn.XrayLogMessage
import app.kaihi.android.core.vpn.XrayMonitoring
import app.kaihi.android.core.vpn.XrayRuntimeConfig
import app.kaihi.android.core.vpn.XrayTrafficStats
import app.kaihi.android.feature.dashboard.impl.domain.VpnSession
import app.kaihi.android.core.vpn.spec.XrayFingerprint
import app.kaihi.android.feature.dashboard.impl.ui.mvi.XrayLogsViewModel
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class XrayLogsViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private val logs = MutableSharedFlow<XrayLogMessage>(extraBufferCapacity = 8192)

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `renders the lines it was given`() = runTest(dispatcher) {
        val viewModel = XrayLogsViewModel(session(logs), dispatcher)
        advanceUntilIdle()

        logs.emit(message("tunnel up"))
        advanceUntilIdle()

        assertEquals(1, viewModel.lines.value.size)
        assertTrue(viewModel.lines.value.single().endsWith("tunnel up"))
    }

    /**
     * The whole reason the buffer exists. xray-core at debug level produces lines faster than
     * anything can render them, and the bound is what keeps memory flat across a long session.
     */
    @Test
    fun `keeps only the most recent lines`() = runTest(dispatcher) {
        val viewModel = XrayLogsViewModel(session(logs), dispatcher)
        advanceUntilIdle()

        repeat(MAX_LINES + 250) { index -> logs.emit(message("line $index")) }
        advanceUntilIdle()

        val lines = viewModel.lines.value
        assertEquals(MAX_LINES, lines.size)
        assertTrue("oldest lines must be evicted, got: ${lines.first()}", lines.first().endsWith("line 250"))
        assertTrue(
            "newest line must survive, got: ${lines.last()}",
            lines.last().endsWith("line ${MAX_LINES + 249}"),
        )
    }

    @Test
    fun `snapshots concurrent emissions without losing the final line`() = runBlocking {
        val uncaught = ConcurrentLinkedQueue<Throwable>()
        val executor = Executors.newFixedThreadPool(4) { task ->
            Thread(task).apply {
                uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, failure ->
                    uncaught.add(failure)
                }
            }
        }
        val ioDispatcher = executor.asCoroutineDispatcher()
        var viewModel: XrayLogsViewModel? = null
        try {
            val lineCount = 100_000
            val finalLine = "line ${lineCount - 1}"
            val emissions = flow {
                repeat(lineCount) { index -> emit(message("line $index")) }
            }
            val model = XrayLogsViewModel(session(emissions), ioDispatcher, snapshotIntervalMillis = 0L)
            viewModel = model

            val finalSnapshot = withTimeoutOrNull(5_000) {
                model.lines.first { it.lastOrNull()?.endsWith(finalLine) == true }
            }

            assertTrue("Uncaught exceptions during snapshotting: $uncaught", uncaught.isEmpty())
            assertTrue("The final snapshot must arrive without a collector crash", finalSnapshot != null)
            assertEquals(MAX_LINES, model.lines.value.size)
            assertTrue(model.lines.value.last().endsWith(finalLine))
        } finally {
            viewModel?.viewModelScope?.cancel()
            ioDispatcher.close()
            assertTrue("Log executor must terminate", executor.awaitTermination(5, TimeUnit.SECONDS))
        }
    }

    private fun message(text: String) = XrayLogMessage(message = text, timestampMillis = 0L)

    private fun session(logs: Flow<XrayLogMessage>) = VpnSession(
        FakeMonitoring(logs),
        object : XrayControl {
            override fun needsVpnPermission() = false
            override suspend fun start(config: XrayRuntimeConfig) = Result.success(Unit)
            override suspend fun stop() = Result.success(Unit)
        },
        TunnelSettingsSource(
            VpnPreferences(InMemoryAppStorage()),
            AppModeRepository(InMemoryAppStorage()),
        ),
    )

    private companion object {
        /** Stated here rather than read off the view model, so changing the bound has to be deliberate. */
        const val MAX_LINES = 1000
    }
}

private class FakeMonitoring(override val logs: Flow<XrayLogMessage>) : XrayMonitoring {
    override val state: StateFlow<XrayEngineState> = MutableStateFlow(XrayEngineState.RUNNING)
    override val stats: Flow<XrayTrafficStats> = MutableSharedFlow()
    override val healthDegraded: Flow<Unit> = MutableSharedFlow()
    override val sessionServerId: StateFlow<String?> = MutableStateFlow(null)
    override val sessionSettingsKey: StateFlow<String?> = MutableStateFlow(null)
    override val sessionFingerprint: StateFlow<XrayFingerprint?> = MutableStateFlow(null)
    override val runningSinceRealtime: StateFlow<Long?> = MutableStateFlow(null)
    override val failure: StateFlow<XrayFailure?> = MutableStateFlow(null)
}
