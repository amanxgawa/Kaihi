package app.kaihi.android.core.vpn.internal

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import app.kaihi.android.R
import app.kaihi.android.core.vpn.SocksEndpoint
import app.kaihi.android.core.vpn.XrayJson
import app.kaihi.android.core.vpn.XrayRuntimeConfig
import app.kaihi.android.platform.di.IoDispatcher
import dagger.hilt.android.AndroidEntryPoint
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import kotlin.coroutines.coroutineContext

@AndroidEntryPoint
internal class KaihiVpnService : VpnService() {

    @Inject
    internal lateinit var runtime: XrayRuntime

    @Inject
    internal lateinit var telemetry: XrayTelemetryMonitor

    @Inject
    internal lateinit var healthWatchdog: XrayHealthWatchdog

    @Inject
    internal lateinit var hevSocks5Tunnel: HevSocks5Tunnel

    @Inject
    internal lateinit var tunnelProbe: SocksTunnelProbe

    @Inject
    @IoDispatcher
    internal lateinit var ioDispatcher: CoroutineDispatcher

    private val lifecycleMutex = Mutex()
    private val recoveryCoordinator = TunnelRecoveryCoordinator()
    private var tunInterface: ParcelFileDescriptor? = null
    private var restartPendingIntent: PendingIntent? = null
    private lateinit var scope: CoroutineScope

    @Volatile
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private val isStarting = AtomicBoolean(false)
    @Volatile
    private var startJob: Job? = null
    @Volatile
    private var recoveryJob: Job? = null
    @Volatile
    private var lastConfig: XrayRuntimeConfig? = null

    override fun onCreate() {
        super.onCreate()
        scope = CoroutineScope(SupervisorJob() + ioDispatcher)
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Timber.i("onStartCommand: %s", intent?.action)
        when (intent?.action) {
            ACTION_START -> {
                // First and unconditional: these arrive via startForegroundService, and any path
                // out of this branch that skips startForeground ends in
                // ForegroundServiceDidNotStartInTimeException. An undecodable config is one such
                // path, which a restart PendingIntent older than XrayRuntimeConfig's shape produces.
                startForeground(NOTIFICATION_ID, createNotification())
                if (!isStarting.compareAndSet(false, true)) {
                    Timber.w("Ignoring %s: a start is already in progress.", intent.action)
                } else {
                    val config = intent.configOrNull()
                    if (config == null) {
                        isStarting.set(false)
                        Timber.e("Ignoring %s: runtime config missing/undecodable from intent extras.", intent.action)
                        telemetry.failed(IllegalArgumentException("Xray runtime configuration is missing."))
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        startVpn(config)
                    }
                }
            }

            ACTION_STOP -> stopVpn()
        }
        return START_NOT_STICKY
    }

    /**
     * The user turned the VPN off from system settings, or another app took the tunnel over.
     * Without this the tun fd is already dead while hev-socks5-tunnel keeps pumping into it,
     * xray-core keeps running and the notification still claims a live connection.
     *
     * Deliberately does not call super: the default implementation stopSelf()s immediately, which
     * would run onDestroy and cancel the scope out from under the teardown below. stopVpn ends in
     * its own stopSelf once there is actually nothing left to stop.
     */
    override fun onRevoke() {
        Timber.w("onRevoke: VPN permission withdrawn, tearing the tunnel down")
        stopVpn()
    }

