import { useEffect, useState } from 'react';
import { apiClient } from '../../api/client';
import type { ApiError, Playlist } from '../../api/types';
import { useI18n } from '../../i18n/I18nProvider';
import { libraryErrorMessage, toApiError } from '../../utils/library';
import { Modal } from '../Modal';
import { LibraryError, LibraryLoading } from './States';

interface AddToPlaylistDialogProps {
  open: boolean;
  trackIds: string[];
  onClose: () => void;
  onAdded?: (playlist: Playlist) => void;
}

type LoadState =
  | { status: 'loading' }
  | { status: 'success'; playlists: Playlist[] }
  | { status: 'error'; error: ApiError };

export function AddToPlaylistDialog({
  open,
  trackIds,
  onClose,
  onAdded,
}: AddToPlaylistDialogProps) {
  const { t } = useI18n();
  const [loadState, setLoadState] = useState<LoadState>({ status: 'loading' });
  const [selectedId, setSelectedId] = useState('');
  const [actionError, setActionError] = useState<ApiError | null>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    if (!open) return;
    const controller = new AbortController();
    setLoadState({ status: 'loading' });
    setSelectedId('');
    setActionError(null);
    setBusy(false);
    apiClient
      .getLibraryPlaylists({ limit: 100 }, controller.signal)
      .then((response) => {
        if (!controller.signal.aborted) {
          setLoadState({ status: 'success', playlists: response.items });
        }
      })
      .catch((error: unknown) => {
        if (controller.signal.aborted) return;
        const apiError = toApiError(error);
        if (apiError.code === 'aborted') return;
        setLoadState({ status: 'error', error: apiError });
      });
    return () => controller.abort();
  }, [open]);

  const handleConfirm = async () => {
    if (!selectedId || trackIds.length === 0) return;
    setBusy(true);
    setActionError(null);
    try {
      const response = await apiClient.addPlaylistTracks(selectedId, { trackIds });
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
      titleId="add-to-playlist-title"
      closeLabel={t('library.cancel')}
      onClose={onClose}
    >
      <div className="modal-header">
        <h2 id="add-to-playlist-title">{t('library.addToPlaylist.title')}</h2>
      </div>
      {actionError && (
        <div className="alert alert-danger" role="alert">
          <strong>{libraryErrorMessage(t, actionError)}</strong>
          <p>{actionError.message}</p>
        </div>
      )}
      {loadState.status === 'loading' && <LibraryLoading />}
      {loadState.status === 'error' && (
        <LibraryError error={loadState.error} />
      )}
      {loadState.status === 'success' && loadState.playlists.length === 0 && (
        <p className="muted">{t('library.addToPlaylist.empty')}</p>
      )}
      {loadState.status === 'success' && loadState.playlists.length > 0 && (
        <div className="form-stack">
          <div className="field">
            <label className="field-label" htmlFor="add-to-playlist-select">
              {t('library.addToPlaylist.selectLabel')}
            </label>
            <select
              id="add-to-playlist-select"
              className="input"
              value={selectedId}
              onChange={(event) => setSelectedId(event.target.value)}
            >
              <option value="">{t('library.addToPlaylist.selectPlaceholder')}</option>
              {loadState.playlists.map((playlist) => (
                <option key={playlist.id} value={playlist.id}>
                  {playlist.name}
                </option>
              ))}
            </select>
          </div>
          <div className="modal-actions">
            <button
              type="button"
              className="button button-primary"
              disabled={!selectedId || busy}
              onClick={() => void handleConfirm()}
            >
              {busy ? t('library.addToPlaylist.adding') : t('library.addToPlaylist.confirm')}
            </button>
            <button type="button" className="button" onClick={onClose} disabled={busy}>
              {t('library.cancel')}
            </button>
          </div>
        </div>
      )}
    </Modal>
  );
}
