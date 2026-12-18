import { act, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { AuthenticatedSessionResponse, OnboardingStatusResponse } from '../api/types';
import { translate } from '../i18n/translations';
import { createDeferred, jsonResponse, renderApp } from './testUtils';

const cloudSyncStatus = {
  available: true,
  enabled: true,
  keyConfigured: true,
  phase: 'ready',
  lastSync: null,
  pending: 0,
  error: null,
  restoreOnly: false,
  active: false,
} as const;

const readySession: AuthenticatedSessionResponse = {
  authenticated: true,
  bootstrapRequired: false,
  account: {
    id: 'acct-1',
    username: 'ana',
    displayName: 'Ana Silva',
    role: 'listener',
    status: 'active',
    totpEnabled: true,
  },
  profile: { id: 'profile-1', name: 'Perfil principal', setupState: 'ready' },
  csrfToken: 'csrf-ready',
  setupRequired: false,
};

function onboardingStatus(
  state: OnboardingStatusResponse['state'],
): OnboardingStatusResponse {
  return {
    profile: { id: 'profile-1', name: 'Perfil principal' },
    state,
    telegramLinked: true,
    telegram: { status: 'ready' },
    bot: { username: 'mlib_bot', status: 'present' },
    destinationConfigured: true,
    destination: { id: 'dest-1', title: 'Destino', canPost: true },
    sources: [{ id: 's1', title: 'Fonte', selected: true }],
    cloudsync: { available: true, state: 'none', message: null },
    indexing: {
      active: false,
      state: 'done',
      processed: 1,
      total: 1,
      currentTitle: null,
      message: null,
    },
    canComplete: false,
  };
}

describe('settings server status', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it('shows loading, then version and health on success', async () => {
    const version = createDeferred<Response>();
    const health = createDeferred<Response>();
    const fetchMock = vi.fn((input: RequestInfo | URL) => {
      const url = String(input);
      if (url.endsWith('/api/library/cloud-sync/status')) {
        return Promise.resolve(jsonResponse(cloudSyncStatus));
      }
      return url.endsWith('/api/version') ? version.promise : health.promise;
    });
    vi.stubGlobal('fetch', fetchMock);

    renderApp('/settings');
    expect(screen.getByRole('heading', { level: 1, name: 'Definições' })).toBeInTheDocument();
    expect(screen.getByText('A consultar o servidor…')).toBeInTheDocument();

    await act(async () => {
      version.resolve(jsonResponse({ version: '0.2.9', format: 1 }));
      health.resolve(jsonResponse({ status: 'ok' }));
    });

    expect(await screen.findByText('Servidor disponível')).toBeInTheDocument();
    expect(screen.getByText('0.2.9')).toBeInTheDocument();
    expect(screen.getByText('1')).toBeInTheDocument();
    expect(screen.getByText('Operacional')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Atualizar' })).toBeInTheDocument();
  });

  it('shows an error state and recovers on retry', async () => {
    const user = userEvent.setup();
    let attempts = 0;
    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input);
      if (url.endsWith('/api/library/cloud-sync/status')) {
        return jsonResponse(cloudSyncStatus);
      }
      attempts += 1;
      if (attempts <= 2) {
        return jsonResponse(
          { error: { code: 'unavailable', message: 'Servidor ocupado' } },
          { status: 503 },
        );
      }
      return url.endsWith('/api/version')
        ? jsonResponse({ version: '0.2.9', format: 1 })
        : jsonResponse({ status: 'ok' });
    });
    vi.stubGlobal('fetch', fetchMock);

    renderApp('/settings');
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('Não foi possível contactar o servidor.');
    expect(alert).toHaveTextContent('Servidor ocupado');
    expect(alert).toHaveTextContent('unavailable');

    await user.click(screen.getByRole('button', { name: 'Tentar novamente' }));
    expect(await screen.findByText('Servidor disponível')).toBeInTheDocument();
    expect(screen.getByText('0.2.9')).toBeInTheDocument();
    const serverCalls = fetchMock.mock.calls.filter(
      ([url]) => !String(url).endsWith('/api/library/cloud-sync/status'),
    );
    expect(serverCalls).toHaveLength(4);
  });
});


