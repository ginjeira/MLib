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
    expect(call?.[1]).toMatchObject({ method: 'GET', credentials: 'include' });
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

describe('auth, CSRF and admin API contract', () => {
  it('uses include credentials, captures the CSRF token in memory and clears it on logout', async () => {
    const calls: Array<{ url: string; init?: RequestInit }> = [];
    const fetchImpl = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input);
      calls.push({ url, init });
      if (url === '/api/auth/session') {
        return jsonResponse({
          authenticated: true,
          bootstrapRequired: false,
          account: {
            id: 'acct-1',
            username: 'ana',
            displayName: 'Ana',
            role: 'admin',
            status: 'active',
            totpEnabled: true,
          },
          profile: { id: 'profile-1', name: 'Perfil', setupState: 'ready' },
          csrfToken: 'csrf-session-token',
          setupRequired: false,
        });
      }
      if (url === '/api/admin/accounts') return jsonResponse({ accounts: [] });
      if (url === '/api/auth/logout') return jsonResponse({ ok: true });
      throw new Error(`Unexpected URL ${url}`);
    });
    const client = createApiClient({ fetchImpl: fetchImpl as unknown as typeof fetch });

    const session = await client.getSession();
    expect(session.authenticated).toBe(true);
    expect(client.getCsrfToken()).toBe('csrf-session-token');

    await client.getAdminAccounts();
    const getInit = calls[1]?.init;
    expect(getInit?.credentials).toBe('include');
    expect((getInit?.headers as Record<string, string>)['X-CSRF-Token']).toBeUndefined();

    await client.logout();
    const logoutInit = calls[2]?.init;
    expect(logoutInit?.method).toBe('POST');
    expect(logoutInit?.credentials).toBe('include');
    expect((logoutInit?.headers as Record<string, string>)['X-CSRF-Token']).toBe(
      'csrf-session-token',
    );
    expect(client.getCsrfToken()).toBeNull();
  });

  it('handles login TOTP payloads and sentinel errors including Retry-After', async () => {
    let lastBody: Record<string, unknown> | null = null;
    const fetchImpl = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      if (String(input) !== '/api/auth/login') throw new Error('Unexpected URL');
      const body = JSON.parse(String(init?.body)) as Record<string, unknown>;
      lastBody = body;
      if (body.username === 'limited') {
        return jsonResponse(
          { error: { code: 'rate_limited', message: 'Too many attempts' } },
          { status: 429, headers: { 'Retry-After': '45' } },
        );
      }
      if (!body.totp) {
        return jsonResponse(
          { error: { code: 'totp_required', message: 'TOTP required' } },
          { status: 401 },
        );
      }
      return jsonResponse(
        { error: { code: 'invalid_totp', message: 'Invalid TOTP' } },
        { status: 401 },
      );
    });
    const client = createApiClient({ fetchImpl: fetchImpl as unknown as typeof fetch });

    await expect(client.login({ username: 'ana', password: 'secret' })).rejects.toMatchObject({
      code: 'totp_required',
      status: 401,
    });
    expect(lastBody).toEqual({ username: 'ana', password: 'secret' });

    const limited = await client
      .login({ username: 'limited', password: 'secret' })
      .catch((reason: unknown) => reason);
    expect(limited).toBeInstanceOf(ApiError);
    expect(limited).toMatchObject({
      code: 'rate_limited',
      status: 429,
      retryAfter: 45,
      message: 'Too many attempts',
    });

    await expect(
      client.login({ username: 'ana', password: 'secret', totp: '123456' }),
    ).rejects.toMatchObject({ code: 'invalid_totp', status: 401 });
    expect(lastBody).toEqual({ username: 'ana', password: 'secret', totp: '123456' });
  });

  it('exposes typed bootstrap, invite, admin and onboarding methods with CSRF on writes', async () => {
    const calls: Array<{ url: string; init?: RequestInit }> = [];
    const fetchImpl = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input);
      calls.push({ url, init });
      const method = (init?.method ?? 'GET').toUpperCase();
      if (url === '/api/auth/bootstrap' && method === 'POST') {
        return jsonResponse({
          account: { id: 'a1', username: 'admin', displayName: 'Admin', role: 'admin', status: 'active' },
          profile: { id: 'p1', name: 'Admin', setupState: 'pending_telegram' },
          csrfToken: 'csrf-bootstrap',
          setupRequired: true,
          totp: { secret: 'SECRET', otpauthUri: 'otpauth://totp/MLib:admin' },
        });
      }
      if (url === '/api/auth/invite/accept' && method === 'POST') {
        return jsonResponse({
          account: { id: 'a2', username: 'bob', displayName: 'Bob', role: 'listener', status: 'active' },
          profile: { id: 'p2', name: 'Bob', setupState: 'pending_telegram' },
          csrfToken: 'csrf-invite',
          setupRequired: true,
        });
      }
      if (url === '/api/admin/accounts' && method === 'POST') {
        return jsonResponse(
          {
            account: { id: 'a3', username: 'cara', displayName: 'Cara', role: 'listener', status: 'active' },
            invite: { token: 'invite-token', expiresAt: '2026-12-20T10:00:00Z', acceptPath: '/invite?token=invite-token' },
          },
          { status: 201 },
        );
      }
      if (url === '/api/admin/accounts/a2/disable' && method === 'POST') {
        return jsonResponse({
          account: { id: 'a2', username: 'bob', displayName: 'Bob', role: 'listener', status: 'disabled' },
        });
      }
      if (url === '/api/admin/accounts/a2/enable' && method === 'POST') {
        return jsonResponse({
          account: { id: 'a2', username: 'bob', displayName: 'Bob', role: 'listener', status: 'active' },
        });
      }
      if (url === '/api/admin/accounts/a2/revoke-sessions' && method === 'POST') {
        return jsonResponse({ ok: true });
      }
      if (url === '/api/onboarding/status' && method === 'GET') {
        return jsonResponse({
          profile: { id: 'p2', name: 'Bob' },
          state: 'pending_telegram',
          telegramLinked: false,
          destinationConfigured: false,
          sources: null,
          indexing: null,
        });
      }
      throw new Error(`Unexpected request ${method} ${url}`);
    });
    const client = createApiClient({ fetchImpl: fetchImpl as unknown as typeof fetch });

    const boot = await client.bootstrap({
      token: 'setup-token',
      username: 'admin',
      displayName: 'Admin',
      password: 'a-very-long-password',
    });
    expect(boot.totp.secret).toBe('SECRET');
    expect(client.getCsrfToken()).toBe('csrf-bootstrap');
    expect(calls[0]?.url).toBe('/api/auth/bootstrap');
    expect(JSON.parse(String(calls[0]?.init?.body))).toEqual({
      token: 'setup-token',
      username: 'admin',
      displayName: 'Admin',
      password: 'a-very-long-password',
    });
    expect((calls[0]?.init?.headers as Record<string, string>)['X-CSRF-Token']).toBeUndefined();

    await client.acceptInvite({ token: 'invite-token', password: 'another-long-password', displayName: 'Bob' });
    expect(client.getCsrfToken()).toBe('csrf-invite');
    expect((calls[1]?.init?.headers as Record<string, string>)['X-CSRF-Token']).toBeUndefined();

    await client.createAdminAccount({ username: 'cara', displayName: 'Cara', role: 'listener' });
    expect((calls[2]?.init?.headers as Record<string, string>)['X-CSRF-Token']).toBe('csrf-invite');
    expect(JSON.parse(String(calls[2]?.init?.body))).toEqual({
      username: 'cara',
      displayName: 'Cara',
      role: 'listener',
    });

    await client.disableAccount('a2');
    await client.enableAccount('a2');
    await client.revokeAccountSessions('a2');
    for (const index of [3, 4, 5]) {
      expect((calls[index]?.init?.headers as Record<string, string>)['X-CSRF-Token']).toBe(
        'csrf-invite',
      );
    }

    const status = await client.getOnboardingStatus();
    expect(status.state).toBe('pending_telegram');
    expect(calls[6]?.url).toBe('/api/onboarding/status');
  });
});

