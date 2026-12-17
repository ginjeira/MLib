import { NavLink } from 'react-router-dom';
import { useI18n } from '../i18n/I18nProvider';
import { mobileNavItems } from './navigation';

export function MobileNav() {
  const { t } = useI18n();
  return (
    <nav className="mobile-nav" aria-label={t('nav.mobileLabel')}>
      {mobileNavItems.map(({ to, labelKey, icon: Icon, end }) => (
        <NavLink key={to} to={to} end={end}>
          <Icon size={20} aria-hidden="true" />
          <span>{t(labelKey)}</span>
        </NavLink>
      ))}
    </nav>
  );
}
