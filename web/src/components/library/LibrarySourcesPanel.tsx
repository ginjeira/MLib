import type { ApiQueryState } from '../../hooks/useApiQuery';
import type { LibrarySourcesResponse } from '../../api/types';
import { SourceList } from './SourceList';
import { EmptyState, LibraryError, LibraryLoading } from './States';

interface LibrarySourcesPanelProps {
  state: ApiQueryState<LibrarySourcesResponse>;
  onRetry: () => void;
}

export function LibrarySourcesPanel({ state, onRetry }: LibrarySourcesPanelProps) {
  if (state.status === 'loading') return <LibraryLoading />;
  if (state.status === 'error') return <LibraryError error={state.error} onRetry={onRetry} />;
  if (state.data.items.length === 0) return <EmptyState titleKey="library.empty.sources" />;
  return <SourceList sources={state.data.items} />;
}
