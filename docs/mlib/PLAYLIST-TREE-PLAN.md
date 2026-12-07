# Playlist tree plan

**Status:** proposal, not scheduled  
**Scope:** optional post-1.0 capability; no protocol or UI change is implied by this document  
**Related:** [Persistence and sync](PERSISTENCE-AND-SYNC.md), [Product and UX proposal](PRODUCT-UX-PROPOSAL.md), [Architecture](ARCHITECTURE.md)

## Summary

A playlist tree lets the user group playlists in folders and play everything from any
folder or playlist downwards. It is a natural fit for a car-first library, where
speaking "play my driving playlist" should mean the whole subtree, not one flat list.

The recommendation is to build a tree of two node kinds:

- **Folder**: organisation only, no tracks directly.
- **Playlist**: an ordered list of tracks; may be placed inside folders.

Optional aliases/references can be added later so the same playlist can appear in more
than one folder without duplication.

The feature should be a browsing/organisation layer over the existing flat playback
queue, not a rewrite of the playback engine.

## Prior art

- **Desktop library managers**: Apple Music/iTunes, MusicBee and MediaMonkey expose
  playlist folders or nested playlist organisation. Folder playback varies by product
  and is often secondary to organisation.
- **Playable library trees**: Kodi custom nodes, Plex/Jellyfin/Emby artist-album-track
  browsing and Poweramp folder browsing all let the user start playback at a container
  level.
- **Streaming services**: Spotify folders are desktop-only and are not a playback
  surface; they do not appear on mobile or Android Auto. YouTube Music, Deezer and Tidal
  do not expose playlist folders.
- **Android Auto**: the host supports multi-level browsing and level-wide play/shuffle
  actions, but user-created playlist folders are rare among media apps.

The concept is therefore not novel, but "editable playlist folders with recursive
playback at every level" is uncommon enough to be a useful differentiator.

## Recommended model

Avoid a uniform tree where every node can contain both tracks and children. That makes
ordering and playback semantics ambiguous. Use:

| Node | Tracks | Children | Playable |
| --- | --- | --- | --- |
| Folder | No | Folders and playlists | Whole subtree |
| Playlist | Yes, ordered | No (initially) | Own tracks, then subtree context if nested |
| Alias/reference (later) | No | Points at a playlist | Same as target, in the reference path |

Constraints:

- One parent per node.
- Siblings have an explicit `position`.
- No cycles; moving a node into one of its descendants must be rejected.
- Maximum depth of 3-4 levels. In the car, prefer 2-3.
- Playlist names remain user-editable; folder names are independent.
- A folder may contain zero children (valid empty state).

## Playback semantics

Define these rules before implementation:

1. **Flattening**: playing a folder concatenates its descendants depth-first, in sibling
   order, then each playlist's tracks in their order.
2. **Start point**: playing a playlist starts at its first track; selecting a track starts
   at that track and continues through the flattened subtree.
3. **Deduplication**: by default, remove repeated `track.id` values, keeping the first
   occurrence. Offer a "keep duplicates" option for intentionally repeated tracks.
4. **Shuffle**: flatten the subtree first, then shuffle the resulting list. Shuffle must
   not reorder the tree itself.
5. **Repeat**: define whether repeat-one/repeat-all applies to the current playlist or the
   whole subtree. Default to the subtree that generated the queue.
6. **End of subtree**: stop at the end of the flattened list. Continuing into the next
   sibling is an explicit preference, not the default.
7. **Queue identity**: persist the origin path (folder/playlist path) with the queue so the
   UI can show breadcrumbs and "play from here".

## Architecture impact

The current playback queue consumes a flat list of track ids. Keep it that way:

- Resolve the subtree to an ordered flat list at play time.
- Reuse the existing queue persistence, resume and listening-history paths.
- Store the origin path as queue metadata, not as tree state inside the player.
- For very large trees, either materialise the list up to a configured cap or expand
  incrementally. A flat, materialised list is simpler and more predictable than a lazy
  recursive player queue.

Do not make the player recursively aware of folders. Browse metadata and playback queues
should remain separate concerns.

