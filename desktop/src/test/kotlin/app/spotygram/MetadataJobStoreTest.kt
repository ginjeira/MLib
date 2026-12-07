package app.spotygram

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MetadataJobStoreTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun store() = MetadataPendingStore(File(temporary.root, METADATA_PENDING_FILE))

    private fun candidate(
        trackId: String,
        year: Int = 0,
        yearSource: String = "",
        genre: String = "",
        genreSource: String = "",
    ) = MetadataCandidate(trackId, year, yearSource, genre, genreSource)

    private fun preview() =
        CombinedMetadataPreview(
            fill =
                MetadataFillPreview(
                    candidates =
                        listOf(
                            candidate("a", 2003, METADATA_SOURCE_ITUNES, "Pop", METADATA_SOURCE_DEEZER)
                        ),
                    yearCount = 1,
                    genreCount = 1,
                    lockedSkipped = 2,
                    examples =
                        listOf(
                            candidate("a", 2003, METADATA_SOURCE_ITUNES, "Pop", METADATA_SOURCE_DEEZER)
                        ),
                ),
            local =
                MetadataFillPreview(
                    candidates =
                        listOf(candidate("b", genre = "Rock", genreSource = METADATA_SOURCE_ALBUM)),
                    yearCount = 0,
                    genreCount = 1,
                    lockedSkipped = 1,
                ),
            localCounts = LocalMetadataCounts(1, 2, 3, 4, 5),
            online =
                ExternalPreview(
                    fill =
                        MetadataFillPreview(
                            candidates =
                                listOf(
                                    candidate(
                                        "a",
                                        2003,
                                        METADATA_SOURCE_ITUNES,
                                        "Pop",
                                        METADATA_SOURCE_DEEZER,
                                    )
                                ),
                            yearCount = 1,
                            genreCount = 1,
                            lockedSkipped = 2,
                        ),
                    providerCounts =
                        mapOf(METADATA_SOURCE_ITUNES to 2, METADATA_SOURCE_DEEZER to 1),
                    ambiguous = 3,
                    noMatch = 4,
                    errors = 5,
                    examples =
                        listOf(
                            ExternalExample(
                                trackId = "a",
                                title = "Song",
                                artist = "Artist",
                                year = 2003,
                                genre = "Pop",
                                provider = METADATA_SOURCE_ITUNES,
                                confidence = 0.75f,
                            )
                        ),
                ),
            providers = setOf(MetadataProvider.ITUNES, MetadataProvider.MUSICBRAINZ),
        )

    @Test
    fun readyPreviewRoundTripsIncludingCountsAndExamples() {
        val expected = preview()
        val store = store()

        store.save(expected, 1_234L)

        val restored = store.load()
        assertNotNull(restored)
        assertEquals(1_234L, restored!!.createdAt)
        assertEquals(expected, restored.preview)
    }

    @Test
    fun localOnlyPreviewRoundTripsWithNullOnline() {
        val expected =
            CombinedMetadataPreview(
                fill = MetadataFillPreview(emptyList(), 0, 0, 0),
                local = MetadataFillPreview(emptyList(), 0, 0, 0),
                localCounts = LocalMetadataCounts(0, 0, 0, 0, 0),
                online = null,
                providers = emptySet(),
            )
        val store = store()

        store.save(expected, 7L)

        assertEquals(expected, store.load()?.preview)
    }

    @Test
    fun corruptFileLoadsAsNull() {
        File(temporary.root, METADATA_PENDING_FILE).writeText("{not json")
        assertNull(store().load())
    }

    @Test
    fun missingFileLoadsAsNull() {
        assertNull(store().load())
    }

    @Test
    fun unsupportedVersionLoadsAsNull() {
        File(temporary.root, METADATA_PENDING_FILE).writeText("{\"version\":999}")
        assertNull(store().load())
    }

    @Test
    fun deleteRemovesThePendingPreview() {
        val store = store()
        store.save(preview(), 1L)
        store.delete()
        assertNull(store.load())
    }
}
