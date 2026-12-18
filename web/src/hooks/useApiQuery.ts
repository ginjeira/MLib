import { useCallback, useEffect, useRef, useState, type DependencyList } from 'react';
import type { ApiError } from '../api/types';
import { LIBRARY_CHANGED_EVENT, toApiError } from '../utils/library';

export type ApiQueryState<T> =
  | { status: 'loading' }
  | { status: 'success'; data: T }
  | { status: 'error'; error: ApiError };

export function useApiQuery<T>(
  loader: (signal: AbortSignal) => Promise<T>,
  deps: DependencyList,
): { state: ApiQueryState<T>; reload: () => void } {
  const [nonce, setNonce] = useState(0);
  const [state, setState] = useState<ApiQueryState<T>>({ status: 'loading' });
  const loaderRef = useRef(loader);
  loaderRef.current = loader;

  useEffect(() => {
    const controller = new AbortController();
    setState({ status: 'loading' });
    loaderRef
      .current(controller.signal)
      .then((data) => {
        if (!controller.signal.aborted) setState({ status: 'success', data });
      })
      .catch((error: unknown) => {
        if (controller.signal.aborted) return;
        const apiError = toApiError(error);
        if (apiError.code === 'aborted') return;
        setState({ status: 'error', error: apiError });
      });
    return () => controller.abort();
  }, [...deps, nonce]);

  const reload = useCallback(() => setNonce((value) => value + 1), []);

  useEffect(() => {
    const handleLibraryChanged = () => setNonce((value) => value + 1);
    window.addEventListener(LIBRARY_CHANGED_EVENT, handleLibraryChanged);
    return () => window.removeEventListener(LIBRARY_CHANGED_EVENT, handleLibraryChanged);
  }, []);

  return { state, reload };
}
