import { Radio } from 'lucide-react';
import { useI18n } from '../i18n/I18nProvider';
import { PlaceholderPage } from '../components/PlaceholderPage';

export function RadioPage() {
  const { t } = useI18n();
  return (
    <PlaceholderPage
      title={t('radio.title')}
      description={t('radio.description')}
      placeholder={t('radio.placeholder')}
      icon={Radio}
    />
  );
}
