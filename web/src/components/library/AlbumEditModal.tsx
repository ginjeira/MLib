import { useEffect, useRef, useState, type FormEvent } from 'react';
import type { Album, ApiError } from '../../api/types';
import { useI18n } from '../../i18n/I18nProvider';
import { editableCoverUrl } from '../../utils/artwork';
import { libraryErrorMessage, toApiError, validateCoverUrl } from '../../utils/library';
import { FormField } from '../FormField';
import { Modal } from '../Modal';
import { CoverUrlField } from './CoverUrlField';

export interface AlbumFormValues {
  title: string;
  artist: string;
  year: string;
  genre: string;
  coverUrl: string;
}

interface AlbumEditModalProps {
  open: boolean;
  album: Album;
  onClose: () => void;
  onSubmit: (values: AlbumFormValues) => Promise<void>;
}

export function AlbumEditModal({ open, album, onClose, onSubmit }: AlbumEditModalProps) {
  const { t } = useI18n();
  const [title, setTitle] = useState(album.title);
  const [artist, setArtist] = useState(album.artist);
  const [year, setYear] = useState(album.year);
  const [genre, setGenre] = useState(album.genre);
  const [coverUrl, setCoverUrl] = useState(editableCoverUrl(album.artworkUrl));
  const [errors, setErrors] = useState<{ title?: string; coverUrl?: string }>({});
  const [apiError, setApiError] = useState<ApiError | null>(null);
  const [busy, setBusy] = useState(false);
  const titleRef = useRef<HTMLInputElement>(null);
  const titleId = 'album-edit-title';

  useEffect(() => {
    if (!open) return;
    setTitle(album.title);
    setArtist(album.artist);
    setYear(album.year);
    setGenre(album.genre);
    setCoverUrl(editableCoverUrl(album.artworkUrl));
    setErrors({});
    setApiError(null);
    setBusy(false);
  }, [open, album]);

  const handleSubmit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    const nextErrors: { title?: string; coverUrl?: string } = {};
    if (!title.trim()) nextErrors.title = t('library.album.validation.titleRequired');
    const coverResult = validateCoverUrl(coverUrl);
    if (!coverResult.ok) nextErrors.coverUrl = t(coverResult.key);
    setErrors(nextErrors);
    setApiError(null);
    if (nextErrors.title) {
      titleRef.current?.focus();
      return;
    }
    if (!coverResult.ok) return;

    setBusy(true);
    try {
      await onSubmit({
        title: title.trim(),
        artist: artist.trim(),
        year: year.trim(),
        genre: genre.trim(),
        coverUrl: coverResult.value,
      });
    } catch (error) {
      setApiError(toApiError(error));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Modal
      open={open}
      titleId={titleId}
      closeLabel={t('library.cancel')}
      onClose={onClose}
      className="modal-form"
    >
      <div className="modal-header">
        <h2 id={titleId}>{t('library.album.editTitle')}</h2>
      </div>
      {apiError && (
        <div className="alert alert-danger" role="alert">
          <strong>{libraryErrorMessage(t, apiError)}</strong>
          <p>{apiError.message}</p>
        </div>
      )}
      <form className="form-stack" onSubmit={handleSubmit} noValidate>
        <FormField
          ref={titleRef}
          id="album-form-title"
          label={t('library.album.titleLabel')}
          value={title}
          onChange={(event) => setTitle(event.target.value)}
          error={errors.title}
          required
        />
        <FormField
          id="album-form-artist"
          label={t('library.album.artistLabel')}
          value={artist}
          onChange={(event) => setArtist(event.target.value)}
        />
        <div className="form-grid">
          <FormField
            id="album-form-year"
            label={t('library.album.yearLabel')}
            value={year}
            onChange={(event) => setYear(event.target.value)}
          />
          <FormField
            id="album-form-genre"
            label={t('library.album.genreLabel')}
            value={genre}
            onChange={(event) => setGenre(event.target.value)}
          />
        </div>
        <CoverUrlField
          id="album-form-cover"
          value={coverUrl}
          onChange={setCoverUrl}
          error={errors.coverUrl}
        />
        <div className="modal-actions">
          <button type="submit" className="button button-primary" disabled={busy}>
            {busy ? t('library.album.saving') : t('library.playlists.save')}
          </button>
          <button type="button" className="button" onClick={onClose} disabled={busy}>
            {t('library.cancel')}
          </button>
        </div>
      </form>
    </Modal>
  );
}
