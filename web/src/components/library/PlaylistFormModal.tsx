import { useEffect, useRef, useState, type FormEvent } from 'react';
import type { ApiError } from '../../api/types';
import { useI18n } from '../../i18n/I18nProvider';
import { libraryErrorMessage, toApiError, validateCoverUrl } from '../../utils/library';
import { FormField } from '../FormField';
import { Modal } from '../Modal';
import { CoverUrlField } from './CoverUrlField';

export interface PlaylistFormValues {
  name: string;
  description: string;
  coverUrl: string;
  mixEnabled: boolean;
}

interface PlaylistFormModalProps {
  open: boolean;
  mode: 'create' | 'edit';
  initialValues?: PlaylistFormValues;
  onClose: () => void;
  onSubmit: (values: PlaylistFormValues) => Promise<void>;
}

const EMPTY_VALUES: PlaylistFormValues = {
  name: '',
  description: '',
  coverUrl: '',
  mixEnabled: false,
};

export function PlaylistFormModal({
  open,
  mode,
  initialValues,
  onClose,
  onSubmit,
}: PlaylistFormModalProps) {
  const { t } = useI18n();
  const [name, setName] = useState((initialValues ?? EMPTY_VALUES).name);
  const [description, setDescription] = useState((initialValues ?? EMPTY_VALUES).description);
  const [coverUrl, setCoverUrl] = useState((initialValues ?? EMPTY_VALUES).coverUrl);
  const [mixEnabled, setMixEnabled] = useState((initialValues ?? EMPTY_VALUES).mixEnabled);
  const [errors, setErrors] = useState<{ name?: string; coverUrl?: string }>({});
  const [apiError, setApiError] = useState<ApiError | null>(null);
  const [busy, setBusy] = useState(false);
  const nameRef = useRef<HTMLInputElement>(null);
  const titleId = `playlist-form-title-${mode}`;

  useEffect(() => {
    if (!open) return;
    const source = initialValues ?? EMPTY_VALUES;
    setName(source.name);
    setDescription(source.description);
    setCoverUrl(source.coverUrl);
    setMixEnabled(source.mixEnabled);
    setErrors({});
    setApiError(null);
    setBusy(false);
  }, [open, initialValues]);

  const handleSubmit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    const nextErrors: { name?: string; coverUrl?: string } = {};
    if (!name.trim()) nextErrors.name = t('library.playlists.validation.nameRequired');
    const coverResult = validateCoverUrl(coverUrl);
    if (!coverResult.ok) nextErrors.coverUrl = t(coverResult.key);
    setErrors(nextErrors);
    setApiError(null);
    if (nextErrors.name) {
      nameRef.current?.focus();
      return;
    }
    if (!coverResult.ok) return;

    setBusy(true);
    try {
      await onSubmit({
        name: name.trim(),
        description: description.trim(),
        coverUrl: coverResult.value,
        mixEnabled,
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
        <h2 id={titleId}>
          {mode === 'create' ? t('library.playlists.createTitle') : t('library.playlists.editTitle')}
        </h2>
      </div>
      {apiError && (
        <div className="alert alert-danger" role="alert">
          <strong>{libraryErrorMessage(t, apiError)}</strong>
          <p>{apiError.message}</p>
        </div>
      )}
      <form className="form-stack" onSubmit={handleSubmit} noValidate>
        <FormField
          ref={nameRef}
          id="playlist-form-name"
          label={t('library.playlists.nameLabel')}
          value={name}
          onChange={(event) => setName(event.target.value)}
          error={errors.name}
          required
        />
        <div className="field">
          <label className="field-label" htmlFor="playlist-form-description">
            {t('library.playlists.descriptionLabel')}
          </label>
          <textarea
            id="playlist-form-description"
            className="input textarea"
            rows={3}
            value={description}
            onChange={(event) => setDescription(event.target.value)}
          />
        </div>
        <CoverUrlField
          id="playlist-form-cover"
          value={coverUrl}
          onChange={setCoverUrl}
          error={errors.coverUrl}
        />
        <label className="checkbox-field" htmlFor="playlist-form-mix">
          <input
            id="playlist-form-mix"
            type="checkbox"
            checked={mixEnabled}
            onChange={(event) => setMixEnabled(event.target.checked)}
          />
          <span>{t('library.playlists.mixLabel')}</span>
        </label>
        <div className="modal-actions">
          <button type="submit" className="button button-primary" disabled={busy}>
            {busy
              ? t(mode === 'create' ? 'library.playlists.creating' : 'library.playlists.saving')
              : t('library.playlists.save')}
          </button>
          <button type="button" className="button" onClick={onClose} disabled={busy}>
            {t('library.cancel')}
          </button>
        </div>
      </form>
    </Modal>
  );
}
