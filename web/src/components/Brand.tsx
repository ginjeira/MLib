import { Link } from 'react-router-dom';
import { useI18n } from '../i18n/I18nProvider';
import { MlibMark } from './MlibMark';

export function Brand({ compact = false }: { compact?: boolean }) {
  const { t } = useI18n();
  return (
    <Link to="/" className="brand">
      <MlibMark size={compact ? 36 : 42} className="brand-mark" />
      <span className="brand-copy">
        <span className="wordmark">{t('app.name')}</span>
        {!compact && <span className="brand-tagline">{t('app.tagline')}</span>}
      </span>
    </Link>
  );
}
