import {
  ApiError,
  type ApiErrorEnvelope,
  type HealthResponse,
  type VersionResponse,
} from './types';

const DEFAULT_TIMEOUT_MS = 10_000;
const DEFAULT_BASE_URL = import.meta.env.VITE_API_BASE ?? '';

export interface ApiClientOptions {
  baseUrl?: string;
  timeoutMs?: number;
  fetchImpl?: typeof fetch;
}

export interface RequestOptions {
  method?: 'GET' | 'HEAD' | 'POST' | 'PUT' | 'PATCH' | 'DELETE';
  signal?: AbortSignal;
  body?: BodyInit | null;
  headers?: Record<string, string>;
}

export interface ApiClient {
  request<T>(path: string, options?: RequestOptions): Promise<T>;
  getVersion(signal?: AbortSignal): Promise<VersionResponse>;
  getHealth(signal?: AbortSignal): Promise<HealthResponse>;
}

function normaliseBaseUrl(baseUrl: string): string {
  return baseUrl.replace(/\/+$/, '');
}

function buildUrl(baseUrl: string, path: string): string {
  if (!baseUrl) return path;
  return `${baseUrl}${path.startsWith('/') ? path : `/${path}`}`;
}

function parseEnvelope(payload: unknown): ApiErrorEnvelope | null {
  if (typeof payload !== 'object' || payload === null || !('error' in payload)) return null;
  const error = (payload as { error: unknown }).error;
  if (typeof error === 'string') {
    return { code: error, message: error };
  }
  if (typeof error === 'object' && error !== null) {
    const record = error as Record<string, unknown>;
    const code = typeof record.code === 'string' ? record.code : 'http_error';
    const message = typeof record.message === 'string' ? record.message : 'Request failed';
    return { code, message };
  }
  return null;
}

function isAbortError(error: unknown): boolean {
  return (
    error instanceof DOMException && error.name === 'AbortError'
  ) || (error instanceof Error && error.name === 'AbortError');
}

export function createApiClient(options: ApiClientOptions = {}): ApiClient {
  const baseUrl = normaliseBaseUrl(options.baseUrl ?? DEFAULT_BASE_URL);
  const timeoutMs = options.timeoutMs ?? DEFAULT_TIMEOUT_MS;

  // TODO(W5.1): attach the session CSRF token on state-changing requests and
  // handle 401 responses through a shared session refresh hook.
  const request = async <T>(path: string, requestOptions: RequestOptions = {}): Promise<T> => {
    const fetchImpl = options.fetchImpl ?? globalThis.fetch.bind(globalThis);
    const controller = new AbortController();
    let timedOut = false;

    const externalSignal = requestOptions.signal;
    const abortFromExternal = () => controller.abort();
    if (externalSignal) {
      if (externalSignal.aborted) {
        controller.abort();
      } else {
        externalSignal.addEventListener('abort', abortFromExternal, { once: true });
      }
    }

    const timer = globalThis.setTimeout(() => {
      timedOut = true;
      controller.abort();
    }, timeoutMs);

    try {
      const headers: Record<string, string> = {
        Accept: 'application/json',
        ...requestOptions.headers,
      };
      const response = await fetchImpl(buildUrl(baseUrl, path), {
        method: requestOptions.method ?? 'GET',
        headers,
        credentials: 'same-origin',
        body: requestOptions.body ?? null,
        signal: controller.signal,
      });

      const rawText = await response.text();
      let payload: unknown = null;
      if (rawText.length > 0) {
        try {
          payload = JSON.parse(rawText);
        } catch {
          if (response.ok) {
            throw new ApiError('The server returned invalid JSON.', {
              code: 'invalid_response',
              status: response.status,
            });
          }
        }
      }

      if (!response.ok) {
        const envelope = parseEnvelope(payload);
        throw new ApiError(envelope?.message ?? `Request failed with status ${response.status}.`, {
          code: envelope?.code ?? 'http_error',
          status: response.status,
        });
      }

      if (payload === null || typeof payload !== 'object') {
        throw new ApiError('The server returned an empty or invalid response.', {
          code: 'invalid_response',
          status: response.status,
        });
      }

      return payload as T;
    } catch (error) {
      if (error instanceof ApiError) throw error;
      if (timedOut) {
        throw new ApiError(`Request timed out after ${timeoutMs} ms.`, {
          code: 'timeout',
          cause: error,
        });
      }
      if (externalSignal?.aborted || (isAbortError(error) && !timedOut)) {
        throw new ApiError('The request was aborted.', { code: 'aborted', cause: error });
      }
      if (error instanceof TypeError) {
        throw new ApiError('Network request failed.', {
          code: 'network_error',
          cause: error,
        });
      }
      throw new ApiError('Unexpected API client failure.', { code: 'unknown', cause: error });
    } finally {
      globalThis.clearTimeout(timer);
      externalSignal?.removeEventListener('abort', abortFromExternal);
    }
  };

  return {
    request,
    getVersion: (signal?: AbortSignal) => request<VersionResponse>('/api/version', { signal }),
    getHealth: (signal?: AbortSignal) => request<HealthResponse>('/healthz', { signal }),
  };
}

export const apiClient = createApiClient();
