import { useEffect, useState, type FormEvent } from 'react';
import { Search } from 'lucide-react';
import { useSearchParams } from 'react-router-dom';
import { apiClient } from '../api/client';
import type {
  AlbumSort,
  ArtistSort,
  PlaylistSort,
  SortOrder,
  TrackSort,
} from '../api/types';
import { useApiQuery } from '../hooks/useApiQuery';
import { useI18n } from '../i18n/I18nProvider';
import type { TranslationKey } from '../i18n/translations';
import {
  LIBRARY_TAB_IDS,
  LibraryTabs,
  type LibraryTabId,
} from '../components/library/LibraryTabs';
import { LibraryTracksPanel } from '../components/library/LibraryTracksPanel';
import { LibraryPlaylistsPanel } from '../components/library/LibraryPlaylistsPanel';
import { LibraryAlbumsPanel } from '../components/library/LibraryAlbumsPanel';
import { LibraryArtistsPanel } from '../components/library/LibraryArtistsPanel';
import { LibrarySourcesPanel } from '../components/library/LibrarySourcesPanel';

const SORT_OPTIONS: Record<LibraryTabId, Array<{ value: string; labelKey: TranslationKey }>> = {
  tracks: [
    { value: 'date', labelKey: 'library.sort.date' },
    { value: 'title', labelKey: 'library.sort.title' },
    { value: 'artist', labelKey: 'library.sort.artist' },
    { value: 'album', labelKey: 'library.sort.album' },
    { value: 'duration', labelKey: 'library.sort.duration' },
    { value: 'year', labelKey: 'library.sort.year' },
    { value: 'source', labelKey: 'library.sort.source' },
  ],
  favorites: [
    { value: 'date', labelKey: 'library.sort.date' },
    { value: 'title', labelKey: 'library.sort.title' },
    { value: 'artist', labelKey: 'library.sort.artist' },
    { value: 'album', labelKey: 'library.sort.album' },
    { value: 'duration', labelKey: 'library.sort.duration' },
    { value: 'year', labelKey: 'library.sort.year' },
    { value: 'source', labelKey: 'library.sort.source' },
  ],
  playlists: [
    { value: 'title', labelKey: 'library.sort.title' },
    { value: 'created', labelKey: 'library.sort.created' },
    { value: 'updated', labelKey: 'library.sort.updated' },
    { value: 'tracks', labelKey: 'library.sort.tracks' },
  ],
  albums: [
    { value: 'artist', labelKey: 'library.sort.artist' },
    { value: 'title', labelKey: 'library.sort.title' },
    { value: 'year', labelKey: 'library.sort.year' },
    { value: 'date', labelKey: 'library.sort.date' },
    { value: 'created', labelKey: 'library.sort.created' },
    { value: 'tracks', labelKey: 'library.sort.tracks' },
  ],
  artists: [
    { value: 'name', labelKey: 'library.sort.name' },
    { value: 'tracks', labelKey: 'library.sort.tracks' },
    { value: 'albums', labelKey: 'library.sort.albums' },
  ],
  sources: [],
};

const DEFAULT_SORT: Record<LibraryTabId, { sort: string; order: SortOrder }> = {
  tracks: { sort: 'date', order: 'desc' },
  favorites: { sort: 'date', order: 'desc' },
  playlists: { sort: 'title', order: 'asc' },
  albums: { sort: 'artist', order: 'asc' },
  artists: { sort: 'name', order: 'asc' },
  sources: { sort: '', order: 'asc' },
};

function preferredOrder(tab: LibraryTabId, sort: string): SortOrder {
  if (tab === 'tracks' || tab === 'favorites') return sort === 'date' ? 'desc' : 'asc';
  if (tab === 'playlists') return sort === 'created' || sort === 'updated' ? 'desc' : 'asc';
  if (tab === 'albums') return sort === 'date' || sort === 'created' ? 'desc' : 'asc';
  return 'asc';
}

function parseTab(value: string | null): LibraryTabId {
  return LIBRARY_TAB_IDS.includes(value as LibraryTabId) ? (value as LibraryTabId) : 'tracks';
}

