// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.artcraftandroid.capcraft.engine.sfx

/** One sound of the app's own Sound FX library, as the search sees it. */
data class SfxEntry(val name: String, val category: String, val tags: List<String>)

/** A library sound and how well it fits a query (higher is better). */
data class SfxMatch(val entry: SfxEntry, val score: Int)

/**
 * Finds a sound effect from words, in Indonesian or English ("suara wus cepat", "ledakan",
 * "notification ding"). No model: the query is folded to plain lowercase words, Indonesian and
 * everyday words are mapped to the library's own vocabulary, and each sound is scored on its name,
 * tags and category. Pure: nothing here touches Android, files or the engine.
 */
object SfxSearch {
    /** A match under this is not offered: better "no sound matches" than a wrong sound. */
    const val THRESHOLD = 6

    /**
     * The library: the names and categories of `SoundFx.kt`'s sounds (all made in the app, sample
     * by sample), each with the words people use for it.
     */
    val LIBRARY: List<SfxEntry> = listOf(
        e("Whoosh", "Swooshes", "whoosh swoosh swish air pass fast movement transition sweep"),
        e("Swoosh down", "Swooshes", "swoosh whoosh down falling sweep transition descend"),
        e("Whip", "Swooshes", "whip crack fast quick snap swish"),
        e("Riser", "Swooshes", "riser rise build buildup tension suspense up sweep"),
        e("Fall", "Swooshes", "fall drop down descend falling slide"),
        e("Swish", "Swooshes", "swish swoosh quick short air sword"),
        e("Wind", "Swooshes", "wind breeze air blow storm weather"),
        e("Pop", "Pops", "pop bubble plop appear"),
        e("Bubble", "Pops", "bubble pop blub water drop"),
        e("Click", "Pops", "click tap button mouse press"),
        e("Tick tock", "Pops", "tick tock clock time timer countdown watch"),
        e("Snap", "Pops", "snap finger click crack"),
        e("Water drop", "Pops", "water drop drip droplet liquid plop"),
        e("Typewriter", "Pops", "typewriter typing type keys writing text bell"),
        e("Ding", "Bells", "ding bell ring correct chime notify"),
        e("Chime", "Bells", "chime bell ding melody magic notify"),
        e("Notify", "Bells", "notify notification alert message ping incoming"),
        e("Beep", "Bells", "beep bleep censor tone signal alert"),
        e("Sparkle", "Bells", "sparkle magic twinkle shine glitter fairy shimmer"),
        e("Success", "Bells", "success win correct complete done achievement victory fanfare"),
        e("Doorbell", "Bells", "doorbell door bell ding dong ring"),
        e("Boom", "Booms", "boom explosion blast bass hit bang"),
        e("Heartbeat", "Booms", "heartbeat heart beat pulse thump tension"),
        e("Shutter", "Booms", "shutter camera photo picture snapshot click"),
        e("Thud", "Booms", "thud hit punch fall drop knock bump"),
        e("Impact", "Booms", "impact hit slam crash cinematic bang punch"),
        e("Drum roll", "Booms", "drum roll drumroll reveal suspense snare announce"),
        e("Laser", "Game", "laser shoot gun pew zap scifi"),
        e("Coin", "Game", "coin money collect cash pickup reward point"),
        e("Error", "Game", "error wrong fail buzzer incorrect denied"),
        e("Glitch", "Game", "glitch digital static distortion broken noise"),
        e("Jump", "Game", "jump hop bounce leap"),
        e("Power up", "Game", "power up powerup level upgrade boost"),
        e("Boing", "Cartoon", "boing bounce spring funny cartoon"),
        e("Slide whistle", "Cartoon", "slide whistle funny cartoon up down comedy"),
        e("Zap", "Cartoon", "zap electric shock spark lightning"),
        e("Honk", "Cartoon", "honk horn car clown funny"),
        e("Bonk", "Cartoon", "bonk hit head knock funny"),
        e("Squeak", "Cartoon", "squeak toy mouse rubber funny"),
        e("Cork pop", "Cartoon", "cork pop bottle champagne open celebrate"),
        e("Tape stop", "Transitions", "tape stop slow down record scratch halt transition"),
        e("Rewind", "Transitions", "rewind reverse back tape replay transition"),
        e("Camera flash", "Transitions", "camera flash photo picture paparazzi transition"),
        e("Reverse swoosh", "Transitions", "reverse swoosh whoosh suck transition intro"),
        e("Rain", "Nature", "rain rainfall drizzle storm weather water"),
        e("Birds", "Nature", "birds bird chirp tweet morning forest"),
        e("Crickets", "Nature", "crickets cricket night awkward silence insects"),
        e("Thunder", "Nature", "thunder storm lightning rumble weather"),
        e("Drone", "Scary", "drone dark ambient horror tension low hum"),
        e("Stinger", "Scary", "stinger jumpscare scare horror shock hit"),
        e("Creak", "Scary", "creak door squeak hinge horror wood"),
        e("Ghost", "Scary", "ghost spooky haunted horror wail eerie"),
        e("Keyboard", "Tech", "keyboard typing type keys computer"),
        e("Phone buzz", "Tech", "phone buzz vibrate vibration ring call"),
        e("Scan", "Tech", "scan scanner beep scifi computer"),
        e("Shutdown", "Tech", "shutdown power off turn computer end"),
    )

