# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile

# --- Rust core via UniFFI + JNA (needed if minification is ever enabled) ---
-keep class com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.* { public *; }
-keep class uniffi.** { *; }
-dontwarn java.awt.*

# Enum constant names are persisted by name (e.g. StartupMode in
# PreferencesStore) and sent over the wire (e.g. MediaCategory), so
# they must not be obfuscated or the stored/wire values would change.
-keepclassmembernames enum * { *; }

# --- Shizuku UserService & Binder ---
-keep class com.alyssis.meshfiles.shizuku.** { *; }
-keep class rikka.shizuku.** { *; }
