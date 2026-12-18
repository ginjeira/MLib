import { useEffect, useMemo, useState } from 'react';
import { ArrowLeft, Pencil } from 'lucide-react';
import { Link, useParams, useSearchParams } from 'react-router-dom';
import { apiClient } from '../api/client';
import type { Album, Track, UpdateAlbumRequest } from '../api/types';
import { useApiQuery } from '../hooks/useApiQuery';
import { useI18n } from '../i18n/I18nProvider';
import { editableCoverUrl } from '../utils/artwork';
import { libraryErrorMessage, toApiError } from '../utils/library';
import { Artwork } from '../components/library/Artwork';
import { AlbumEditModal, type AlbumFormValues } from '../components/library/AlbumEditModal';
import { TrackList } from '../components/library/TrackList';
import { Pagination } from '../components/library/Pagination';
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

export function AlbumDetailPage() {
  const { t } = useI18n();
  const { snapshot, actions } = usePlayer();
  const params = useParams<{ albumId: string }>();
  const albumId = params.albumId ?? '';
  const [searchParams, setSearchParams] = useSearchParams();
  const offset = parseOffset(searchParams.get('offset'));

  const { state, reload } = useApiQuery(
    (signal) => apiClient.getLibraryAlbum(albumId, { limit: PAGE_SIZE, offset }, signal),
    [albumId, offset],
  );

  const [albumOverride, setAlbumOverride] = useState<Album | null>(null);
  const [likedOverrides, setLikedOverrides] = useState<Record<string, boolean>>({});
  const [editing, setEditing] = useState(false);
  const [addToPlaylistTrackIds, setAddToPlaylistTrackIds] = useState<string[] | null>(null);
  const [announcement, setAnnouncement] = useState('');
  const [errorMessage, setErrorMessage] = useState('');

  useEffect(() => {
    setAlbumOverride(null);
    setLikedOverrides({});
    setAnnouncement('');
    setErrorMessage('');
  }, [albumId]);

  const album = state.status === 'success' ? albumOverride ?? state.data.album : null;
  const tracksData = state.status === 'success' ? state.data.tracks : null;

  const displayTracks = useMemo(() => {
    if (!tracksData) return [];
    return tracksData.items.map((track) =>
      likedOverrides[track.id] === undefined
        ? track
        : { ...track, liked: likedOverrides[track.id] as boolean },
    );
  }, [tracksData, likedOverrides]);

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

  const handleEditSubmit = async (values: AlbumFormValues) => {
    const initialCover = album ? editableCoverUrl(album.artworkUrl) : '';
    const payload: UpdateAlbumRequest = {
      title: values.title,
      artist: values.artist,
      year: values.year,
      genre: values.genre,
    };
    if (values.coverUrl !== initialCover) payload.coverUrl = values.coverUrl;
    const response = await apiClient.updateAlbum(albumId, payload);
    setAlbumOverride(response.album);
    setEditing(false);
    setAnnouncement(t('library.album.editSuccess'));
  };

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
        <Link to="/library?tab=albums" className="button">
          <ArrowLeft size={18} aria-hidden="true" />
          {t('library.backToAlbums')}
        </Link>
        <LibraryError error={state.error} onRetry={reload} />
      </section>
    );
  }

  if (!album || !tracksData) return null;

  return (
    <section className="page">
      <div>
        <Link to="/library?tab=albums" className="button">
          <ArrowLeft size={18} aria-hidden="true" />
          {t('library.backToAlbums')}
        </Link>
      </div>

      <header className="detail-header card">
        <Artwork
          src={album.artworkUrl}
          alt={t('library.artworkAlt', { title: album.title })}
          size="xl"
        />
        <div className="detail-body">
          <p className="eyebrow">{t('library.album.eyebrow')}</p>
          <h1>{album.title}</h1>
          <p className="detail-meta">
            {album.artist ? (
              <Link
                to={`/library?tab=artists&q=${encodeURIComponent(album.artist)}`}
                aria-label={t('library.track.artistLink', { artist: album.artist })}
              >
                {album.artist}
              </Link>
            ) : (
              '—'
            )}
            {album.year && <span> · {album.year}</span>}
            {album.genre && <span> · {album.genre}</span>}
          </p>
          <div className="badge-row">
            {album.autoDetected && (
              <span className="badge badge-accent">{t('library.album.autoDetected')}</span>
            )}
            <span className="pill">{t('library.card.tracks', { count: album.trackCount })}</span>
          </div>
          <div className="actions">
            <button type="button" className="button" onClick={() => setEditing(true)}>
              <Pencil size={18} aria-hidden="true" />
              {t('library.album.edit')}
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

      <section className="stack" aria-labelledby="album-tracks-title">
        <div className="card-header">
          <h2 id="album-tracks-title">{t('library.album.tracksTitle')}</h2>
        </div>
        {tracksData.items.length === 0 ? (
          <EmptyState titleKey="library.empty.albumTracks" />
        ) : (
          <>
            <TrackList
              label={t('library.album.tracksTable')}
              tracks={displayTracks}
              currentTrackId={snapshot.currentTrack?.id}
              isPlaying={snapshot.isPlaying}
              onPlay={(_track, index) => {
                actions.playQueue(displayTracks, index);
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
              onToggleFavorite={handleToggleFavorite}
              onAddToPlaylist={(track) => setAddToPlaylistTrackIds([track.id])}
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

      <AlbumEditModal
        open={editing}
        album={album}
        onClose={() => setEditing(false)}
        onSubmit={handleEditSubmit}
      />

      <AddToPlaylistDialog
        open={addToPlaylistTrackIds !== null}
        trackIds={addToPlaylistTrackIds ?? []}
        onClose={() => setAddToPlaylistTrackIds(null)}
        onAdded={(playlist) => {
          setAnnouncement(t('library.addToPlaylist.success', { name: playlist.name }));
        }}
      />
    </section>
  );
}
