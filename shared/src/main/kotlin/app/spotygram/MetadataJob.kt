package app.spotygram

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission
import org.json.JSONArray
import org.json.JSONObject

/** Observable state of the one-button metadata fill job. Nothing is written until apply. */
sealed interface MetadataJobState {
    data object Idle : MetadataJobState

    data class Running(
        val stage: String,
        val done: Int,
        val total: Int,
    ) : MetadataJobState

    data class Ready(
        val preview: CombinedMetadataPreview,
        val createdAt: Long,
    ) : MetadataJobState

    data class Failed(val message: String) : MetadataJobState
}

internal const val METADATA_PENDING_FILE = "metadata-pending.json"
internal const val METADATA_PENDING_VERSION = 1

/** A persisted Ready preview plus the time the job finished. */
data class StoredMetadataPreview(
    val preview: CombinedMetadataPreview,
    val createdAt: Long,
)

/**
 * Versioned JSON store for the finished preview. Only the preview is persisted: applying it
 * still goes through the normal [SpotygramApp.applyMetadataJob] single-job path, so a process
 * restart never turns into a silent write. Writes are atomic and private when the platform
 * supports POSIX permissions.
 */
internal class MetadataPendingStore(private val file: File) {
    fun save(preview: CombinedMetadataPreview, createdAt: Long) {
        val root =
            JSONObject()
                .put("version", METADATA_PENDING_VERSION)
                .put("createdAt", createdAt)
                .put(
                    "providers",
                    JSONArray().apply {
                        preview.providers.map { it.name }.sorted().forEach { put(it) }
                    },
                )
                .put("fill", fillJson(preview.fill))
                .put("local", fillJson(preview.local))
                .put(
                    "localCounts",
                    JSONObject()
                        .put("tagYear", preview.localCounts.tagYear)
                        .put("tagGenre", preview.localCounts.tagGenre)
                        .put("albumYear", preview.localCounts.albumYear)
                        .put("albumGenre", preview.localCounts.albumGenre)
                        .put("lockedSkipped", preview.localCounts.lockedSkipped),
                )
                .put("online", preview.online?.let(::onlineJson) ?: JSONObject.NULL)
        val directory = file.parentFile ?: File(".")
        directory.mkdirs()
        val temporary = File(directory, file.name + ".tmp")
        temporary.writeText(root.toString())
        restrict(temporary)
        try {
            Files.move(
                temporary.toPath(),
                file.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        restrict(file)
    }

    fun load(): StoredMetadataPreview? {
        if (!file.isFile) return null
        return runCatching {
            val root = JSONObject(file.readText())
            if (root.optInt("version", -1) != METADATA_PENDING_VERSION) return null
            val providers =
                buildSet {
                    val array = root.optJSONArray("providers") ?: JSONArray()
                    for (index in 0 until array.length()) {
                        val name = array.optString(index)
                        val provider = MetadataProvider.entries.firstOrNull { it.name == name }
                        if (provider != null) add(provider)
                    }
                }
            val onlineValue = root.opt("online")
            StoredMetadataPreview(
                preview =
                    CombinedMetadataPreview(
                        fill = readFill(root.getJSONObject("fill")),
                        local = readFill(root.getJSONObject("local")),
                        localCounts = readLocalCounts(root.optJSONObject("localCounts")),
                        online = (onlineValue as? JSONObject)?.let(::readOnline),
                        providers = providers,
                    ),
                createdAt = root.optLong("createdAt", 0L),
            )
        }
            .getOrNull()
    }

    fun delete() {
        runCatching { file.delete() }
        runCatching { File(file.parentFile ?: File("."), file.name + ".tmp").delete() }
    }

    private fun restrict(target: File) {
        runCatching {
            Files.setPosixFilePermissions(
                target.toPath(),
                setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
            )
        }
    }

    private companion object {
        fun fillJson(fill: MetadataFillPreview): JSONObject =
            JSONObject()
                .put("candidates", candidatesJson(fill.candidates))
                .put("yearCount", fill.yearCount)
                .put("genreCount", fill.genreCount)
                .put("lockedSkipped", fill.lockedSkipped)
                .put("examples", candidatesJson(fill.examples))

        fun candidatesJson(candidates: List<MetadataCandidate>): JSONArray =
            JSONArray().apply {
                candidates.forEach { candidate ->
                    put(
                        JSONObject()
                            .put("trackId", candidate.trackId)
                            .put("year", candidate.year)
                            .put("yearSource", candidate.yearSource)
                            .put("genre", candidate.genre)
                            .put("genreSource", candidate.genreSource)
                    )
                }
            }

        fun readFill(value: JSONObject): MetadataFillPreview =
            MetadataFillPreview(
                candidates = readCandidates(value.optJSONArray("candidates")),
                yearCount = value.optInt("yearCount"),
                genreCount = value.optInt("genreCount"),
                lockedSkipped = value.optInt("lockedSkipped"),
                examples = readCandidates(value.optJSONArray("examples")),
            )

        fun readCandidates(value: JSONArray?): List<MetadataCandidate> {
            if (value == null) return emptyList()
            return buildList {
                for (index in 0 until value.length()) {
                    val item = value.optJSONObject(index) ?: continue
                    add(
                        MetadataCandidate(
                            trackId = item.optString("trackId"),
                            year = item.optInt("year"),
                            yearSource = item.optString("yearSource"),
                            genre = item.optString("genre"),
                            genreSource = item.optString("genreSource"),
                        )
                    )
                }
            }
        }

        fun readLocalCounts(value: JSONObject?): LocalMetadataCounts =
            LocalMetadataCounts(
                tagYear = value?.optInt("tagYear") ?: 0,
                tagGenre = value?.optInt("tagGenre") ?: 0,
                albumYear = value?.optInt("albumYear") ?: 0,
                albumGenre = value?.optInt("albumGenre") ?: 0,
                lockedSkipped = value?.optInt("lockedSkipped") ?: 0,
            )

        fun onlineJson(online: ExternalPreview): JSONObject =
            JSONObject()
                .put("fill", fillJson(online.fill))
                .put(
                    "providerCounts",
                    JSONObject().apply {
                        online.providerCounts.forEach { (key, count) -> put(key, count) }
                    },
                )
                .put("ambiguous", online.ambiguous)
                .put("noMatch", online.noMatch)
                .put("errors", online.errors)
                .put(
                    "examples",
                    JSONArray().apply {
                        online.examples.forEach { example ->
                            put(
                                JSONObject()
                                    .put("trackId", example.trackId)
                                    .put("title", example.title)
                                    .put("artist", example.artist)
                                    .put("year", example.year)
                                    .put("genre", example.genre)
                                    .put("provider", example.provider)
                                    .put("confidence", example.confidence.toDouble())
                            )
                        }
                    },
                )

        fun readOnline(value: JSONObject): ExternalPreview {
            val counts = linkedMapOf<String, Int>()
            value.optJSONObject("providerCounts")?.let { objectValue ->
                val keys = objectValue.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    counts[key] = objectValue.optInt(key)
                }
            }
            val examplesValue = value.optJSONArray("examples")
            val examples = buildList {
                if (examplesValue != null) {
                    for (index in 0 until examplesValue.length()) {
                        val item = examplesValue.optJSONObject(index) ?: continue
                        add(
                            ExternalExample(
                                trackId = item.optString("trackId"),
                                title = item.optString("title"),
                                artist = item.optString("artist"),
                                year = item.optInt("year"),
                                genre = item.optString("genre"),
                                provider = item.optString("provider"),
                                confidence = item.optDouble("confidence").toFloat(),
                            )
                        )
                    }
                }
            }
            return ExternalPreview(
                fill = value.optJSONObject("fill")?.let(::readFill) ?: MetadataFillPreview(emptyList(), 0, 0, 0),
                providerCounts = counts,
                ambiguous = value.optInt("ambiguous"),
                noMatch = value.optInt("noMatch"),
                errors = value.optInt("errors"),
                examples = examples,
            )
        }
    }
}
