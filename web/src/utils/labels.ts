import type { TranslationKey } from '../i18n/translations';

type Translate = (key: TranslationKey, params?: Record<string, string | number>) => string;

const SETUP_STATE_KEYS: Record<string, TranslationKey> = {
  pending_telegram: 'onboarding.state.pending_telegram',
  pending_destination: 'onboarding.state.pending_destination',
  pending_sources: 'onboarding.state.pending_sources',
  ready: 'onboarding.state.ready',
};

export function roleLabel(t: Translate, role: string): string {
  if (role === 'admin') return t('auth.role.admin');
  if (role === 'listener') return t('auth.role.listener');
  return role;
}

export function setupStateLabel(t: Translate, state: string | undefined): string {
  if (!state) return t('admin.noValue');
  const key = SETUP_STATE_KEYS[state];
  return key ? t(key) : state;
}

export function formatDateTime(value: string, locale: string): string {
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return value;
  try {
    return new Intl.DateTimeFormat(locale, { dateStyle: 'medium', timeStyle: 'short' }).format(date);
  } catch {
    return value;
  }
}
