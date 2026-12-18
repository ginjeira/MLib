import { useEffect, useMemo, useState } from 'react';
import { ArrowLeft } from 'lucide-react';
import { Link, useParams, useSearchParams } from 'react-router-dom';
import { apiClient } from '../api/client';
import type { Track } from '../api/types';
import { useApiQuery } from '../hooks/useApiQuery';
import { useI18n } from '../i18n/I18nProvider';
import { libraryErrorMessage, toApiError } from '../utils/library';
import { Artwork } from '../components/library/Artwork';
import { AlbumCard } from '../components/library/AlbumCard';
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

export function ArtistDetailPage() {
  const { t } = useI18n();
  const { snapshot, actions } = usePlayer();
  const params = useParams<{ artistId: string }>();
  const artistId = params.artistId ?? '';
  const [searchParams, setSearchParams] = useSearchParams();
  const offset = parseOffset(searchParams.get('offset'));

  const { state, reload } = useApiQuery(
    (signal) => apiClient.getLibraryArtist(artistId, { limit: PAGE_SIZE, offset }, signal),
    [artistId, offset],
  );

  const [likedOverrides, setLikedOverrides] = useState<Record<string, boolean>>({});
  const [addToPlaylistTrackIds, setAddToPlaylistTrackIds] = useState<string[] | null>(null);
  const [announcement, setAnnouncement] = useState('');
  const [errorMessage, setErrorMessage] = useState('');

  useEffect(() => {
    setLikedOverrides({});
    setAnnouncement('');
    setErrorMessage('');
  }, [artistId]);

  const artist = state.status === 'success' ? state.data.artist : null;
  const albums = state.status === 'success' ? state.data.albums : [];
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
        <Link to="/library?tab=artists" className="button">
          <ArrowLeft size={18} aria-hidden="true" />
          {t('library.backToArtists')}
        </Link>
        <LibraryError error={state.error} onRetry={reload} />
      </section>
    );
  }

  if (!artist || !tracksData) return null;

  return (
    <section className="page">
      <div>
        <Link to="/library?tab=artists" className="button">
          <ArrowLeft size={18} aria-hidden="true" />
          {t('library.backToArtists')}
        </Link>
      </div>

      <header className="detail-header card">
        <Artwork
          src={artist.artworkUrl}
          alt={t('library.artworkAlt', { title: artist.name })}
          size="xl"
        />
        <div className="detail-body">
          <p className="eyebrow">{t('library.artist.eyebrow')}</p>
          <h1>{artist.name}</h1>
          <div className="badge-row">
            <span className="pill">{t('library.card.tracks', { count: artist.trackCount })}</span>
            <span className="pill">{t('library.card.albums', { count: artist.albumCount })}</span>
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

      <section className="stack" aria-labelledby="artist-albums-title">
        <div className="card-header">
          <h2 id="artist-albums-title">{t('library.artist.albumsTitle')}</h2>
        </div>
        {albums.length === 0 ? (
          <EmptyState titleKey="library.empty.artistAlbums" />
        ) : (
          <div className="card-grid">
            {albums.map((album) => (
              <AlbumCard key={album.id} album={album} />
            ))}
          </div>
        )}
      </section>

      <section className="stack" aria-labelledby="artist-tracks-title">
        <div className="card-header">
          <h2 id="artist-tracks-title">{t('library.artist.tracksTitle')}</h2>
        </div>
        {tracksData.items.length === 0 ? (
          <EmptyState titleKey="library.empty.artistTracks" />
        ) : (
          <>
            <TrackList
              label={t('library.artist.tracksTable')}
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
