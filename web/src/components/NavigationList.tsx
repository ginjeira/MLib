import { NavLink } from 'react-router-dom';
import { useAuth } from '../auth/AuthProvider';
import { useI18n } from '../i18n/I18nProvider';
import { adminNavItem, navItems } from './navigation';

export function NavigationList({ onNavigate }: { onNavigate?: () => void }) {
  const { t } = useI18n();
  const { account } = useAuth();
  const items =
    account?.role === 'admin' ? [...navItems, adminNavItem] : navItems;

  return (
    <ul className="nav-list">
      {items.map(({ to, labelKey, icon: Icon, end }) => (
        <li key={to}>
          <NavLink to={to} end={end} className="nav-link" onClick={onNavigate}>
            <Icon size={20} aria-hidden="true" />
            <span>{t(labelKey)}</span>
          </NavLink>
        </li>
      ))}
    </ul>
  );
}
