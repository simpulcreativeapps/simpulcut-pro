// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.artcraftandroid.capcraft.engine.search

import io.github.artcraftandroid.capcraft.core.SearchItem
import io.github.artcraftandroid.capcraft.core.searchBuild
import io.github.artcraftandroid.capcraft.core.searchQuery
import java.text.Normalizer

/**
 * Every search box's engine: meaning, typos and any language (the engine's bundled multilingual
 * model, fuzzy word correction and word matching). It is simply how search works in the app, so
 * nothing on screen calls it AI.
 *
 * When the engine library is not loaded (unit tests on the JVM), it falls back to plain word
 * matching so callers never need a second path.
 */
object SemanticSearch {
    /** What a search box holds, for the engine. */
    data class Entry(val id: String, val name: String, val tags: List<String> = emptyList(), val description: String = "")

    @Volatile private var native: Boolean? = null
    private val built = HashMap<String, Int>()

    /** Whether the engine's search is there (not on the JVM in unit tests). */
    val available: Boolean get() = nativeReady()

    private fun nativeReady(): Boolean = native ?: runCatching {
        searchQuery("__probe__", "", 1u)
        true
    }.getOrElse { false }.also { native = it }

    /**
     * The ids of [entries] that [query] names, best first, at most [limit]. [surface] names the box
     * ("tools", "sfx", "effects"…), so each box's items are indexed once and again only when they change.
     */
    @Synchronized
    fun rank(surface: String, query: String, entries: List<Entry>, limit: Int = 50): List<String> {
        if (query.isBlank() || entries.isEmpty()) return emptyList()
        if (nativeReady()) {
            val key = entries.hashCode()
            if (built[surface] != key) {
                runCatching { searchBuild(surface, entries.map { SearchItem(it.id, it.name, it.tags, it.description) }) }
                    .onSuccess { built[surface] = key }
            }
            val hits = runCatching { searchQuery(surface, query, limit.toUInt()) }.getOrNull()
            if (hits != null) {
                val known = entries.mapTo(HashSet()) { it.id }
                return hits.map { it.id }.filter { it in known }.distinct()
            }
        }
        return plain(query, entries).take(limit)
    }

    /** [items] that [query] names, best first, read through [entry]. */
    fun <T> filter(surface: String, query: String, items: List<T>, limit: Int = 200, entry: (T) -> Entry): List<T> {
        if (query.isBlank()) return items
        val byId = LinkedHashMap<String, T>()
        val entries = items.map { item -> entry(item).also { byId.putIfAbsent(it.id, item) } }
        return rank(surface, query, entries, limit).mapNotNull { byId[it] }
    }

    /** Word matching only: the fallback when the engine is not there. */
    fun plain(query: String, entries: List<Entry>): List<String> {
        val q = fold(query)
        if (q.isEmpty()) return emptyList()
        return entries.withIndex().mapNotNull { (i, e) ->
            val phrases = listOf(fold(e.name)) + e.tags.map(::fold)
            val s = phrases.maxOf { p ->
                when {
                    p == q -> 100
                    p.startsWith(q) -> 85
                    p.split(' ').any { it.startsWith(q) } -> 70
                    q.length >= 3 && p.contains(q) -> 55
                    else -> 0
                }
            }
            if (s > 0) Triple(e.id, s, i) else null
        }.sortedWith(compareByDescending<Triple<String, Int, Int>> { it.second }.thenBy { it.third }).map { it.first }.distinct()
    }

    private fun fold(text: String): String {
        val plain = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
        return plain.replace(Regex("[^a-z0-9]+"), " ").trim().replace(Regex("\\s+"), " ")
    }
}

/** An effect, filter, transition or audio effect as a search box entry: the engine adds its description. */
fun io.github.artcraftandroid.capcraft.core.PackageInfo.searchEntry(): SemanticSearch.Entry =
    SemanticSearch.Entry(id, name, listOf(category) + shelves)