    private fun e(name: String, category: String, tags: String) = SfxEntry(name, category, tags.split(' '))

    /** Indonesian and everyday words → the library's words. A phrase key may hold a space. */
    private val SYNONYMS: Map<String, String> = mapOf(
        // movement and transitions
        "wus" to "whoosh", "wuss" to "whoosh", "wush" to "whoosh", "wusss" to "whoosh", "woosh" to "whoosh",
        "swus" to "swoosh", "desing" to "whoosh", "angin lewat" to "whoosh", "melesat" to "whoosh",
        "kibasan" to "swish", "cambuk" to "whip", "pecut" to "whip",
        "transisi" to "transition", "perpindahan" to "transition", "pergantian" to "transition",
        "naik" to "riser", "menegangkan" to "tension", "tegang" to "tension", "ketegangan" to "tension",
        "jatuh" to "fall", "turun" to "down", "mundur" to "rewind", "putar balik" to "rewind", "ulang" to "rewind",
        "berhenti" to "stop", "kaset" to "tape",
        // hits
        "ledakan" to "explosion", "meledak" to "explosion", "bom" to "boom", "dentuman" to "impact",
        "dentum" to "impact", "hantaman" to "impact", "benturan" to "impact", "tabrakan" to "impact",
        "pukulan" to "punch", "pukul" to "punch", "tinju" to "punch", "gedebuk" to "thud", "bruk" to "thud",
        "ketukan" to "knock", "ketuk" to "knock", "tembakan" to "shoot", "tembak" to "shoot", "pistol" to "gun",
        "senapan" to "gun", "drum" to "drum", "genderang" to "drum",
        // small sounds
        "klik" to "click", "tombol" to "button", "ketik" to "typing", "mengetik" to "typing", "ngetik" to "typing",
        "mesin tik" to "typewriter", "papan ketik" to "keyboard", "jentik" to "snap", "jentikan" to "snap",
        "jari" to "finger", "gelembung" to "bubble", "letupan" to "pop", "plop" to "pop",
        "tetes" to "drop", "tetesan" to "drop", "air" to "water", "jam" to "clock", "detik" to "tick",
        "waktu" to "time", "hitung mundur" to "countdown",
        // bells and alerts
        "lonceng" to "bell", "bel" to "bell", "bel pintu" to "doorbell", "denting" to "ding", "dentingan" to "ding",
        "ting" to "ding", "notifikasi" to "notify", "notif" to "notify", "pemberitahuan" to "notify",
        "pesan" to "message", "pesan masuk" to "notify", "peringatan" to "alert", "sensor" to "censor",
        "bip" to "beep", "kilau" to "sparkle", "berkilau" to "sparkle", "sihir" to "magic", "ajaib" to "magic",
        "magis" to "magic", "kelap kelip" to "sparkle", "berhasil" to "success", "sukses" to "success",
        "menang" to "win", "benar" to "correct", "selesai" to "done", "salah" to "wrong", "gagal" to "fail",
        "galat" to "error", "eror" to "error",
        // things
        "kamera" to "camera", "foto" to "photo", "jepret" to "shutter", "cekrek" to "shutter", "kilat" to "flash",
        "blitz" to "flash", "pintu" to "door", "berderit" to "creak", "derit" to "creak", "klakson" to "honk",
        "terompet" to "horn", "telepon" to "phone", "hp" to "phone", "ponsel" to "phone", "getar" to "vibrate",
        "getaran" to "vibrate", "bergetar" to "vibrate", "komputer" to "computer", "mati" to "off",
        "koin" to "coin", "uang" to "money", "duit" to "money", "laser" to "laser", "listrik" to "electric",
        "setrum" to "zap", "sengatan" to "zap", "botol" to "bottle", "gabus" to "cork",
        // body and feelings
        "jantung" to "heartbeat", "detak" to "heartbeat", "detak jantung" to "heartbeat", "degup" to "heartbeat",
        "lucu" to "funny", "kocak" to "funny", "kartun" to "cartoon", "lompat" to "jump", "loncat" to "jump",
        "melompat" to "jump", "pantul" to "bounce", "memantul" to "bounce", "per" to "spring",
        "peluit" to "whistle", "siulan" to "whistle", "cicit" to "squeak", "decit" to "squeak",
        // nature
        "hujan" to "rain", "gerimis" to "rain", "angin" to "wind", "badai" to "storm", "petir" to "thunder",
        "guntur" to "thunder", "geledek" to "thunder", "gledek" to "thunder", "halilintar" to "thunder",
        "burung" to "birds", "kicau" to "birds", "kicauan" to "birds", "jangkrik" to "crickets",
        "malam" to "night", "pagi" to "morning", "hutan" to "forest", "krik" to "crickets",
        // scary
        "hantu" to "ghost", "seram" to "horror", "horor" to "horror", "horror" to "horror", "menakutkan" to "horror",
        "angker" to "haunted", "kaget" to "jumpscare", "mengagetkan" to "jumpscare", "gelap" to "dark",
        // tech
        "glitch" to "glitch", "rusak" to "broken", "digital" to "digital", "pindai" to "scan", "robot" to "scifi",
        // English variants
        "explode" to "explosion", "explosive" to "explosion", "bang" to "boom", "swooshing" to "swoosh",
        "whooshing" to "whoosh", "notification" to "notify", "applause" to "applause", "clap" to "applause",
        "tepuk tangan" to "applause", "tawa" to "laugh", "tertawa" to "laugh", "ketawa" to "laugh",
        "langkah" to "footsteps", "langkah kaki" to "footsteps", "kaca" to "glass", "kaca pecah" to "glass",
        "pecah" to "glass", "api" to "fire", "kebakaran" to "fire", "typing" to "typing", "keys" to "keyboard",
        "ringtone" to "ring", "dering" to "ring", "berdering" to "ring", "alarm" to "alert",
        "countdown" to "countdown", "suspense" to "tension", "cinematic" to "cinematic", "sinematik" to "cinematic",
        "magic" to "magic", "win" to "win", "victory" to "win", "lose" to "fail", "wrong" to "wrong",
    )

