import { useRef, type KeyboardEvent } from 'react';
import { useI18n } from '../../i18n/I18nProvider';
import type { TranslationKey } from '../../i18n/translations';

export type LibraryTabId =
  | 'tracks'
  | 'favorites'
  | 'playlists'
  | 'albums'
  | 'artists'
  | 'sources';

export const LIBRARY_TABS: Array<{ id: LibraryTabId; labelKey: TranslationKey }> = [
  { id: 'tracks', labelKey: 'library.tab.tracks' },
  { id: 'favorites', labelKey: 'library.tab.favorites' },
  { id: 'playlists', labelKey: 'library.tab.playlists' },
  { id: 'albums', labelKey: 'library.tab.albums' },
  { id: 'artists', labelKey: 'library.tab.artists' },
  { id: 'sources', labelKey: 'library.tab.sources' },
];

export const LIBRARY_TAB_IDS = LIBRARY_TABS.map((tab) => tab.id);

interface LibraryTabsProps {
  active: LibraryTabId;
  onChange: (tab: LibraryTabId) => void;
}

export function LibraryTabs({ active, onChange }: LibraryTabsProps) {
  const { t } = useI18n();
  const refs = useRef<Array<HTMLButtonElement | null>>([]);

  const focusTab = (index: number) => {
    const nextIndex = (index + LIBRARY_TABS.length) % LIBRARY_TABS.length;
    const next = LIBRARY_TABS[nextIndex];
    if (!next) return;
    onChange(next.id);
    refs.current[nextIndex]?.focus();
  };

  const handleKeyDown = (event: KeyboardEvent<HTMLButtonElement>, index: number) => {
    if (event.key === 'ArrowRight') {
      event.preventDefault();
      focusTab(index + 1);
    } else if (event.key === 'ArrowLeft') {
      event.preventDefault();
      focusTab(index - 1);
    } else if (event.key === 'Home') {
      event.preventDefault();
      focusTab(0);
    } else if (event.key === 'End') {
      event.preventDefault();
      focusTab(LIBRARY_TABS.length - 1);
    }
  };

  return (
    <div className="library-tabs" role="tablist" aria-label={t('library.tabsLabel')}>
      {LIBRARY_TABS.map((tab, index) => {
        const selected = tab.id === active;
        return (
          <button
            key={tab.id}
            ref={(element) => {
              refs.current[index] = element;
            }}
            type="button"
            role="tab"
            id={`library-tab-${tab.id}`}
            aria-selected={selected}
            aria-controls={`library-panel-${tab.id}`}
            tabIndex={selected ? 0 : -1}
            className="library-tab"
            onClick={() => onChange(tab.id)}
            onKeyDown={(event) => handleKeyDown(event, index)}
          >
            {t(tab.labelKey)}
          </button>
        );
      })}
    </div>
  );
}
