import { useEffect, useMemo, useState } from 'react';
import { ArrowLeft, Pencil, Play, Plus, Trash2 } from 'lucide-react';
import { Link, useNavigate, useParams, useSearchParams } from 'react-router-dom';
import { apiClient } from '../api/client';
import type { Playlist, Track, UpdatePlaylistRequest } from '../api/types';
import { useApiQuery } from '../hooks/useApiQuery';
import { useI18n } from '../i18n/I18nProvider';
import { editableCoverUrl } from '../utils/artwork';
import { formatLibraryDate, libraryErrorMessage, toApiError } from '../utils/library';
import { ConfirmDialog } from '../components/ConfirmDialog';
import { Artwork } from '../components/library/Artwork';
import { TrackList } from '../components/library/TrackList';
import { Pagination } from '../components/library/Pagination';
import { PlaylistFormModal, type PlaylistFormValues } from '../components/library/PlaylistFormModal';
import { AddTracksDialog } from '../components/library/AddTracksDialog';
import { AddToPlaylistDialog } from '../components/library/AddToPlaylistDialog';
import { EmptyState, LibraryError, LibraryLoading } from '../components/library/States';
import { usePlayer } from '../audio/PlayerProvider';

const PAGE_SIZE = 20;

function parseOffset(value: string | null): number {
  if (!value) return 0;
  const parsed = Number(value);
  if (!Number.isFinite(parsed) || parsed < 0) return 0;
  return Math.floor(parsed);
}

