package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.data.contracts.StartupMode
import com.example.data.rust.PreferencesStore

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            intent.action != MeshServerService.ACTION_RESTART_SERVER
        ) {
            return
        }
        val settings = PreferencesStore(context).loadSettings()
        if (settings.serverEnabled && settings.startupMode == StartupMode.STANDARD) {
            runCatching { MeshServerService.start(context) }
        }
    }
}
