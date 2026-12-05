package app.spotygram

import java.text.Collator
import java.util.Locale

enum class SortField {
    CUSTOM,
    TITLE,
    ARTIST,
    ALBUM,
    DATE_ADDED,
    DATE_UPDATED,
    DURATION,
    YEAR,
    TRACK_COUNT,
    ALBUM_COUNT,
    SOURCE,
    GENRE,
}

enum class SortDirection {
    ASC,
    DESC;

    fun reversed(): SortDirection = if (this == ASC) DESC else ASC
}

data class SortSpec(val field: SortField, val direction: SortDirection = SortDirection.ASC) {
    fun reversed(): SortSpec = copy(direction = direction.reversed())

    fun encode(): String = "${field.name}:${direction.name}"

    companion object {
        fun decode(value: String?): SortSpec? {
            val parts = value?.trim()?.split(':') ?: return null
            if (parts.size != 2) return null
            val field = SortField.entries.firstOrNull { it.name.equals(parts[0].trim(), ignoreCase = true) }
                ?: return null
            val direction = SortDirection.entries.firstOrNull { it.name.equals(parts[1].trim(), ignoreCase = true) }
                ?: return null
            return SortSpec(field, direction)
        }
    }
}

object LibrarySort {
    fun tracks(
        items: List<Track>,
        spec: SortSpec,
        albumOf: (Track) -> String? = { null },
    ): List<Track> {
        val collator = collator()
        val tie = Comparator<Track> { left, right ->
            val title = compareText(left.title, right.title, collator)
            if (title != 0) title else left.id.compareTo(right.id)
        }
        return when (spec.field) {
            SortField.CUSTOM -> items.toList()
            SortField.TITLE -> order(items, textOrder(collator, spec.direction) { it.title }, tie)
            SortField.ARTIST -> order(items, textOrder(collator, spec.direction) { it.artist }, tie)
            SortField.ALBUM -> order(items, textOrder(collator, spec.direction) { albumOf(it).orEmpty() }, tie)
            SortField.DATE_ADDED -> order(items, numberOrder(spec.direction) { it.date }, tie)
            SortField.DURATION -> order(items, numberOrder(spec.direction) { it.duration.toLong() }, tie)
            SortField.SOURCE -> order(items, textOrder(collator, spec.direction) { it.source }, tie)
            else -> items.toList()
        }
    }

    fun albums(items: List<Album>, spec: SortSpec, counts: Map<String, Int> = emptyMap()): List<Album> {
        val collator = collator()
        val tie = Comparator<Album> { left, right ->
            val title = compareText(left.title, right.title, collator)
            if (title != 0) title else left.id.compareTo(right.id)
        }
        return when (spec.field) {
            SortField.CUSTOM -> items.toList()
            SortField.TITLE -> order(items, textOrder(collator, spec.direction) { it.title }, tie)
            SortField.ARTIST -> order(items, textOrder(collator, spec.direction) { it.artist }, tie)
            SortField.YEAR -> order(items, numberOrder(spec.direction) { it.year.trim().toIntOrNull()?.toLong() }, tie)
            SortField.DATE_ADDED -> order(items, numberOrder(spec.direction) { it.createdAt }, tie)
            SortField.TRACK_COUNT -> order(items, numberOrder(spec.direction) { (counts[it.id] ?: it.tracks.size).toLong() }, tie)
            SortField.GENRE -> order(items, textOrder(collator, spec.direction) { it.genre }, tie)
            else -> items.toList()
        }
    }

    fun playlists(
        items: List<Playlist>,
        spec: SortSpec,
        counts: Map<Long, Int> = emptyMap(),
    ): List<Playlist> {
        val collator = collator()
        val tie = Comparator<Playlist> { left, right ->
            val name = compareText(left.name, right.name, collator)
            if (name != 0) name else left.id.compareTo(right.id)
        }
        return when (spec.field) {
            SortField.CUSTOM -> items.toList()
            SortField.TITLE, SortField.ALBUM -> order(items, textOrder(collator, spec.direction) { it.name }, tie)
            SortField.TRACK_COUNT -> order(items, numberOrder(spec.direction) { (counts[it.id] ?: it.tracks.size).toLong() }, tie)
            SortField.DATE_ADDED -> order(items, numberOrder(spec.direction) { it.createdAt }, tie)
            SortField.DATE_UPDATED -> order(items, numberOrder(spec.direction) { it.updatedAt }, tie)
            else -> items.toList()
        }
    }

