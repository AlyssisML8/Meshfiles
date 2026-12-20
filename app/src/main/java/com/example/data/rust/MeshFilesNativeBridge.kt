package com.example.data.rust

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
        get() = if (isNativeLoaded) "Rust Core (UniFFI)" else "Kotlin Fallback (Run build-rust-android.sh for Rust .so)"
}
