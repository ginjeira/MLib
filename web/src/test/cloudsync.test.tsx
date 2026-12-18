import { act, fireEvent, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { createApiClient } from '../api/client';
import type { CloudSyncStatus } from '../api/types';
import { translate } from '../i18n/translations';
import {
  cloudSyncErrorMessage,
  formatCloudSyncLastSync,
  normalizeCloudSyncStatus,
} from '../utils/cloudSync';
import { LIBRARY_CHANGED_EVENT } from '../utils/library';
import { normalizeCloudSync, normalizeOnboardingStatus } from '../utils/onboarding';
import {
  createDeferred,
  jsonResponse,
  renderApp,
  stubFetchRoutes,
  type ApiRouteHandler,
} from './testUtils';

function makeStatus(overrides: Partial<CloudSyncStatus> = {}): CloudSyncStatus {
  return {
    available: true,
    enabled: true,
    keyConfigured: true,
    phase: 'ready',
    lastSync: 1_767_000_000_000,
    pending: 0,
    error: null,
    restoreOnly: false,
    active: false,
    ...overrides,
  };
}

function settingsRoutes(routes: Record<string, ApiRouteHandler>) {
  return stubFetchRoutes({
    'GET /api/version': () => jsonResponse({ version: '0.2.9', format: 1 }),
    'GET /healthz': () => jsonResponse({ status: 'ok' }),
    ...routes,
  });
}

function storageContents(): string {
  const collect = (storage: Storage) => {
    const entries: Array<[string, string | null]> = [];
    for (let index = 0; index < storage.length; index += 1) {
      const key = storage.key(index);
      if (key !== null) entries.push([key, storage.getItem(key)]);
    }
    return entries;
  };
  return JSON.stringify({
    local: collect(window.localStorage),
    session: collect(window.sessionStorage),
  });
}

async function flushTimers(ms = 0) {
  await act(async () => {
    await vi.advanceTimersByTimeAsync(ms);
  });
}

afterEach(() => {
  vi.useRealTimers();
});

describe('CloudSync API client contract', () => {
  it('calls all CloudSync endpoints with credentials, CSRF writes and contract bodies', async () => {
    const calls: Array<{
      url: string;
      method: string;
      body: unknown;
      headers: Record<string, string>;
      credentials: RequestCredentials | undefined;
    }> = [];
    const fetchImpl = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input);
      const method = (init?.method ?? 'GET').toUpperCase();
      calls.push({
        url,
        method,
        body: init?.body ? JSON.parse(String(init.body)) : null,
        headers: init?.headers as Record<string, string>,
        credentials: init?.credentials,
      });
      if (url === '/api/library/cloud-sync/status' && method === 'GET') {
        return jsonResponse(makeStatus());
      }
      if (url === '/api/library/cloud-sync/recovery-code' && method === 'POST') {
        return jsonResponse(
          { recoveryCode: 'NEW-RECOVERY-SECRET', status: makeStatus({ phase: 'syncing' }) },
          { status: 201 },
        );
      }
      if (url === '/api/library/cloud-sync/import' && method === 'POST') {
        return jsonResponse({ status: makeStatus({ pending: 1 }) });
      }
      if (url === '/api/library/cloud-sync/enable' && method === 'POST') {
        return jsonResponse({ status: makeStatus({ enabled: true }) });
      }
      if (url === '/api/library/cloud-sync/retry' && method === 'POST') {
        return jsonResponse({ status: makeStatus({ phase: 'syncing' }) });
      }
      if (url === '/api/onboarding/cloud-sync/enable' && method === 'POST') {
        return jsonResponse({
          profile: { id: 'profile-1', name: 'Perfil' },
          state: 'pending_sources',
          telegramLinked: true,
          destinationConfigured: true,
          cloudsync: {
            available: true,
            state: 'restored',
            message: null,
            enabled: true,
            keyConfigured: true,
            phase: 'syncing',
            lastSync: null,
            pending: 1,
            error: null,
            restoreOnly: false,
          },
        });
      }
      throw new Error(`Unexpected ${method} ${url}`);
    });
    const client = createApiClient({ fetchImpl: fetchImpl as unknown as typeof fetch });
    client.setCsrfToken('csrf-cloud');

    await client.getCloudSyncStatus();
    await client.createCloudSyncRecoveryCode();
    await client.importCloudSyncRecoveryCode({ recoveryCode: 'ANDROID-RECOVERY-CODE' });
    await client.enableCloudSync();
    await client.retryCloudSync();
    await client.enableOnboardingCloudSync();

    expect(calls.map((call) => `${call.method} ${call.url}`)).toEqual([
      'GET /api/library/cloud-sync/status',
      'POST /api/library/cloud-sync/recovery-code',
      'POST /api/library/cloud-sync/import',
      'POST /api/library/cloud-sync/enable',
      'POST /api/library/cloud-sync/retry',
      'POST /api/onboarding/cloud-sync/enable',
    ]);
    for (const call of calls) {
      expect(call.credentials).toBe('include');
    }
    expect(calls[0]?.headers['X-CSRF-Token']).toBeUndefined();
    for (const call of calls.slice(1)) {
      expect(call.headers['X-CSRF-Token']).toBe('csrf-cloud');
      expect(call.headers['Content-Type']).toBe('application/json');
    }
    expect(calls.slice(1).map((call) => call.body)).toEqual([
      {},
      { recoveryCode: 'ANDROID-RECOVERY-CODE' },
      {},
      {},
      {},
    ]);
  });

  it('preserves Retry-After on rate-limited retries and never embeds the recovery code in errors', async () => {
    const bodies: unknown[] = [];
    const fetchImpl = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input);
      if (url === '/api/library/cloud-sync/retry') {
        return jsonResponse(
          { error: { code: 'rate_limited', message: 'Slow down' } },
          { status: 429, headers: { 'Retry-After': '12' } },
        );
      }
      if (url === '/api/library/cloud-sync/import') {
        bodies.push(JSON.parse(String(init?.body)));
        return jsonResponse(
          { error: { code: 'invalid_recovery_code', message: 'Invalid recovery code.' } },
          { status: 400 },
        );
      }
      throw new Error(`Unexpected URL ${url}`);
    });
    const client = createApiClient({ fetchImpl: fetchImpl as unknown as typeof fetch });

    await expect(client.retryCloudSync()).rejects.toMatchObject({
      code: 'rate_limited',
      status: 429,
      retryAfter: 12,
    });
    const error = await client
      .importCloudSyncRecoveryCode({ recoveryCode: 'ANDROID-SECRET-XYZ' })
      .catch((reason: unknown) => reason);
    expect(error).toMatchObject({ code: 'invalid_recovery_code', status: 400 });
    expect(String((error as Error).message)).not.toContain('ANDROID-SECRET-XYZ');
    expect(bodies).toEqual([{ recoveryCode: 'ANDROID-SECRET-XYZ' }]);
  });
});

