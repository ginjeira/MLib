import { Link } from 'react-router-dom';
import { ShieldAlert } from 'lucide-react';
import { useI18n } from '../i18n/I18nProvider';

export function ForbiddenPage() {
  const { t } = useI18n();
  return (
    <section className="page">
      <div className="placeholder">
        <div className="placeholder-header">
          <span className="badge badge-danger">
            <ShieldAlert size={16} aria-hidden="true" />
            {t('forbidden.eyebrow')}
          </span>
        </div>
        <h1>{t('forbidden.title')}</h1>
        <p>{t('forbidden.description')}</p>
        <div className="actions">
          <Link to="/" className="button button-primary">
            {t('forbidden.backHome')}
          </Link>
        </div>
      </div>
    </section>
  );
}