    override fun onDestroy() {
        Timber.i("onDestroy")
        lastConfig = null
        startJob?.cancel()
        recoveryJob?.cancel()
        unregisterNetworkCallback()
        recoveryCoordinator.reset()
        scope.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun startVpn(config: XrayRuntimeConfig) {
        lastConfig = config
        startJob = scope.launch {
            try {
                lifecycleMutex.withLock {
                    if (lastConfig == null) return@withLock
                    startTunnelLocked(config, waitForXrayStop = true)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                Timber.e(error, "VPN failed to start")
                telemetry.failed(error)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            } finally {
                val self = coroutineContext[Job]
                if (startJob === self) startJob = null
                isStarting.set(false)
            }
        }
    }

    private suspend fun startTunnelLocked(config: XrayRuntimeConfig, waitForXrayStop: Boolean) {
        healthWatchdog.stop()
        unregisterNetworkCallback()
        recoveryCoordinator.reset()
        teardown(waitForXrayStop)
        telemetry.stopping()
        telemetry.starting()
        var coreStarted = false
        var establishedTun: ParcelFileDescriptor? = null
        var hevStartAttempted = false
        try {
            val sessionFingerprint = if (config.fingerprintCandidates.isNotEmpty()) {
                FingerprintSelector(
                    startCore = { json -> runtime.start(config.copy(rawJson = json), telemetry) },
                    stopCore = { runtime.stop() },
                    probe = { tunnelProbe.probe(config.socksEndpoint) },
                ).select(config.fingerprintCandidates).fingerprint.wireValue.also {
                    coreStarted = true
                }
            } else {
                runtime.start(config, telemetry)
                coreStarted = true
                config.fingerprint?.wireValue
            }
            val openedTun = establishTun(config.ipv6Enabled, config.excludedPackages)
            establishedTun = openedTun
            hevStartAttempted = true
            hevSocks5Tunnel.start(openedTun, config.socksEndpoint, config.ipv6Enabled)
            tunInterface = openedTun
            coroutineContext.ensureActive()
            telemetry.running(
                config.statusIntervalMillis,
                config.serverId,
                config.settingsKey,
                sessionFingerprint,
            )
            registerNetworkCallback(config.socksEndpoint)
            healthWatchdog.start(scope, config.socksEndpoint, ::onHealthDegraded)
            Timber.i("VPN started")
        } catch (error: Throwable) {
            try {
                withContext(NonCancellable) {
                    healthWatchdog.stop()
                    unregisterNetworkCallback()
                    recoveryCoordinator.reset()
                    try {
                        if (hevStartAttempted) hevSocks5Tunnel.stop()
                    } finally {
                        try {
                            establishedTun?.close()
                        } finally {
                            if (tunInterface === establishedTun) tunInterface = null
                            if (coreStarted) {
                                if (waitForXrayStop) runtime.stop() else runtime.stopWithoutWaiting()
                            }
                        }
                    }
                }
            } catch (cleanupError: Throwable) {
                if (cleanupError is CancellationException) throw cleanupError
                Timber.e(cleanupError, "VPN startup cleanup failed")
            }
            throw error
        }
    }

    private suspend fun onHealthDegraded() {
        // A sibling of the watchdog/debounce job: restarting the tunnel cancels both of those.
        scope.launch {
            try {
                recoveryCoordinator.recover(
                    softReconnect = softReconnect@{
                        // Only the admitted recovery owns this handle, never a coalesced trigger.
                        recoveryJob = coroutineContext[Job]
                        val config = lastConfig ?: return@softReconnect
                        lifecycleMutex.withLock {
                            if (lastConfig == null) return@withLock
                            Timber.w("onHealthDegraded: attempting an in-process reconnect")
                            startTunnelLocked(config, waitForXrayStop = false)
                        }
                    },
                    hardRestart = {
                        coroutineContext.ensureActive()
                        if (lastConfig != null) {
                            telemetry.degraded()
                            lastConfig?.let(::scheduleRestart)
                            stopVpnAndRestartProcess()
                        }
                    },
                )
            } finally {
                if (recoveryJob === coroutineContext[Job]) recoveryJob = null
            }
        }
    }

    @Synchronized
    private fun registerNetworkCallback(socksEndpoint: SocksEndpoint) {
        unregisterNetworkCallback()
        if (lastConfig == null) return
        val connectivityManager = getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                synchronized(this@KaihiVpnService) {
                    if (networkCallback !== this || lastConfig == null) return
                    val capabilities = connectivityManager.getNetworkCapabilities(network)
                    if (capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) != true) return
                    val preferred = bestUnderlyingNetwork(connectivityManager) ?: network
                    setUnderlyingNetworks(arrayOf(preferred))
                    recoveryCoordinator.onNetworkAvailable(
                        scope,
                        preferred.networkHandle,
                        probe = { tunnelProbe.probe(socksEndpoint) },
                        onUnhealthy = ::onHealthDegraded,
                    )
                }
            }

            override fun onLost(network: Network) {
                synchronized(this@KaihiVpnService) {
                    if (networkCallback !== this || lastConfig == null) return
                    val remaining = bestUnderlyingNetwork(connectivityManager, excluding = network)
                    setUnderlyingNetworks(remaining?.let { arrayOf(it) })
                    if (remaining != null) {
                        recoveryCoordinator.onNetworkAvailable(
                            scope,
                            remaining.networkHandle,
                            probe = { tunnelProbe.probe(socksEndpoint) },
                            onUnhealthy = ::onHealthDegraded,
                        )
                    }
                }
            }
        }
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        networkCallback = callback
        runCatching { connectivityManager.registerNetworkCallback(request, callback) }
            .onFailure { error ->
                networkCallback = null
                Timber.w(error, "Non-VPN network callback unavailable")
            }
    }

    // Include live networks whose onAvailable callback may still be queued.
    @Suppress("DEPRECATION")
    private fun bestUnderlyingNetwork(
        connectivityManager: ConnectivityManager,
        excluding: Network? = null,
    ): Network? = connectivityManager.allNetworks
        .asSequence()
        .filterNot { it == excluding }
        .mapNotNull { candidate ->
            connectivityManager.getNetworkCapabilities(candidate)?.let { candidate to it }
        }
        .filter { (_, capabilities) ->
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        }
        .maxWithOrNull(
            compareBy<Pair<Network, NetworkCapabilities>>(
                { it.second.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) },
                { it.second.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) },
                { it.second.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) },
            ),
        )?.first

    @Synchronized
    private fun unregisterNetworkCallback() {
        val callback = networkCallback ?: return
        networkCallback = null
        val connectivityManager = getSystemService(ConnectivityManager::class.java)
        runCatching { connectivityManager.unregisterNetworkCallback(callback) }
    }

    @Synchronized
    private fun scheduleRestart(config: XrayRuntimeConfig) {
        if (lastConfig == null) return
        val pendingIntent = PendingIntent.getForegroundService(
            this,
            RESTART_REQUEST_CODE,
            startIntent(this, config),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        restartPendingIntent = pendingIntent
        getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + RESTART_DELAY_MS,
            pendingIntent,
        )
    }

    // Plain user-initiated disconnect: tear down but keep this process alive. VpnIpcService is
    // bound from the main process, and killing a process out from under an active bind reads to
    // Android as a crash, earning an escalating restart backoff. Waiting out that backoff before
    // the UI could rebind is what made disconnects look like they took minutes.
    @Synchronized
    private fun stopVpn() {
        lastConfig = null
        restartPendingIntent?.cancel()
        restartPendingIntent = null
        startJob?.cancel()
        recoveryJob?.cancel()
        scope.launch {
            lifecycleMutex.withLock {
                unregisterNetworkCallback()
                recoveryCoordinator.reset()
                healthWatchdog.stop()
                teardown(waitForXrayStop = false)
                telemetry.stopping()
                stopForeground(STOP_FOREGROUND_REMOVE)
                Timber.i("VPN stopped")
                stopSelf()
            }
        }
    }

    // Only for onHealthDegraded: xray-core may be wedged past what a fresh CoreController can fix
    // in-process, so this path pays the process kill, and its restart backoff, for a clean slate.
    private fun stopVpnAndRestartProcess() {
        startJob?.cancel()
        scope.launch {
            lifecycleMutex.withLock {
                if (lastConfig == null) return@withLock
                unregisterNetworkCallback()
                recoveryCoordinator.reset()
                healthWatchdog.stop()
                teardown(waitForXrayStop = false)
                telemetry.stopping()
                stopForeground(STOP_FOREGROUND_REMOVE)
                Timber.i("VPN stopped; restarting the :vpn process for a clean slate")
                Process.killProcess(Process.myPid())
            }
        }
    }

    private fun Intent.configOrNull(): XrayRuntimeConfig? =
        getStringExtra(EXTRA_RUNTIME_CONFIG)?.let { payload ->
            runCatching { XrayJson.default.decodeFromString<XrayRuntimeConfig>(payload) }.getOrNull()
        }

    private fun establishTun(
        ipv6Enabled: Boolean,
        excludedPackages: List<String>,
    ): ParcelFileDescriptor = checkNotNull(
        Builder()
            .apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) setMetered(false)
            }
            .addAddress(VpnTunnelDefaults.VPN_ADDRESS, VpnTunnelDefaults.VPN_PREFIX_LENGTH)
            .addRoute("0.0.0.0", 0)
            // By default there is no IPv6 address or route, so apps go straight to IPv4 instead
            // of timing out before falling back. Xray also blackholes ::/0 as defense in depth
            // unless the user opted in to carrying IPv6 through the tunnel.
            .apply {
                if (ipv6Enabled) {
                    addAddress(VpnTunnelDefaults.VPN_ADDRESS_V6, VpnTunnelDefaults.VPN_PREFIX_LENGTH_V6)
                    addRoute("::", 0)
                }
            }
            .addDnsServer("1.1.1.1")
            .apply {
                addDisallowedApplication(packageName)
                excludedPackages
                    .asSequence()
                    .filterNot { it == packageName }
                    .forEach { excludedPackage ->
                        try {
                            addDisallowedApplication(excludedPackage)
                        } catch (error: PackageManager.NameNotFoundException) {
                            Timber.w(error, "Excluded app %s is no longer installed", excludedPackage)
                        }
                    }
            }
            .setMtu(VpnTunnelDefaults.VPN_MTU)
            .setSession("Kaihi Xray")
            .establish()
    ) { "Android rejected VPN interface establishment." }

    // Disconnect and soft recovery cannot wait on a wedged stopLoop(). A later runtime.start()
    // waits only briefly for that detached stop, then reports any remaining inbound-port conflict.
    private suspend fun teardown(waitForXrayStop: Boolean = true) {
        hevSocks5Tunnel.stop()
        if (waitForXrayStop) runtime.stop() else runtime.stopWithoutWaiting()
        tunInterface?.close()
        tunInterface = null
    }

    private fun createNotification(): Notification {
        // Resolve the launcher because core may not depend on an activity in the app root.
        val contentIntent = packageManager.getLaunchIntentForPackage(packageName)?.let { launch ->
            PendingIntent.getActivity(this, CONTENT_REQUEST_CODE, launch, PendingIntent.FLAG_IMMUTABLE)
        }
        val disconnectIntent = PendingIntent.getService(
            this,
            DISCONNECT_REQUEST_CODE,
            stopIntent(this),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_kaihi_glyph)
            .setContentTitle(getString(R.string.notification_vpn_title))
            .setContentText(getString(R.string.notification_vpn_content))
            .addAction(R.drawable.ic_kaihi_glyph, getString(R.string.notification_vpn_disconnect), disconnectIntent)
            .setOngoing(true)
        contentIntent?.let(builder::setContentIntent)
        return builder.build()
    }

    private fun ensureNotificationChannel() {
        val channel = NotificationChannel(
            NOTIFICATION_CHANNEL_ID,
            getString(R.string.notification_vpn_title),
            NotificationManager.IMPORTANCE_LOW,
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    companion object {
        const val ACTION_START = "app.kaihi.xray.START"
        const val ACTION_STOP = "app.kaihi.xray.STOP"
        private const val NOTIFICATION_ID = 1001
        private const val NOTIFICATION_CHANNEL_ID = "kaihi_vpn"
        private const val EXTRA_RUNTIME_CONFIG = "runtime_config"
        private const val RESTART_REQUEST_CODE = 2001
        private const val RESTART_DELAY_MS = 3_000L
        private const val CONTENT_REQUEST_CODE = 2002
        private const val DISCONNECT_REQUEST_CODE = 2003

        fun startIntent(context: Context, config: XrayRuntimeConfig): Intent =
            configIntent(context, ACTION_START, config)

        fun stopIntent(context: Context): Intent = Intent(context, KaihiVpnService::class.java)
            .setAction(ACTION_STOP)

        private fun configIntent(
            context: Context,
            action: String,
            config: XrayRuntimeConfig,
        ): Intent = Intent(context, KaihiVpnService::class.java)
            .setAction(action)
            .putExtra(EXTRA_RUNTIME_CONFIG, XrayJson.default.encodeToString(config))
    }
}
