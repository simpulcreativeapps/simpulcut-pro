package io.github.artcraftandroid.capcraft.ui.editor

import android.content.Context
import androidx.compose.runtime.mutableIntStateOf
import java.text.Normalizer

/**
 * Finding a tool by what people call it. The tools themselves come from the bars that show them
 * (the video editor's dock and the photo editor's foot), so the search can never offer a tool
 * that is not there; this only knows the other words for each, English and Indonesian, keyed
 * by the tool's id.
 */
object ToolSearchIndex {

    /** One tool as the search sees it. */
    data class Entry(val id: String, val label: String)

    /**
     * Other names for a tool, by its id. Several ids share a meaning (the dock's "autoremove"
     * and the photo editor's "removebg" both take the background off), so each gets the words.
     */
    val SYNONYMS: Map<String, List<String>> = buildMap {
        fun put(ids: List<String>, words: List<String>) = ids.forEach { put(it, (get(it).orEmpty()) + words) }
        put(
            listOf("removebg", "autoremove"),
            listOf("remove background", "remove bg", "hapus latar", "hapus background", "hapus bg", "buang latar", "latar belakang", "cutout", "potong orang", "background removal"),
        )
        put(listOf("customremove"), listOf("hapus latar manual", "kuas latar", "manual cutout"))
        put(listOf("changebg"), listOf("ganti latar", "ganti background", "change background", "latar baru"))
        put(listOf("chroma"), listOf("green screen", "layar hijau", "chroma key", "hapus warna"))
        put(listOf("text", "addtext"), listOf("teks", "tulisan", "judul", "title", "tambah teks", "huruf"))
        put(listOf("texttemplate"), listOf("template teks", "judul siap pakai"))
        put(listOf("speed", "normal", "curve"), listOf("kecepatan", "cepat", "lambat", "slow motion", "slowmo", "fast motion", "percepat", "perlambat", "speed ramp"))
        put(listOf("captions", "autocaptions"), listOf("subtitle", "subtitel", "takarir", "teks otomatis", "caption otomatis", "auto subtitle"))
        put(listOf("entercaptions"), listOf("ketik caption", "ketik subtitle", "naskah"))
        put(listOf("captiontemplates"), listOf("gaya caption", "template caption"))
        put(listOf("importcaptions"), listOf("srt", "vtt", "impor subtitle", "buka subtitle"))
        put(listOf("exportcaptions"), listOf("simpan subtitle", "ekspor subtitle", "srt"))
        put(listOf("autolyrics"), listOf("lirik", "lyrics", "lirik otomatis"))
        put(listOf("audio", "sounds"), listOf("musik", "lagu", "music", "song", "backsound", "suara latar", "bgm"))
        put(listOf("soundfx"), listOf("efek suara", "sfx", "sound effect"))
        put(listOf("voiceover", "record"), listOf("rekam", "rekam suara", "voice over", "sulih suara", "narasi", "mic"))
        put(listOf("texttoaudio", "tts"), listOf("narrator", "text to speech", "teks ke suara", "baca teks", "suara dari teks", "tts", "narator", "narasi", "suara", "pengisi suara", "voice over", "voiceover"))
        put(listOf("extract", "extracted"), listOf("ambil audio", "pisahkan audio", "ekstrak audio", "suara dari video"))
        put(listOf("isolate"), listOf("pisah vokal", "isolasi suara", "vokal saja", "hapus musik"))
        put(listOf("noise"), listOf("noise", "bising", "berisik", "denoise", "kurangi noise", "hapus noise", "desis"))
        put(listOf("enhance"), listOf("perjelas suara", "suara jernih", "studio sound"))
        put(listOf("voice"), listOf("efek audio", "ubah suara", "voice changer", "efek vokal"))
        put(listOf("volume"), listOf("suara", "keras", "pelan", "kecilkan suara", "besarkan suara", "loudness"))
        put(listOf("fade"), listOf("pudar", "fade in", "fade out", "memudar"))
        put(listOf("beats"), listOf("ketukan", "beat", "irama", "tempo"))
        put(listOf("chorus"), listOf("reff", "refrain", "chorus", "bagian populer", "bagian terbaik", "potong lagu", "lagu", "musik"))
        put(listOf("split"), listOf("potong", "belah", "cut", "pisah", "bagi"))
        put(listOf("delete"), listOf("hapus", "buang", "remove"))
        put(listOf("duplicate"), listOf("gandakan", "duplikat", "salin klip", "copy clip"))
        put(listOf("replace"), listOf("ganti", "ganti klip", "tukar"))
        put(listOf("crop"), listOf("pangkas", "potong gambar", "crop", "trim gambar"))
        put(listOf("filters", "filter", "filterlayer"), listOf("filter", "lut", "look", "preset warna", "tone"))
        put(
            listOf("adjust", "tune", "adjustlayer"),
            listOf("atur", "warna", "kecerahan", "brightness", "kontras", "contrast", "saturasi", "saturation", "exposure", "pencahayaan", "hsl", "kurva warna", "color grading"),
        )
        put(listOf("effects", "videoeffects", "texteffects"), listOf("efek", "efek video", "fx", "glitch"))
        put(listOf("bodyeffects"), listOf("efek tubuh", "efek badan"))
        put(listOf("stickers"), listOf("stiker", "emoji", "gif"))
        put(listOf("draw"), listOf("gambar", "coret", "kuas", "sketsa", "corat coret"))
        put(listOf("transcript"), listOf("transkrip", "edit lewat teks", "naskah"))
        put(listOf("ratio"), listOf("rasio", "ukuran video", "format", "9:16", "16:9", "1:1", "potret", "lanskap"))
        put(listOf("background", "bgcolor", "bgimage", "bgblur"), listOf("latar", "background", "bg", "warna latar", "latar blur"))
        put(listOf("stabilize"), listOf("stabil", "stabilkan", "goyang", "shake", "anti goyang", "gimbal"))
        put(listOf("reverse"), listOf("mundur", "putar balik", "rewind", "terbalik"))
        put(listOf("freeze"), listOf("bekukan", "frame diam", "freeze frame"))
        put(listOf("mask"), listOf("masker", "bentuk", "lingkaran"))
        put(listOf("retouch"), listOf("cantik", "wajah", "beauty", "haluskan kulit", "kulit mulus", "makeup"))
        put(listOf("enhancequality"), listOf("hd", "tajam", "perjelas", "kualitas", "upscale", "jernihkan video"))
        put(listOf("animation"), listOf("animasi", "gerak masuk", "gerak keluar", "intro", "outro"))
        put(listOf("transform", "rotate", "mirror"), listOf("putar", "rotasi", "cermin", "flip", "balik", "rotate", "mirror"))
        put(listOf("opacity"), listOf("transparansi", "tembus pandang", "transparent"))
        put(listOf("blend"), listOf("campur", "blend mode", "splice"))
        put(listOf("motionblur"), listOf("blur gerak", "motion blur"))
        put(listOf("relight"), listOf("cahaya", "pencahayaan", "lighting", "smart lighting", "terangkan"))
        put(listOf("autoreframe"), listOf("reframe", "ubah rasio otomatis", "ikuti wajah"))
        put(listOf("cameratracking", "tracking"), listOf("lacak", "ikuti objek", "tracking", "motion tracking"))
        put(listOf("autocut"), listOf("potong otomatis", "auto edit", "highlight", "montase", "edit otomatis"))
        put(listOf("describe"), listOf("ai", "perintah", "asisten", "describe", "suruh ai", "edit pakai kata"))
        put(listOf("overlay", "addoverlay", "tooverlay"), listOf("tumpuk", "pip", "picture in picture", "gambar di atas", "lapisan video"))
        put(listOf("tomain"), listOf("ke track utama", "main track"))
        put(listOf("layer"), listOf("lapisan", "urutan lapisan"))
        put(listOf("graphs"), listOf("kurva", "keyframe", "easing"))
        put(listOf("unlink"), listOf("lepas", "putus", "link"))
        put(listOf("lasting"), listOf("teks sepanjang video", "permanen"))
        put(listOf("autosplit"), listOf("pecah teks", "bagi teks"))
        put(listOf("multiselect"), listOf("pilih banyak", "multi pilih"))
        put(listOf("basic"), listOf("posisi", "skala", "ukuran", "geser"))
        put(listOf("recover"), listOf("kembalikan audio"))
        put(listOf("collage"), listOf("kolase", "layout"))
        put(listOf("autofix"), listOf("otomatis", "perbaiki", "auto enhance", "sekali tap", "auto fix"))
        put(listOf("copystyle"), listOf("salin gaya", "copy style", "salin efek", "salin warna"))
        put(listOf("pastestyle"), listOf("tempel gaya", "paste style", "terapkan ke semua", "apply to all", "samakan gaya"))
        put(listOf("search"), listOf("cari", "cari alat"))
        put(listOf("removefillers"), listOf("hapus eh", "hapus em", "filler", "buang jeda", "hapus jeda", "eh em", "potong eh", "remove fillers", "um uh"))
        put(listOf("dub"), listOf("dubbing", "dub", "sulih suara", "terjemahkan suara", "alih bahasa", "translate voice", "terjemahan"))
        put(listOf("splitvocals"), listOf("pisah vokal", "pisahkan vokal", "pisah suara musik", "karaoke", "vocal remover", "hapus vokal", "split vocals", "stem"))
        put(listOf("animatedtext", "editanimated"), listOf("judul animasi", "teks animasi", "animated title", "animated text", "lottie", "intro", "lower third"))
        put(listOf("autoblur"), listOf("blur wajah", "sensor wajah", "sensor plat", "blur plat", "samarkan wajah", "auto blur", "privasi", "mosaic wajah", "face blur"))
        put(listOf("depthzoom"), listOf("zoom 3d", "3d zoom", "efek 3d", "parallax", "foto bergerak", "dolly zoom", "kedalaman"))
        put(listOf("studiosound"), listOf("suara studio", "studio sound", "jernihkan suara", "hapus noise", "bersihkan suara", "auto duck", "musik turun", "audio ai", "ubah suara", "suara jernih"))
        put(listOf("magiceraser"), listOf("penghapus ajaib", "hapus objek", "magic eraser", "hapus orang", "hapus benda", "eraser", "bersihkan foto"))
        put(listOf("selectobject"), listOf("pilih objek", "seleksi objek", "select object", "object mask", "tandai objek", "pilih benda"))
        put(listOf("speedramp", "curve"), listOf("speed ramp", "ramp", "kurva kecepatan", "slow motion", "slowmo", "hero", "bullet", "montage", "ikut beat", "ramp musik", "slowmo ikut lagu", "kecepatan ikut beat"))
    }