describe('onboarding API contract', () => {
  const statusPayload = {
    profile: { id: 'p1', name: 'Perfil' },
    state: 'pending_telegram',
    telegramLinked: false,
    telegram: { status: 'waiting_phone', phoneMasked: '+351***678' },
    bot: { username: 'mlib_bot', status: 'unknown' },
    destinationConfigured: false,
    destination: null,
    sources: [] as Array<{ id: string; title: string; selected: boolean }>,
    cloudsync: { available: false, state: 'none', message: null },
    indexing: {
      active: false,
      state: 'idle',
      processed: 0,
      total: 0,
      currentTitle: null,
      message: null,
    },
    canComplete: false,
  };

  it('sends CSRF-protected JSON writes with the agreed paths and bodies', async () => {
    const calls: Array<{ url: string; init?: RequestInit }> = [];
    const fetchImpl = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input);
      calls.push({ url, init });
      if (url === '/api/onboarding/status') return jsonResponse(statusPayload);
      if (url.startsWith('/api/onboarding/chats?')) {
        return jsonResponse({ items: [{ id: 'c1', title: 'Chat', type: 'channel', canPost: true }] });
      }
      return jsonResponse(statusPayload);
    });
    const client = createApiClient({ fetchImpl: fetchImpl as unknown as typeof fetch });
    client.setCsrfToken('csrf-onboarding');

    await client.getOnboardingStatus();
    await client.startTelegram();
    await client.submitTelegramPhone({ phone: '+351912345678' });
    await client.submitTelegramCode({ code: '123456' });
    await client.resendTelegramCode();
    await client.submitTelegramPassword({ password: 'two-factor-secret' });
    await client.startTelegramQr();
    await client.cancelTelegramQr();
    await client.logoutTelegram();
    await client.checkBot();
    await client.startBot();
    await client.setOnboardingDestination({ chatId: 'dest-1' });
    await client.updateCloudSync({ mode: 'restore', recoveryCode: 'RECOVERY-CODE' });
    await client.updateCloudSync({ mode: 'skip' });
    await client.setOnboardingSources({ sourceIds: ['src-1', 'src-2'] });
    await client.completeOnboarding();
    await client.reconfigureOnboarding();
    await client.reconfigureOnboarding({ target: 'sources' });
    const chats = await client.getOnboardingChats('destination', 'fado');
    expect(chats.items[0]).toMatchObject({ id: 'c1', canPost: true });
    const chatsNoQuery = await client.getOnboardingChats('source');
    expect(chatsNoQuery.items).toHaveLength(1);

    const expectedWrites: Array<[string, Record<string, unknown>]> = [
      ['/api/onboarding/telegram/start', {}],
      ['/api/onboarding/telegram/phone', { phone: '+351912345678' }],
      ['/api/onboarding/telegram/code', { code: '123456' }],
      ['/api/onboarding/telegram/code/resend', {}],
      ['/api/onboarding/telegram/password', { password: 'two-factor-secret' }],
      ['/api/onboarding/telegram/qr', {}],
      ['/api/onboarding/telegram/qr/cancel', {}],
      ['/api/onboarding/telegram/logout', {}],
      ['/api/onboarding/bot/check', {}],
      ['/api/onboarding/bot/start', {}],
      ['/api/onboarding/destination', { chatId: 'dest-1' }],
      ['/api/onboarding/cloud-sync', { mode: 'restore', recoveryCode: 'RECOVERY-CODE' }],
      ['/api/onboarding/cloud-sync', { mode: 'skip' }],
      ['/api/onboarding/sources', { sourceIds: ['src-1', 'src-2'] }],
      ['/api/onboarding/complete', {}],
      ['/api/onboarding/reconfigure', {}],
      ['/api/onboarding/reconfigure', { target: 'sources' }],
    ];

    const writes = calls.filter((call) => {
      const method = (call.init?.method ?? 'GET').toUpperCase();
      return method === 'POST';
    });
    expect(writes).toHaveLength(expectedWrites.length);
    expectedWrites.forEach(([path, body], index) => {
      const call = writes[index];
      expect(call?.url).toBe(path);
      expect(call?.init?.method).toBe('POST');
      expect(call?.init?.credentials).toBe('include');
      expect(JSON.parse(String(call?.init?.body))).toEqual(body);
      const headers = call?.init?.headers as Record<string, string>;
      expect(headers['X-CSRF-Token']).toBe('csrf-onboarding');
      expect(headers['Content-Type']).toBe('application/json');
    });

    const statusCall = calls[0];
    expect(statusCall?.url).toBe('/api/onboarding/status');
    expect((statusCall?.init?.headers as Record<string, string>)['X-CSRF-Token']).toBeUndefined();
    expect(statusCall?.init?.credentials).toBe('include');

    const chatsCall = calls.find((call) => call.url.startsWith('/api/onboarding/chats?'));
    expect(chatsCall?.url).toBe('/api/onboarding/chats?role=destination&query=fado');
    const noQueryCall = calls.filter((call) => call.url.startsWith('/api/onboarding/chats?'))[1];
    expect(noQueryCall?.url).toBe('/api/onboarding/chats?role=source');
  });

  it('maps onboarding error envelopes, status codes and Retry-After', async () => {
    const fetchImpl = vi.fn(async (input: RequestInfo | URL) => {
      if (String(input) === '/api/onboarding/telegram/phone') {
        return jsonResponse(
          { error: { code: 'flood_wait', message: 'Flood wait', field: 'phone' } },
          { status: 429, headers: { 'Retry-After': '17' } },
        );
      }
      return jsonResponse(
        { error: { code: 'invalid_state', message: 'Invalid state' } },
        { status: 409 },
      );
    });
    const client = createApiClient({ fetchImpl: fetchImpl as unknown as typeof fetch });
    client.setCsrfToken('csrf');
    const error = await client
      .submitTelegramPhone({ phone: '+351' })
      .catch((reason: unknown) => reason);
    expect(error).toBeInstanceOf(ApiError);
    expect(error).toMatchObject({
      code: 'flood_wait',
      status: 429,
      retryAfter: 17,
      field: 'phone',
    });
    await expect(client.completeOnboarding()).rejects.toMatchObject({
      code: 'invalid_state',
      status: 409,
    });
    await expect(client.reconfigureOnboarding()).rejects.toMatchObject({
      code: 'invalid_state',
      status: 409,
    });
  });
});
