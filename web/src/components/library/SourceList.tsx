import { Link } from 'react-router-dom';
import type { LibrarySource } from '../../api/types';
import { useI18n } from '../../i18n/I18nProvider';

export function SourceList({ sources }: { sources: LibrarySource[] }) {
  const { t } = useI18n();
  return (
    <div className="stack">
      <ul className="source-list" aria-label={t('library.source.listLabel')}>
        {sources.map((source) => (
          <li key={source.id} className="source-item">
            <div className="source-main">
              <strong>{source.title}</strong>
              <div className="badge-row">
                <span className="pill">
                  {source.kind === 'profile'
                    ? t('library.source.kind.profile')
                    : t('library.source.kind.chat')}
                </span>
                {source.indexed ? (
                  <span className="badge badge-success">{t('library.source.indexed')}</span>
                ) : (
                  <span className="badge">{t('library.source.notIndexed')}</span>
                )}
                {source.indexed && (
                  <span className="pill">
                    {source.fullyIndexed
                      ? t('library.source.fullyIndexed')
                      : t('library.source.partiallyIndexed')}
                  </span>
                )}
              </div>
            </div>
            <span className="pill">{t('library.card.tracks', { count: source.trackCount })}</span>
          </li>
        ))}
      </ul>
      <div>
        <Link to="/onboarding" className="button">
          {t('library.source.reconfigure')}
        </Link>
      </div>
    </div>
  );
}
