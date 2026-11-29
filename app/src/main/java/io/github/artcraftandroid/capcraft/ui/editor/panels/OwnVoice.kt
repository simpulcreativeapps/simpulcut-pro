package io.github.artcraftandroid.capcraft.ui.editor.panels

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import io.github.artcraftandroid.capcraft.ui.common.kit.KitTextButton
import io.github.artcraftandroid.capcraft.ui.common.kit.Radius
import io.github.artcraftandroid.capcraft.ui.common.kit.SecondaryButton
import io.github.artcraftandroid.capcraft.ui.common.kit.Space
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * "Your voice": the user's own recording, kept in the app's private files and nowhere else. The
 * narrator reads in it, in Indonesian or English, fully on the phone.
 */
object OwnVoiceStore {
    /** What the cloning models listen at. */
    const val RATE = 24_000

    /** The longest recording kept: the models read the voice from ten seconds. */
    const val SECONDS = 10

    private const val PREFS = "own_voice"

    fun file(context: Context): File = File(context.filesDir, "own-voice/voice.wav")

    fun exists(context: Context): Boolean = file(context).let { it.isFile && it.length() > 44 }

    fun delete(context: Context) {
        file(context).delete()
        runCatching { io.github.artcraftandroid.capcraft.core.setOwnVoice(null) }
    }

    /** "id" or "en": the language the user's voice reads in. */
    fun language(context: Context, fallback: String): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("lang", null) ?: fallback

    fun setLanguage(context: Context, lang: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("lang", lang).apply()
    }

    /** Tells the engine which recording the cloning voices read in. */
    fun publish(context: Context) {
        val f = file(context)
        runCatching { io.github.artcraftandroid.capcraft.core.setOwnVoice(if (exists(context)) f.absolutePath else null) }
    }

    /** The guided script to read while recording. */
    fun script(lang: String): String = if (lang == "id") {
        "Halo, ini suara saya. Saya sedang merekam contoh suara untuk narasi video saya, jadi saya membaca dengan tenang, jelas, dan tidak terburu-buru."
    } else {
        "Hi, this is my voice. I'm recording a short sample for my video narration, so I'm reading calmly, clearly and without rushing."
    }

    /** 16-bit mono PCM as a WAV file. */
    fun wav(samples: ShortArray, count: Int, rate: Int): ByteArray {
        val data = count * 2
        val out = java.io.ByteArrayOutputStream(44 + data)
        fun le32(v: Int) { out.write(v and 0xff); out.write(v shr 8 and 0xff); out.write(v shr 16 and 0xff); out.write(v shr 24 and 0xff) }
        fun le16(v: Int) { out.write(v and 0xff); out.write(v shr 8 and 0xff) }
        out.write("RIFF".toByteArray()); le32(36 + data); out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray()); le32(16); le16(1); le16(1); le32(rate); le32(rate * 2); le16(2); le16(16)
        out.write("data".toByteArray()); le32(data)
        for (i in 0 until count) le16(samples[i].toInt())
        return out.toByteArray()
    }

    /** A level from 0 to 1 for the meter: the block's RMS on a rough dB scale. */
    fun level(block: ShortArray, n: Int): Float {
        if (n <= 0) return 0f
        var sum = 0.0
        for (i in 0 until n) { val s = block[i] / 32768.0; sum += s * s }
        val rms = kotlin.math.sqrt(sum / n)
        val db = 20 * kotlin.math.log10(rms.coerceAtLeast(1e-5))
        return ((db + 60) / 60).toFloat().coerceIn(0f, 1f)
    }
}

/**
 * The recorder for "Your voice": the line to read, a level meter and a countdown, then re-record or
 * delete. [onSaved] is told when a recording is kept.
 */