    /** Lower case, accents dropped, punctuation turned to spaces, spaces collapsed. */
    fun normalize(text: String): String {
        val plain = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
        return plain.replace(Regex("[^a-z0-9:]+"), " ").trim().replace(Regex("\\s+"), " ")
    }

    /** How well [query] (already normalised) names [phrase] (already normalised): 0 for not at all. */
    fun match(query: String, phrase: String): Int {
        if (query.isEmpty() || phrase.isEmpty()) return 0
        if (phrase == query) return 100
        if (phrase.startsWith(query)) return 85
        val words = phrase.split(' ')
        if (words.any { it.startsWith(query) }) return 70
        if (phrase.contains(query)) return 55
        val asked = query.split(' ').filter { it.isNotEmpty() }
        if (asked.size > 1 && asked.all { a -> words.any { it.startsWith(a) } }) return 50
        return 0
    }

    /** How well [query] names the tool: its own name counts a little more than another word for it. */
    fun score(query: String, entry: Entry): Int {
        val q = normalize(query)
        if (q.isEmpty()) return 0
        val own = match(q, normalize(entry.label)).let { if (it > 0) it + 5 else 0 }
        val other = SYNONYMS[entry.id].orEmpty().maxOfOrNull { match(q, normalize(it)) } ?: 0
        return maxOf(own, other)
    }

