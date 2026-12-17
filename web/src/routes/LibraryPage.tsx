import { Library } from 'lucide-react';
import { useI18n } from '../i18n/I18nProvider';
import { PlaceholderPage } from '../components/PlaceholderPage';

export function LibraryPage() {
  const { t } = useI18n();
  return (
    <PlaceholderPage
      title={t('library.title')}
      description={t('library.description')}
      placeholder={t('library.placeholder')}
      icon={Library}
    />
  );
}