export function PlaylistDetailPage() {
  const { t, locale } = useI18n();
  const { snapshot, actions } = usePlayer();
  const params = useParams<{ playlistId: string }>();
  const playlistId = params.playlistId ?? '';
  const navigate = useNavigate();
  const [searchParams, setSearchParams] = useSearchParams();
  const offset = parseOffset(searchParams.get('offset'));

  const { state, reload } = useApiQuery(
    (signal) => apiClient.getLibraryPlaylist(playlistId, { limit: PAGE_SIZE, offset }, signal),
    [playlistId, offset],
  );

  const [playlistOverride, setPlaylistOverride] = useState<Playlist | null>(null);
  const [likedOverrides, setLikedOverrides] = useState<Record<string, boolean>>({});
  const [selectedIds, setSelectedIds] = useState<Set<string>>(new Set());
  const [editing, setEditing] = useState(false);
  const [deleting, setDeleting] = useState(false);
  const [confirmDeleteOpen, setConfirmDeleteOpen] = useState(false);
  const [addTracksOpen, setAddTracksOpen] = useState(false);
  const [addToPlaylistTrackIds, setAddToPlaylistTrackIds] = useState<string[] | null>(null);
  const [announcement, setAnnouncement] = useState('');
  const [errorMessage, setErrorMessage] = useState('');
  const [reordering, setReordering] = useState(false);

  useEffect(() => {
    setPlaylistOverride(null);
    setLikedOverrides({});
    setSelectedIds(new Set());
    setAnnouncement('');
    setErrorMessage('');
  }, [playlistId]);

  useEffect(() => {
    setSelectedIds(new Set());
  }, [offset]);

  const playlist =
    state.status === 'success' ? playlistOverride ?? state.data.playlist : null;
  const tracksData = state.status === 'success' ? state.data.tracks : null;

  const displayTracks = useMemo(() => {
    if (!tracksData) return [];
    return tracksData.items.map((track) =>
      likedOverrides[track.id] === undefined
        ? track
        : { ...track, liked: likedOverrides[track.id] as boolean },
    );
  }, [tracksData, likedOverrides]);

  const editInitialValues = useMemo<PlaylistFormValues | undefined>(() => {
    if (!playlist) return undefined;
    return {
      name: playlist.name,
      description: playlist.description,
      coverUrl: editableCoverUrl(playlist.artworkUrl),
      mixEnabled: playlist.mixEnabled,
    };
  }, [playlist]);

  const handleToggleFavorite = async (track: Track) => {
    const current = likedOverrides[track.id] ?? track.liked;
    const next = !current;
    setErrorMessage('');
    setLikedOverrides((previous) => ({ ...previous, [track.id]: next }));
    try {
      const response = await apiClient.setTrackFavorite(track.id, { liked: next });
      setLikedOverrides((previous) => ({ ...previous, [track.id]: response.liked }));
    } catch (error) {
      setLikedOverrides((previous) => ({ ...previous, [track.id]: current }));
      setErrorMessage(libraryErrorMessage(t, toApiError(error)));
    }
  };

  const handleEditSubmit = async (values: PlaylistFormValues) => {
    const initialCover = playlist ? editableCoverUrl(playlist.artworkUrl) : '';
    const payload: UpdatePlaylistRequest = {
      name: values.name,
      description: values.description,
      mixEnabled: values.mixEnabled,
    };
    if (values.coverUrl !== initialCover) payload.coverUrl = values.coverUrl;
    const response = await apiClient.updatePlaylist(playlistId, payload);
    setPlaylistOverride(response.playlist);
    setEditing(false);
    setAnnouncement(t('library.playlists.editSuccess'));
  };

  const handleDelete = async () => {
    setDeleting(true);
    setErrorMessage('');
    try {
      await apiClient.deletePlaylist(playlistId);
      navigate('/library?tab=playlists');
    } catch (error) {
      setDeleting(false);
      setConfirmDeleteOpen(false);
      setErrorMessage(libraryErrorMessage(t, toApiError(error)));
    }
  };

  const handleRemoveSingle = async (track: Track) => {
    setErrorMessage('');
    setAnnouncement('');
    try {
      const response = await apiClient.removePlaylistTracks(playlistId, {
        trackIds: [track.id],
      });
      setPlaylistOverride(response.playlist);
      setSelectedIds((previous) => {
        const next = new Set(previous);
        next.delete(track.id);
        return next;
      });
      setAnnouncement(t('library.playlist.removeSuccess'));
      reload();
    } catch (error) {
      setErrorMessage(libraryErrorMessage(t, toApiError(error)));
    }
  };

  const handleRemoveSelected = async () => {
    if (selectedIds.size === 0) return;
    setErrorMessage('');
    setAnnouncement('');
    const count = selectedIds.size;
    try {
      const response = await apiClient.removePlaylistTracks(playlistId, {
        trackIds: Array.from(selectedIds),
      });
      setPlaylistOverride(response.playlist);
      setSelectedIds(new Set());
      setAnnouncement(t('library.playlist.removeBulkSuccess', { count }));
      reload();
    } catch (error) {
      setErrorMessage(libraryErrorMessage(t, toApiError(error)));
    }
  };

  const handleReorder = async (track: Track, direction: -1 | 1) => {
    if (!tracksData || reordering) return;
    const items = tracksData.items;
    const index = items.findIndex((item) => item.id === track.id);
    const targetIndex = index + direction;
    if (index < 0 || targetIndex < 0 || targetIndex >= items.length) return;
    const reordered = [...items];
    const moved = reordered[index];
    const swapped = reordered[targetIndex];
    if (!moved || !swapped) return;
    reordered[index] = swapped;
    reordered[targetIndex] = moved;
    setReordering(true);
    setErrorMessage('');
    setAnnouncement('');
    try {
      const response = await apiClient.reorderPlaylistTracks(playlistId, {
        trackIds: reordered.map((item) => item.id),
      });
      setPlaylistOverride(response.playlist);
      setAnnouncement(t('library.playlist.reorderSuccess'));
      reload();
    } catch (error) {
      setErrorMessage(libraryErrorMessage(t, toApiError(error)));
    } finally {
      setReordering(false);
    }
  };

  const toggleSelect = (track: Track) => {
    setSelectedIds((previous) => {
      const next = new Set(previous);
      if (next.has(track.id)) next.delete(track.id);
      else next.add(track.id);
      return next;
    });
  };

  const allSelected =
    displayTracks.length > 0 && displayTracks.every((track) => selectedIds.has(track.id));

  const handleOffsetChange = (nextOffset: number) => {
    const next = new URLSearchParams(searchParams);
    if (nextOffset > 0) next.set('offset', String(nextOffset));
    else next.delete('offset');
    setSearchParams(next);
  };

  if (state.status === 'loading') {
    return (
      <section className="page">
        <LibraryLoading />
      </section>
    );
  }

  if (state.status === 'error') {
    return (
      <section className="page">
        <Link to="/library?tab=playlists" className="button">
          <ArrowLeft size={18} aria-hidden="true" />
          {t('library.backToPlaylists')}
        </Link>
        <LibraryError error={state.error} onRetry={reload} />
      </section>
    );
  }

  if (!playlist || !tracksData) return null;

  return (
    <section className="page">
      <div>
        <Link to="/library?tab=playlists" className="button">
          <ArrowLeft size={18} aria-hidden="true" />
          {t('library.backToPlaylists')}
        </Link>
      </div>

      <header className="detail-header card">
        <Artwork
          src={playlist.artworkUrl}
          alt={t('library.artworkAlt', { title: playlist.name })}
          size="xl"
        />
        <div className="detail-body">
          <p className="eyebrow">{t('library.playlist.eyebrow')}</p>
          <h1>{playlist.name}</h1>
          {playlist.description && <p className="lede">{playlist.description}</p>}
          <div className="badge-row">
            {playlist.mixEnabled && (
              <span className="badge badge-accent">{t('library.playlists.mixBadge')}</span>
            )}
            <span className="pill">{t('library.card.tracks', { count: playlist.trackCount })}</span>
            <span className="pill">
              {t('library.playlists.updated', {
                date: formatLibraryDate(playlist.updatedAt, locale),
              })}
            </span>
          </div>
          <div className="actions">
            <button
              type="button"
              className="button button-primary"
              disabled={displayTracks.length === 0}
              onClick={() => {
                if (displayTracks.length === 0) return;
                actions.playQueue(
                  displayTracks,
                  0,
                  playlist.mixEnabled
                    ? { mixEnabled: true, blendFromCurrent: true }
                    : { mixEnabled: false },
                );
              }}
            >
              <Play size={18} aria-hidden="true" />
              {t('library.playlist.play')}
            </button>
            <button type="button" className="button" onClick={() => setAddTracksOpen(true)}>
              <Plus size={18} aria-hidden="true" />
              {t('library.playlist.addTracks')}
            </button>
            <button type="button" className="button" onClick={() => setEditing(true)}>
              <Pencil size={18} aria-hidden="true" />
              {t('library.playlist.edit')}
            </button>
            <button
              type="button"
              className="button button-danger"
              onClick={() => setConfirmDeleteOpen(true)}
            >
              <Trash2 size={18} aria-hidden="true" />
              {t('library.playlist.delete')}
            </button>
          </div>
        </div>
      </header>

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

      <section className="stack" aria-labelledby="playlist-tracks-title">
        <div className="section-heading-row">
          <div className="card-header">
            <h2 id="playlist-tracks-title">{t('library.playlist.tracksTitle')}</h2>
          </div>
          {displayTracks.length > 0 && (
            <div className="actions">
              <label className="checkbox-field" htmlFor="playlist-select-all">
                <input
                  id="playlist-select-all"
                  type="checkbox"
                  checked={allSelected}
                  onChange={() => {
                    setSelectedIds(
                      allSelected ? new Set() : new Set(displayTracks.map((track) => track.id)),
                    );
                  }}
                />
                <span>{t('library.playlist.selectAll')}</span>
              </label>
              <button
                type="button"
                className="button button-danger"
                disabled={selectedIds.size === 0}
                onClick={() => void handleRemoveSelected()}
              >
                <Trash2 size={18} aria-hidden="true" />
                {t('library.playlist.removeSelected', { count: selectedIds.size })}
              </button>
            </div>
          )}
        </div>

        {tracksData.items.length === 0 ? (
          <EmptyState titleKey="library.empty.playlistTracks" />
        ) : (
          <>
            <TrackList
              label={t('library.playlist.tracksTable')}
              tracks={displayTracks}
              selectable
              selectedIds={selectedIds}
              currentTrackId={snapshot.currentTrack?.id}
              isPlaying={snapshot.isPlaying}
              onPlay={(_track, index) => {
                actions.playQueue(
                  displayTracks,
                  index,
                  playlist.mixEnabled
                    ? { mixEnabled: true, blendFromCurrent: true }
                    : { mixEnabled: false },
                );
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
                  setAnnouncement(
                    t('player.queue.playNextAdded', { title: track.title || track.id }),
                  );
                }
              }}
              onToggleSelect={toggleSelect}
              onToggleFavorite={handleToggleFavorite}
              onAddToPlaylist={(track) => setAddToPlaylistTrackIds([track.id])}
              onRemoveTrack={(track) => void handleRemoveSingle(track)}
              onMoveTrack={(track, direction) => void handleReorder(track, direction)}
            />
            <Pagination
              total={tracksData.total}
              limit={tracksData.limit}
              offset={tracksData.offset}
              onOffsetChange={handleOffsetChange}
            />
          </>
        )}
      </section>

      <PlaylistFormModal
        open={editing}
        mode="edit"
        initialValues={editInitialValues}
        onClose={() => setEditing(false)}
        onSubmit={handleEditSubmit}
      />

      <ConfirmDialog
        open={confirmDeleteOpen}
        title={t('library.playlist.deleteTitle')}
        titleId="playlist-delete-title"
        body={t('library.playlist.deleteBody', { name: playlist.name })}
        confirmLabel={t('library.playlist.deleteConfirm')}
        cancelLabel={t('library.cancel')}
        destructive
        busy={deleting}
        onConfirm={() => void handleDelete()}
        onCancel={() => setConfirmDeleteOpen(false)}
      />

      <AddTracksDialog
        open={addTracksOpen}
        playlistId={playlistId}
        onClose={() => setAddTracksOpen(false)}
        onAdded={(updated) => {
          setPlaylistOverride(updated);
          setAnnouncement(t('library.playlist.addTracksSuccess'));
          reload();
        }}
      />

      <AddToPlaylistDialog
        open={addToPlaylistTrackIds !== null}
        trackIds={addToPlaylistTrackIds ?? []}
        onClose={() => setAddToPlaylistTrackIds(null)}
        onAdded={(updated) => {
          setAnnouncement(t('library.addToPlaylist.success', { name: updated.name }));
        }}
      />
    </section>
  );
}
