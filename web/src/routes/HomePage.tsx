import { Link } from 'react-router-dom';
import { Languages, Server, Smartphone } from 'lucide-react';
import { useI18n } from '../i18n/I18nProvider';
import { MlibMark } from '../components/MlibMark';

export function HomePage() {
  const { t } = useI18n();
  return (
    <section className="page">
      <div className="hero">
        <div className="hero-content">
          <p className="eyebrow">{t('home.eyebrow')}</p>
          <h1>{t('home.title')}</h1>
          <p className="lede">{t('home.description')}</p>
          <div className="actions">
            <Link to="/settings" className="button button-primary">
              {t('home.ctaSettings')}
            </Link>
            <Link to="/library" className="button">
              {t('nav.library')}
            </Link>
          </div>
        </div>
        <div className="hero-mark" aria-hidden="true">
          <MlibMark size={270} />
        </div>
      </div>

      <div className="feature-grid">
        <article className="card feature-card">
          <span className="feature-icon">
            <Smartphone size={24} aria-hidden="true" />
          </span>
          <h2>{t('home.featureShellTitle')}</h2>
          <p>{t('home.featureShellBody')}</p>
        </article>
        <article className="card feature-card">
          <span className="feature-icon">
            <Languages size={24} aria-hidden="true" />
          </span>
          <h2>{t('home.featureI18nTitle')}</h2>
          <p>{t('home.featureI18nBody')}</p>
        </article>
        <article className="card feature-card">
          <span className="feature-icon">
            <Server size={24} aria-hidden="true" />
          </span>
          <h2>{t('home.featureServerTitle')}</h2>
          <p>{t('home.featureServerBody')}</p>
        </article>
      </div>

      <section className="card">
        <div className="card-header">
          <h2>{t('home.nextTitle')}</h2>
          <p>{t('home.nextBody')}</p>
        </div>
        <div className="pill-list">
          <span className="pill">{t('nav.library')}</span>
          <span className="pill">{t('nav.search')}</span>
          <span className="pill">{t('nav.smartmix')}</span>
          <span className="pill">{t('nav.settings')}</span>
        </div>
      </section>
    </section>
  );
}
