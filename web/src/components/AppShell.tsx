import { useEffect, useState } from 'react';
import { Outlet, useLocation } from 'react-router-dom';
import { X } from 'lucide-react';
import { useI18n } from '../i18n/I18nProvider';
import { Brand } from './Brand';
import { MobileNav } from './MobileNav';
import { NavigationList } from './NavigationList';
import { TopBar } from './TopBar';
import { MiniPlayer } from '../audio/MiniPlayer';

export function AppShell() {
  const { t } = useI18n();
  const [menuOpen, setMenuOpen] = useState(false);
  const location = useLocation();

  useEffect(() => {
    setMenuOpen(false);
  }, [location.pathname]);

  useEffect(() => {
    if (!menuOpen) return;
    const handleKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape') setMenuOpen(false);
    };
    document.addEventListener('keydown', handleKey);
    return () => document.removeEventListener('keydown', handleKey);
  }, [menuOpen]);

  return (
    <>
      <a className="skip-link" href="#main-content">
        {t('app.skipToContent')}
      </a>
      <div className="app-shell">
        <aside className="sidebar">
          <Brand />
          <nav aria-label={t('nav.label')}>
            <p className="nav-section-title">{t('nav.allSections')}</p>
            <NavigationList />
          </nav>
          <div className="sidebar-footer">
            <strong>{t('app.name')}</strong>
            <p>{t('footer.version')}</p>
          </div>
        </aside>
        <div className="shell-column">
          <TopBar menuOpen={menuOpen} onOpenMenu={() => setMenuOpen(true)} />
          <main id="main-content" className="main-content" tabIndex={-1}>
            <Outlet />
          </main>
          <MiniPlayer />
          <MobileNav />
        </div>
      </div>
      {menuOpen && (
        <div
          id="mobile-navigation-drawer"
          className="mobile-drawer"
          role="dialog"
          aria-modal="true"
          aria-label={t('nav.allSections')}
        >
          <button
            type="button"
            className="mobile-drawer-backdrop"
            aria-label={t('nav.closeMenu')}
            onClick={() => setMenuOpen(false)}
          />
          <div className="mobile-drawer-panel">
            <div className="mobile-drawer-header">
              <Brand compact />
              <button
                type="button"
                className="icon-button"
                aria-label={t('nav.closeMenu')}
                onClick={() => setMenuOpen(false)}
              >
                <X size={20} aria-hidden="true" />
              </button>
            </div>
            <nav aria-label={t('nav.allSections')}>
              <p className="nav-section-title">{t('nav.allSections')}</p>
              <NavigationList onNavigate={() => setMenuOpen(false)} />
            </nav>
          </div>
        </div>
      )}
    </>
  );
}