    /** Words that say nothing about which sound is wanted. */
    private val FILLER = setOf(
        "suara", "bunyi", "efek", "sound", "sfx", "effect", "effects", "fx", "audio", "tambahkan", "tambah", "beri",
        "kasih", "add", "put", "a", "an", "the", "of", "yang", "dan", "and", "dengan", "with", "di", "ke", "pada",
        "saat", "ketika", "untuk", "for", "some", "please", "tolong", "seperti", "like", "cepat", "pelan", "keras",
        "fast", "slow", "loud", "short", "long", "pendek", "panjang", "kecil", "besar", "sebuah", "satu",
    )

    /** The query as the library's own words: lowercase, punctuation gone, synonyms applied, filler dropped. */
    fun terms(query: String): List<String> {
        var text = " " + query.lowercase().map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("").trim().replace(Regex("\\s+"), " ") + " "
        // phrases first, longest first, so "bel pintu" is a doorbell rather than a bell and a door
        for ((phrase, word) in SYNONYMS.filterKeys { ' ' in it }.entries.sortedByDescending { it.key.length }) {
            text = text.replace(" $phrase ", " $word ")
        }
        return text.trim().split(' ').filter { it.isNotEmpty() }.map { SYNONYMS[it] ?: it }.filter { it !in FILLER }.distinct()
    }

    /** Every library sound that fits [query] at all, best first. */
    fun rank(query: String, library: List<SfxEntry> = LIBRARY): List<SfxMatch> {
        val terms = terms(query)
        if (terms.isEmpty()) return emptyList()
        val whole = terms.joinToString(" ")
        return library.mapNotNull { entry ->
            val name = entry.name.lowercase()
            val nameWords = name.split(' ')
            var score = 0
            if (name == whole) score += 20
            for (term in terms) {
                score += when {
                    term == name -> 12
                    term in nameWords -> 9
                    nameWords.any { related(it, term) } -> 6
                    term in entry.tags -> 6
                    entry.tags.any { related(it, term) } -> 3
                    term == entry.category.lowercase() || related(entry.category.lowercase(), term) -> 2
                    else -> 0
                }
            }
            if (score > 0) SfxMatch(entry, score) else null
        }.sortedWith(compareByDescending<SfxMatch> { it.score }.thenBy { it.entry.name.length })
    }

    /** The best sound for [query], or null when nothing fits well enough. */
    fun best(query: String, library: List<SfxEntry> = LIBRARY): SfxEntry? =
        rank(query, library).firstOrNull()?.takeIf { it.score >= THRESHOLD }?.entry

    /** One word begins the other ("type"/"typing", "bird"/"birds"), four letters at least. */
    private fun related(a: String, b: String): Boolean {
        if (a.length < 4 || b.length < 4) return false
        return a.startsWith(b) || b.startsWith(a)
    }
}
