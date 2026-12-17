import { SUPPORTED_LOCALES, type Locale } from '../i18n/translations';
import { useI18n } from '../i18n/I18nProvider';

function localeName(locale: Locale, t: ReturnType<typeof useI18n>['t']): string {
  return locale === 'pt-PT' ? t('language.pt') : t('language.en');
}

function localeShort(locale: Locale, t: ReturnType<typeof useI18n>['t']): string {
  return locale === 'pt-PT' ? t('language.shortPt') : t('language.shortEn');
}

export function LanguageSwitcher({ compact = false }: { compact?: boolean }) {
  const { locale, setLocale, t } = useI18n();
  return (
    <div className="segmented" role="group" aria-label={t('language.label')}>
      {SUPPORTED_LOCALES.map((option) => (
        <button
          key={option}
          type="button"
          aria-pressed={locale === option}
          aria-label={localeName(option, t)}
          title={localeName(option, t)}
          onClick={() => setLocale(option)}
        >
          {compact ? localeShort(option, t) : localeName(option, t)}
        </button>
      ))}
    </div>
  );
}
