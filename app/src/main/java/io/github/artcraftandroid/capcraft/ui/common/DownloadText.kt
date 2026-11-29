package io.github.artcraftandroid.capcraft.ui.common

import java.util.Locale

/**
 * The words every download card uses, in one place so each tool says the same things the same
 * way: what it is for, how big, that it works offline, how much memory it takes, and whether it
 * fits. Pure, so it is unit tested.
 */
object DownloadText {
    private const val MB = 1_000_000L

    /** Memory from which a card mentions it. */
    const val HEAVY_RAM_MB = 500

    /** Size from which mobile data gets a "Wi-Fi recommended". */
    const val BIG_DOWNLOAD_BYTES = 100 * MB

    /** "62 MB", "1.2 GB" (whole megabytes rounded up so a small file never reads "0 MB"). */
    fun size(bytes: Long): String {
        val mb = ((bytes.coerceAtLeast(0) + MB - 1) / MB).coerceAtLeast(1)
        return if (mb < 1000) "$mb MB" else String.format(Locale.US, "%.1f GB", mb / 1000.0).replace(".0 GB", " GB")
    }

    /** "62 MB, one-time download · Works offline after download". */
    fun sizeLine(bytes: Long): String = "${size(bytes)}, one-time download · Works offline after download"

    /** "Uses about 2 GB of memory while working" for a heavy model; null when it is light or unknown. */
    fun memoryLine(ramMb: Int?): String? {
        if (ramMb == null || ramMb < HEAVY_RAM_MB) return null
        val amount = if (ramMb < 1000) "${(ramMb + 50) / 100 * 100} MB"
        else String.format(Locale.US, "%.1f GB", ramMb / 1000.0).replace(".0 GB", " GB")
        return "Uses about $amount of memory while working"
    }

    /** Whether [freeBytes] holds a download of [bytes] with room to unpack and work (1.5×). */
    fun fits(freeBytes: Long, bytes: Long): Boolean = freeBytes >= bytes + bytes / 2

    /** The line shown instead of Download when it doesn't fit. */
    const val NO_SPACE = "Not enough space"

    /** "Wi-Fi recommended" for a big download on mobile data; null otherwise. */
    fun networkLine(bytes: Long, metered: Boolean): String? =
        if (metered && bytes > BIG_DOWNLOAD_BYTES) "Wi-Fi recommended" else null

    /** "31 of 62 MB" while it downloads. */
    fun progress(fraction: Float, bytes: Long): String {
        val total = ((bytes + MB - 1) / MB).coerceAtLeast(1)
        val done = (fraction.coerceIn(0f, 1f) * total).toLong().coerceAtMost(total)
        return "$done of $total MB"
    }

    /** "Downloaded · 62 MB". */
    fun ready(bytes: Long?): String = if (bytes != null && bytes > 0) "Downloaded · ${size(bytes)}" else "Downloaded"

    /** Why a download stopped, said plainly. */
    fun failure(message: String, freeBytes: Long, bytes: Long): String {
        val e = message.lowercase()
        return when {
            listOf("no space", "enospc", "disk full", "not enough space").any { it in e } || !fits(freeBytes, bytes) -> NO_SPACE
            listOf("resolve", "dns", "lookup", "timed out", "timeout", "connect", "network", "unreachable", "offline", "ssl", "socket").any { it in e } ->
                io.github.artcraftandroid.capcraft.engine.net.NetErrors.CANT_REACH
            else -> "Download failed"
        }
    }

    /** One line for several downloads one tool needs: "3 downloads · 340 MB in total". */
    fun total(sizes: List<Long>): String {
        val sum = sizes.sum()
        return if (sizes.size <= 1) sizeLine(sum) else "${sizes.size} downloads · ${size(sum)} in total · Works offline after download"
    }
}
