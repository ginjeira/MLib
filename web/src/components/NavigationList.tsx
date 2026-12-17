import { NavLink } from 'react-router-dom';
import { useI18n } from '../i18n/I18nProvider';
import { navItems } from './navigation';

export function NavigationList({ onNavigate }: { onNavigate?: () => void }) {
  const { t } = useI18n();
  return (
    <ul className="nav-list">
      {navItems.map(({ to, labelKey, icon: Icon, end }) => (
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
