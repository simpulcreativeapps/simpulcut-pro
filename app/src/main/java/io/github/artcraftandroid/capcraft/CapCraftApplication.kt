package io.github.artcraftandroid.capcraft

import android.app.Application
import android.content.ComponentCallbacks2
import android.system.Os
import io.github.artcraftandroid.capcraft.core.init
import io.github.artcraftandroid.capcraft.core.trimMemory
import io.github.artcraftandroid.capcraft.diag.SimpulCrashCollector
import io.github.artcraftandroid.capcraft.diag.SimpulLogManager
import io.github.artcraftandroid.capcraft.engine.notifications.SimpulNotificationFramework
import io.github.artcraftandroid.capcraft.engine.preview.PreviewCacheManager
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

class CapCraftApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        System.setProperty("jna.nosys", "true")
        SimpulLogManager.init(this)
        SimpulCrashCollector.install(this)
        SimpulLogManager.trace("CapCraftApplication", "onCreate") { "init PreviewCacheManager & NotificationFramework" }
        runCatching { PreviewCacheManager.getInstance(this) }
        io.github.artcraftandroid.capcraft.engine.LightMode.load(this)
        SimpulNotificationFramework.registerChannels(this)
        io.github.artcraftandroid.capcraft.engine.update.UpdateCheckJob.schedule(this)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The engine, started once per process on a background thread. */
    val engine: Deferred<Result<Unit>> by lazy {
        scope.async {
            runCatching {
                System.setProperty("jna.nosys", "true")
                // Rust's temporary folder and home on Android are not the app's own: point them at
                // it before the library first reads them.
                Os.setenv("TMPDIR", cacheDir.absolutePath, true)
                Os.setenv("HOME", filesDir.absolutePath, true)
                File(cacheDir, "exports").mkdirs()
                // Pre-load transitive native dependencies via Android's classloader linker before JNA/UniFFI dlopen
                for (lib in listOf("c++_shared", "onnxruntime", "sherpa-onnx-c-api", "capcraft_android")) {
                    runCatching { System.loadLibrary(lib) }
                        .onSuccess { SimpulLogManager.nativeLoad(lib, null) }
                        .onFailure { SimpulLogManager.nativeLoad(lib, it) }
                }
                init(filesDir.absolutePath, cacheDir.absolutePath)
                NativeContext.start(this@CapCraftApplication)
                io.github.artcraftandroid.capcraft.engine.LightMode.applyToEngine()
                engineLoaded = true
                SimpulLogManager.event("engine", "engine initialised")
            }.onFailure { SimpulLogManager.e("engine", "engine start failed", it) }
        }
    }

    @Volatile
    private var engineLoaded = false

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        SimpulLogManager.trace("CapCraftApplication", "onTrimMemory") { "level=$level engineLoaded=$engineLoaded" }
        runCatching { PreviewCacheManager.getInstance(this).onTrimMemory(level) }
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN && engineLoaded) {
            scope.launch { runCatching { trimMemory() } }
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW && engineLoaded) {
            // Still on screen but memory is short: drop the AI models, keep the frames.
            scope.launch { runCatching { io.github.artcraftandroid.capcraft.core.releaseAiModels() } }
        }
    }
}
