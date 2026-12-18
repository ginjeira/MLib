import { RefreshCw } from 'lucide-react';
import type { ApiError } from '../../api/types';
import { useI18n } from '../../i18n/I18nProvider';
import type { TranslationKey } from '../../i18n/translations';
import { libraryErrorKey } from '../../utils/library';

export function LibraryLoading({ labelKey = 'library.loading' }: { labelKey?: TranslationKey }) {
  const { t } = useI18n();
  return (
    <div className="spinner-row" role="status">
      <span className="spinner" aria-hidden="true" />
      <span>{t(labelKey)}</span>
    </div>
  );
}

export function LibraryError({
  error,
  onRetry,
  titleKey,
}: {
  error: ApiError;
  onRetry?: () => void;
  titleKey?: TranslationKey;
}) {
  const { t } = useI18n();
  const key = titleKey ?? libraryErrorKey(error);
  return (
    <div className="alert alert-danger" role="alert">
      <strong>{t(key)}</strong>
      {error.message && error.message !== t(key) && <p>{error.message}</p>}
      <p className="error-code">
        {t('settings.errorCode')}: {error.code}
      </p>
      {onRetry && (
        <div className="actions">
          <button type="button" className="button" onClick={onRetry}>
            <RefreshCw size={18} aria-hidden="true" />
            {t('library.retry')}
          </button>
        </div>
      )}
    </div>
  );
}

export function EmptyState({
  titleKey,
  body,
  bodyKey,
}: {
  titleKey: TranslationKey;
  body?: string;
  bodyKey?: TranslationKey;
}) {
  const { t } = useI18n();
  return (
    <div className="empty-state">
      <p className="empty-state-title">{t(titleKey)}</p>
      {(body || bodyKey) && <p className="muted">{body ?? t(bodyKey as TranslationKey)}</p>}
    </div>
  );
}
