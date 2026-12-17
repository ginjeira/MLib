import { useSearchParams } from 'react-router-dom';
import { Search } from 'lucide-react';
import { useI18n } from '../i18n/I18nProvider';
import { PlaceholderPage } from '../components/PlaceholderPage';

export function SearchPage() {
  const { t } = useI18n();
  const [searchParams] = useSearchParams();
  const query = searchParams.get('q')?.trim() ?? '';

  return (
    <PlaceholderPage
      title={t('search.title')}
      description={t('search.description')}
      placeholder={t('search.placeholder')}
      icon={Search}
    >
      {query.length > 0 && (
        <p>
          <strong>{t('search.queryLabel')}:</strong> {query}
        </p>
      )}
    </PlaceholderPage>
  );
}
