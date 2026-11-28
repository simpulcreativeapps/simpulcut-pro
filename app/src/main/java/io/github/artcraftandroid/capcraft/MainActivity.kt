package io.github.artcraftandroid.capcraft

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import io.github.artcraftandroid.capcraft.diag.SimpulLogManager
import io.github.artcraftandroid.capcraft.engine.Media
import io.github.artcraftandroid.capcraft.engine.userMessage
import io.github.artcraftandroid.capcraft.ui.CapCraftTheme
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import io.github.artcraftandroid.capcraft.ui.editor.EditorScreen
import io.github.artcraftandroid.capcraft.ui.home.HomeScreen

/** Where the app is. */
sealed interface Screen {
    data object Home : Screen
    /** The editor on a project; [incoming] are files to add to its main track first. */
    data class Editor(val path: String, val incoming: List<Uri> = emptyList(), val then: String? = null) : Screen
    /** The photo editor (no timeline) on a photo project; it can hand the project to [Editor]. */
    data class Photo(val path: String, val incoming: List<Uri> = emptyList(), val then: String? = null) : Screen
}

class MainActivity : ComponentActivity() {
    /** Files shared to the app while it runs, for the home screen to turn into a project. */
    private val shared = mutableStateOf<List<Uri>>(emptyList())

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.BLACK),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.BLACK),
        )
        super.onCreate(savedInstanceState)
        // SEC-16a: Anti-tapjacking overlay protection (zero frame/touch overhead)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { window.setHideOverlayWindows(true) }
        }
        runCatching { window.decorView.rootView.filterTouchesWhenObscured = true }
        shared.value = sharedUris(intent)
        handleUpdateIntent(intent)
        io.github.artcraftandroid.capcraft.engine.notifications.SimpulNotificationFramework.requestOnceIfEnabled(this)
        val app = application as CapCraftApplication
        setContent {
            CapCraftTheme {
                var ready by remember { mutableStateOf<Result<Unit>?>(null) }
                LaunchedEffect(Unit) { ready = app.engine.await() }
                when (val r = ready) {
                    null -> Loading()
                    else -> r.fold(
                        onSuccess = {
                            androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize()) {
                                App(shared.value) { shared.value = emptyList() }
                                io.github.artcraftandroid.capcraft.ui.common.UpdateStatusBanner(
                                    androidx.compose.ui.Modifier.align(androidx.compose.ui.Alignment.BottomCenter),
                                )
                            }
                        },
                        onFailure = { Failed(it.userMessage) },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        shared.value = sharedUris(intent)
        handleUpdateIntent(intent)
    }

    /** The "update available" notification was tapped: check again, then download, verify and install. */
    private fun handleUpdateIntent(intent: Intent?) {
        if (intent?.action != io.github.artcraftandroid.capcraft.engine.update.UpdateCheckJob.ACTION_INSTALL_UPDATE) return
        val trusted = io.github.artcraftandroid.capcraft.engine.update.UpdateCheckJob.isTrustedInstallIntent(this, intent)
        intent.action = null
        if (!trusted) {
            SimpulLogManager.w("MainActivity", "Ignored install-update intent without our launch token")
            return
        }
        val fw = io.github.artcraftandroid.capcraft.engine.update.UpdateCheckerFramework
        // Already downloaded and verified ("ready to install" notification): open the installer again.
        if (fw.installDownloaded(this)) return
        if (fw.isDownloading) return
        lifecycleScope.launch {
            when (val res = fw.triggerCheck(this@MainActivity)) {
                is io.github.artcraftandroid.capcraft.engine.update.UpdateCheckState.UpdateAvailable ->
                    fw.startDownload(this@MainActivity, res.release)
                is io.github.artcraftandroid.capcraft.engine.update.UpdateCheckState.Failed ->
                    android.widget.Toast.makeText(this@MainActivity, res.errorMessage, android.widget.Toast.LENGTH_LONG).show()
                else -> android.widget.Toast.makeText(this@MainActivity, "You're up to date.", android.widget.Toast.LENGTH_LONG).show()
            }
        }
        // Progress and the next steps show in the update banner (UpdateStatusBanner) and the notification.
    }

    override fun onStart() {
        super.onStart()
        io.github.artcraftandroid.capcraft.engine.update.UpdateCheckJob.checkOnAppStart(this)
    }

    private fun sharedUris(intent: Intent?): List<Uri> {
        intent ?: return emptyList()
        val raw = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            else -> emptyList()
        }
        // SEC-03: Confused-deputy URI validation for external intent streams
        return raw.filter { uri ->
            val ok = Media.isSafeExternalUri(this, uri)
            if (!ok) {
                SimpulLogManager.w("MainActivity", "Rejected unsafe external intent URI: $uri")
            }
            ok
        }
    }
}

@Composable
private fun App(shared: List<Uri>, consumeShared: () -> Unit) {
    var screen by remember { mutableStateOf<Screen>(Screen.Home) }
    Box(Modifier.fillMaxSize()) {
        when (val s = screen) {
            Screen.Home -> HomeScreen(
                shared = shared,
                consumeShared = consumeShared,
                open = { path, incoming, then ->
                    screen = if (io.github.artcraftandroid.capcraft.ui.editor.opensAsPhoto(path, incoming, then)) {
                        Screen.Photo(path, incoming, then)
                    } else {
                        Screen.Editor(path, incoming, then)
                    }
                },
            )
            is Screen.Photo -> io.github.artcraftandroid.capcraft.ui.editor.PhotoEditorScreen(
                path = s.path,
                incoming = s.incoming,
                then = s.then,
                close = { screen = Screen.Home },
                openFullEditor = { screen = Screen.Editor(s.path) },
            )
            is Screen.Editor -> {
                io.github.artcraftandroid.capcraft.ui.editor.EditorSystemBars()
                EditorScreen(
                    path = s.path,
                    incoming = s.incoming,
                    then = s.then,
                    close = { screen = Screen.Home },
                )
            }
        }
        io.github.artcraftandroid.capcraft.ui.common.MediaPickerHost()
    }
}

@Composable
private fun Loading() {
    Box(Modifier.fillMaxSize().background(Palette.Chrome), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = Palette.Accent)
    }
}

@Composable
private fun Failed(message: String) {
    LaunchedEffect(message) { io.github.artcraftandroid.capcraft.diag.SimpulLogManager.e("engine", "editor could not start: $message") }
    Box(Modifier.fillMaxSize().background(Palette.Chrome), contentAlignment = Alignment.Center) {
        io.github.artcraftandroid.capcraft.ui.common.ErrorReportDialog("The editor could not start", message, null)
    }
}
