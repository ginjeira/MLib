import { useState, type ChangeEvent } from 'react';
import { useI18n } from '../../i18n/I18nProvider';
import type { TranslationKey } from '../../i18n/translations';
import { fileToCoverDataUrl } from '../../utils/library';
import { artworkUrl } from '../../utils/artwork';
import { Artwork } from './Artwork';

interface CoverUrlFieldProps {
  id: string;
  value: string;
  onChange: (value: string) => void;
  error?: string;
}

export function CoverUrlField({ id, value, onChange, error }: CoverUrlFieldProps) {
  const { t } = useI18n();
  const [localError, setLocalError] = useState<TranslationKey | null>(null);
  const [uploading, setUploading] = useState(false);
  const displayError = error ?? (localError ? t(localError) : undefined);
  const preview = artworkUrl(value);

  const handleFile = async (event: ChangeEvent<HTMLInputElement>) => {
    const file = event.target.files?.[0];
    if (!file) return;
    setUploading(true);
    setLocalError(null);
    try {
      const result = await fileToCoverDataUrl(file);
      if (result.ok) {
        onChange(result.value);
      } else {
        setLocalError(result.key);
      }
    } finally {
      setUploading(false);
      event.target.value = '';
    }
  };

  return (
    <div className="field">
      <label className="field-label" htmlFor={id}>
        {t('library.cover.label')}
      </label>
      <input
        id={id}
        className="input"
        type="text"
        inputMode="url"
        value={value}
        aria-invalid={displayError ? true : undefined}
        aria-describedby={displayError ? `${id}-error` : `${id}-hint`}
        onChange={(event) => {
          setLocalError(null);
          onChange(event.target.value);
        }}
      />
      <p id={`${id}-hint`} className="field-hint">
        {t('library.cover.hint')}
      </p>
      {displayError && (
        <p id={`${id}-error`} className="field-error" aria-live="polite">
          {displayError}
        </p>
      )}
      <div className="cover-upload">
        <label className="field-label" htmlFor={`${id}-file`}>
          {t('library.cover.upload')}
        </label>
        <input
          id={`${id}-file`}
          className="input"
          type="file"
          accept="image/*"
          disabled={uploading}
          onChange={(event) => void handleFile(event)}
        />
      </div>
      {preview && (
        <Artwork src={preview} alt={t('library.cover.previewAlt')} size="lg" />
      )}
    </div>
  );
}
