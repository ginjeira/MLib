import { useEffect, useState } from 'react';
import { apiClient } from '../../api/client';
import type { ApiError, LibrarySource, Paged, Playlist, Track } from '../../api/types';
import { useI18n } from '../../i18n/I18nProvider';
import { formatDuration, libraryErrorMessage, toApiError } from '../../utils/library';
import { Modal } from '../Modal';
import { Artwork } from './Artwork';
import { Pagination } from './Pagination';
import { LibraryError, LibraryLoading } from './States';

interface AddTracksDialogProps {
  open: boolean;
  playlistId: string;
  onClose: () => void;
  onAdded?: (playlist: Playlist) => void;
}

const LIMIT = 10;

type TracksState =
  | { status: 'loading' }
  | { status: 'success'; page: Paged<Track> }
  | { status: 'error'; error: ApiError };

export function AddTracksDialog({ open, playlistId, onClose, onAdded }: AddTracksDialogProps) {
  const { t } = useI18n();
  const [searchInput, setSearchInput] = useState('');
  const [query, setQuery] = useState('');
  const [source, setSource] = useState('');
  const [offset, setOffset] = useState(0);
  const [reloadNonce, setReloadNonce] = useState(0);
  const [sources, setSources] = useState<LibrarySource[]>([]);
  const [tracksState, setTracksState] = useState<TracksState>({ status: 'loading' });
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const [actionError, setActionError] = useState<ApiError | null>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    if (!open) return;
    setSearchInput('');
    setQuery('');
    setSource('');
    setOffset(0);
    setSelected(new Set());
    setActionError(null);
    setBusy(false);
    const controller = new AbortController();
    apiClient
      .getLibrarySources(controller.signal)
      .then((response) => {
        if (!controller.signal.aborted) setSources(response.items);
      })
      .catch(() => undefined);
    return () => controller.abort();
  }, [open]);

  useEffect(() => {
    if (!open) return;
    const timer = globalThis.setTimeout(() => {
      setQuery(searchInput.trim());
      setOffset(0);
    }, 300);
    return () => globalThis.clearTimeout(timer);
  }, [open, searchInput]);

  useEffect(() => {
    if (!open) return;
    const controller = new AbortController();
    setTracksState({ status: 'loading' });
    apiClient
      .getLibraryTracks(
        {
          limit: LIMIT,
          offset,
          q: query.length > 0 ? query : undefined,
          source: source.length > 0 ? source : undefined,
        },
        controller.signal,
      )
      .then((page) => {
        if (!controller.signal.aborted) setTracksState({ status: 'success', page });
      })
      .catch((error: unknown) => {
        if (controller.signal.aborted) return;
        const apiError = toApiError(error);
        if (apiError.code === 'aborted') return;
        setTracksState({ status: 'error', error: apiError });
      });
    return () => controller.abort();
  }, [open, offset, query, source, reloadNonce]);

  const toggleSelected = (id: string) => {
    setSelected((previous) => {
      const next = new Set(previous);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });
  };

  const handleConfirm = async () => {
    if (selected.size === 0) return;
    setBusy(true);
    setActionError(null);
    try {
      const response = await apiClient.addPlaylistTracks(playlistId, {
        trackIds: Array.from(selected),
      });
      onAdded?.(response.playlist);
      onClose();
    } catch (error) {
      setActionError(toApiError(error));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Modal
      open={open}
      titleId="add-tracks-title"
      closeLabel={t('library.cancel')}
      onClose={onClose}
      className="modal-wide"
    >
      <div className="modal-header">
        <h2 id="add-tracks-title">{t('library.addTracks.title')}</h2>
      </div>
      {actionError && (
        <div className="alert alert-danger" role="alert">
          <strong>{libraryErrorMessage(t, actionError)}</strong>
          <p>{actionError.message}</p>
        </div>
      )}
      <div className="add-tracks-toolbar">
        <div className="field">
          <label className="field-label" htmlFor="add-tracks-search">
            {t('library.addTracks.searchLabel')}
          </label>
          <input
            id="add-tracks-search"
            className="input"
            type="search"
            placeholder={t('library.addTracks.searchPlaceholder')}
            value={searchInput}
            onChange={(event) => setSearchInput(event.target.value)}
          />
        </div>
        <div className="field">
          <label className="field-label" htmlFor="add-tracks-source">
            {t('library.filter.source')}
          </label>
          <select
            id="add-tracks-source"
            className="input"
            value={source}
            onChange={(event) => {
              setSource(event.target.value);
              setOffset(0);
            }}
          >
            <option value="">{t('library.filter.allSources')}</option>
            {sources.map((item) => (
              <option key={item.id} value={item.id}>
                {item.title}
              </option>
            ))}
          </select>
        </div>
      </div>

      {tracksState.status === 'loading' && <LibraryLoading />}
      {tracksState.status === 'error' && (
        <LibraryError
          error={tracksState.error}
          onRetry={() => setReloadNonce((value) => value + 1)}
        />
      )}
      {tracksState.status === 'success' && tracksState.page.items.length === 0 && (
        <p className="muted">{t('library.addTracks.empty')}</p>
      )}
      {tracksState.status === 'success' && tracksState.page.items.length > 0 && (
        <div className="add-tracks-results">
          <ul className="select-track-list" aria-label={t('library.addTracks.resultsLabel')}>
            {tracksState.page.items.map((track) => {
              const title = track.title || track.id;
              return (
                <li key={track.id} className="select-track-item">
                  <label>
                    <input
                      type="checkbox"
                      checked={selected.has(track.id)}
                      aria-label={t('library.track.select', { title })}
                      onChange={() => toggleSelected(track.id)}
                    />
                    <Artwork
                      src={track.artworkUrl}
                      alt={t('library.artworkAlt', { title })}
                      size="sm"
                    />
                    <span className="select-track-body">
                      <strong>{title}</strong>
                      <span className="muted">
                        {track.artist}
                        {track.album ? ` · ${track.album}` : ''}
                      </span>
                    </span>
                    <span className="muted">{formatDuration(track.duration)}</span>
                  </label>
                </li>
              );
            })}
          </ul>
          <Pagination
            total={tracksState.page.total}
            limit={LIMIT}
            offset={offset}
            onOffsetChange={setOffset}
            disabled={busy}
          />
        </div>
      )}

      <div className="modal-actions">
        <button
          type="button"
          className="button button-primary"
          disabled={selected.size === 0 || busy}
          onClick={() => void handleConfirm()}
        >
          {busy
            ? t('library.addTracks.adding')
            : t('library.addTracks.confirm', { count: selected.size })}
        </button>
        <button type="button" className="button" onClick={onClose} disabled={busy}>
          {t('library.cancel')}
        </button>
      </div>
    </Modal>
  );
}