@Composable
fun OwnVoiceRecorder(lang: String, onSaved: () -> Unit, onDeleted: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var has by remember { mutableStateOf(OwnVoiceStore.exists(context)) }
    var recording by remember { mutableStateOf(false) }
    var level by remember { mutableFloatStateOf(0f) }
    var seconds by remember { mutableFloatStateOf(0f) }
    var note by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    // Stop ends the take and keeps it; leaving the sheet cancels it
    val stop = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    DisposableEffect(Unit) { onDispose { job?.cancel() } }

    fun record() {
        if (!granted) { ask.launch(Manifest.permission.RECORD_AUDIO); return }
        note = null
        recording = true
        seconds = 0f
        stop.set(false)
        job = scope.launch(Dispatchers.IO) {
            val rate = OwnVoiceStore.RATE
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(4096)
            val total = ShortArray(rate * OwnVoiceStore.SECONDS)
            var count = 0
            val recorder = runCatching {
                @Suppress("MissingPermission")
                AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, min * 2)
            }.getOrNull()
            if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
                withContext(Dispatchers.Main) { recording = false; note = "The microphone isn't available right now." }
                recorder?.release()
                return@launch
            }
            val block = ShortArray(rate / 20)
            try {
                recorder.startRecording()
                while (isActive && !stop.get() && count < total.size) {
                    val n = recorder.read(block, 0, minOf(block.size, total.size - count))
                    if (n <= 0) break
                    System.arraycopy(block, 0, total, count, n)
                    count += n
                    val l = OwnVoiceStore.level(block, n)
                    val s = count / rate.toFloat()
                    withContext(Dispatchers.Main) { level = l; seconds = s }
                }
            } finally {
                runCatching { recorder.stop() }
                recorder.release()
            }
            // under five seconds is too little to take a voice from
            val enough = count >= rate * 5
            val loud = OwnVoiceStore.level(total, count) > 0.25f
            if (enough && loud) {
                val f = OwnVoiceStore.file(context)
                f.parentFile?.mkdirs()
                f.writeBytes(OwnVoiceStore.wav(total, count, rate))
                OwnVoiceStore.publish(context)
            }
            withContext(Dispatchers.Main) {
                recording = false
                level = 0f
                when {
                    !enough -> note = "That was too short. Record at least 5 seconds."
                    !loud -> note = "That was too quiet. Hold the phone closer and try again."
                    else -> { has = true; onSaved() }
                }
            }
        }
    }

    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(Radius.card)).background(Palette.Card).padding(Space.m)) {
        Text(if (has) "Your voice is ready" else "Record your voice", style = Type.Label.copy(color = Palette.Text))
        Spacer(Modifier.height(Space.xs))
        Text(
            if (recording) "Read this aloud:" else "Read the line below in a quiet place. 10 seconds is enough.",
            style = Type.Support.copy(color = Palette.TextSecondary),
        )
        Spacer(Modifier.height(Space.s))
        Text(
            OwnVoiceStore.script(lang),
            style = Type.Body.copy(color = Palette.Text),
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(Radius.control)).background(Palette.Field).padding(Space.m),
        )
        if (recording) {
            Spacer(Modifier.height(Space.s))
            // the level, and how far into the ten seconds
            Box(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(Palette.Field)) {
                Box(Modifier.fillMaxWidth(level).fillMaxHeight().clip(RoundedCornerShape(4.dp)).background(Palette.Accent))
            }
            Text("%.0f / %d s".format(seconds, OwnVoiceStore.SECONDS), style = Type.Support.copy(color = Palette.TextSecondary), modifier = Modifier.padding(top = Space.xs))
        }
        note?.let { Text(it, style = Type.Support.copy(color = Palette.Warning), modifier = Modifier.padding(top = Space.xs)) }
        Spacer(Modifier.height(Space.s))
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            if (recording) {
                SecondaryButton("Stop", { stop.set(true) })
            } else {
                SecondaryButton(if (has) "Re-record" else "Record", { record() })
                if (has) {
                    KitTextButton("Delete", {
                        OwnVoiceStore.delete(context)
                        has = false
                        onDeleted()
                    }, destructive = true)
                }
            }
        }
        Spacer(Modifier.height(Space.s))
        Text("Only clone your own voice or with permission.", style = Type.Support.copy(color = Palette.TextSecondary))
        Text("Your recording stays on this phone.", style = Type.Support.copy(color = Palette.TextSecondary))
    }
}
