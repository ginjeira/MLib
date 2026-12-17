import { useState, type FormEvent } from 'react';
import { useNavigate } from 'react-router-dom';
import { Menu, Search } from 'lucide-react';
import { useI18n } from '../i18n/I18nProvider';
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
  const [query, setQuery] = useState('');

  const handleSubmit = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    const trimmed = query.trim();
    navigate(trimmed ? `/search?q=${encodeURIComponent(trimmed)}` : '/search');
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
        <LanguageSwitcher compact />
        <PwaInstallButton variant="topbar" />
      </div>
    </header>
  );
}