function parseOffset(value: string | null): number {
  if (!value) return 0;
  const parsed = Number(value);
  if (!Number.isFinite(parsed) || parsed < 0) return 0;
  return Math.floor(parsed);
}

export function LibraryPage() {
  const { t } = useI18n();
  const [searchParams, setSearchParams] = useSearchParams();
  const tab = parseTab(searchParams.get('tab'));
  const q = searchParams.get('q')?.trim() ?? '';
  const offset = parseOffset(searchParams.get('offset'));
  const source = searchParams.get('source') ?? '';
  const offline = searchParams.get('offline') === 'true';
  const favoriteFilter = searchParams.get('favorite') === 'true';

  const configuredSort = searchParams.get('sort');
  const sortOptions = SORT_OPTIONS[tab];
  const sort = sortOptions.some((option) => option.value === configuredSort)
    ? (configuredSort as string)
    : DEFAULT_SORT[tab].sort;
  const rawOrder = searchParams.get('order');
  const order: SortOrder =
    rawOrder === 'asc' || rawOrder === 'desc' ? rawOrder : DEFAULT_SORT[tab].order;

  const [searchInput, setSearchInput] = useState(q);

  useEffect(() => {
    setSearchInput((previous) => (previous.trim() === q ? previous : q));
  }, [q]);

  useEffect(() => {
    const timer = globalThis.setTimeout(() => {
      const trimmed = searchInput.trim();
      if (trimmed === q) return;
      const next = new URLSearchParams(searchParams);
      if (trimmed.length > 0) next.set('q', trimmed);
      else next.delete('q');
      next.delete('offset');
      setSearchParams(next, { replace: true });
    }, 300);
    return () => globalThis.clearTimeout(timer);
  }, [searchInput, q, searchParams, setSearchParams]);

  const needsSources = tab === 'tracks' || tab === 'favorites' || tab === 'sources';
  const sourcesQuery = useApiQuery(
    (signal) =>
      needsSources
        ? apiClient.getLibrarySources(signal)
        : Promise.resolve({ items: [], total: 0 }),
    [needsSources],
  );

  const updateParams = (updates: Record<string, string | null>, options: { replace?: boolean } = {}) => {
    const next = new URLSearchParams(searchParams);
    for (const [key, value] of Object.entries(updates)) {
      if (value === null || value.length === 0) next.delete(key);
      else next.set(key, value);
    }
    setSearchParams(next, { replace: options.replace ?? false });
  };

  const handleTabChange = (nextTab: LibraryTabId) => {
    updateParams({
      tab: nextTab,
      sort: null,
      order: null,
      offset: null,
      source: null,
      offline: null,
      favorite: null,
    });
  };

  const handleSearchSubmit = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    const trimmed = searchInput.trim();
    updateParams({ q: trimmed.length > 0 ? trimmed : null, offset: null });
  };

  const handleSortChange = (nextSort: string) => {
    updateParams({
      sort: nextSort,
      order: preferredOrder(tab, nextSort),
      offset: null,
    });
  };

  const handleOrderChange = (nextOrder: SortOrder) => {
    updateParams({ order: nextOrder, offset: null });
  };

  const handleOffsetChange = (nextOffset: number) => {
    updateParams({ offset: nextOffset > 0 ? String(nextOffset) : null });
  };

  const hasSort = tab !== 'sources';
  const hasSearch = tab !== 'sources';
  const showTrackFilters = tab === 'tracks' || tab === 'favorites';
  const sources = sourcesQuery.state.status === 'success' ? sourcesQuery.state.data.items : [];

  return (
    <section className="page">
      <header className="page-header">
        <p className="eyebrow">{t('home.eyebrow')}</p>
        <h1>{t('library.title')}</h1>
        <p className="lede">{t('library.description')}</p>
      </header>

      <LibraryTabs active={tab} onChange={handleTabChange} />

      {(hasSearch || hasSort || showTrackFilters) && (
        <div className="library-toolbar card">
          {hasSearch && (
            <form className="library-search" role="search" onSubmit={handleSearchSubmit}>
              <div className="field">
                <label className="field-label" htmlFor="library-search">
                  {t('library.searchLabel')}
                </label>
                <div className="library-search-row">
                  <input
                    id="library-search"
                    className="input"
                    type="search"
                    placeholder={t('library.searchPlaceholder')}
                    value={searchInput}
                    onChange={(event) => setSearchInput(event.target.value)}
                  />
                  <button type="submit" className="button button-primary">
                    <Search size={18} aria-hidden="true" />
                    {t('library.searchSubmit')}
                  </button>
                </div>
              </div>
            </form>
          )}
          {hasSort && (
            <div className="toolbar-field">
              <label className="field-label" htmlFor="library-sort">
                {t('library.sortLabel')}
              </label>
              <select
                id="library-sort"
                className="input"
                value={sort}
                onChange={(event) => handleSortChange(event.target.value)}
              >
                {sortOptions.map((option) => (
                  <option key={option.value} value={option.value}>
                    {t(option.labelKey)}
                  </option>
                ))}
              </select>
            </div>
          )}
          {hasSort && (
            <div className="toolbar-field">
              <label className="field-label" htmlFor="library-order">
                {t('library.orderLabel')}
              </label>
              <select
                id="library-order"
                className="input"
                value={order}
                onChange={(event) => handleOrderChange(event.target.value as SortOrder)}
              >
                <option value="asc">{t('library.order.asc')}</option>
                <option value="desc">{t('library.order.desc')}</option>
              </select>
            </div>
          )}
          {showTrackFilters && (
            <div className="toolbar-field">
              <label className="field-label" htmlFor="library-source-filter">
                {t('library.filter.source')}
              </label>
              <select
                id="library-source-filter"
                className="input"
                value={source}
                onChange={(event) =>
                  updateParams({ source: event.target.value || null, offset: null })
                }
              >
                <option value="">{t('library.filter.allSources')}</option>
                {sources.map((item) => (
                  <option key={item.id} value={item.id}>
                    {item.title}
                  </option>
                ))}
              </select>
            </div>
          )}
          {showTrackFilters && (
            <div className="toolbar-checks">
              <label className="checkbox-field" htmlFor="library-filter-offline">
                <input
                  id="library-filter-offline"
                  type="checkbox"
                  checked={offline}
                  onChange={(event) =>
                    updateParams({
                      offline: event.target.checked ? 'true' : null,
                      offset: null,
                    })
                  }
                />
                <span>{t('library.filter.offlineOnly')}</span>
              </label>
              {tab === 'tracks' && (
                <label className="checkbox-field" htmlFor="library-filter-favorite">
                  <input
                    id="library-filter-favorite"
                    type="checkbox"
                    checked={favoriteFilter}
                    onChange={(event) =>
                      updateParams({
                        favorite: event.target.checked ? 'true' : null,
                        offset: null,
                      })
                    }
                  />
                  <span>{t('library.filter.favoriteOnly')}</span>
                </label>
              )}
            </div>
          )}
        </div>
      )}

      <div
        role="tabpanel"
        id={`library-panel-${tab}`}
        aria-labelledby={`library-tab-${tab}`}
        className="stack"
      >
        {(tab === 'tracks' || tab === 'favorites') && (
          <LibraryTracksPanel
            mode={tab}
            q={q}
            sort={sort as TrackSort}
            order={order}
            offset={offset}
            source={source}
            offline={offline}
            favoriteFilter={favoriteFilter}
            onOffsetChange={handleOffsetChange}
          />
        )}
        {tab === 'playlists' && (
          <LibraryPlaylistsPanel
            q={q}
            sort={sort as PlaylistSort}
            order={order}
            offset={offset}
            onOffsetChange={handleOffsetChange}
          />
        )}
        {tab === 'albums' && (
          <LibraryAlbumsPanel
            q={q}
            sort={sort as AlbumSort}
            order={order}
            offset={offset}
            onOffsetChange={handleOffsetChange}
          />
        )}
        {tab === 'artists' && (
          <LibraryArtistsPanel
            q={q}
            sort={sort as ArtistSort}
            order={order}
            offset={offset}
            onOffsetChange={handleOffsetChange}
          />
        )}
        {tab === 'sources' && (
          <LibrarySourcesPanel state={sourcesQuery.state} onRetry={sourcesQuery.reload} />
        )}
      </div>
    </section>
  );
}
