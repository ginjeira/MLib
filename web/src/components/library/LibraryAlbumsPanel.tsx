import { apiClient } from '../../api/client';
import type { AlbumSort, SortOrder } from '../../api/types';
import { useApiQuery } from '../../hooks/useApiQuery';
import { AlbumCard } from './AlbumCard';
import { Pagination } from './Pagination';
import { EmptyState, LibraryError, LibraryLoading } from './States';

interface LibraryAlbumsPanelProps {
  q: string;
  sort: AlbumSort;
  order: SortOrder;
  offset: number;
  onOffsetChange: (offset: number) => void;
}

const PAGE_SIZE = 20;

export function LibraryAlbumsPanel({
  q,
  sort,
  order,
  offset,
  onOffsetChange,
}: LibraryAlbumsPanelProps) {
  const { state, reload } = useApiQuery(
    (signal) =>
      apiClient.getLibraryAlbums(
        { limit: PAGE_SIZE, offset, sort, order, q: q || undefined },
        signal,
      ),
    [offset, sort, order, q],
  );

  return (
    <div className="stack">
      {state.status === 'loading' && <LibraryLoading />}
      {state.status === 'error' && <LibraryError error={state.error} onRetry={reload} />}
      {state.status === 'success' && state.data.items.length === 0 && (
        <EmptyState titleKey="library.empty.albums" />
      )}
      {state.status === 'success' && state.data.items.length > 0 && (
        <>
          <div className="card-grid">
            {state.data.items.map((album) => (
              <AlbumCard key={album.id} album={album} />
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
    </div>
  );
}
