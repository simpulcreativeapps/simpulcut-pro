package io.github.artcraftandroid.capcraft.ui.editor.panels

/**
 * The Narrator's cast: every engine voice as a persona people can choose by ear — a name, one line
 * of character, who it suits (the filter tags) and which language shelf it sits on. Data only, so a
 * new voice family plugs in by adding its rule here.
 */
object NarratorVoices {
    /** The filter chips over the gallery, in order. "all" shows everyone. */
    val FILTERS: List<Pair<String, String>> = listOf(
        "all" to "All",
        "female" to "Female",
        "male" to "Male",
        "calm" to "Calm",
        "energetic" to "Energetic",
        "storyteller" to "Storyteller",
        "news" to "News",
    )

    /** The language shelves, in order. */
    const val SHELF_ID = "Indonesian & English"
    const val SHELF_EN = "English"
    const val SHELF_OTHER = "More voices"
    val SHELVES = listOf(SHELF_ID, SHELF_EN, SHELF_OTHER)

    /** One voice as the gallery shows it. */
    data class Persona(
        val name: String,
        val character: String,
        val female: Boolean?,
        val tags: Set<String>,
        val shelf: String,
    ) {
        /** The letter on its avatar. */
        val initial: String get() = name.take(1).uppercase()

        /** Whether [filter] (one of [FILTERS]' ids) lets it through. */
        fun matches(filter: String): Boolean = when (filter) {
            "all" -> true
            "female" -> female == true
            "male" -> female == false
            else -> filter in tags
        }
    }

    // The bilingual set: five men and five women, each given one clear character.
    private val SUPERTONIC_MEN = listOf(
        Triple("Ari", "Warm storyteller", setOf("storyteller", "calm")),
        Triple("Bima", "Clear news reader", setOf("news")),
        Triple("Dimas", "Deep and steady", setOf("calm", "news")),
        Triple("Raka", "Upbeat host", setOf("energetic")),
        Triple("Yoga", "Soft and relaxed", setOf("calm")),
    )
    private val SUPERTONIC_WOMEN = listOf(
        Triple("Ayu", "Warm storyteller", setOf("storyteller", "calm")),
        Triple("Sari", "Clear news reader", setOf("news")),
        Triple("Dewi", "Gentle and calm", setOf("calm")),
        Triple("Nia", "Bright and lively", setOf("energetic")),
        Triple("Putri", "Friendly explainer", setOf("storyteller", "energetic")),
    )

    // Known English voices by their engine name; the rest get a plain line from gender and accent.
    private val ENGLISH = mapOf(
        "heart" to ("Warm storyteller" to setOf("storyteller", "calm")),
        "bella" to ("Bright and lively" to setOf("energetic")),
        "nicole" to ("Soft and close" to setOf("calm")),
        "sarah" to ("Clear news reader" to setOf("news")),
        "sky" to ("Light and upbeat" to setOf("energetic")),
        "aoede" to ("Smooth narrator" to setOf("storyteller")),
        "kore" to ("Confident presenter" to setOf("news")),
        "nova" to ("Friendly explainer" to setOf("storyteller")),
        "adam" to ("Deep and steady" to setOf("calm")),
        "michael" to ("Clear news reader" to setOf("news")),
        "eric" to ("Upbeat host" to setOf("energetic")),
        "liam" to ("Casual and friendly" to setOf("energetic")),
        "onyx" to ("Rich and deep" to setOf("storyteller", "calm")),
        "puck" to ("Playful and quick" to setOf("energetic")),
        "fenrir" to ("Bold trailer voice" to setOf("energetic")),
        "emma" to ("Polished British reader" to setOf("news")),
        "isabella" to ("Elegant storyteller" to setOf("storyteller")),
        "alice" to ("Gentle British voice" to setOf("calm")),
        "lily" to ("Bright British voice" to setOf("energetic")),
        "george" to ("Classic British narrator" to setOf("storyteller", "calm")),
        "lewis" to ("Calm British voice" to setOf("calm")),
        "daniel" to ("British news reader" to setOf("news")),
        "fable" to ("Cheerful storyteller" to setOf("storyteller", "energetic")),
    )