describe('account onboarding reconfiguration', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it('reconfigures from settings, refreshes the session and navigates to onboarding', async () => {
    let reconfigureBody: unknown;
    let reconfigureHeaders: Record<string, string> = {};
    let sessionCalls = 0;
    const pendingSession: AuthenticatedSessionResponse = {
      ...readySession,
      profile: { ...readySession.profile, setupState: 'pending_destination' },
      csrfToken: 'csrf-pending',
      setupRequired: true,
    };
    const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input);
      const method = (init?.method ?? 'GET').toUpperCase();
      if (url.endsWith('/api/library/cloud-sync/status')) {
        return jsonResponse(cloudSyncStatus);
      }
      if (url.endsWith('/api/version')) return jsonResponse({ version: '0.2.9', format: 1 });
      if (url.endsWith('/healthz')) return jsonResponse({ status: 'ok' });
      if (url === '/api/onboarding/reconfigure' && method === 'POST') {
        reconfigureBody = JSON.parse(String(init?.body));
        reconfigureHeaders = init?.headers as Record<string, string>;
        return jsonResponse(onboardingStatus('pending_destination'));
      }
      if (url === '/api/auth/session' && method === 'GET') {
        sessionCalls += 1;
        return jsonResponse(pendingSession);
      }
      if (url === '/api/onboarding/status') {
        return jsonResponse(onboardingStatus('pending_destination'));
      }
      if (url.startsWith('/api/onboarding/chats?')) {
        return jsonResponse({ items: [] });
      }
      throw new Error(`Unexpected request ${method} ${url}`);
    });
    vi.stubGlobal('fetch', fetchMock);
    const user = userEvent.setup();
    renderApp('/settings', { session: readySession });
    expect(await screen.findByText('Servidor disponível')).toBeInTheDocument();
    const button = screen.getByRole('button', { name: 'Reconfigurar destino/origens' });
    expect(
      fetchMock.mock.calls.some(([url]) => String(url) === '/api/onboarding/status'),
    ).toBe(false);

    await user.click(button);
    expect(
      await screen.findByRole('heading', { level: 1, name: 'Configuração inicial da conta' }),
    ).toBeInTheDocument();
    expect(reconfigureBody).toEqual({});
    expect(reconfigureHeaders['X-CSRF-Token']).toBe('csrf-ready');
    expect(reconfigureHeaders['Content-Type']).toBe('application/json');
    const calls = fetchMock.mock.calls.map(
      ([url, init]) => `${(init?.method ?? 'GET').toUpperCase()} ${String(url)}`,
    );
    const reconfigureIndex = calls.indexOf('POST /api/onboarding/reconfigure');
    const sessionIndex = calls.indexOf('GET /api/auth/session');
    expect(reconfigureIndex).toBeGreaterThanOrEqual(0);
    expect(sessionIndex).toBeGreaterThan(reconfigureIndex);
    expect(sessionCalls).toBeGreaterThanOrEqual(1);
  });

  it('hides reconfiguration unless the authenticated profile is ready', () => {
    const pendingSession: AuthenticatedSessionResponse = {
      ...readySession,
      profile: { ...readySession.profile, setupState: 'pending_sources' },
      setupRequired: true,
    };
    vi.stubGlobal(
      'fetch',
      vi.fn(() => {
        throw new Error('No request expected');
      }),
    );
    renderApp('/account', { session: pendingSession });
    expect(screen.getByRole('heading', { level: 1, name: 'Conta' })).toBeInTheDocument();
    expect(
      screen.queryByRole('button', { name: 'Reconfigurar destino/origens' }),
    ).not.toBeInTheDocument();
  });

  it('maps the reconfiguration action copy in PT-PT and EN', () => {
    expect(translate('pt-PT', 'onboarding.reconfigure')).toBe(
      'Reconfigurar destino/origens',
    );
    expect(translate('pt-PT', 'onboarding.reconfiguring')).toBe('A reconfigurar…');
    expect(translate('en', 'onboarding.reconfigure')).toBe(
      'Reconfigure destination/sources',
    );
    expect(translate('en', 'onboarding.reconfiguring')).toBe('Reconfiguring…');
  });
});
