import { Podcast } from 'lucide-react';
import { useI18n } from '../i18n/I18nProvider';
import { PlaceholderPage } from '../components/PlaceholderPage';

export function PodcastsPage() {
  const { t } = useI18n();
  return (
    <PlaceholderPage
      title={t('podcasts.title')}
      description={t('podcasts.description')}
      placeholder={t('podcasts.placeholder')}
      icon={Podcast}
    />
  );
}
