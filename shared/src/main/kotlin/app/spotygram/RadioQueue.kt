package app.spotygram

/**
 * Expands a single selected radio station into its surrounding navigation queue.
 *
 * Multi-item requests and selections outside favourites/recents keep the supplied list.
 * Favourites and recents are expected to already be filtered to HTTPS-playable stations in
 * persisted order; this helper preserves that order and never sorts or reverses it.
 */
fun radioQueueUuids(
    selectedUuid: String,
    suppliedUuids: List<String>,
    favoriteUuids: List<String>,
    recentUuids: List<String>,
): List<String> {
    if (suppliedUuids.size > 1) return suppliedUuids
    val selected = selectedUuid.trim()
    if (selected.isEmpty()) return suppliedUuids
    if (favoriteUuids.any { it.trim() == selected }) return favoriteUuids
    if (recentUuids.any { it.trim() == selected }) return recentUuids
    return suppliedUuids
}
