# ==============================================================================
# SimpulCut Pro Bulletproof R8 / ProGuard Configuration (SEC-02)
# ==============================================================================

# Preserve source file and line numbers for crash diagnostics without leaking host paths
-renamesourcefileattribute SourceFile
-keepattributes SourceFile,LineNumberTable,EnclosingMethod,InnerClasses,Signature,*Annotation*

# ------------------------------------------------------------------------------
# 1. JNA (Java Native Access) & C-FFI Reflection
# ------------------------------------------------------------------------------
-dontwarn java.awt.**
-dontwarn com.sun.jna.**

-keep class com.sun.jna.** { *; }
-keep interface com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }

# JNA Structure fields are mapped directly to native C struct layouts in memory by field name:
# NEVER rename, obfuscate, or strip fields of JNA Structures or their ByValue/ByReference subclasses!
-keepclassmembers class * extends com.sun.jna.Structure {
    <fields>;
    <methods>;
}
-keep class * extends com.sun.jna.Structure { *; }
-keep class * implements com.sun.jna.Structure$ByValue { *; }
-keep class * implements com.sun.jna.Structure$ByReference { *; }
-keep class * implements com.sun.jna.Callback { *; }
-keep class * implements com.sun.jna.Library { *; }

# ------------------------------------------------------------------------------
# 2. UniFFI Generated Rust Bindings (io.github.artcraftandroid.capcraft.core)
# ------------------------------------------------------------------------------
-keep class uniffi.** { *; }
-keep class io.github.artcraftandroid.capcraft.core.** { *; }
-keepclassmembers class io.github.artcraftandroid.capcraft.core.** {
    <fields>;
    <methods>;
}

# JNI native methods (e.g., NativeContext.init)
-keepclasseswithmembernames class * {
    native <methods>;
}
-keep class io.github.artcraftandroid.capcraft.NativeContext {
    native <methods>;
    *;
}

# ------------------------------------------------------------------------------
# 3. kotlinx.serialization Runtime Model Preservation
# ------------------------------------------------------------------------------
-keepclassmembers class * {
    @kotlinx.serialization.Serializable <fields>;
}
-keepclassmembers class * {
    @kotlinx.serialization.SerialName <fields>;
}
-keepclassmembers class * {
    *** Companion;
}
-keepclassmembers class * {
    *** serializer(...);
}
-keepclassmembers class * extends kotlinx.serialization.KSerializer {
    <fields>;
    <methods>;
}
-keep class * extends kotlinx.serialization.internal.** { *; }

# ------------------------------------------------------------------------------
# 4. Android Framework, Parcelable, & Services
# ------------------------------------------------------------------------------
-keepclassmembers class * implements android.os.Parcelable {
    static ** CREATOR;
}

-keep class io.github.artcraftandroid.capcraft.CapCraftApplication { *; }
-keep class io.github.artcraftandroid.capcraft.MainActivity { *; }
-keep class io.github.artcraftandroid.capcraft.engine.ExportService { *; }

# ------------------------------------------------------------------------------
# 5. Diagnostics & Logging (SimpulLogManager & Warning/Error Logging)
# ------------------------------------------------------------------------------
-keep class io.github.artcraftandroid.capcraft.engine.diagnostics.SimpulLogManager { *; }
-keep class io.github.artcraftandroid.capcraft.engine.diagnostics.SimpulLogManager$* { *; }
-keepclassmembers class io.github.artcraftandroid.capcraft.engine.diagnostics.SimpulLogManager {
    public static <methods>;
}

# Keep error and warning log calls intact
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
}

# Credential Manager loads its Play services provider by reflection
-if class androidx.credentials.CredentialManager
-keep class androidx.credentials.playservices.** { *; }