describe('CloudSync normalization and error mapping', () => {
  it('normalizes partial and legacy CloudSync status payloads safely', () => {
    expect(normalizeCloudSyncStatus(null)).toEqual({
      available: false,
      enabled: false,
      keyConfigured: false,
      phase: 'offline',
      lastSync: null,
      pending: 0,
      error: null,
      restoreOnly: false,
      active: false,
    });
    expect(
      normalizeCloudSyncStatus({
        available: true,
        enabled: true,
        keyConfigured: true,
        phase: 'ready',
        lastSync: 12345,
        pending: 4,
        error: 'telegram_required',
        restoreOnly: true,
        active: true,
      }),
    ).toEqual({
      available: true,
      enabled: true,
      keyConfigured: true,
      phase: 'ready',
      lastSync: 12345,
      pending: 4,
      error: 'telegram_required',
      restoreOnly: true,
      active: true,
    });
    expect(
      normalizeCloudSyncStatus({
        available: true,
        phase: 'not-a-phase',
        lastSync: 'later',
        pending: -5,
        error: 42,
      }),
    ).toEqual({
      available: true,
      enabled: false,
      keyConfigured: false,
      phase: 'offline',
      lastSync: null,
      pending: 0,
      error: null,
      restoreOnly: false,
      active: false,
    });
  });

  it('extends onboarding cloudsync normalization additively while preserving legacy shapes', () => {
    const legacy = normalizeCloudSync({ available: true, state: 'available', message: null });
    expect(legacy).toEqual({ available: true, state: 'available', message: null });
    const extended = normalizeCloudSync({
      available: true,
      state: 'restored',
      message: null,
      enabled: false,
      keyConfigured: true,
      phase: 'disabled',
      lastSync: 99,
      pending: 2,
      error: 'sync_disabled',
      restoreOnly: true,
    });
    expect(extended).toMatchObject({
      available: true,
      state: 'restored',
      enabled: false,
      keyConfigured: true,
      phase: 'disabled',
      lastSync: 99,
      pending: 2,
      error: 'sync_disabled',
      restoreOnly: true,
    });
    const normalized = normalizeOnboardingStatus({
      profile: { id: 'p', name: 'P' },
      state: 'pending_sources',
      telegramLinked: true,
      destinationConfigured: true,
      cloudsync: {
        available: true,
        state: 'restored',
        message: null,
        enabled: false,
        keyConfigured: true,
        restoreOnly: true,
        phase: 'disabled',
        lastSync: null,
        pending: 0,
        error: null,
      },
    });
    expect(normalized.cloudsync).toMatchObject({
      enabled: false,
      keyConfigured: true,
      restoreOnly: true,
      phase: 'disabled',
    });
  });

  it('maps all CloudSync error codes with retry counts in PT-PT and EN', () => {
    const pt = (key: Parameters<typeof translate>[1], params?: Record<string, string | number>) =>
      translate('pt-PT', key, params);
    const en = (key: Parameters<typeof translate>[1], params?: Record<string, string | number>) =>
      translate('en', key, params);
    const cases: Array<[string, RegExp, RegExp]> = [
      ['invalid_recovery_code', /inválido/i, /Invalid recovery code/i],
      ['recovery_key_exists', /Já existe uma chave/i, /already exists/i],
      ['recovery_key_conflict', /diferente/i, /different sync key/i],
      ['sync_key_required', /código de recuperação/i, /recovery code/i],
      ['telegram_required', /Telegram/i, /Telegram/i],
      ['sync_disabled', /desativada/i, /disabled/i],
      ['cloud_sync_unavailable', /indisponível/i, /unavailable/i],
    ];
    for (const [code, ptPattern, enPattern] of cases) {
      expect(cloudSyncErrorMessage(pt, { code })).toMatch(ptPattern);
      expect(cloudSyncErrorMessage(en, { code })).toMatch(enPattern);
    }
    expect(cloudSyncErrorMessage(pt, { code: 'rate_limited', retryAfter: 12 })).toContain(
      '12 segundos',
    );
    expect(cloudSyncErrorMessage(en, { code: 'flood_wait' }, 9)).toContain('9 seconds');
    expect(cloudSyncErrorMessage(pt, { code: 'unknown_error' })).toContain('sincronização');
    expect(
      cloudSyncErrorMessage(en, { code: 'something_else' }, 0),
    ).toContain('Could not complete');
  });

  it('formats last sync in the active locale', () => {
    const formatted = formatCloudSyncLastSync(1_767_000_000_000, 'pt-PT');
    expect(formatted).not.toBeNull();
    expect(formatted).not.toBe('1767000000000');
    expect(formatCloudSyncLastSync(null, 'pt-PT')).toBeNull();
    expect(formatCloudSyncLastSync(0, 'en')).toBeNull();
  });
});

