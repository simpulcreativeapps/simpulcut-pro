package io.github.artcraftandroid.capcraft.engine.captions

/**
 * Which words of a caption line to make stand out, and which emoji (if any) fits it: on the phone,
 * instantly, with no model. Indonesian and English. A word scores for being a number or amount, for
 * being shouted (ALL CAPS, "!"), for coming right after an intensifier ("banget", "paling", "really"),
 * for being a word people emphasise in short videos ("gratis", "rahasia", "free", "secret"), and a
 * little for length; common function words never count.
 */
object CaptionEmphasis {
    /** A word in a line: where it starts and ends (UTF-16 indexes into the line) and its text. */
    data class Word(val start: Int, val end: Int, val text: String)

    private val WORD = Regex("""[\p{L}\p{N}][\p{L}\p{N}'’\-.,%]*[\p{L}\p{N}%]|[\p{L}\p{N}]""")

    private val STOP_ID = setOf(
        "yang", "dan", "di", "ke", "dari", "ini", "itu", "dengan", "untuk", "pada", "adalah", "juga", "saya", "aku",
        "kamu", "kita", "kami", "mereka", "dia", "ia", "akan", "sudah", "telah", "masih", "bisa", "dapat", "tidak",
        "nggak", "gak", "enggak", "ga", "ya", "yah", "kalau", "kalo", "jadi", "karena", "tapi", "atau", "lagi",
        "aja", "saja", "sih", "dong", "deh", "kok", "nah", "loh", "lho", "kan", "pun", "ada", "mau", "ingin",
        "harus", "sama", "seperti", "kayak", "kaya", "buat", "oleh", "dalam", "para", "setiap", "semua", "satu",
        "nya", "tuh", "gitu", "begitu", "gimana", "bagaimana", "apa", "siapa", "kapan", "mana", "udah", "belum",
        "lebih", "sangat", "banget", "paling", "terlalu", "agak", "cuma", "hanya", "biar", "supaya", "agar",
        "eh", "em", "anu", "oke", "ok", "iya", "yuk", "ayo", "si", "sang", "nih", "kalian", "gue", "gw", "lu", "lo",
    )
    private val STOP_EN = setOf(
        "the", "a", "an", "and", "or", "but", "of", "to", "in", "on", "at", "for", "with", "from", "by", "is", "are",
        "was", "were", "be", "been", "it", "its", "this", "that", "these", "those", "i", "you", "he", "she", "we",
        "they", "me", "my", "your", "our", "their", "so", "very", "really", "just", "not", "no", "do", "does", "did",
        "have", "has", "had", "will", "would", "can", "could", "should", "if", "then", "than", "as", "about", "like",
        "what", "when", "where", "who", "how", "why", "all", "any", "some", "more", "most", "too", "also", "up",
        "out", "get", "got", "go", "going", "gonna", "um", "uh", "oh", "yeah", "okay", "ok", "there", "here",
    )
    private val INTENSIFIERS = setOf(
        "sangat", "banget", "paling", "super", "sungguh", "benar-benar", "bener-bener", "amat", "terlalu",
        "really", "so", "most", "super", "extremely", "totally", "absolutely", "very",
    )
    private val HOT = setOf(
        "gratis", "rahasia", "penting", "viral", "terbaik", "murah", "mahal", "hemat", "cepat", "mudah", "wajib",
        "jangan", "bahaya", "pertama", "terakhir", "baru", "keren", "gila", "parah", "uang", "duit", "untung",
        "rugi", "promo", "diskon", "solusi", "tips", "trik", "hack", "fakta", "bohong", "benar", "salah",
        "free", "secret", "important", "best", "worst", "cheap", "easy", "fast", "never", "always", "must",
        "first", "last", "new", "money", "profit", "hack", "tips", "tricks", "fact", "truth", "wrong", "crazy",
        "amazing", "insane", "huge", "win", "lose", "stop", "warning",
    )

