package io.github.artcraftandroid.capcraft.diag

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Letting SimpulCut keep running in the background (battery optimization whitelist), so renders,
 * exports and downloads finish while the phone is locked or another app is open.
 */
object BackgroundRunning {
    private const val PREFS = "background_running"
    private const val KEY_ASKED_AT = "asked_at"
    private const val ASK_AGAIN_MS = 7L * 24 * 3600 * 1000

    private val _suggest = MutableStateFlow(false)
    /** True when Android closed the app in the background and we should offer the fix. */
    val suggest: StateFlow<Boolean> = _suggest.asStateFlow()

    fun isAllowed(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    /** Called when Android closed the app in the background to free memory. */
    fun onClosedInBackground(context: Context) {
        if (isAllowed(context)) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (System.currentTimeMillis() - prefs.getLong(KEY_ASKED_AT, 0L) < ASK_AGAIN_MS) return
        _suggest.value = true
    }

    fun dismiss(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_ASKED_AT, System.currentTimeMillis()).apply()
        _suggest.value = false
    }

    /** Opens the system screen that lets the user allow background running. */
    @SuppressLint("BatteryLife")
    fun request(context: Context) {
        val pkg = Uri.parse("package:${context.packageName}")
        val tries = listOf(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkg),
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg),
        )
        for (intent in tries) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(intent) }.isSuccess) return
        }
    }
}

/** Shown on launch after Android closed SimpulCut in the background, instead of a crash report. */
@Composable
fun BackgroundRunningDialog() {
    val context = LocalContext.current
    val show by BackgroundRunning.suggest.collectAsState()
    if (!show) return
    AlertDialog(
        onDismissRequest = { BackgroundRunning.dismiss(context) },
        title = { Text("Keep SimpulCut running in the background?") },
        text = {
            Text(
                "Android closed SimpulCut while it was in the background to save battery. " +
                    "Allow it to run in the background so exports, renders and downloads keep going " +
                    "while your screen is off or you use another app.\n\n" +
                    "On Xiaomi, also set Battery saver to \"No restrictions\" in the app's settings.",
            )
        },
        confirmButton = {
            TextButton(onClick = { BackgroundRunning.request(context); BackgroundRunning.dismiss(context) }) { Text("Allow") }
        },
        dismissButton = {
            TextButton(onClick = { BackgroundRunning.dismiss(context) }) { Text("Not now") }
        },
    )
}
