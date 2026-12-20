package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.MeshFilesApp
import com.example.R
import com.example.data.rust.LocalServerHandle
import com.example.data.rust.MeshFilesNativeBridge
import com.example.data.rust.MeshLocalServer
import com.example.data.rust.RustLocalServer
import com.example.data.rust.TailscaleAddress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import java.io.File

class MeshServerService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var localServer: LocalServerHandle? = null
    private var usingRust: Boolean = false
    private var tickerJob: Job? = null
    private var reloadJob: Job? = null
    private var startTimeMs: Long = 0L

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
                val (srv, rust) = startBestServer(app, settings.serverPort)
                localServer = srv
                usingRust = rust
                app.container.serverController.updateStatusFromService(
                    running = true,
                    uptimeSecs = 0L,
                    usingRust = usingRust,
                )
                serviceScope.launch {
                    app.container.searchEngine.rebuildLocalIndex()
                }
                if (srv is RustLocalServer) watchRustConfig(app, srv)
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
     * Prefers the Rust core (libmeshfiles_core.so via UniFFI). If the native library is
     * missing, was built for another ABI, or fails to start for any reason, falls back to
     * the pure-Kotlin server. Returns the running server and whether it is the Rust one.
     */
    private fun startBestServer(app: MeshFilesApp, port: Int): Pair<LocalServerHandle, Boolean> {
        if (MeshFilesNativeBridge.isNativeLoaded) {
            val rust = RustLocalServer(
                stateDir = File(filesDir, "meshfiles-rust"),
                settingsProvider = { app.container.settings.value },
                rootsProvider = { app.container.sharedRoots.value },
            )
            val started = runCatching { rust.start(port) }
                .onFailure { Log.w(TAG, "Rust core failed to start, falling back to Kotlin server", it) }
                .isSuccess
            if (started) return rust to true
            runCatching { rust.stop() }
        }
        val kotlinServer = MeshLocalServer(
            localEngine = app.container.localStorageEngine,
            aliasProvider = { app.container.settings.value.localAlias },
            tokenProvider = { app.container.settings.value.serverToken },
            addressProvider = {
                TailscaleAddress.advertisedHost(app.container.settings.value)
            },
        )
        kotlinServer.start(port)
        return kotlinServer to false
    }

    /**
     * The Rust server snapshots its config at start (the Kotlin one reads live providers),
     * so restart it when something it depends on changes: token, alias, address, port or
     * the shared roots. Unrelated UI settings do not cause a restart.
     */
    private fun watchRustConfig(app: MeshFilesApp, rust: RustLocalServer) {
        reloadJob?.cancel()
        reloadJob = serviceScope.launch {
            combine(app.container.settings, app.container.sharedRoots) { _, _ -> rust.configJson() }
                .distinctUntilChanged()
                .drop(1)
                .collect {
                    runCatching { rust.reload() }
                        .onFailure { Log.w(TAG, "Rust config reload failed", it) }
                }
        }
    }

    private fun stopServerAndSelf() {
        tickerJob?.cancel()
        reloadJob?.cancel()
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
            .setSmallIcon(R.drawable.ic_launcher_foreground)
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
        const val ACTION_STOP = "com.example.meshfiles.ACTION_STOP_SERVER"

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
