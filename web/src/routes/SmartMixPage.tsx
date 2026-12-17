import { Sparkles } from 'lucide-react';
import { useI18n } from '../i18n/I18nProvider';
import { PlaceholderPage } from '../components/PlaceholderPage';

export function SmartMixPage() {
  const { t } = useI18n();
  return (
    <PlaceholderPage
      title={t('smartmix.title')}
      description={t('smartmix.description')}
      placeholder={t('smartmix.placeholder')}
      icon={Sparkles}
    />
  );
}