## Data and sync

Proposed schema:

```text
playlist_nodes(
  id TEXT PRIMARY KEY,
  parent_id TEXT,          -- NULL at root
  kind TEXT NOT NULL,      -- folder | playlist
  position INTEGER NOT NULL,
  name TEXT NOT NULL,
  description TEXT,
  cover_url TEXT,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  account INTEGER NOT NULL
)

playlist_tracks(
  node_id TEXT NOT NULL,
  track TEXT NOT NULL,
  position INTEGER NOT NULL,
  PRIMARY KEY (node_id, track)
)
```

Indexes: `(account, parent_id, position)` and `(node_id, position)`.

Implementation rules:

- Use a recursive SQLite CTE to enumerate a subtree; validate depth and cycles when
  moving nodes.
- CloudSync must treat `parent_id` and `position` as their own records. Moving a folder
  must not rewrite member records.
- Metadata updates must never rebuild membership. This is the same failure class fixed
  for albums and playlists in 0.1.37.
- Deletions need tombstones for the node and a defined behaviour for children: promote
  them to the parent or delete recursively after explicit confirmation. Promotion is the
  safer default.
- Sync conflicts: last-writer-wins per field is acceptable for name/description; moves
  should be explicit records and validated on apply.
- Protocol compatibility: bump the sync format only when older clients cannot safely
  ignore the new records. Prefer additive records and a migration that backfills existing
  flat playlists as root-level playlist nodes.

## UI and UX

Mobile:

- Tree or sidebar view with drag-and-drop, multi-select, "New folder", "New playlist
  here", move, duplicate and delete.
- Breadcrumbs in playlist detail; tapping a folder opens it rather than playing it.
- Counts and duration with duplicate-aware totals.
- Folder cover: explicit cover or mosaic of descendants, with the existing artwork
  fallbacks.
- Search within a subtree, with the path shown in results.
- Undo for move/delete operations.

Android Auto:

- Folders must be **browsable**, not playable. Marking a container playable makes the
  host start playback on tap; 0.1.39 reverted exactly that behaviour.
- Expose play-all/shuffle for the current level through the container media id, expanding
  the subtree in the service.
- Keep depth shallow in the car. If the host does not expose a level-wide shuffle action,
  consider a "Play all" pseudo-item as the first row.
- Avoid recursive prefetch: `onGetChildren` must stay per-level and paginated.

## Edge cases and decisions

- A playlist inside two folders: use aliases/references, not moving the original.
- Duplicate tracks across descendant playlists: default dedupe, optional keep.
- Moving a folder into its own descendant: reject with a clear error.
- Deleting a folder: promote children by default.
- Empty folders: allowed and visible while editing; optionally hidden in the car.
- Playlist referenced by an alias that is later deleted: remove the alias or keep an
  "unavailable" node; choose one and document it.
- Sharing/export: M3U8 is flat. Export a subtree as a JSON document if the hierarchy must
  be preserved; also allow per-playlist M3U8.
- Smart playlists or filters: treat them as playlist leaves initially; do not allow
  recursive smart nodes.
- Maximum depth and maximum flattened size should be configurable constants.

## Phased plan

1. **Phase 1 - one level of folders**
   - Folders contain playlists.
   - Play/shuffle a folder; flatten depth-first; dedupe by default.
   - Android Auto shows folders as browsable and exposes level playback.
   - No aliases, no arbitrary depth.

2. **Phase 2 - deeper editing**
   - Folder nesting up to the configured maximum.
   - Drag-and-drop, move, duplicate, breadcrumbs and subtree search.
   - Sync records for parent/position and cycle validation.

3. **Phase 3 - advanced composition**
   - Aliases/references for playlists used in multiple folders.
   - Configurable duplicate policy and end-of-subtree behaviour.
   - JSON import/export of a whole tree.
   - Smart playlist leaves.

## Recommendation

Proceed, but start with Phase 1. It delivers most of the value with limited UI, sync and
playback risk. The tree should remain an organisation layer that resolves to the existing
flat queue at play time; the playback engine, persistence format and Android Auto
transport should not become hierarchy-aware.