    /** Emoji by word stem; a word matches a stem it starts with (so "makanannya" finds "makan"). */
    private val EMOJI: List<Pair<String, String>> = listOf(
        "uang" to "💰", "duit" to "💰", "rupiah" to "💰", "money" to "💰", "cash" to "💰", "gaji" to "💰", "salary" to "💰",
        "makan" to "🍽️", "nasi" to "🍚", "food" to "🍽️", "lapar" to "🍽️", "hungry" to "🍽️", "eat" to "🍽️",
        "masak" to "👨‍🍳", "dapur" to "👨‍🍳", "cook" to "👨‍🍳", "kitchen" to "👨‍🍳",
        "kopi" to "☕", "coffee" to "☕",
        "cinta" to "❤️", "sayang" to "❤️", "love" to "❤️",
        "panas" to "🔥", "viral" to "🔥", "hot" to "🔥", "fire" to "🔥", "keren" to "🔥",
        "ide" to "💡", "idea" to "💡", "tips" to "💡", "trik" to "💡", "trick" to "💡",
        "waktu" to "⏰", "jam" to "⏰", "time" to "⏰", "deadline" to "⏰",
        "rumah" to "🏠", "home" to "🏠", "house" to "🏠",
        "kerja" to "💼", "kantor" to "💼", "work" to "💼", "job" to "💼", "office" to "💼",
        "sekolah" to "📚", "belajar" to "📚", "guru" to "📚", "school" to "📚", "study" to "📚", "teacher" to "📚",
        "musik" to "🎵", "lagu" to "🎵", "music" to "🎵", "song" to "🎵",
        "foto" to "📸", "kamera" to "📸", "photo" to "📸", "camera" to "📸",
        "telepon" to "📱", "ponsel" to "📱", "phone" to "📱",
        "mobil" to "🚗", "motor" to "🏍️", "car" to "🚗",
        "liburan" to "✈️", "travel" to "✈️", "pesawat" to "✈️", "trip" to "✈️",
        "lucu" to "😂", "ketawa" to "😂", "haha" to "😂", "funny" to "😂", "lol" to "😂",
        "sedih" to "😢", "nangis" to "😢", "sad" to "😢", "cry" to "😢",
        "marah" to "😠", "kesal" to "😠", "angry" to "😠",
        "kaget" to "😮", "wow" to "😮", "shock" to "😮", "surprise" to "😮",
        "menang" to "🏆", "juara" to "🏆", "win" to "🏆", "champion" to "🏆",
        "gratis" to "🎁", "hadiah" to "🎁", "free" to "🎁", "gift" to "🎁", "promo" to "🎁", "diskon" to "🏷️", "sale" to "🏷️",
        "rahasia" to "🤫", "secret" to "🤫",
        "penting" to "❗", "important" to "❗", "warning" to "⚠️", "bahaya" to "⚠️", "danger" to "⚠️",
        "cepat" to "⚡", "fast" to "⚡", "quick" to "⚡",
        "olahraga" to "💪", "gym" to "💪", "kuat" to "💪", "sport" to "💪", "strong" to "💪",
        "sehat" to "💚", "health" to "💚",
        "tidur" to "😴", "ngantuk" to "😴", "sleep" to "😴",
        "bola" to "⚽", "football" to "⚽", "soccer" to "⚽",
        "hujan" to "🌧️", "rain" to "🌧️", "matahari" to "☀️", "sun" to "☀️",
        "bintang" to "⭐", "star" to "⭐",
    )
    private val ALL_EMOJI: Set<String> = EMOJI.map { it.second }.toSet()

    /** The words of [line], with where they sit. */
    fun words(line: String): List<Word> = WORD.findAll(line).map { Word(it.range.first, it.range.last + 1, it.value) }.toList()

    private fun bare(word: String) = word.lowercase().trimEnd('.', ',', '!', '?').trim('\'', '’')

    private fun isNumberish(word: String) = word.any { it.isDigit() } || bare(word).startsWith("rp")

    private fun isStop(w: String) = w in STOP_ID || w in STOP_EN

    /** How much [w] (at [index] of [all]) wants to stand out, or null when it never should. */
    private fun score(all: List<Word>, index: Int, line: String): Double? {
        val raw = all[index].text
        val w = bare(raw)
        if (w.isEmpty() || isStop(w)) return null
        if (!isNumberish(raw) && w.length < 3) return null
        var s = 0.0
        if (isNumberish(raw)) s += 3.0
        if (raw.length >= 3 && raw.any { it.isLetter() } && raw.filter { it.isLetter() }.all { it.isUpperCase() }) s += 2.0
        if (w in HOT) s += 3.0
        val before = all.getOrNull(index - 1)?.let { bare(it.text) }
        val after = all.getOrNull(index + 1)?.let { bare(it.text) }
        if (before in INTENSIFIERS || after == "banget" || after == "sekali") s += 1.5
        // the word a "!" lands on
        val tail = line.substring(all[index].end).trimStart()
        if (tail.startsWith("!")) s += 1.0
        s += (w.length.coerceAtMost(10) - 3) * 0.15
        // a slight lean to the end of the line, where the point usually lands
        s += index.toDouble() / all.size.coerceAtLeast(1) * 0.3
        return s
    }

    /**
     * The words of [line] to emphasise: one for an ordinary line, two for a long one (9+ words), none
     * when nothing scores above the plain-word level. In the line's order.
     */
    fun keywords(line: String): List<Word> {
        val all = words(line)
        if (all.isEmpty()) return emptyList()
        val take = if (all.size >= 9) 2 else 1
        return all.indices
            .mapNotNull { i -> score(all, i, line)?.let { i to it } }
            .filter { it.second >= 0.6 }
            .sortedByDescending { it.second }
            .take(take)
            .map { all[it.first] }
            .sortedBy { it.start }
    }

    /** One emoji that fits [line], or null; the strongest-matching word wins, keywords first. */
    fun emojiFor(line: String): String? {
        val all = words(line)
        val keys = keywords(line).map { bare(it.text) }
        val order = keys + all.map { bare(it.text) }.filter { it !in keys }
        for (w in order) {
            if (w.length < 2) continue
            EMOJI.firstOrNull { (stem, _) -> w == stem || (stem.length >= 4 && w.startsWith(stem)) }?.let { return it.second }
        }
        return null
    }

    /** [line] without an emoji this styling added at its end earlier, so styling twice adds one, not two. */
    fun withoutAddedEmoji(line: String): String {
        val trimmed = line.trimEnd()
        for (e in ALL_EMOJI) {
            if (trimmed.endsWith(" $e")) return trimmed.removeSuffix(" $e")
        }
        return line
    }

    /** A UTF-16 index of [s] as the engine counts characters: Unicode scalar values. */
    fun scalarIndex(s: String, utf16: Int): Int = s.codePointCount(0, utf16.coerceIn(0, s.length))
}