describe('CloudSync panel states and actions', () => {
  it('loads status on mount, shows loading/ready state, last sync, pending and key info', async () => {
    const deferred = createDeferred<Response>();
    let statusCalls = 0;
    settingsRoutes({
      'GET /api/library/cloud-sync/status': () => {
        statusCalls += 1;
        return deferred.promise;
      },
    });
    renderApp('/settings');
    const region = screen.getByRole('region', { name: 'Controlo da sincronização na nuvem' });
    expect(within(region).getByRole('status')).toHaveTextContent(
      'A consultar o estado da sincronização…',
    );
    expect(statusCalls).toBe(1);

    const lastSync = Date.UTC(2026, 0, 15, 10, 30);
    await act(async () => {
      deferred.resolve(
        jsonResponse(makeStatus({ phase: 'ready', lastSync, pending: 3 })),
      );
    });
    expect(
      await within(region).findByText('Sincronizado'),
    ).toBeInTheDocument();
    expect(within(region).getByText(formatCloudSyncLastSync(lastSync, 'pt-PT') as string)).toBeInTheDocument();
    expect(within(region).getByText('3')).toBeInTheDocument();
    expect(within(region).getByText('Configurada')).toBeInTheDocument();
    expect(within(region).queryByRole('button', { name: /Criar código de recuperação/ })).not.toBeInTheDocument();
    expect(statusCalls).toBe(1);
  });

  it('shows a load error and recovers on retry', async () => {
    const user = userEvent.setup();
    let calls = 0;
    settingsRoutes({
      'GET /api/library/cloud-sync/status': () => {
        calls += 1;
        if (calls === 1) {
          return jsonResponse(
            { error: { code: 'cloud_sync_unavailable', message: 'Unavailable' } },
            { status: 503 },
          );
        }
        return jsonResponse(makeStatus());
      },
    });
    renderApp('/settings');
    const region = screen.getByRole('region', { name: 'Controlo da sincronização na nuvem' });
    const alert = await within(region).findByRole('alert');
    expect(alert).toHaveTextContent('Não foi possível consultar o estado da sincronização.');
    expect(alert).toHaveTextContent(/indisponível|não está disponível/);
    await user.click(within(region).getByRole('button', { name: 'Tentar novamente' }));
    expect(await within(region).findByText('Sincronizado')).toBeInTheDocument();
    expect(calls).toBe(2);
  });

  it('creates a recovery code with confirmation, copies it, clears it on close and never stores it', async () => {
    const user = userEvent.setup();
    const clipboard = { writeText: vi.fn(async () => undefined) };
    Object.defineProperty(navigator, 'clipboard', { value: clipboard, configurable: true });
    let createCalls = 0;
    let createBody: unknown;
    let createHeaders: Record<string, string> = {};
    settingsRoutes({
      'GET /api/library/cloud-sync/status': () =>
        jsonResponse(
          makeStatus({
            enabled: false,
            keyConfigured: false,
            phase: 'key_required',
            lastSync: null,
          }),
        ),
      'POST /api/library/cloud-sync/recovery-code': (init) => {
        createCalls += 1;
        createBody = JSON.parse(String(init?.body));
        createHeaders = init?.headers as Record<string, string>;
        return jsonResponse(
          {
            recoveryCode: 'RECOVERY-SECRET-SHOW-ONCE',
            status: makeStatus({
              enabled: true,
              keyConfigured: true,
              phase: 'ready',
              lastSync: null,
            }),
          },
          { status: 201 },
        );
      },
    });
    const events = vi.fn();
    window.addEventListener(LIBRARY_CHANGED_EVENT, events);
    try {
      renderApp('/settings');
      const region = screen.getByRole('region', { name: 'Controlo da sincronização na nuvem' });
      const importInput = await within(region).findByLabelText(
        'Importar código de recuperação do Android',
      );
      expect(importInput).toHaveAttribute('autocomplete', 'off');
      expect(importInput).toHaveAttribute('spellcheck', 'false');
      expect(within(region).getByText('Código necessário')).toBeInTheDocument();

      const createButton = within(region).getByRole('button', {
        name: 'Criar código de recuperação',
      });
      await user.click(createButton);
      expect(createCalls).toBe(0);
      const confirmDialog = screen.getByRole('dialog', { name: 'Criar código de recuperação' });
      expect(confirmDialog).toHaveAttribute('aria-modal', 'true');
      expect(within(confirmDialog).getByText(/apenas uma vez/i)).toBeInTheDocument();
      expect(within(confirmDialog).getByText(/offline/i)).toBeInTheDocument();
      await user.click(within(confirmDialog).getByRole('button', { name: 'Criar código' }));
      expect(createBody).toEqual({});
      expect(createHeaders['X-CSRF-Token']).toBe('csrf-default-token');

      const codeDialog = await screen.findByRole('dialog', {
        name: 'Código de recuperação criado',
      });
      const codeInput = within(codeDialog).getByLabelText('Código de recuperação');
      expect(codeInput).toHaveValue('RECOVERY-SECRET-SHOW-ONCE');
      expect(codeInput).toHaveAttribute('readonly');
      expect(within(codeDialog).getByText(/Mostrado apenas uma vez/i)).toBeInTheDocument();
      expect(storageContents()).not.toContain('RECOVERY-SECRET-SHOW-ONCE');
      expect(window.location.href).not.toContain('RECOVERY-SECRET-SHOW-ONCE');

      await user.click(within(codeDialog).getByRole('button', { name: /copiar/i }));
      expect(clipboard.writeText).toHaveBeenCalledWith('RECOVERY-SECRET-SHOW-ONCE');

      await user.click(within(codeDialog).getByRole('button', { name: 'Guardar/Fechei' }));
      expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
      expect(document.body.textContent).not.toContain('RECOVERY-SECRET-SHOW-ONCE');
      expect(storageContents()).not.toContain('RECOVERY-SECRET-SHOW-ONCE');
    } finally {
      window.removeEventListener(LIBRARY_CHANGED_EVENT, events);
    }
  });

  it('starts polling after a recovery code is shown and stops at ready with a new lastSync', async () => {
    vi.useFakeTimers();
    let statusCalls = 0;
    settingsRoutes({
      'GET /api/library/cloud-sync/status': () => {
        statusCalls += 1;
        if (statusCalls === 1) {
          return jsonResponse(
            makeStatus({ keyConfigured: false, enabled: false, phase: 'key_required', lastSync: null }),
          );
        }
        return jsonResponse(makeStatus({ phase: 'ready', lastSync: 555_000 }));
      },
      'POST /api/library/cloud-sync/recovery-code': () =>
        jsonResponse(
          {
            recoveryCode: 'POLL-SECRET-CODE',
            status: makeStatus({
              keyConfigured: true,
              enabled: true,
              phase: 'syncing',
              pending: 2,
              lastSync: null,
            }),
          },
          { status: 201 },
        ),
    });
    const events = vi.fn();
    window.addEventListener(LIBRARY_CHANGED_EVENT, events);
    try {
      renderApp('/settings');
      await flushTimers(0);
      const region = screen.getByRole('region', { name: 'Controlo da sincronização na nuvem' });
      fireEvent.click(
        within(region).getByRole('button', { name: 'Criar código de recuperação' }),
      );
      fireEvent.click(screen.getByRole('button', { name: 'Criar código' }));
      await flushTimers(0);
      expect(screen.getByDisplayValue('POLL-SECRET-CODE')).toBeInTheDocument();
      expect(statusCalls).toBe(1);

      await flushTimers(2000);
      expect(statusCalls).toBe(2);
      expect(screen.getByText('Sincronizado')).toBeInTheDocument();
      expect(events).toHaveBeenCalled();
      await flushTimers(10000);
      expect(statusCalls).toBe(2);
      expect(screen.getByDisplayValue('POLL-SECRET-CODE')).toBeInTheDocument();
    } finally {
      window.removeEventListener(LIBRARY_CHANGED_EVENT, events);
    }
  });

  it('clears an issued code when the dialog closes with Escape', async () => {
    const user = userEvent.setup();
    settingsRoutes({
      'GET /api/library/cloud-sync/status': () =>
        jsonResponse(
          makeStatus({ enabled: false, keyConfigured: false, phase: 'key_required', lastSync: null }),
        ),
      'POST /api/library/cloud-sync/recovery-code': () =>
        jsonResponse(
          {
            recoveryCode: 'ESCAPE-SECRET-CODE',
            status: makeStatus({ enabled: true, keyConfigured: true, phase: 'ready' }),
          },
          { status: 201 },
        ),
    });
    renderApp('/settings');
    const region = screen.getByRole('region', { name: 'Controlo da sincronização na nuvem' });
    await user.click(
      await within(region).findByRole('button', { name: 'Criar código de recuperação' }),
    );
    await user.click(screen.getByRole('button', { name: 'Criar código' }));
    expect(await screen.findByDisplayValue('ESCAPE-SECRET-CODE')).toBeInTheDocument();
    await user.keyboard('{Escape}');
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    expect(document.body.textContent).not.toContain('ESCAPE-SECRET-CODE');
    expect(storageContents()).not.toContain('ESCAPE-SECRET-CODE');
  });

  it('handles recovery_key_exists by refreshing status and explaining the conflict', async () => {
    const user = userEvent.setup();
    let statusCalls = 0;
    settingsRoutes({
      'GET /api/library/cloud-sync/status': () => {
        statusCalls += 1;
        if (statusCalls === 1) {
          return jsonResponse(
            makeStatus({ enabled: false, keyConfigured: false, phase: 'key_required' }),
          );
        }
        return jsonResponse(makeStatus({ enabled: true, keyConfigured: true, phase: 'ready' }));
      },
      'POST /api/library/cloud-sync/recovery-code': () =>
        jsonResponse(
          { error: { code: 'recovery_key_exists', message: 'Key exists' } },
          { status: 409 },
        ),
    });
    renderApp('/settings');
    const region = screen.getByRole('region', { name: 'Controlo da sincronização na nuvem' });
    await user.click(
      await within(region).findByRole('button', { name: 'Criar código de recuperação' }),
    );
    await user.click(screen.getByRole('button', { name: 'Criar código' }));
    expect(
      await within(region).findByText(/Já existe uma chave de sincronização/),
    ).toBeInTheDocument();
    await waitFor(() => expect(statusCalls).toBe(2));
    expect(await within(region).findByText('Configurada')).toBeInTheDocument();
    expect(
      within(region).queryByRole('button', { name: 'Criar código de recuperação' }),
    ).not.toBeInTheDocument();
  });

  it('imports an Android recovery code, trims it, clears on success and never echoes it on error', async () => {
    const user = userEvent.setup();
    let importCalls = 0;
    const bodies: unknown[] = [];
    const headers: Array<Record<string, string>> = [];
    settingsRoutes({
      'GET /api/library/cloud-sync/status': () =>
        jsonResponse(
          makeStatus({
            available: true,
            enabled: false,
            keyConfigured: false,
            phase: 'key_required',
            lastSync: null,
          }),
        ),
      'POST /api/library/cloud-sync/import': (init) => {
        importCalls += 1;
        bodies.push(JSON.parse(String(init?.body)));
        headers.push(init?.headers as Record<string, string>);
        if (importCalls === 1) {
          return jsonResponse(
            {
              error: {
                code: 'invalid_recovery_code',
                message: 'Invalid recovery code ANDROID-SECRET-99',
              },
            },
            { status: 400 },
          );
        }
        return jsonResponse({
          status: makeStatus({
            keyConfigured: true,
            enabled: true,
            phase: 'ready',
            lastSync: 777_000,
          }),
        });
      },
    });
    const events = vi.fn();
    window.addEventListener(LIBRARY_CHANGED_EVENT, events);
    try {
      renderApp('/settings');
      const region = screen.getByRole('region', { name: 'Controlo da sincronização na nuvem' });
      const input = await within(region).findByLabelText(
        'Importar código de recuperação do Android',
      );
      await user.type(input, '  ANDROID-SECRET-99  ');
      await user.click(within(region).getByRole('button', { name: 'Importar código' }));

      const alert = await within(region).findByRole('alert');
      expect(alert).toHaveTextContent('Código de recuperação inválido');
      expect(alert.textContent).not.toContain('ANDROID-SECRET-99');
      expect(input).toHaveValue('  ANDROID-SECRET-99  ');
      expect(bodies[0]).toEqual({ recoveryCode: 'ANDROID-SECRET-99' });
      expect(headers[0]?.['X-CSRF-Token']).toBe('csrf-default-token');
      expect(headers[0]?.['Content-Type']).toBe('application/json');
      expect(storageContents()).not.toContain('ANDROID-SECRET-99');

      fireEvent.click(within(region).getByRole('button', { name: 'Importar código' }));
      expect(
        await within(region).findByText(/Código de recuperação importado/),
      ).toBeInTheDocument();
      expect(
        within(region).queryByLabelText('Importar código de recuperação do Android'),
      ).not.toBeInTheDocument();
      expect(bodies[1]).toEqual({ recoveryCode: 'ANDROID-SECRET-99' });
      expect(region.textContent).not.toContain('ANDROID-SECRET-99');
      expect(events).toHaveBeenCalled();
    } finally {
      window.removeEventListener(LIBRARY_CHANGED_EVENT, events);
    }
  });

  it('shows restore-only and disabled banners, enables sync and polls until ready', async () => {
    vi.useFakeTimers();
    let statusCalls = 0;
    let enableBody: unknown;
    let enableHeaders: Record<string, string> = {};
    settingsRoutes({
      'GET /api/library/cloud-sync/status': () => {
        statusCalls += 1;
        if (statusCalls === 1) {
          return jsonResponse(
            makeStatus({
              enabled: false,
              keyConfigured: true,
              phase: 'disabled',
              lastSync: null,
              restoreOnly: true,
            }),
          );
        }
        return jsonResponse(
          makeStatus({ enabled: true, restoreOnly: false, phase: 'ready', lastSync: 888_000 }),
        );
      },
      'POST /api/library/cloud-sync/enable': (init) => {
        enableBody = JSON.parse(String(init?.body));
        enableHeaders = init?.headers as Record<string, string>;
        return jsonResponse({
          status: makeStatus({
            enabled: true,
            restoreOnly: false,
            phase: 'syncing',
            pending: 2,
            lastSync: null,
          }),
        });
      },
    });
    const events = vi.fn();
    window.addEventListener(LIBRARY_CHANGED_EVENT, events);
    try {
      renderApp('/settings');
      await flushTimers(0);
      const region = screen.getByRole('region', { name: 'Controlo da sincronização na nuvem' });
      expect(within(region).getByText(/apenas de leitura/i)).toBeInTheDocument();
      expect(within(region).getByText(/nos dois sentidos/i)).toBeInTheDocument();
      const enableButton = within(region).getByRole('button', {
        name: 'Ativar sincronização',
      });
      fireEvent.click(enableButton);
      await flushTimers(0);
      expect(enableBody).toEqual({});
      expect(enableHeaders['X-CSRF-Token']).toBe('csrf-default-token');
      expect(within(region).getByText('Sincronização ativada.')).toBeInTheDocument();
      expect(within(region).getByText('A sincronizar…')).toBeInTheDocument();
      expect(events).toHaveBeenCalled();
      expect(statusCalls).toBe(1);

      await flushTimers(2000);
      expect(statusCalls).toBe(2);
      expect(within(region).getByText('Sincronizado')).toBeInTheDocument();
      await flushTimers(10000);
      expect(statusCalls).toBe(2);
    } finally {
      window.removeEventListener(LIBRARY_CHANGED_EVENT, events);
    }
  });

  it('retries a failed sync with Retry-After countdown and dispatches refresh on success', async () => {
    vi.useFakeTimers();
    let retryCalls = 0;
    const retryBodies: unknown[] = [];
    const retryHeaders: Array<Record<string, string>> = [];
    settingsRoutes({
      'GET /api/library/cloud-sync/status': () =>
        jsonResponse(
          makeStatus({
            phase: 'error',
            error: 'telegram_required',
            lastSync: null,
          }),
        ),
      'POST /api/library/cloud-sync/retry': (init) => {
        retryCalls += 1;
        retryBodies.push(JSON.parse(String(init?.body)));
        retryHeaders.push(init?.headers as Record<string, string>);
        if (retryCalls === 1) {
          return jsonResponse(
            { error: { code: 'rate_limited', message: 'Slow down' } },
            { status: 429, headers: { 'Retry-After': '3' } },
          );
        }
        return jsonResponse({
          status: makeStatus({ phase: 'ready', lastSync: 999_000 }),
        });
      },
    });
    const events = vi.fn();
    window.addEventListener(LIBRARY_CHANGED_EVENT, events);
    try {
      renderApp('/settings');
      await flushTimers(0);
      const region = screen.getByRole('region', { name: 'Controlo da sincronização na nuvem' });
      const alert = within(region).getByRole('alert');
      expect(alert).toHaveTextContent('Liga a conta Telegram');
      const retryButton = within(region).getByRole('button', { name: 'Tentar novamente' });
      fireEvent.click(retryButton);
      await flushTimers(0);
      expect(within(region).getByText(/3 segundos/)).toBeInTheDocument();
      expect(retryButton).toBeDisabled();
      expect(retryButton).toHaveAttribute('aria-busy', 'false');
      expect(within(region).getAllByRole('alert')).toHaveLength(1);

      await flushTimers(1000);
      expect(within(region).getByText(/2 segundos/)).toBeInTheDocument();
      expect(retryButton).toBeDisabled();
      await flushTimers(1000);
      await flushTimers(1000);
      expect(within(region).queryByText(/segundos/)).not.toBeInTheDocument();
      expect(retryButton).toBeEnabled();

      fireEvent.click(retryButton);
      await flushTimers(0);
      expect(screen.getByText('Sincronizado')).toBeInTheDocument();
      expect(retryBodies).toEqual([{}, {}]);
      expect(retryHeaders[0]?.['X-CSRF-Token']).toBe('csrf-default-token');
      expect(events).toHaveBeenCalled();
    } finally {
      window.removeEventListener(LIBRARY_CHANGED_EVENT, events);
    }
  });

  it('continues polling a ready status while pending changes remain and refreshes on drain', async () => {
    vi.useFakeTimers();
    let statusCalls = 0;
    settingsRoutes({
      'GET /api/library/cloud-sync/status': () => {
        statusCalls += 1;
        if (statusCalls === 1) {
          return jsonResponse(
            makeStatus({ phase: 'ready', pending: 2, active: true, lastSync: 1_000 }),
          );
        }
        if (statusCalls === 2) {
          return jsonResponse(
            makeStatus({ phase: 'ready', pending: 1, active: true, lastSync: 1_000 }),
          );
        }
        return jsonResponse(
          makeStatus({ phase: 'ready', pending: 0, active: true, lastSync: 2_000 }),
        );
      },
    });
    const events = vi.fn();
    window.addEventListener(LIBRARY_CHANGED_EVENT, events);
    try {
      renderApp('/settings');
      await flushTimers(0);
      const region = screen.getByRole('region', { name: 'Controlo da sincronização na nuvem' });
      expect(within(region).getByText('Sincronizado')).toBeInTheDocument();
      expect(within(region).getByText('2')).toBeInTheDocument();
      expect(statusCalls).toBe(1);

      await flushTimers(2000);
      expect(statusCalls).toBe(2);
      expect(within(region).getByText('1')).toBeInTheDocument();
      expect(events).not.toHaveBeenCalled();

      await flushTimers(2000);
      expect(statusCalls).toBe(3);
      expect(within(region).getByText('0')).toBeInTheDocument();
      expect(events).toHaveBeenCalledTimes(1);
      expect(
        within(region).getByText(formatCloudSyncLastSync(2_000, 'pt-PT') as string),
      ).toBeInTheDocument();

      await flushTimers(10_000);
      expect(statusCalls).toBe(3);
    } finally {
      window.removeEventListener(LIBRARY_CHANGED_EVENT, events);
    }
  });

  it('synchronizes now from ready through the retry endpoint and polls until completion', async () => {
    vi.useFakeTimers();
    let statusCalls = 0;
    const retryBodies: unknown[] = [];
    const retryHeaders: Array<Record<string, string>> = [];
    let retryCalls = 0;
    settingsRoutes({
      'GET /api/library/cloud-sync/status': () => {
        statusCalls += 1;
        if (statusCalls === 1) {
          return jsonResponse(
            makeStatus({ phase: 'ready', pending: 0, active: true, lastSync: 111_000 }),
          );
        }
        if (statusCalls === 2) {
          return jsonResponse(
            makeStatus({ phase: 'syncing', pending: 3, active: true, lastSync: 111_000 }),
          );
        }
        return jsonResponse(
          makeStatus({ phase: 'ready', pending: 0, active: true, lastSync: 222_000 }),
        );
      },
      'POST /api/library/cloud-sync/retry': (init) => {
        retryCalls += 1;
        retryBodies.push(JSON.parse(String(init?.body)));
        retryHeaders.push(init?.headers as Record<string, string>);
        return jsonResponse({
          status: makeStatus({
            phase: 'ready',
            pending: 0,
            active: true,
            lastSync: 111_000,
          }),
        });
      },
    });
    const events = vi.fn();
    window.addEventListener(LIBRARY_CHANGED_EVENT, events);
    try {
      renderApp('/settings');
      await flushTimers(0);
      const region = screen.getByRole('region', { name: 'Controlo da sincronização na nuvem' });
      const syncNow = within(region).getByRole('button', { name: 'Sincronizar agora' });
      fireEvent.click(syncNow);
      await flushTimers(0);
      expect(retryCalls).toBe(1);
      expect(retryBodies).toEqual([{}]);
      expect(retryHeaders[0]?.['X-CSRF-Token']).toBe('csrf-default-token');
      expect(statusCalls).toBe(1);
      expect(events).not.toHaveBeenCalled();

      await flushTimers(2000);
      expect(statusCalls).toBe(2);
      expect(within(region).getByText('A sincronizar…')).toBeInTheDocument();

      await flushTimers(2000);
      expect(statusCalls).toBe(3);
      expect(within(region).getByText('Sincronizado')).toBeInTheDocument();
      expect(events).toHaveBeenCalledTimes(1);
      expect(
        within(region).getByText(formatCloudSyncLastSync(222_000, 'pt-PT') as string),
      ).toBeInTheDocument();

      await flushTimers(10_000);
      expect(statusCalls).toBe(3);
    } finally {
      window.removeEventListener(LIBRARY_CHANGED_EVENT, events);
    }
  });

  it('handles rate limits and errors for sync now with a countdown', async () => {
    vi.useFakeTimers();
    let statusCalls = 0;
    settingsRoutes({
      'GET /api/library/cloud-sync/status': () => {
        statusCalls += 1;
        return jsonResponse(
          makeStatus({ phase: 'ready', pending: 1, active: true, lastSync: 5_000 }),
        );
      },
      'POST /api/library/cloud-sync/retry': () =>
        jsonResponse(
          { error: { code: 'rate_limited', message: 'Slow down' } },
          { status: 429, headers: { 'Retry-After': '2' } },
        ),
    });
    renderApp('/settings');
    await flushTimers(0);
    const region = screen.getByRole('region', { name: 'Controlo da sincronização na nuvem' });
    const syncNow = within(region).getByRole('button', { name: 'Sincronizar agora' });
    fireEvent.click(syncNow);
    await flushTimers(0);
    expect(within(region).getByRole('alert')).toHaveTextContent(/2 segundos/);
    expect(syncNow).toBeDisabled();
    expect(statusCalls).toBe(1);
    await flushTimers(1000);
    expect(within(region).getByText(/1 segundos/)).toBeInTheDocument();
    await flushTimers(1000);
    expect(syncNow).toBeEnabled();
  });

  it('renders the panel in English with accessible labels and status', async () => {
    window.localStorage.setItem('mlib.locale', 'en');
    settingsRoutes({
      'GET /api/library/cloud-sync/status': () =>
        jsonResponse(
          makeStatus({
            enabled: false,
            keyConfigured: false,
            phase: 'key_required',
            lastSync: null,
          }),
        ),
    });
    renderApp('/settings');
    const region = await screen.findByRole('region', { name: 'Cloud sync controls' });
    expect(await within(region).findByText('Recovery code required')).toBeInTheDocument();
    expect(within(region).getByText('Last sync')).toBeInTheDocument();
    expect(within(region).getByText('Not synced yet')).toBeInTheDocument();
    expect(within(region).getByText('Pending changes')).toBeInTheDocument();
    expect(within(region).getByText('Sync key')).toBeInTheDocument();
    expect(within(region).getByText('Not configured')).toBeInTheDocument();
    expect(
      within(region).getByRole('button', { name: 'Create recovery code' }),
    ).toBeInTheDocument();
    expect(within(region).getByText('Set up sync')).toBeInTheDocument();
    expect(
      within(region).getByLabelText('Import Android recovery code'),
    ).toBeInTheDocument();
    for (const button of within(region).getAllByRole('button')) {
      expect(button).toHaveAccessibleName();
    }
  });
});
