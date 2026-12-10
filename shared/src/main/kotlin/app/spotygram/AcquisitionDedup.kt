package app.spotygram

/** Pure source-selection rules for the pre-acquisition dedup index refresh. */
object AcquisitionDedup {
    /**
     * Destination is always refreshed; with cross-source dedup enabled, complete chat sources
     * are refreshed too. Incomplete non-destination sources keep their existing snapshot.
     */
    fun dedupRefreshSourceIds(
        destinationId: Long,
        sourceIds: Collection<Long>,
        completeIds: Collection<Long>,
        destinationOnly: Boolean,
    ): Set<Long> =
        when {
            destinationId !in sourceIds -> emptySet()
            destinationOnly -> setOf(destinationId)
            else -> setOf(destinationId) + completeIds
        }
}
