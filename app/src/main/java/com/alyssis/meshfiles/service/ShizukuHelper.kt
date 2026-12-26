package com.alyssis.meshfiles.service

import android.content.Context
import android.content.pm.PackageManager

/**
 * Lightweight optional availability check for Shizuku / Shizuku-Next without
 * adding any hard SDK dependency.
 */
object ShizukuHelper {
    private const val SHIZUKU_PKG = "moe.shizuku.privileged.api"

    data class ShizukuStatus(
        val installed: Boolean,
        val summary: String,
    )

    fun check(context: Context): ShizukuStatus {
        val installed = runCatching {
            context.packageManager.getPackageInfo(SHIZUKU_PKG, PackageManager.GET_META_DATA)
            true
        }.getOrDefault(false)
        return if (installed) {
            ShizukuStatus(true, "Shizuku detected (moe.shizuku.privileged.api)")
        } else {
            ShizukuStatus(false, "Shizuku not detected — Standard ForegroundService remains active")
        }
    }
}
