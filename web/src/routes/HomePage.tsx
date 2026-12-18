import { useState } from 'react';
import { Link } from 'react-router-dom';
import { apiClient } from '../api/client';
import type { Track } from '../api/types';
import { useApiQuery } from '../hooks/useApiQuery';
import { useI18n } from '../i18n/I18nProvider';
import { LibraryError, LibraryLoading, EmptyState } from '../components/library/States';
import { TrackList } from '../components/library/TrackList';
import { PlaylistCard } from '../components/library/PlaylistCard';
import { AlbumCard } from '../components/library/AlbumCard';
import { SourceList } from '../components/library/SourceList';
import { AddToPlaylistDialog } from '../components/library/AddToPlaylistDialog';
import { libraryErrorMessage, toApiError } from '../utils/library';
import { usePlayer } from '../audio/PlayerProvider';

export function HomePage() {
  const { t } = useI18n();
  const { snapshot, actions } = usePlayer();
  const { state, reload } = useApiQuery(
    (signal) => apiClient.getLibraryOverview(signal),
    [],
  );
  const [likedOverrides, setLikedOverrides] = useState<Record<string, boolean>>({});
  const [errorMessage, setErrorMessage] = useState('');
  const [announcement, setAnnouncement] = useState('');
  const [addTrackIds, setAddTrackIds] = useState<string[] | null>(null);

  const handleToggleFavorite = async (track: Track) => {
    const current = likedOverrides[track.id] ?? track.liked;
    const next = !current;
    setLikedOverrides((previous) => ({ ...previous, [track.id]: next }));
    setErrorMessage('');
    try {
      const response = await apiClient.setTrackFavorite(track.id, { liked: next });
      setLikedOverrides((previous) => ({ ...previous, [track.id]: response.liked }));
    } catch (error) {
      setLikedOverrides((previous) => ({ ...previous, [track.id]: current }));
      setErrorMessage(libraryErrorMessage(t, toApiError(error)));
    }
  };

  const overview = state.status === 'success' ? state.data : null;
  const recentTracks = overview
    ? overview.recent.map((track) => ({
        ...track,
        liked: likedOverrides[track.id] ?? track.liked,
      }))
    : [];

  const countCards = overview
    ? [
        { key: 'tracks', labelKey: 'library.counts.tracks', to: '/library?tab=tracks', count: overview.counts.tracks },
        { key: 'favorites', labelKey: 'library.counts.favorites', to: '/library?tab=favorites', count: overview.counts.favorites },
        { key: 'playlists', labelKey: 'library.counts.playlists', to: '/library?tab=playlists', count: overview.counts.playlists },
        { key: 'albums', labelKey: 'library.counts.albums', to: '/library?tab=albums', count: overview.counts.albums },
        { key: 'artists', labelKey: 'library.counts.artists', to: '/library?tab=artists', count: overview.counts.artists },
        { key: 'sources', labelKey: 'library.counts.sources', to: '/library?tab=sources', count: overview.counts.sources },
      ] as const
    : [];

  return (
    <section className="page">
      <header className="page-header">
        <p className="eyebrow">{t('home.eyebrow')}</p>
        <h1>{t('home.title')}</h1>
        <p className="lede">
          {overview ? t('home.profile', { name: overview.profile.name }) : t('home.description')}
        </p>
      </header>

      {state.status === 'loading' && <LibraryLoading labelKey="home.loading" />}
      {state.status === 'error' && <LibraryError error={state.error} onRetry={reload} />}

      {overview && (
        <>
          <section className="count-grid" aria-label={t('home.countsLabel')}>
            {countCards.map((card) => (
              <Link key={card.key} to={card.to} className="count-card">
                <span className="count-value">{card.count}</span>
                <span className="count-label">{t(card.labelKey)}</span>
              </Link>
            ))}
          </section>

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

          <section className="stack" aria-labelledby="home-recent-title">
            <div className="section-heading-row">
              <div className="card-header">
                <h2 id="home-recent-title">{t('home.recentTitle')}</h2>
              </div>
              <Link to="/library?tab=tracks" className="button">
                {t('home.viewAll')}
              </Link>
            </div>
            {overview.recent.length === 0 ? (
              <EmptyState titleKey="home.recentEmpty" />
            ) : (
              <TrackList
                label={t('home.recentTitle')}
                tracks={recentTracks}
                currentTrackId={snapshot.currentTrack?.id}
                isPlaying={snapshot.isPlaying}
                onPlay={(_track, index) => {
                  actions.playQueue(recentTracks, index);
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
                onAddToPlaylist={(track) => setAddTrackIds([track.id])}
              />
            )}
          </section>

          <section className="stack" aria-labelledby="home-playlists-title">
            <div className="section-heading-row">
              <div className="card-header">
                <h2 id="home-playlists-title">{t('home.playlistsTitle')}</h2>
              </div>
              <Link to="/library?tab=playlists" className="button">
                {t('home.viewAll')}
              </Link>
            </div>
            {overview.playlists.length === 0 ? (
              <EmptyState titleKey="home.playlistsEmpty" />
            ) : (
              <div className="card-grid">
                {overview.playlists.map((playlist) => (
                  <PlaylistCard key={playlist.id} playlist={playlist} />
                ))}
              </div>
            )}
          </section>

          <section className="stack" aria-labelledby="home-albums-title">
            <div className="section-heading-row">
              <div className="card-header">
                <h2 id="home-albums-title">{t('home.albumsTitle')}</h2>
              </div>
              <Link to="/library?tab=albums" className="button">
                {t('home.viewAll')}
              </Link>
            </div>
            {overview.albums.length === 0 ? (
              <EmptyState titleKey="home.albumsEmpty" />
            ) : (
              <div className="card-grid">
                {overview.albums.map((album) => (
                  <AlbumCard key={album.id} album={album} />
                ))}
              </div>
            )}
          </section>

          <section className="stack" aria-labelledby="home-sources-title">
            <div className="section-heading-row">
              <div className="card-header">
                <h2 id="home-sources-title">{t('home.sourcesTitle')}</h2>
              </div>
              <Link to="/library?tab=sources" className="button">
                {t('home.viewAll')}
              </Link>
            </div>
            {overview.sources.length === 0 ? (
              <EmptyState titleKey="home.sourcesEmpty" />
            ) : (
              <SourceList sources={overview.sources} />
            )}
          </section>

          <AddToPlaylistDialog
            open={addTrackIds !== null}
            trackIds={addTrackIds ?? []}
            onClose={() => setAddTrackIds(null)}
            onAdded={(playlist) => {
              setAnnouncement(t('library.addToPlaylist.success', { name: playlist.name }));
            }}
          />
        </>
      )}
    </section>
  );
}
