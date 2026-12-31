package com.alyssis.meshfiles

import android.app.Application
import coil.Coil
import coil.ImageLoader
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.alyssis.meshfiles.di.AppContainer
import java.io.File

class MeshFilesApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        Coil.setImageLoader(
            ImageLoader.Builder(this)
                .memoryCache {
                    MemoryCache.Builder(this)
                        .maxSizePercent(0.22)
                        .build()
                }
                .diskCache {
                    DiskCache.Builder()
                        .directory(File(cacheDir, "meshfiles_thumbnails"))
                        .maxSizeBytes(48L * 1024 * 1024)
                        .build()
                }
                .build(),
        )
        container = AppContainer(this)
        com.alyssis.meshfiles.service.ShizukuConnector.init(this)
    }
}
