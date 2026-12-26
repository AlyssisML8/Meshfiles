package com.alyssis.meshfiles.service

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import com.alyssis.meshfiles.MainActivity
import com.alyssis.meshfiles.MeshFilesApp
import com.alyssis.meshfiles.R
import com.alyssis.meshfiles.data.rust.MeshFilesNativeBridge
import com.alyssis.meshfiles.data.rust.RustLocalServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

class MeshServerService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var localServer: RustLocalServer? = null
    private var usingRust: Boolean = false
    private var tickerJob: Job? = null
    private var reloadJob: Job? = null
    private var startTimeMs: Long = 0L
    private var wifiLock: WifiManager.WifiLock? = null
    private var cpuWakeLock: PowerManager.WakeLock? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopServerAndSelf()
            return START_NOT_STICKY
        }

        ensureChannel()
        val app = application as MeshFilesApp
        val settings = app.container.settings.value
        val notif = buildNotification(settings.serverPort)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }

        if (localServer == null) {
            startTimeMs = System.currentTimeMillis()
            runCatching {
                val srv = startBestServer(app, settings.serverPort)
                localServer = srv
                usingRust = true
                app.container.serverController.updateStatusFromService(
                    running = true,
                    uptimeSecs = 0L,
                    usingRust = usingRust,
                )
                // No rebuildLocalIndex() here: Rust start_local_server() already
                // configured the shared indexer and kicked off its rebuild.
                acquireKeepAliveLocks(app.container.settings.value.keepCpuAwake)
                registerNetworkWatcher(srv)
                watchRustConfig(app, srv)
                tickerJob?.cancel()
                tickerJob = serviceScope.launch {
                    while (true) {
                        delay(5_000)
                        val up = ((System.currentTimeMillis() - startTimeMs) / 1000L).coerceAtLeast(0L)
                        app.container.serverController.updateStatusFromService(
                            running = true,
                            uptimeSecs = up,
                            usingRust = usingRust,
                        )
                    }
                }
            }.onFailure { err ->
                app.container.serverController.updateStatusFromService(
                    running = false,
                    uptimeSecs = 0L,
                    usingRust = false,
                    error = err.message ?: "Failed to bind port ${settings.serverPort}",
                )
                stopSelf()
            }
        }
        return START_STICKY
    }

    /**
     * Starts the Rust core (libmeshfiles_core.so via UniFFI) on the container's
     * shared engine/indexer. There is no Kotlin server fallback: a missing
     * native library or a bind failure throws, and the caller reports it in the
     * server status instead of silently serving from Kotlin.
     */
    private fun startBestServer(app: MeshFilesApp, port: Int): RustLocalServer {
        check(MeshFilesNativeBridge.isNativeLoaded) {
            "Rust core required but libmeshfiles_core.so is not loaded; " +
                "build it with scripts/build-rust-android.sh and package it in jniLibs/"
        }
        val rust = app.container.rustLocalServer
        rust.start(port)
        return rust
    }

    /**
     * The Rust server snapshots its config at start (the Kotlin one reads live providers),
     * so restart it when something it depends on changes: token, alias, address, port or
     * the shared roots. Unrelated UI settings do not cause a restart.
     */
    private fun watchRustConfig(app: MeshFilesApp, rust: RustLocalServer) {
        reloadJob?.cancel()
        reloadJob = serviceScope.launch {
            combine(app.container.settings, app.container.sharedRoots) { s, _ ->
                s.keepCpuAwake to rust.serverConfigJson()
            }
                .distinctUntilChanged()
                .drop(1)
                .collect { (keepAwake, _) ->
                    syncCpuWakeLock(keepAwake)
                    runCatching { rust.reload() }
                        .onFailure { Log.w(TAG, "Rust config reload failed", it) }
                }
        }
    }

    private fun acquireKeepAliveLocks(keepCpuAwake: Boolean) {
        if (wifiLock == null) {
            runCatching {
                val wm = applicationContext.getSystemService(WifiManager::class.java)
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm?.createWifiLock(mode, "meshfiles:server_wifi")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }.onFailure { Log.w(TAG, "WifiLock unavailable", it) }
        }
        syncCpuWakeLock(keepCpuAwake)
    }

    private fun syncCpuWakeLock(enabled: Boolean) {
        if (!enabled) {
            runCatching { if (cpuWakeLock?.isHeld == true) cpuWakeLock?.release() }
            cpuWakeLock = null
            return
        }
        if (!BackgroundKeepAlive.hasManifestPermission(this, Manifest.permission.WAKE_LOCK)) return
        if (cpuWakeLock == null) {
            runCatching {
                val pm = getSystemService(PowerManager::class.java)
                cpuWakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "meshfiles:server_cpu")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }.onFailure { Log.w(TAG, "WakeLock unavailable", it) }
        }
    }

    private fun releaseKeepAliveLocks() {
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        wifiLock = null
        runCatching { if (cpuWakeLock?.isHeld == true) cpuWakeLock?.release() }
        cpuWakeLock = null
    }

    private fun registerNetworkWatcher(rust: RustLocalServer) {
        if (networkCallback != null) return
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                serviceScope.launch {
                    delay(400)
                    runCatching { rust.reload() }
                }
            }
        }
        runCatching {
            cm.registerDefaultNetworkCallback(cb)
            networkCallback = cb
        }
    }

    private fun unregisterNetworkWatcher() {
        val cb = networkCallback ?: return
        networkCallback = null
        runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        val app = application as MeshFilesApp
        if (!app.container.settings.value.serverEnabled) return
        // Schedule immediate resurrection if an OEM kills the service when the task is swiped away.
        runCatching {
            val am = getSystemService(AlarmManager::class.java) ?: return
            val pi = PendingIntent.getBroadcast(
                applicationContext,
                4402,
                Intent(applicationContext, BootReceiver::class.java).setAction(ACTION_RESTART_SERVER),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + 1_200L, pi)
        }
    }

    private fun stopServerAndSelf() {
        tickerJob?.cancel()
        reloadJob?.cancel()
        unregisterNetworkWatcher()
        releaseKeepAliveLocks()
        localServer?.stop()
        localServer = null
        val app = application as MeshFilesApp
        app.container.serverController.updateStatusFromService(
            running = false,
            uptimeSecs = 0L,
            usingRust = false,
        )
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        tickerJob?.cancel()
        reloadJob?.cancel()
        unregisterNetworkWatcher()
        releaseKeepAliveLocks()
        localServer?.stop()
        localServer = null
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val ch = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.fgs_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.fgs_channel_desc)
                setShowBadge(false)
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(port: Int): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, MeshServerService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_meshfiles)
            .setContentTitle(getString(R.string.fgs_notification_title))
            .setContentText("Listening on port $port over Tailscale mesh")
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, getString(R.string.fgs_notification_stop), stopIntent)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "meshfiles_server_channel"
        private const val NOTIF_ID = 4401
        private const val TAG = "MeshServerService"
        const val ACTION_STOP = "com.alyssis.meshfiles.ACTION_STOP_SERVER"
        const val ACTION_RESTART_SERVER = "com.alyssis.meshfiles.ACTION_RESTART_SERVER"

        fun start(context: Context) {
            val intent = Intent(context, MeshServerService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, MeshServerService::class.java).setAction(ACTION_STOP)
            context.startService(intent)
        }
    }
}
