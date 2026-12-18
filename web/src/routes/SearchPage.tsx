import { useEffect, useState, type FormEvent } from 'react';
import { Search } from 'lucide-react';
import { useSearchParams } from 'react-router-dom';
import { apiClient } from '../api/client';
import type { ApiError, LibrarySearchResponse, Track } from '../api/types';
import { useI18n } from '../i18n/I18nProvider';
import { libraryErrorMessage, toApiError } from '../utils/library';
import { TrackList } from '../components/library/TrackList';
import { AlbumCard } from '../components/library/AlbumCard';
import { ArtistCard } from '../components/library/ArtistCard';
import { PlaylistCard } from '../components/library/PlaylistCard';
import { AddToPlaylistDialog } from '../components/library/AddToPlaylistDialog';
import { EmptyState, LibraryError, LibraryLoading } from '../components/library/States';
import { usePlayer } from '../audio/PlayerProvider';

type SearchState =
  | { status: 'idle' }
  | { status: 'loading' }
  | { status: 'success'; data: LibrarySearchResponse }
  | { status: 'error'; error: ApiError };

export function SearchPage() {
  const { t } = useI18n();
  const { snapshot, actions } = usePlayer();
  const [searchParams, setSearchParams] = useSearchParams();
  const query = searchParams.get('q')?.trim() ?? '';
  const [input, setInput] = useState(query);
  const [state, setState] = useState<SearchState>({ status: 'idle' });
  const [reloadNonce, setReloadNonce] = useState(0);
  const [likedOverrides, setLikedOverrides] = useState<Record<string, boolean>>({});
  const [errorMessage, setErrorMessage] = useState('');
  const [announcement, setAnnouncement] = useState('');
  const [addTrackIds, setAddTrackIds] = useState<string[] | null>(null);

  useEffect(() => {
    setInput((previous) => (previous.trim() === query ? previous : query));
  }, [query]);

  useEffect(() => {
    const timer = globalThis.setTimeout(() => {
      const trimmed = input.trim();
      if (trimmed === query) return;
      const next = new URLSearchParams(searchParams);
      if (trimmed.length > 0) next.set('q', trimmed);
      else next.delete('q');
      setSearchParams(next, { replace: true });
    }, 300);
    return () => globalThis.clearTimeout(timer);
  }, [input, query, searchParams, setSearchParams]);

  useEffect(() => {
    if (query.length === 0) {
      setState({ status: 'idle' });
      return;
    }
    const controller = new AbortController();
    setState({ status: 'loading' });
    setLikedOverrides({});
    setErrorMessage('');
    apiClient
      .searchLibrary({ q: query, limit: 20 }, controller.signal)
      .then((data) => {
        if (!controller.signal.aborted) {
          setState({ status: 'success', data });
        }
      })
      .catch((error: unknown) => {
        if (controller.signal.aborted) return;
        const apiError = toApiError(error);
        if (apiError.code === 'aborted') return;
        setState({ status: 'error', error: apiError });
      });
    return () => controller.abort();
  }, [query, reloadNonce]);

  const handleSubmit = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    const trimmed = input.trim();
    const next = new URLSearchParams(searchParams);
    if (trimmed.length > 0) next.set('q', trimmed);
    else next.delete('q');
    setSearchParams(next);
  };

  const handleToggleFavorite = async (track: Track) => {
    const current = likedOverrides[track.id] ?? track.liked;
    const next = !current;
    setErrorMessage('');
    setAnnouncement('');
    setLikedOverrides((previous) => ({ ...previous, [track.id]: next }));
    try {
      const response = await apiClient.setTrackFavorite(track.id, { liked: next });
      setLikedOverrides((previous) => ({ ...previous, [track.id]: response.liked }));
    } catch (error) {
      setLikedOverrides((previous) => ({ ...previous, [track.id]: current }));
      setErrorMessage(libraryErrorMessage(t, toApiError(error)));
    }
  };

  const data = state.status === 'success' ? state.data : null;
  const searchTracks =
    data === null
      ? []
      : data.tracks.items.map((track) =>
          likedOverrides[track.id] === undefined
            ? track
            : { ...track, liked: likedOverrides[track.id] as boolean },
        );
  const hasResults =
    data !== null &&
    (data.tracks.items.length > 0 ||
      data.albums.items.length > 0 ||
      data.artists.items.length > 0 ||
      data.playlists.items.length > 0);

  return (
    <section className="page">
      <header className="page-header">
        <p className="eyebrow">{t('home.eyebrow')}</p>
        <h1>{t('search.title')}</h1>
        <p className="lede">{t('search.description')}</p>
      </header>

      <form className="search-page-form" role="search" onSubmit={handleSubmit}>
        <label className="field-label" htmlFor="search-page-input">
          {t('search.inputLabel')}
        </label>
        <div className="library-search-row">
          <input
            id="search-page-input"
            className="input"
            type="search"
            placeholder={t('search.placeholder')}
            value={input}
            onChange={(event) => setInput(event.target.value)}
            autoComplete="off"
          />
          <button type="submit" className="button button-primary">
            <Search size={18} aria-hidden="true" />
            {t('search.submit')}
          </button>
        </div>
      </form>

      {query.length === 0 && (
        <EmptyState titleKey="search.noQueryTitle" bodyKey="search.noQueryBody" />
      )}
      {query.length > 0 && (
        <p className="muted" aria-live="polite">
          {t('search.forQuery', { query })}
        </p>
      )}

      {state.status === 'loading' && <LibraryLoading labelKey="search.loading" />}
      {state.status === 'error' && (
        <LibraryError
          error={state.error}
          onRetry={() => setReloadNonce((value) => value + 1)}
        />
      )}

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

      {data && !hasResults && (
        <EmptyState
          titleKey="search.emptyTitle"
          body={t('search.emptyBody', { query: data.query || query })}
        />
      )}

      {data && hasResults && (
        <div className="search-results stack">
          {data.tracks.items.length > 0 && (
            <section className="stack" aria-labelledby="search-tracks-title">
              <div className="card-header">
                <h2 id="search-tracks-title">{t('search.tracks')}</h2>
              </div>
              <TrackList
                label={t('search.tracks')}
                tracks={searchTracks}
                currentTrackId={snapshot.currentTrack?.id}
                isPlaying={snapshot.isPlaying}
                onPlay={(_track, index) => {
                  actions.playQueue(searchTracks, index);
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
            </section>
          )}
          {data.albums.items.length > 0 && (
            <section className="stack" aria-labelledby="search-albums-title">
              <div className="card-header">
                <h2 id="search-albums-title">{t('search.albums')}</h2>
              </div>
              <div className="card-grid">
                {data.albums.items.map((album) => (
                  <AlbumCard key={album.id} album={album} />
                ))}
              </div>
            </section>
          )}
          {data.artists.items.length > 0 && (
            <section className="stack" aria-labelledby="search-artists-title">
              <div className="card-header">
                <h2 id="search-artists-title">{t('search.artists')}</h2>
              </div>
              <div className="card-grid">
                {data.artists.items.map((artist) => (
                  <ArtistCard key={artist.id} artist={artist} />
                ))}
              </div>
            </section>
          )}
          {data.playlists.items.length > 0 && (
            <section className="stack" aria-labelledby="search-playlists-title">
              <div className="card-header">
                <h2 id="search-playlists-title">{t('search.playlists')}</h2>
              </div>
              <div className="card-grid">
                {data.playlists.items.map((playlist) => (
                  <PlaylistCard key={playlist.id} playlist={playlist} />
                ))}
              </div>
            </section>
          )}
        </div>
      )}

      <AddToPlaylistDialog
        open={addTrackIds !== null}
        trackIds={addTrackIds ?? []}
        onClose={() => setAddTrackIds(null)}
        onAdded={(playlist) => {
          setAnnouncement(t('library.addToPlaylist.success', { name: playlist.name }));
        }}
      />
    </section>
  );
}
