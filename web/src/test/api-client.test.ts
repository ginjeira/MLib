import { afterEach, describe, expect, it, vi } from 'vitest';
import { createApiClient } from '../api/client';
import { ApiError } from '../api/types';
import { jsonResponse } from './testUtils';

afterEach(() => {
  vi.useRealTimers();
});

describe('createApiClient', () => {
  it('fetches version and health from same-origin paths by default', async () => {
    const fetchImpl = vi.fn(async (input: RequestInfo | URL, _init?: RequestInit) => {
      const url = String(input);
      if (url === '/api/version') return jsonResponse({ version: '0.2.9', format: 1 });
      if (url === '/healthz') return jsonResponse({ status: 'ok' });
      throw new Error(`Unexpected URL ${url}`);
    });
    const client = createApiClient({ fetchImpl: fetchImpl as unknown as typeof fetch });

    await expect(client.getVersion()).resolves.toEqual({ version: '0.2.9', format: 1 });
    await expect(client.getHealth()).resolves.toEqual({ status: 'ok' });

    expect(fetchImpl).toHaveBeenCalledTimes(2);
    const call = fetchImpl.mock.calls[0];
    expect(call?.[0]).toBe('/api/version');
    expect(call?.[1]).toMatchObject({ method: 'GET', credentials: 'same-origin' });
    expect((call?.[1]?.headers as Record<string, string>).Accept).toBe('application/json');
    expect(String(fetchImpl.mock.calls[1]?.[0])).toBe('/healthz');
  });

  it('prefixes VITE_API_BASE overrides without duplicating slashes', async () => {
    const fetchImpl = vi.fn(async (_input: RequestInfo | URL, _init?: RequestInit) =>
      jsonResponse({ version: '1.0.0', format: 1 }),
    );
    const client = createApiClient({
      baseUrl: 'http://127.0.0.1:8080/',
      fetchImpl: fetchImpl as unknown as typeof fetch,
    });

    await client.getVersion();
    expect(fetchImpl.mock.calls[0]?.[0]).toBe('http://127.0.0.1:8080/api/version');
  });

  it('maps an error envelope and HTTP status to ApiError', async () => {
    const fetchImpl = vi.fn(async () =>
      jsonResponse({ error: { code: 'unavailable', message: 'Try later' } }, { status: 503 }),
    );
    const client = createApiClient({ fetchImpl: fetchImpl as unknown as typeof fetch });

    const error = await client.getVersion().catch((reason: unknown) => reason);
    expect(error).toBeInstanceOf(ApiError);
    expect(error).toMatchObject({
      code: 'unavailable',
      message: 'Try later',
      status: 503,
    });
  });

  it('maps network failures to network_error', async () => {
    const fetchImpl = vi.fn(async () => {
      throw new TypeError('Failed to fetch');
    });
    const client = createApiClient({ fetchImpl: fetchImpl as unknown as typeof fetch });

    await expect(client.getHealth()).rejects.toMatchObject({
      name: 'ApiError',
      code: 'network_error',
    });
  });

  it('maps invalid successful JSON to invalid_response', async () => {
    const fetchImpl = vi.fn(
      async () =>
        ({
          ok: true,
          status: 200,
          text: async () => 'not-json',
        }) as unknown as Response,
    );
    const client = createApiClient({ fetchImpl: fetchImpl as unknown as typeof fetch });

    await expect(client.getVersion()).rejects.toMatchObject({ code: 'invalid_response' });
  });

  it('aborts and reports timeout when the server does not answer in time', async () => {
    vi.useFakeTimers();
    const fetchImpl = vi.fn(
      (_input: RequestInfo | URL, init?: RequestInit) =>
        new Promise<Response>((_resolve, reject) => {
          init?.signal?.addEventListener('abort', () => {
            reject(new DOMException('Aborted', 'AbortError'));
          });
        }),
    );
    const client = createApiClient({
      timeoutMs: 50,
      fetchImpl: fetchImpl as unknown as typeof fetch,
    });

    const pending = client.getVersion().catch((reason: unknown) => reason);
    await vi.advanceTimersByTimeAsync(60);
    const error = await pending;

    expect(error).toBeInstanceOf(ApiError);
    expect(error).toMatchObject({ code: 'timeout' });
  });

  it('reports an external abort as aborted', async () => {
    const controller = new AbortController();
    const fetchImpl = vi.fn(
      (_input: RequestInfo | URL, init?: RequestInit) =>
        new Promise<Response>((_resolve, reject) => {
          init?.signal?.addEventListener('abort', () => {
            reject(new DOMException('Aborted', 'AbortError'));
          });
        }),
    );
    const client = createApiClient({ fetchImpl: fetchImpl as unknown as typeof fetch });
    const pending = client.getVersion(controller.signal).catch((reason: unknown) => reason);
    controller.abort();

    await expect(pending).resolves.toMatchObject({ code: 'aborted' });
  });
});