    fun artists(items: List<ArtistProfile>, spec: SortSpec): List<ArtistProfile> {
        val collator = collator()
        val tie = Comparator<ArtistProfile> { left, right ->
            val name = compareText(left.name, right.name, collator)
            if (name != 0) name else left.key.compareTo(right.key)
        }
        return when (spec.field) {
            SortField.CUSTOM -> items.toList()
            SortField.TITLE, SortField.ALBUM -> order(items, artistNameOrder(collator, spec.direction), tie)
            SortField.ALBUM_COUNT -> order(items, numberOrder(spec.direction) { it.albums.size.toLong() }, tie)
            SortField.TRACK_COUNT -> order(items, numberOrder(spec.direction) { it.tracks.size.toLong() }, tie)
            else -> items.toList()
        }
    }

    fun sources(items: List<Source>, spec: SortSpec, counts: Map<Long, Int> = emptyMap()): List<Source> {
        val collator = collator()
        val tie = Comparator<Source> { left, right ->
            val title = compareText(left.displayTitle, right.displayTitle, collator)
            if (title != 0) title else left.id.compareTo(right.id)
        }
        return when (spec.field) {
            SortField.CUSTOM -> items.toList()
            SortField.TITLE -> order(items, textOrder(collator, spec.direction) { it.displayTitle }, tie)
            SortField.TRACK_COUNT -> order(items, numberOrder(spec.direction) { (counts[it.id] ?: 0).toLong() }, tie)
            else -> items.toList()
        }
    }
}

object SortPrefs {
    fun key(base: String): String = "sort:$base"

    fun read(prefs: Preferences, base: String, default: SortSpec): SortSpec =
        SortSpec.decode(prefs.getString(key(base), null)) ?: default

    fun write(prefs: Preferences, base: String, spec: SortSpec) {
        prefs.edit().putString(key(base), spec.encode()).apply()
    }
}

private fun collator(): Collator =
    Collator.getInstance(Locale.getDefault()).apply { strength = Collator.SECONDARY }

private fun SortDirection.oriented(value: Int): Int =
    if (this == SortDirection.DESC) -value else value

private fun compareText(left: String, right: String, collator: Collator): Int = when {
    left.isBlank() && right.isBlank() -> 0
    left.isBlank() -> 1
    right.isBlank() -> -1
    else -> collator.compare(left, right)
}

private fun <T> textOrder(
    collator: Collator,
    direction: SortDirection,
    selector: (T) -> String,
): Comparator<T> = Comparator { left, right ->
    val leftValue = selector(left)
    val rightValue = selector(right)
    when {
        leftValue.isBlank() && rightValue.isBlank() -> 0
        leftValue.isBlank() -> 1
        rightValue.isBlank() -> -1
        else -> direction.oriented(collator.compare(leftValue, rightValue))
    }
}

private fun <T> numberOrder(
    direction: SortDirection,
    selector: (T) -> Long?,
): Comparator<T> = Comparator { left, right ->
    val leftValue = selector(left)
    val rightValue = selector(right)
    when {
        leftValue == null && rightValue == null -> 0
        leftValue == null -> 1
        rightValue == null -> -1
        else -> direction.oriented(leftValue.compareTo(rightValue))
    }
}

private fun artistNameOrder(collator: Collator, direction: SortDirection): Comparator<ArtistProfile> =
    Comparator { left, right ->
        when {
            left.unknown && right.unknown -> nameOrder(left.name, right.name, collator, direction)
            left.unknown -> 1
            right.unknown -> -1
            else -> nameOrder(left.name, right.name, collator, direction)
        }
    }

private fun nameOrder(left: String, right: String, collator: Collator, direction: SortDirection): Int = when {
    left.isBlank() && right.isBlank() -> 0
    left.isBlank() -> 1
    right.isBlank() -> -1
    else -> direction.oriented(collator.compare(left, right))
}

private fun <T> order(items: List<T>, primary: Comparator<T>, tie: Comparator<T>): List<T> =
    items.sortedWith(
        Comparator { left, right ->
            val result = primary.compare(left, right)
            if (result != 0) result else tie.compare(left, right)
        },
    )
