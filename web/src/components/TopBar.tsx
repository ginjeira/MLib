import { useState, type FormEvent } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { LogOut, Menu, Search } from 'lucide-react';
import { useAuth } from '../auth/AuthProvider';
import { useI18n } from '../i18n/I18nProvider';
import { roleLabel, setupStateLabel } from '../utils/labels';
import { Brand } from './Brand';
import { LanguageSwitcher } from './LanguageSwitcher';
import { PwaInstallButton } from '../pwa/PwaInstallButton';

interface TopBarProps {
  menuOpen: boolean;
  onOpenMenu: () => void;
}

export function TopBar({ menuOpen, onOpenMenu }: TopBarProps) {
  const { t } = useI18n();
  const navigate = useNavigate();
  const { account, profile, logout } = useAuth();
  const [query, setQuery] = useState('');
  const [loggingOut, setLoggingOut] = useState(false);

  const handleSubmit = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    const trimmed = query.trim();
    navigate(trimmed ? `/search?q=${encodeURIComponent(trimmed)}` : '/search');
  };

  const handleLogout = async () => {
    setLoggingOut(true);
    try {
      await logout();
    } finally {
      setLoggingOut(false);
    }
  };

  return (
    <header className="topbar">
      <button
        type="button"
        className="icon-button topbar-menu"
        aria-label={t('nav.openMenu')}
        aria-expanded={menuOpen}
        aria-controls="mobile-navigation-drawer"
        onClick={onOpenMenu}
      >
        <Menu size={20} aria-hidden="true" />
      </button>
      <div className="topbar-brand">
        <Brand compact />
      </div>
      <form className="search-form" role="search" onSubmit={handleSubmit}>
        <div className="search-field">
          <Search size={18} aria-hidden="true" />
          <label className="visually-hidden" htmlFor="topbar-search">
            {t('topbar.searchLabel')}
          </label>
          <input
            id="topbar-search"
            className="search-input"
            type="search"
            placeholder={t('topbar.searchPlaceholder')}
            value={query}
            onChange={(event) => setQuery(event.target.value)}
            autoComplete="off"
          />
        </div>
        <button type="submit" className="icon-button" aria-label={t('topbar.searchSubmit')}>
          <Search size={18} aria-hidden="true" />
        </button>
      </form>
      <div className="topbar-actions">
        {account && (
          <div className="topbar-account">
            <Link to="/account" className="account-link">
              <span className="account-name">{account.displayName}</span>
              <span className="account-role">{roleLabel(t, account.role)}</span>
            </Link>
            <Link to="/onboarding" className="button topbar-link">
              {t('nav.onboarding')}
              {profile?.setupState && profile.setupState !== 'ready' && (
                <span className="topbar-onboarding-status">
                  {setupStateLabel(t, profile.setupState)}
                </span>
              )}
            </Link>
            {account.role === 'admin' && (
              <Link to="/admin" className="button topbar-link">
                {t('nav.admin')}
              </Link>
            )}
            <button
              type="button"
              className="button"
              aria-label={t('auth.logout')}
              onClick={() => void handleLogout()}
              disabled={loggingOut}
            >
              <LogOut size={18} aria-hidden="true" />
              <span className="button-label">
                {loggingOut ? t('auth.logoutPending') : t('auth.logout')}
              </span>
            </button>
          </div>
        )}
        <LanguageSwitcher compact />
        <PwaInstallButton variant="topbar" />
      </div>
    </header>
  );
}
