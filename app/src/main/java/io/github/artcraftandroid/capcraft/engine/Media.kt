package io.github.artcraftandroid.capcraft.engine

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import android.system.Os
import io.github.artcraftandroid.capcraft.core.mediaFolder
import io.github.artcraftandroid.capcraft.diag.SimpulLogManager
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/** Picked files copied into a project, so the project keeps working whatever happens to the originals. */
object Media {
    /**
     * SEC-03: Validates that an external intent [uri] (`ACTION_SEND`, `ACTION_SEND_MULTIPLE`, `ACTION_VIEW`)
     * is a safe external `content://` URI and not a confused-deputy reference to app-private storage
     * or our own internal FileProvider.
     */
    fun isSafeExternalUri(context: Context, uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != ContentResolver.SCHEME_CONTENT) {
            return false
        }
        val authority = uri.authority?.lowercase().orEmpty()
        val pkg = context.packageName.lowercase()
        if (authority.isEmpty() || authority == "$pkg.files" || authority == "$pkg.fileprovider" || authority.startsWith("$pkg.")) {
            return false
        }
        val decodedPath = Uri.decode(uri.path.orEmpty())
        if (decodedPath.contains("..") || isProtectedInternalPath(context, decodedPath)) {
            return false
        }
        return true
    }

    private fun isProtectedInternalPath(context: Context, rawPath: String): Boolean {
        if (rawPath.isEmpty()) return false
        val normalized = rawPath.replace('\\', '/')
        val appDataDir = context.applicationInfo.dataDir.replace('\\', '/')
        val canonicalDataDir = runCatching { File(context.applicationInfo.dataDir).canonicalPath.replace('\\', '/') }.getOrDefault(appDataDir)
        return normalized.startsWith(appDataDir) ||
            normalized.startsWith(canonicalDataDir) ||
            normalized.startsWith("/data/data/") ||
            normalized.startsWith("/data/user/") ||
            normalized.startsWith("/data/user_de/") ||
            normalized.startsWith("/proc/") ||
            normalized.startsWith("/sys/") ||
            normalized.startsWith("/dev/")
    }

    /**
     * SEC-03: Verifies that [uri] (whether `content://` or `file://`) does not resolve into
     * app-private internal storage (`/data/data/...`, `/data/user/...`), `/proc/`, `/sys/`, or our own FileProvider.
     */
    private fun assertSafeImportUri(context: Context, uri: Uri) {
        val scheme = uri.scheme?.lowercase()
            ?: throw SecurityException("Rejected URI with missing scheme.")
        val pkg = context.packageName.lowercase()
        val authority = uri.authority?.lowercase().orEmpty()
        if (authority == "$pkg.files" || authority == "$pkg.fileprovider" || authority.startsWith("$pkg.")) {
            throw SecurityException("Rejected internal FileProvider URI.")
        }
        val decodedPath = Uri.decode(uri.path.orEmpty())
        if (decodedPath.contains("..") || isProtectedInternalPath(context, decodedPath)) {
            throw SecurityException("Rejected unsafe or internal file path.")
        }
        if (scheme == ContentResolver.SCHEME_FILE) {
            val path = uri.path ?: throw SecurityException("Rejected empty file URI.")
            val canonical = runCatching { File(path).canonicalPath }.getOrNull()
                ?: throw SecurityException("Could not resolve file URI path.")
            if (isProtectedInternalPath(context, canonical)) {
                throw SecurityException("Rejected internal sandbox file URI.")
            }
        } else if (scheme != ContentResolver.SCHEME_CONTENT) {
            throw SecurityException("Unsupported URI scheme: $scheme")
        }
    }

    /** Copies [uri] into the project's media folder and returns the copy. */
    fun importUri(context: Context, projectPath: String, uri: Uri): File {
        assertSafeImportUri(context, uri)
        val resolver = context.contentResolver
        val dir = File(mediaFolder(projectPath))
        val name = safeName(displayName(resolver, uri))
        val out = uniqueFile(dir, name)
        resolver.openFileDescriptor(uri, "r")?.use { pfd ->
            // SEC-03: Resolve actual underlying fd target via /proc/self/fd to block symlink / confused-deputy bypass
            val fdTarget = runCatching { Os.readlink("/proc/self/fd/${pfd.fd}") }.getOrNull()
            if (fdTarget != null) {
                val canonicalTarget = runCatching { File(fdTarget).canonicalPath }.getOrDefault(fdTarget)
                if (isProtectedInternalPath(context, fdTarget) || isProtectedInternalPath(context, canonicalTarget)) {
                    SimpulLogManager.w("Media", "Blocked confused-deputy fd target: $canonicalTarget")
                    throw SecurityException("Access to internal application files is not permitted.")
                }
            }
            FileInputStream(pfd.fileDescriptor).use { input ->
                FileOutputStream(out).use { output -> input.copyTo(output, 1 shl 16) }
            }
        } ?: resolver.openInputStream(uri)?.use { input ->
            FileOutputStream(out).use { input.copyTo(it, 1 shl 16) }
        } ?: throw IllegalStateException("Could not read the file.")
        // kept so the picker can mark what is in this project already
        runCatching { File(projectPath, IMPORTED).appendText(uri.toString() + "\n") }
        return out
    }

    /** Where "Shoot and record" asks the camera app to write; the only folder [importCapturedFile] accepts. */
    fun capturesDir(context: Context): File = File(context.cacheDir, "captures")

    /**
     * Moves a video the phone's camera recorded for "Shoot and record" into the project.
     *
     * This is a separate path from [importUri] on purpose: the recording sits in our own cache
     * behind our own FileProvider, which SEC-03 rightly refuses for anything arriving from outside.
     * Here the file is one we created ourselves, so it is checked by its canonical path instead:
     * it must be a regular, non-empty file directly inside [capturesDir], not a link out of it.
     */
    fun importCapturedFile(context: Context, projectPath: String, capturedFile: File): File {
        val root = capturesDir(context).canonicalPath
        // canonicalFile resolves links, so a link inside captures/ pointing elsewhere fails here
        val canonical = capturedFile.canonicalFile
        if (canonical.parentFile?.path != root) {
            throw SecurityException("Recording is not in the capture folder.")
        }
        if (!canonical.isFile || canonical.length() <= 0L) {
            throw IllegalStateException("The recording is empty.")
        }
        val out = uniqueFile(File(mediaFolder(projectPath)), safeName(canonical.name))
        FileInputStream(canonical).use { input ->
            FileOutputStream(out).use { output -> input.copyTo(output, 1 shl 16) }
        }
        if (out.length() != canonical.length()) {
            out.delete()
            throw IllegalStateException("Could not copy the recording.")
        }
        canonical.delete()
        return out
    }

    /** Removes recordings left in [capturesDir] by cancelled or failed shoots. */
    fun clearCaptures(context: Context) {
        runCatching { capturesDir(context).listFiles()?.forEach { if (it.isFile) it.delete() } }
    }

    /** The file in a project's folder listing the phone's media brought into it, a URI a line. */
    const val IMPORTED = "imported.txt"

    /** The media brought into the project at [projectPath], by URI. */
    fun imported(projectPath: String): Set<String> =
        runCatching { File(projectPath, IMPORTED).readLines().filter { it.isNotBlank() }.toSet() }.getOrDefault(emptySet())

    /** Saves a project's cover picture (a JPEG beside its document). */
    fun saveCover(projectPath: String, bitmap: Bitmap) {
        runCatching {
            val file = File(projectPath, "cover.jpg")
            val tmp = File(projectPath, "cover.jpg.tmp")
            FileOutputStream(tmp).use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            tmp.renameTo(file)
        }
    }

    fun displayName(resolver: ContentResolver, uri: Uri): String {
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) return c.getString(0) ?: "media"
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "media"
    }

    fun safeName(name: String): String =
        name.replace(Regex("[^A-Za-z0-9._ -]"), "_").trim().ifBlank { "media" }.take(80)

    fun uniqueFile(dir: File, name: String): File {
        dir.mkdirs()
        var f = File(dir, name)
        var i = 1
        val stem = name.substringBeforeLast('.')
        val ext = name.substringAfterLast('.', "")
        while (f.exists()) {
            f = File(dir, if (ext.isEmpty()) "$stem ($i)" else "$stem ($i).$ext")
            i++
        }
        return f
    }
}
