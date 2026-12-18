import { useEffect, useState } from 'react';
import { apiClient } from '../../api/client';
import type { SortOrder, Track, TrackSort } from '../../api/types';
import { useApiQuery } from '../../hooks/useApiQuery';
import { useI18n } from '../../i18n/I18nProvider';
import { libraryErrorMessage, toApiError } from '../../utils/library';
import { AddToPlaylistDialog } from './AddToPlaylistDialog';
import { Pagination } from './Pagination';
import { TrackList } from './TrackList';
import { EmptyState, LibraryError, LibraryLoading } from './States';
import { usePlayer } from '../../audio/PlayerProvider';

export const LIBRARY_PAGE_SIZE = 20;

interface LibraryTracksPanelProps {
  mode: 'tracks' | 'favorites';
  q: string;
  sort: TrackSort;
  order: SortOrder;
  offset: number;
  source: string;
  offline: boolean;
  favoriteFilter: boolean;
  onOffsetChange: (offset: number) => void;
}

export function LibraryTracksPanel({
  mode,
  q,
  sort,
  order,
  offset,
  source,
  offline,
  favoriteFilter,
  onOffsetChange,
}: LibraryTracksPanelProps) {
  const { t } = useI18n();
  const { snapshot, actions } = usePlayer();
  const { state, reload } = useApiQuery(
    (signal) =>
      apiClient.getLibraryTracks(
        {
          limit: LIBRARY_PAGE_SIZE,
          offset,
          sort,
          order,
          q: q || undefined,
          source: source || undefined,
          favorite: mode === 'favorites' ? true : favoriteFilter || undefined,
          offline: offline || undefined,
        },
        signal,
      ),
    [mode, offset, sort, order, q, source, offline, favoriteFilter],
  );

  const [likedOverrides, setLikedOverrides] = useState<Record<string, boolean>>({});
  const [removedIds, setRemovedIds] = useState<Set<string>>(new Set());
  const [errorMessage, setErrorMessage] = useState('');
  const [announcement, setAnnouncement] = useState('');
  const [addTrackIds, setAddTrackIds] = useState<string[] | null>(null);

  useEffect(() => {
    setLikedOverrides({});
    setRemovedIds(new Set());
    setErrorMessage('');
  }, [mode, offset, sort, order, q, source, offline, favoriteFilter]);

  const handleToggleFavorite = async (track: Track) => {
    const currentLiked = likedOverrides[track.id] ?? track.liked;
    const nextLiked = !currentLiked;
    setErrorMessage('');
    setAnnouncement('');
    setLikedOverrides((previous) => ({ ...previous, [track.id]: nextLiked }));
    if (mode === 'favorites' && !nextLiked) {
      setRemovedIds((previous) => new Set(previous).add(track.id));
    }
    try {
      const response = await apiClient.setTrackFavorite(track.id, { liked: nextLiked });
      setLikedOverrides((previous) => ({ ...previous, [track.id]: response.liked }));
      if (mode === 'favorites' && !response.liked) {
        setRemovedIds((previous) => new Set(previous).add(track.id));
      }
    } catch (error) {
      setLikedOverrides((previous) => ({ ...previous, [track.id]: currentLiked }));
      setRemovedIds((previous) => {
        const next = new Set(previous);
        next.delete(track.id);
        return next;
      });
      setErrorMessage(libraryErrorMessage(t, toApiError(error)));
    }
  };

  if (state.status === 'loading') return <LibraryLoading />;
  if (state.status === 'error') return <LibraryError error={state.error} onRetry={reload} />;

  const effectiveTracks = state.data.items
    .filter((track) => !removedIds.has(track.id))
    .map((track) =>
      likedOverrides[track.id] === undefined
        ? track
        : { ...track, liked: likedOverrides[track.id] as boolean },
    );
  const effectiveTotal = Math.max(0, state.data.total - removedIds.size);

  if (state.data.items.length === 0 || effectiveTracks.length === 0) {
    return (
      <div className="stack">
        {errorMessage && (
          <div className="alert alert-danger" role="alert">
            <strong>{errorMessage}</strong>
          </div>
        )}
        {announcement && (
          <p className="alert alert-success" role="status">
            {announcement}
          </p>
        )}
        <EmptyState
          titleKey={mode === 'favorites' ? 'library.empty.favorites' : 'library.empty.tracks'}
        />
      </div>
    );
  }

  return (
    <div className="stack">
      {errorMessage && (
        <div className="alert alert-danger" role="alert">
          <strong>{errorMessage}</strong>
        </div>
      )}
      {announcement && (
        <p className="alert alert-success" role="status">
          {announcement}
        </p>
      )}
      <TrackList
        label={mode === 'favorites' ? t('library.favoritesTable') : t('library.tracksTable')}
        tracks={effectiveTracks}
        sort={sort}
        order={order}
        currentTrackId={snapshot.currentTrack?.id}
        isPlaying={snapshot.isPlaying}
        onPlay={(_track, index) => {
          actions.playQueue(effectiveTracks, index);
        }}
        onAddToQueue={(track) => {
          if (actions.addToQueue(track)) {
            setErrorMessage('');
            setAnnouncement(t('player.queue.added', { title: track.title || track.id }));
          }
        }}
        onPlayNext={(track) => {
          if (actions.addToQueue(track, { next: true })) {
            setErrorMessage('');
            setAnnouncement(t('player.queue.playNextAdded', { title: track.title || track.id }));
          }
        }}
        onToggleFavorite={handleToggleFavorite}
        onAddToPlaylist={(track) => setAddTrackIds([track.id])}
      />
      <Pagination
        total={effectiveTotal}
        limit={LIBRARY_PAGE_SIZE}
        offset={offset}
        onOffsetChange={onOffsetChange}
      />
      <AddToPlaylistDialog
        open={addTrackIds !== null}
        trackIds={addTrackIds ?? []}
        onClose={() => setAddTrackIds(null)}
        onAdded={(playlist) => {
          setAnnouncement(t('library.addToPlaylist.success', { name: playlist.name }));
        }}
      />
    </div>
  );
}
