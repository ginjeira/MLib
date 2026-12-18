import { apiClient } from '../../api/client';
import type { ArtistSort, SortOrder } from '../../api/types';
import { useApiQuery } from '../../hooks/useApiQuery';
import { ArtistCard } from './ArtistCard';
import { Pagination } from './Pagination';
import { EmptyState, LibraryError, LibraryLoading } from './States';

interface LibraryArtistsPanelProps {
  q: string;
  sort: ArtistSort;
  order: SortOrder;
  offset: number;
  onOffsetChange: (offset: number) => void;
}

const PAGE_SIZE = 20;

export function LibraryArtistsPanel({
  q,
  sort,
  order,
  offset,
  onOffsetChange,
}: LibraryArtistsPanelProps) {
  const { state, reload } = useApiQuery(
    (signal) =>
      apiClient.getLibraryArtists(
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
        <EmptyState titleKey="library.empty.artists" />
      )}
      {state.status === 'success' && state.data.items.length > 0 && (
        <>
          <div className="card-grid">
            {state.data.items.map((artist) => (
              <ArtistCard key={artist.id} artist={artist} />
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
