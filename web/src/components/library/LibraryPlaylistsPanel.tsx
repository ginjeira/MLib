import { useState } from 'react';
import { Plus } from 'lucide-react';
import { apiClient } from '../../api/client';
import type { PlaylistSort, SortOrder } from '../../api/types';
import { useApiQuery } from '../../hooks/useApiQuery';
import { useI18n } from '../../i18n/I18nProvider';
import { PlaylistCard } from './PlaylistCard';
import { PlaylistFormModal, type PlaylistFormValues } from './PlaylistFormModal';
import { Pagination } from './Pagination';
import { EmptyState, LibraryError, LibraryLoading } from './States';

interface LibraryPlaylistsPanelProps {
  q: string;
  sort: PlaylistSort;
  order: SortOrder;
  offset: number;
  onOffsetChange: (offset: number) => void;
}

const PAGE_SIZE = 20;

export function LibraryPlaylistsPanel({
  q,
  sort,
  order,
  offset,
  onOffsetChange,
}: LibraryPlaylistsPanelProps) {
  const { t } = useI18n();
  const { state, reload } = useApiQuery(
    (signal) =>
      apiClient.getLibraryPlaylists(
        {
          limit: PAGE_SIZE,
          offset,
          sort,
          order,
          q: q || undefined,
        },
        signal,
      ),
    [offset, sort, order, q],
  );
  const [creating, setCreating] = useState(false);
  const [announcement, setAnnouncement] = useState('');

  const handleCreate = async (values: PlaylistFormValues) => {
    await apiClient.createPlaylist({
      name: values.name,
      description: values.description || undefined,
      coverUrl: values.coverUrl || undefined,
      mixEnabled: values.mixEnabled,
    });
    setCreating(false);
    setAnnouncement(t('library.playlists.createSuccess'));
    reload();
  };

  return (
    <div className="stack">
      <div className="actions">
        <button type="button" className="button button-primary" onClick={() => setCreating(true)}>
          <Plus size={18} aria-hidden="true" />
          {t('library.playlists.create')}
        </button>
      </div>
      {announcement && (
        <p className="alert alert-success" role="status">
          {announcement}
        </p>
      )}
      {state.status === 'loading' && <LibraryLoading />}
      {state.status === 'error' && <LibraryError error={state.error} onRetry={reload} />}
      {state.status === 'success' && state.data.items.length === 0 && (
        <EmptyState titleKey="library.empty.playlists" />
      )}
      {state.status === 'success' && state.data.items.length > 0 && (
        <>
          <div className="card-grid">
            {state.data.items.map((playlist) => (
              <PlaylistCard key={playlist.id} playlist={playlist} />
            ))}
          </div>
          <Pagination
            total={state.data.total}
            limit={PAGE_SIZE}
            offset={offset}
            onOffsetChange={onOffsetChange}
          />
        </>
      )}
      <PlaylistFormModal
        open={creating}
        mode="create"
        onClose={() => setCreating(false)}
        onSubmit={handleCreate}
      />
    </div>
  );
}