    // KittenTTS's eight English voices, by the name the engine gives each (upstream's own aliases).
    private val KITTEN = mapOf(
        "kiki" to Triple("Playful and bright", true, setOf("energetic")),
        "bella" to Triple("Warm and friendly", true, setOf("storyteller")),
        "luna" to Triple("Soft and dreamy", true, setOf("calm")),
        "rosie" to Triple("Cheerful presenter", true, setOf("energetic", "news")),
        "jasper" to Triple("Clear and confident", false, setOf("news")),
        "bruno" to Triple("Deep storyteller", false, setOf("storyteller", "calm")),
        "hugo" to Triple("Easy-going host", false, setOf("energetic")),
        "leo" to Triple("Calm and steady", false, setOf("calm")),
    )

    /** The persona for an engine voice of [family] named [raw]. */
    fun persona(family: String, raw: String): Persona {
        if (family == "kitten") {
            val key = raw.lowercase().substringAfterLast('_')
            KITTEN[key]?.let { (character, female, tags) ->
                return Persona(key.replaceFirstChar { it.uppercase() }, character, female, tags, SHELF_EN)
            }
        }
        if (family == "supertonic") {
            val tag = Regex("([MF])(\\d)").find(raw.uppercase())
            if (tag != null) {
                val male = tag.groupValues[1] == "M"
                val n = tag.groupValues[2].toInt().coerceIn(1, 5) - 1
                val (name, character, tags) = (if (male) SUPERTONIC_MEN else SUPERTONIC_WOMEN)[n]
                return Persona(name, character, !male, tags, SHELF_ID)
            }
        }
        val parts = raw.lowercase().split('_')
        if (parts.size >= 2 && parts.first().length == 2) {
            val key = parts.last()
            val female = when (parts.first()[1]) { 'f' -> true; 'm' -> false; else -> null }
            val british = parts.first()[0] == 'b'
            val english = parts.first()[0] == 'a' || british
            val known = ENGLISH[key]
            val character = known?.first ?: when (female) {
                true -> if (british) "British female voice" else "Natural female voice"
                false -> if (british) "British male voice" else "Natural male voice"
                null -> "Natural voice"
            }
            return Persona(
                key.replaceFirstChar { it.uppercase() },
                character,
                female,
                known?.second ?: emptySet(),
                if (english) SHELF_EN else SHELF_OTHER,
            )
        }
        val name = raw.substringAfterLast('_').replaceFirstChar { it.uppercase() }.ifBlank { "Voice" }
        return Persona(
            name,
            if (family == "pocket") "Expressive English voice" else "Natural voice",
            null,
            if (family == "pocket") setOf("storyteller") else emptySet(),
            if (family == "pocket" || family == "kokoro") SHELF_EN else SHELF_OTHER,
        )
    }

    /** A short line in the script's language for a voice sample: Indonesian when the words look Indonesian. */
    fun sampleLine(script: String, deviceIndonesian: Boolean): String {
        val words = script.lowercase().split(Regex("[^a-z]+")).filter { it.isNotEmpty() }
        val id = setOf("yang", "dan", "ini", "itu", "dengan", "untuk", "tidak", "aku", "saya", "kita", "kamu", "ada", "di", "ke", "dari")
        val en = setOf("the", "and", "this", "that", "with", "for", "not", "you", "is", "are", "to", "of", "in")
        val idScore = words.count { it in id }
        val enScore = words.count { it in en }
        val indonesian = when {
            idScore > enScore -> true
            enScore > idScore -> false
            else -> deviceIndonesian
        }
        return if (indonesian) "Halo, begini suara saya saat membacakan ceritamu." else "Hi, this is how I sound reading your story."
    }

    /** The first sentence of [script], for Preview; the whole (trimmed to 160 chars) when there is no stop. */
    fun firstSentence(script: String): String {
        val t = script.trim()
        val end = Regex("[.!?](\\s|$)").find(t)?.range?.first
        val one = if (end != null) t.substring(0, end + 1) else t
        return one.take(160).trim()
    }
}
