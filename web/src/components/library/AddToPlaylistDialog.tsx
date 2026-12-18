import { useEffect, useRef, useState, type FormEvent } from 'react';
import { apiClient } from '../../api/client';
import type { ApiError, Playlist } from '../../api/types';
import { useI18n } from '../../i18n/I18nProvider';
import { libraryErrorMessage, toApiError } from '../../utils/library';
import { FormField } from '../FormField';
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

type DialogMode = 'existing' | 'create';

const MAX_PLAYLIST_NAME = 80;
const MAX_PLAYLIST_DESCRIPTION = 512;

export function AddToPlaylistDialog({
  open,
  trackIds,
  onClose,
  onAdded,
}: AddToPlaylistDialogProps) {
  const { t } = useI18n();
  const [loadState, setLoadState] = useState<LoadState>({ status: 'loading' });
  const [mode, setMode] = useState<DialogMode>('existing');
  const [selectedId, setSelectedId] = useState('');
  const [name, setName] = useState('');
  const [description, setDescription] = useState('');
  const [mixEnabled, setMixEnabled] = useState(false);
  const [nameError, setNameError] = useState('');
  const [actionError, setActionError] = useState<ApiError | null>(null);
  const [busy, setBusy] = useState(false);
  const nameRef = useRef<HTMLInputElement>(null);

  useEffect(() => {
    if (!open) return;
    const controller = new AbortController();
    setLoadState({ status: 'loading' });
    setMode('existing');
    setSelectedId('');
    setName('');
    setDescription('');
    setMixEnabled(false);
    setNameError('');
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

  const handleCreate = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (trackIds.length === 0) return;
    const trimmedName = name.trim();
    if (!trimmedName) {
      setNameError(t('library.playlists.validation.nameRequired'));
      setActionError(null);
      nameRef.current?.focus();
      return;
    }
    if (trimmedName.length > MAX_PLAYLIST_NAME) {
      setNameError(t('library.playlists.validation.nameTooLong'));
      setActionError(null);
      nameRef.current?.focus();
      return;
    }
    setNameError('');
    setActionError(null);
    setBusy(true);
    try {
      const trimmedDescription = description.trim();
      const response = await apiClient.createPlaylist({
        name: trimmedName,
        ...(trimmedDescription ? { description: trimmedDescription } : {}),
        ...(mixEnabled ? { mixEnabled } : {}),
        trackIds,
      });
      onAdded?.(response.playlist);
      onClose();
    } catch (error) {
      setActionError(toApiError(error));
    } finally {
      setBusy(false);
    }
  };

  const openCreateMode = () => {
    setMode('create');
    setNameError('');
    setActionError(null);
  };

  const backToExistingMode = () => {
    setMode('existing');
    setNameError('');
    setActionError(null);
  };

  return (
    <Modal
      open={open}
      titleId="add-to-playlist-title"
      closeLabel={t('library.cancel')}
      onClose={onClose}
    >
      <div className="modal-header">
        <h2 id="add-to-playlist-title">
          {mode === 'create'
            ? t('library.addToPlaylist.createTitle')
            : t('library.addToPlaylist.title')}
        </h2>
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
      {loadState.status === 'success' && mode === 'existing' && loadState.playlists.length === 0 && (
        <div className="form-stack">
          <p className="muted">{t('library.addToPlaylist.empty')}</p>
          <p className="muted">{t('library.addToPlaylist.emptyCreateHint')}</p>
          <div className="modal-actions">
            <button
              type="button"
              className="button button-primary"
              disabled={busy}
              onClick={openCreateMode}
            >
              {t('library.addToPlaylist.createNew')}
            </button>
            <button type="button" className="button" onClick={onClose} disabled={busy}>
              {t('library.cancel')}
            </button>
          </div>
        </div>
      )}
      {loadState.status === 'success' && mode === 'existing' && loadState.playlists.length > 0 && (
        <div className="form-stack">
          <div className="field">
            <label className="field-label" htmlFor="add-to-playlist-select">
              {t('library.addToPlaylist.selectLabel')}
            </label>
            <select
              id="add-to-playlist-select"
              className="input"
              value={selectedId}
              onChange={(event) => {
                setSelectedId(event.target.value);
                setActionError(null);
              }}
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
              disabled={!selectedId || busy || trackIds.length === 0}
              onClick={() => void handleConfirm()}
            >
              {busy ? t('library.addToPlaylist.adding') : t('library.addToPlaylist.confirm')}
            </button>
            <button
              type="button"
              className="button"
              onClick={openCreateMode}
              disabled={busy}
            >
              {t('library.addToPlaylist.createNew')}
            </button>
            <button type="button" className="button" onClick={onClose} disabled={busy}>
              {t('library.cancel')}
            </button>
          </div>
        </div>
      )}
      {loadState.status === 'success' && mode === 'create' && (
        <form className="form-stack" onSubmit={handleCreate} noValidate>
          <FormField
            ref={nameRef}
            id="add-to-playlist-new-name"
            label={t('library.addToPlaylist.newNameLabel')}
            value={name}
            maxLength={MAX_PLAYLIST_NAME}
            disabled={busy}
            required
            error={nameError}
            onChange={(event) => {
              setName(event.target.value);
              setNameError('');
              setActionError(null);
            }}
          />
          <div className="field">
            <label className="field-label" htmlFor="add-to-playlist-new-description">
              {t('library.playlists.descriptionLabel')}
            </label>
            <textarea
              id="add-to-playlist-new-description"
              className="input textarea"
              rows={3}
              maxLength={MAX_PLAYLIST_DESCRIPTION}
              value={description}
              disabled={busy}
              onChange={(event) => {
                setDescription(event.target.value);
                setActionError(null);
              }}
            />
          </div>
          <label className="checkbox-field" htmlFor="add-to-playlist-new-mix">
            <input
              id="add-to-playlist-new-mix"
              type="checkbox"
              checked={mixEnabled}
              disabled={busy}
              onChange={(event) => {
                setMixEnabled(event.target.checked);
                setActionError(null);
              }}
            />
            <span>{t('library.playlists.mixLabel')}</span>
          </label>
          <div className="modal-actions">
            <button
              type="submit"
              className="button button-primary"
              disabled={busy || trackIds.length === 0}
            >
              {busy
                ? t('library.playlists.creating')
                : t('library.addToPlaylist.createAndAdd')}
            </button>
            <button
              type="button"
              className="button"
              onClick={backToExistingMode}
              disabled={busy}
            >
              {t('library.addToPlaylist.back')}
            </button>
            <button type="button" className="button" onClick={onClose} disabled={busy}>
              {t('library.cancel')}
            </button>
          </div>
        </form>
      )}
    </Modal>
  );
}
