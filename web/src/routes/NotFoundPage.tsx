import { Link } from 'react-router-dom';
import { ArrowLeft, CircleAlert } from 'lucide-react';
import { useI18n } from '../i18n/I18nProvider';

export function NotFoundPage() {
  const { t } = useI18n();
  return (
    <section className="page">
      <div className="placeholder">
        <p className="eyebrow">{t('notFound.eyebrow')}</p>
        <div className="placeholder-header">
          <span className="feature-icon">
            <CircleAlert size={24} aria-hidden="true" />
          </span>
          <span className="badge">{t('placeholder.badge')}</span>
        </div>
        <h1>{t('notFound.title')}</h1>
        <p>{t('notFound.description')}</p>
        <div className="actions">
          <Link to="/" className="button button-primary">
            <ArrowLeft size={18} aria-hidden="true" />
            {t('notFound.backHome')}
          </Link>
        </div>
      </div>
    </section>
  );
}
