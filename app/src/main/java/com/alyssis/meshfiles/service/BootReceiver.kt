package com.alyssis.meshfiles.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.alyssis.meshfiles.data.contracts.StartupMode
import com.alyssis.meshfiles.data.rust.PreferencesStore

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            intent.action != MeshServerService.ACTION_RESTART_SERVER
        ) {
            return
        }
        val settings = PreferencesStore(context).loadSettings()
        if (settings.serverEnabled) {
            runCatching { MeshServerService.start(context) }
        }
    }
}