    /**
     * The tools [query] names, best first; a tool offered twice (the same id in two bars) once.
     * Ties keep the order the tools were given in, so the bar's own order breaks them.
     */
    fun rank(query: String, entries: List<Entry>): List<Entry> {
        // the engine's search (meaning, typos, any language), with this index's words as tags;
        // on the JVM (unit tests) it is not there and the word scoring below decides
        val engine = io.github.artcraftandroid.capcraft.engine.search.SemanticSearch
        if (engine.available) {
            val byId = entries.distinctBy { it.id }.associateBy { it.id }
            val ids = engine.rank(
                "tools",
                query,
                byId.values.map { io.github.artcraftandroid.capcraft.engine.search.SemanticSearch.Entry(it.id, it.label, SYNONYMS[it.id].orEmpty()) },
            )
            if (ids.isNotEmpty()) return ids.mapNotNull { byId[it] }
        }
        return rankByWords(query, entries)
    }

    /** [rank] by words alone. */
    fun rankByWords(query: String, entries: List<Entry>): List<Entry> =
        entries.withIndex()
            .map { (i, e) -> Triple(e, score(query, e), i) }
            .filter { it.second > 0 }
            .sortedWith(compareByDescending<Triple<Entry, Int, Int>> { it.second }.thenBy { it.third })
            .map { it.first }
            .distinctBy { it.id }
}

/**
 * The tools a person keeps first in the bar: a long-press adds or takes one away. Kept on the phone
 * apart for the video editor and the photo editor, in the order they were added.
 */
object ToolFavourites {
    /** Bumped on every change, for anything showing the favourites to read them again. */
    val version = mutableIntStateOf(0)

    const val VIDEO = "video"
    const val PHOTO = "photo"
    private const val PREFS = "capcraft-settings"
    private fun key(scope: String) = "favourite-tools-$scope"

    fun of(context: Context, scope: String): List<String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(key(scope), null)
            ?.split(',')?.filter { it.isNotBlank() }.orEmpty()

    /** Adds [id] if it is not there, takes it away if it is; true when it is now a favourite. */
    fun toggle(context: Context, scope: String, id: String): Boolean {
        val next = toggled(of(context, scope), id)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(key(scope), next.joinToString(",")).apply()
        version.intValue++
        return id in next
    }

    /** [list] with [id] added at the end, or taken out when it was in it. */
    fun toggled(list: List<String>, id: String): List<String> =
        if (id in list) list - id else (list + id).takeLast(MAX)

    /** How many a bar keeps: more would push the bar's own tools out of sight. */
    const val MAX = 8
}
