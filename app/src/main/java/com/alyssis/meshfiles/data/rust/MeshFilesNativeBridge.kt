package com.alyssis.meshfiles.data.rust

import uniffi.meshfiles_core.MeshFilesEngine

/**
 * Checks whether the compiled UniFFI native library (`libmeshfiles_core.so`)
 * is packaged in `jniLibs/` and safely exposes availability state.
 */
object MeshFilesNativeBridge {
    val isNativeLoaded: Boolean = runCatching {
        System.loadLibrary("meshfiles_core")
        true
    }.getOrDefault(false)

    val backendLabel: String
        get() = if (isNativeLoaded) "Rust Core (UniFFI)" else "Rust Core unavailable (libmeshfiles_core.so missing)"

    /**
     * Creates the shared Rust engine. There is deliberately no Kotlin fallback
     * for local search/indexing: a missing native library fails explicitly
     * here (callers surface this error) instead of silently using Kotlin.
     */
    fun createEngine(): MeshFilesEngine {
        check(isNativeLoaded) {
            "Rust native library libmeshfiles_core.so is not loaded; " +
                "build it with scripts/build-rust-android.sh and package it in jniLibs/"
        }
        return MeshFilesEngine()
    }
}
