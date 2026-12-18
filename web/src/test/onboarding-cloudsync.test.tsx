import { act, fireEvent, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import type { AuthenticatedSessionResponse, OnboardingStatusResponse } from '../api/types';
import { LIBRARY_CHANGED_EVENT } from '../utils/library';
import { jsonResponse, renderApp, stubFetchRoutes } from './testUtils';

const onboardingSession: AuthenticatedSessionResponse = {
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
  profile: { id: 'profile-1', name: 'Perfil principal', setupState: 'pending_sources' },
  csrfToken: 'csrf-onboarding',
  setupRequired: true,
};

function onboardingStatus(
  cloudsync: NonNullable<OnboardingStatusResponse['cloudsync']>,
): OnboardingStatusResponse {
  return {
    profile: { id: 'profile-1', name: 'Perfil principal' },
    state: 'pending_sources',
    telegramLinked: true,
    telegram: { status: 'ready' },
    bot: { username: 'mlib_bot', status: 'present' },
    destinationConfigured: true,
    destination: { id: 'dest', title: 'Destino', canPost: true },
    sources: [{ id: 's1', title: 'Fonte Um', selected: true }],
    cloudsync,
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
}

async function flushTimers(ms = 0) {
  await act(async () => {
    await vi.advanceTimersByTimeAsync(ms);
  });
}

describe('onboarding restore-only CloudSync', () => {
  it('shows the read-only notice, enables outbound sync and polls until enabled', async () => {
    vi.useFakeTimers();
    let statusCalls = 0;
    let enableBody: unknown;
    let enableHeaders: Record<string, string> = {};
    const restoreOnlyState = onboardingStatus({
      available: true,
      state: 'restored',
      message: null,
      enabled: false,
      keyConfigured: true,
      phase: 'disabled',
      lastSync: null,
      pending: 0,
      error: null,
      restoreOnly: true,
    });
    const syncingState = onboardingStatus({
      available: true,
      state: 'restored',
      message: null,
      enabled: false,
      keyConfigured: true,
      phase: 'syncing',
      lastSync: null,
      pending: 1,
      error: null,
      restoreOnly: true,
    });
    const enabledState = onboardingStatus({
      available: true,
      state: 'restored',
      message: null,
      enabled: true,
      keyConfigured: true,
      phase: 'ready',
      lastSync: 444_000,
      pending: 0,
      error: null,
      restoreOnly: false,
    });
    stubFetchRoutes({
      'GET /api/onboarding/status': () => {
        statusCalls += 1;
        return jsonResponse(statusCalls === 1 ? restoreOnlyState : enabledState);
      },
      'GET /api/onboarding/chats?role=source&query=': () =>
        jsonResponse({
          items: [{ id: 's1', title: 'Fonte Um', type: 'channel', selected: true }],
        }),
      'POST /api/onboarding/cloud-sync/enable': (init) => {
        enableBody = JSON.parse(String(init?.body));
        enableHeaders = init?.headers as Record<string, string>;
        return jsonResponse(syncingState);
      },
    });
    const events = vi.fn();
    window.addEventListener(LIBRARY_CHANGED_EVENT, events);
    try {
      renderApp('/onboarding', { session: onboardingSession });
      await flushTimers(0);
      expect(
        screen.getByText(/O restauro foi apenas de leitura/i),
      ).toBeInTheDocument();
      expect(screen.getByText(/nos dois sentidos/i)).toBeInTheDocument();
      const enableButton = screen.getByRole('button', { name: 'Ativar sincronização' });
      fireEvent.click(enableButton);
      await flushTimers(0);
      expect(enableBody).toEqual({});
      expect(enableHeaders['X-CSRF-Token']).toBe('csrf-onboarding');
      const busyButton = screen.getByRole('button', { name: 'A ativar sincronização…' });
      expect(busyButton).toBeDisabled();
      expect(busyButton).toHaveAttribute('aria-busy', 'true');
      expect(events).toHaveBeenCalled();
      expect(statusCalls).toBe(1);

      await flushTimers(2000);
      expect(statusCalls).toBe(2);
      expect(
        screen.queryByText(/O restauro foi apenas de leitura/i),
      ).not.toBeInTheDocument();
      expect(
        screen.queryByRole('button', { name: 'Ativar sincronização' }),
      ).not.toBeInTheDocument();
      await flushTimers(6000);
      expect(statusCalls).toBe(2);
    } finally {
      window.removeEventListener(LIBRARY_CHANGED_EVENT, events);
    }
  });

  it('keeps polling onboarding status while ready with pending changes', async () => {
    vi.useFakeTimers();
    let statusCalls = 0;
    const pendingReady = onboardingStatus({
      available: true,
      state: 'enabled',
      message: null,
      enabled: true,
      keyConfigured: true,
      phase: 'ready',
      lastSync: 111_000,
      pending: 2,
      error: null,
      restoreOnly: false,
    });
    const drainedReady = onboardingStatus({
      available: true,
      state: 'enabled',
      message: null,
      enabled: true,
      keyConfigured: true,
      phase: 'ready',
      lastSync: 222_000,
      pending: 0,
      error: null,
      restoreOnly: false,
    });
    stubFetchRoutes({
      'GET /api/onboarding/status': () => {
        statusCalls += 1;
        return jsonResponse(statusCalls === 1 ? pendingReady : drainedReady);
      },
      'GET /api/onboarding/chats?role=source&query=': () => jsonResponse({ items: [] }),
    });
    renderApp('/onboarding', { session: onboardingSession });
    await flushTimers(0);
    expect(statusCalls).toBe(1);
    await flushTimers(2000);
    expect(statusCalls).toBe(2);
    await flushTimers(6000);
    expect(statusCalls).toBe(2);
  });

  it('maps telegram_required errors when enabling outbound sync', async () => {
    vi.useFakeTimers();
    const restoreOnlyState = onboardingStatus({
      available: true,
      state: 'restored',
      message: null,
      enabled: false,
      keyConfigured: true,
      phase: 'disabled',
      lastSync: null,
      pending: 0,
      error: null,
      restoreOnly: true,
    });
    stubFetchRoutes({
      'GET /api/onboarding/status': () => jsonResponse(restoreOnlyState),
      'GET /api/onboarding/chats?role=source&query=': () => jsonResponse({ items: [] }),
      'POST /api/onboarding/cloud-sync/enable': () =>
        jsonResponse(
          { error: { code: 'telegram_required', message: 'Telegram required' } },
          { status: 409 },
        ),
    });
    renderApp('/onboarding', { session: onboardingSession });
    await flushTimers(0);
    fireEvent.click(screen.getByRole('button', { name: 'Ativar sincronização' }));
    await flushTimers(0);
    expect(screen.getByRole('alert')).toHaveTextContent('Liga a conta Telegram');
    expect(screen.getByRole('button', { name: 'Ativar sincronização' })).toBeEnabled();
  });
});
