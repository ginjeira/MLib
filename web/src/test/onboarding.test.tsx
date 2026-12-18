import { act, fireEvent, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import type {
  AuthenticatedSessionResponse,
  OnboardingStatusResponse,
  SessionResponse,
  SetupState,
} from '../api/types';
import { translate } from '../i18n/translations';
import { normalizeOnboardingStatus, onboardingErrorMessage } from '../utils/onboarding';
import { createDeferred, emptyOverview, jsonResponse, renderApp } from './testUtils';

type Handler = (init?: RequestInit) => Response | Promise<Response>;

function stubApi(routes: Record<string, Handler>) {
  const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input);
    const method = (init?.method ?? 'GET').toUpperCase();
    const handler = routes[`${method} ${url}`] ?? routes[url];
    if (!handler) throw new Error(`Unexpected request ${method} ${url}`);
    return handler(init);
  });
  vi.stubGlobal('fetch', fetchMock);
  return fetchMock;
}

function authenticatedSession(
  options: {
    setupRequired?: boolean;
    setupState?: SetupState;
    csrfToken?: string;
  } = {},
): AuthenticatedSessionResponse {
  const setupRequired = options.setupRequired ?? true;
  return {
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
    profile: {
      id: 'profile-1',
      name: 'Perfil principal',
      setupState: options.setupState ?? (setupRequired ? 'pending_telegram' : 'ready'),
    },
    csrfToken: options.csrfToken ?? 'csrf-onboarding',
    setupRequired,
  };
}

const readySession = authenticatedSession({
  setupRequired: false,
  setupState: 'ready',
  csrfToken: 'csrf-ready',
});

const anonymousSession: SessionResponse = {
  authenticated: false,
  bootstrapRequired: false,
};

function baseStatus(
  overrides: Partial<OnboardingStatusResponse> = {},
): OnboardingStatusResponse {
  return {
    profile: { id: 'profile-1', name: 'Perfil principal' },
    state: 'pending_telegram',
    telegramLinked: false,
    telegram: { status: 'closed' },
    bot: null,
    destinationConfigured: false,
    destination: null,
    sources: [],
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
    ...overrides,
  };
}

function dumpStorage(storage: Storage): Array<[string, string | null]> {
  const entries: Array<[string, string | null]> = [];
  for (let index = 0; index < storage.length; index += 1) {
    const key = storage.key(index);
    if (key !== null) entries.push([key, storage.getItem(key)]);
  }
  return entries;
}

function expectNotStored(...values: string[]) {
  const local = JSON.stringify(dumpStorage(window.localStorage));
  const session = JSON.stringify(dumpStorage(window.sessionStorage));
  for (const value of values) {
    expect(local).not.toContain(value);
    expect(session).not.toContain(value);
  }
}

async function flushTimers(ms = 0) {
  await act(async () => {
    await vi.advanceTimersByTimeAsync(ms);
  });
}

describe('onboarding Telegram wizard', () => {
  it('runs phone -> code -> 2FA flow, clears sensitive inputs and never stores secrets', async () => {
    let startBody: unknown;
    let phoneBody: unknown;
    let codeBody: unknown;
    let passwordBody: unknown;
    stubApi({
      'GET /api/onboarding/status': () => jsonResponse(baseStatus()),
      'POST /api/onboarding/telegram/start': (init) => {
        startBody = JSON.parse(String(init?.body));
        return jsonResponse(
          baseStatus({
            telegram: { status: 'waiting_phone', phoneMasked: null },
          }),
        );
      },
      'POST /api/onboarding/telegram/phone': (init) => {
        phoneBody = JSON.parse(String(init?.body));
        return jsonResponse(
          baseStatus({
            telegram: {
              status: 'waiting_code',
              phoneMasked: '+351 *** 678',
              codeLength: 5,
              resendSeconds: 30,
            },
          }),
        );
      },
      'POST /api/onboarding/telegram/code': (init) => {
        codeBody = JSON.parse(String(init?.body));
        return jsonResponse(
          baseStatus({
            telegram: {
              status: 'waiting_password',
              phoneMasked: '+351 *** 678',
            },
          }),
        );
      },
      'POST /api/onboarding/telegram/password': (init) => {
        passwordBody = JSON.parse(String(init?.body));
        return jsonResponse(
          baseStatus({
            state: 'pending_destination',
            telegramLinked: true,
            telegram: { status: 'ready', phoneMasked: '+351 *** 678' },
            bot: { username: 'mlib_bot', status: 'unknown' },
          }),
        );
      },
      'GET /api/onboarding/chats?role=destination&query=': () =>
        jsonResponse({ items: [] }),
    });
    const user = userEvent.setup();
    renderApp('/onboarding', { session: authenticatedSession() });

    const startButton = await screen.findByRole('button', {
      name: 'Iniciar ligação ao Telegram',
    });
    await user.click(startButton);
    const phoneInput = await screen.findByLabelText('Número de telefone');
    expect(phoneInput).toHaveAttribute('type', 'tel');
    expect(phoneInput).toHaveAttribute('autocomplete', 'tel');
    await waitFor(() => expect(phoneInput).toHaveFocus());

    await user.type(phoneInput, '+351912345678');
    await user.click(screen.getByRole('button', { name: 'Enviar código' }));

    const codeInput = await screen.findByLabelText('Código de verificação');
    expect(codeInput).toHaveAttribute('inputmode', 'numeric');
    expect(codeInput).toHaveAttribute('autocomplete', 'one-time-code');
    expect(codeInput).toHaveAttribute('maxlength', '5');
    await waitFor(() => expect(codeInput).toHaveFocus());
    expect(screen.getByText('+351 *** 678')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Reenviar código (30 s)' })).toBeDisabled();

    await user.type(codeInput, '12345');
    await user.click(screen.getByRole('button', { name: 'Confirmar código' }));

    const passwordInput = await screen.findByLabelText('Palavra-passe 2FA do Telegram');
    expect(passwordInput).toHaveAttribute('type', 'password');
    await waitFor(() => expect(passwordInput).toHaveFocus());
    await user.type(passwordInput, 'two-factor-secret');
    await user.click(screen.getByRole('button', { name: 'Confirmar palavra-passe' }));

    expect(
      await screen.findByRole('heading', { name: 'Bot do Telegram' }),
    ).toBeInTheDocument();
    expect(screen.getByText('@mlib_bot')).toBeInTheDocument();
    expect(startBody).toEqual({});
    expect(phoneBody).toEqual({ phone: '+351912345678' });
    expect(codeBody).toEqual({ code: '12345' });
    expect(passwordBody).toEqual({ password: 'two-factor-secret' });
    expect(screen.queryByLabelText('Número de telefone')).not.toBeInTheDocument();
    expect(screen.queryByLabelText('Palavra-passe 2FA do Telegram')).not.toBeInTheDocument();
    expectNotStored('+351912345678', '12345', 'two-factor-secret', 'two-factor');
  });

  it('shows resend countdown and allows resending after it expires', async () => {
    let resendBody: unknown;
    stubApi({
      'GET /api/onboarding/status': () =>
        jsonResponse(
          baseStatus({
            telegram: { status: 'waiting_code', phoneMasked: '+351 *** 678', resendSeconds: 2 },
          }),
        ),
      'POST /api/onboarding/telegram/code/resend': (init) => {
        resendBody = JSON.parse(String(init?.body));
        return jsonResponse(
          baseStatus({
            telegram: { status: 'waiting_code', phoneMasked: '+351 *** 678', resendSeconds: 0 },
          }),
        );
      },
    });
    const user = userEvent.setup();
    renderApp('/onboarding', { session: authenticatedSession() });
    const codeInput = await screen.findByLabelText('Código de verificação');
    expect(codeInput).toBeInTheDocument();
    const resend = screen.getByRole('button', { name: 'Reenviar código (2 s)' });
    expect(resend).toBeDisabled();
    await waitFor(
      () => expect(screen.getByRole('button', { name: 'Reenviar código' })).toBeEnabled(),
      { timeout: 3500 },
    );
    await user.click(screen.getByRole('button', { name: 'Reenviar código' }));
    expect(resendBody).toEqual({});
  });

  it('supports QR start, renders the QR SVG/link fallback and cancels back to phone', async () => {
    let qrBody: unknown;
    let cancelBody: unknown;
    stubApi({
      'GET /api/onboarding/status': () =>
        jsonResponse(baseStatus({ telegram: { status: 'waiting_phone' } })),
      'POST /api/onboarding/telegram/qr': (init) => {
        qrBody = JSON.parse(String(init?.body));
        return jsonResponse(
          baseStatus({
            telegram: {
              status: 'waiting_qr',
              qr: { link: 'tg://login?token=qr-token-123' },
            },
          }),
        );
      },
      'POST /api/onboarding/telegram/qr/cancel': (init) => {
        cancelBody = JSON.parse(String(init?.body));
        return jsonResponse(baseStatus({ telegram: { status: 'waiting_phone' } }));
      },
    });
    const user = userEvent.setup();
    renderApp('/onboarding', { session: authenticatedSession() });
    expect(await screen.findByLabelText('Número de telefone')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Código QR' }));
    expect(await screen.findByText('Ligar com código QR')).toBeInTheDocument();
    const link = screen.getByRole('link', { name: 'tg://login?token=qr-token-123' });
    expect(link).toHaveAttribute('href', 'tg://login?token=qr-token-123');
    const img = await screen.findByRole('img', {
      name: 'Código QR para ligar a conta Telegram',
    });
    expect(img.getAttribute('src')).toMatch(/^data:image\/svg\+xml/);
    expect(screen.getByText('À espera de confirmação no Telegram…')).toBeInTheDocument();
    expect(qrBody).toEqual({});
    expectNotStored('qr-token-123');

    await user.click(screen.getByRole('button', { name: 'Cancelar QR e usar telefone' }));
    expect(await screen.findByLabelText('Número de telefone')).toBeInTheDocument();
    expect(cancelBody).toEqual({});
  });

  it('polls QR status every 1.5s while waiting and stops when the state changes', async () => {
    vi.useFakeTimers();
    let statusCalls = 0;
    stubApi({
      'GET /api/onboarding/status': () => {
        statusCalls += 1;
        if (statusCalls === 1) {
          return jsonResponse(
            baseStatus({
              telegram: {
                status: 'waiting_qr',
                qr: { link: 'tg://login?token=qr-poll' },
              },
            }),
          );
        }
        return jsonResponse(
          baseStatus({
            telegram: { status: 'waiting_code', phoneMasked: '+351 *** 111' },
          }),
        );
      },
    });
    renderApp('/onboarding', { session: authenticatedSession() });
    await flushTimers(0);
    expect(screen.getByText('À espera do código QR')).toBeInTheDocument();
    expect(statusCalls).toBe(1);

    await flushTimers(1500);
    await flushTimers(0);
    expect(statusCalls).toBe(2);
    expect(screen.getByText('Código do Telegram')).toBeInTheDocument();
    expect(screen.getByText('+351 *** 111')).toBeInTheDocument();

    await flushTimers(5000);
    expect(statusCalls).toBe(2);
  });

  it('reconciles QR login completion into pending_destination', async () => {
    vi.useFakeTimers();
    let statusCalls = 0;
    let startCalls = 0;
    let startBody: unknown;
    stubApi({
      'GET /api/onboarding/status': () => {
        statusCalls += 1;
        if (statusCalls === 1) {
          return jsonResponse(
            baseStatus({
              telegram: { status: 'waiting_qr', qr: { link: 'tg://login?token=qr-ready' } },
            }),
          );
        }
        return jsonResponse(
          baseStatus({ telegram: { status: 'ready', phoneMasked: null } }),
        );
      },
      'POST /api/onboarding/telegram/start': (init) => {
        startCalls += 1;
        startBody = JSON.parse(String(init?.body));
        return jsonResponse(
          baseStatus({
            state: 'pending_destination',
            telegramLinked: true,
            telegram: { status: 'ready' },
            bot: { username: 'mlib_bot', status: 'unknown' },
          }),
        );
      },
      'GET /api/onboarding/chats?role=destination&query=': () =>
        jsonResponse({ items: [] }),
    });
    renderApp('/onboarding', { session: authenticatedSession() });
    await flushTimers(0);
    expect(screen.getByText('À espera do código QR')).toBeInTheDocument();
    await flushTimers(1500);
    await flushTimers(0);
    await flushTimers(0);
    expect(statusCalls).toBe(2);
    expect(startCalls).toBe(1);
    expect(startBody).toEqual({});
    expect(screen.getByRole('heading', { name: 'Bot do Telegram' })).toBeInTheDocument();
  });

  it('stops QR polling and cleans up on unmount', async () => {
    vi.useFakeTimers();
    let statusCalls = 0;
    stubApi({
      'GET /api/onboarding/status': () => {
        statusCalls += 1;
        return jsonResponse(
          baseStatus({
            telegram: { status: 'waiting_qr', qr: { link: 'tg://login?token=unmount' } },
          }),
        );
      },
    });
    const view = renderApp('/onboarding', { session: authenticatedSession() });
    await flushTimers(0);
    expect(statusCalls).toBe(1);
    act(() => view.unmount());
    await flushTimers(5000);
    expect(statusCalls).toBe(1);
  });

  it('shows expiry errors from the QR poll and stops polling', async () => {
    vi.useFakeTimers();
    let statusCalls = 0;
    stubApi({
      'GET /api/onboarding/status': () => {
        statusCalls += 1;
        if (statusCalls === 1) {
          return jsonResponse(
            baseStatus({
              telegram: { status: 'waiting_qr', qr: { link: 'tg://login?token=expire' } },
            }),
          );
        }
        return jsonResponse(
          baseStatus({ telegram: { status: 'error', error: 'expired' } }),
        );
      },
    });
    renderApp('/onboarding', { session: authenticatedSession() });
    await flushTimers(0);
    await flushTimers(1500);
    expect(statusCalls).toBe(2);
    expect(screen.getByRole('alert')).toHaveTextContent(
      'O código ou pedido expirou. Reinicia a ligação e tenta novamente.',
    );
    await flushTimers(5000);
    expect(statusCalls).toBe(2);
  });

  it('resets Telegram linking from the advanced section', async () => {
    let resetBody: unknown;
    stubApi({
      'GET /api/onboarding/status': () =>
        jsonResponse(baseStatus({ telegram: { status: 'waiting_phone' } })),
      'POST /api/onboarding/telegram/logout': (init) => {
        resetBody = JSON.parse(String(init?.body));
        return jsonResponse(baseStatus({ telegram: { status: 'closed' } }));
      },
    });
    const user = userEvent.setup();
    renderApp('/onboarding', { session: authenticatedSession() });
    await screen.findByLabelText('Número de telefone');
    await user.click(screen.getByText('Avançado'));
    await user.click(screen.getByRole('button', { name: 'Repor ligação ao Telegram' }));
    expect(resetBody).toEqual({});
    expect(
      await screen.findByRole('button', { name: 'Iniciar ligação ao Telegram' }),
    ).toBeInTheDocument();
  });

  it('maps validation and rate-limit errors and clears sensitive fields', async () => {
    let phoneCalls = 0;
    let codeCalls = 0;
    stubApi({
      'GET /api/onboarding/status': () =>
        jsonResponse(
          baseStatus({
            telegram: { status: 'waiting_phone' },
          }),
        ),
      'POST /api/onboarding/telegram/phone': () => {
        phoneCalls += 1;
        return jsonResponse(
          { error: { code: 'invalid_phone', message: 'Bad phone' } },
          { status: 400 },
        );
      },
      'POST /api/onboarding/telegram/code': () => {
        codeCalls += 1;
        if (codeCalls === 1) {
          return jsonResponse(
            { error: { code: 'invalid_code', message: 'Bad code' } },
            { status: 400 },
          );
        }
        return jsonResponse(
          { error: { code: 'flood_wait', message: 'Slow down' } },
          { status: 429, headers: { 'Retry-After': '7' } },
        );
      },
    });
    const user = userEvent.setup();
    renderApp('/onboarding', { session: authenticatedSession() });
    const phoneInput = await screen.findByLabelText('Número de telefone');
    await user.type(phoneInput, '123');
    await user.click(screen.getByRole('button', { name: 'Enviar código' }));
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent(
      'Número de telefone inválido. Verifica o indicativo e tenta novamente.',
    );
    expect(alert).toHaveAttribute('aria-live', 'assertive');
    expect(phoneInput).toHaveValue('');
    expect(phoneCalls).toBe(1);
  });

  it('handles invalid_code and flood_wait on the code form', async () => {
    let codeCalls = 0;
    stubApi({
      'GET /api/onboarding/status': () =>
        jsonResponse(
          baseStatus({
            telegram: { status: 'waiting_code', phoneMasked: '+351 *** 678', resendSeconds: 0 },
          }),
        ),
      'POST /api/onboarding/telegram/code': () => {
        codeCalls += 1;
        if (codeCalls === 1) {
          return jsonResponse(
            { error: { code: 'invalid_code', message: 'Bad code' } },
            { status: 400 },
          );
        }
        return jsonResponse(
          { error: { code: 'flood_wait', message: 'Slow down' } },
          { status: 429, headers: { 'Retry-After': '7' } },
        );
      },
    });
    const user = userEvent.setup();
    renderApp('/onboarding', { session: authenticatedSession() });
    const codeInput = await screen.findByLabelText('Código de verificação');
    await user.type(codeInput, '11111');
    await user.click(screen.getByRole('button', { name: 'Confirmar código' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Código inválido.');
    expect(codeInput).toHaveValue('');
    expect(codeInput).toHaveFocus();
    await user.type(codeInput, '22222');
    await user.click(screen.getByRole('button', { name: 'Confirmar código' }));
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'O Telegram limitou os pedidos. Tenta novamente dentro de 7 segundos.',
    );
    expect(codeInput).toHaveValue('');
  });

  it('counts down 429 Retry-After and re-enables actions', async () => {
    vi.useFakeTimers();
    stubApi({
      'GET /api/onboarding/status': () => jsonResponse(baseStatus()),
      'POST /api/onboarding/telegram/start': () =>
        jsonResponse(
          { error: { code: 'rate_limited', message: 'Slow down' } },
          { status: 429, headers: { 'Retry-After': '30' } },
        ),
    });
    renderApp('/onboarding', { session: authenticatedSession() });
    await flushTimers(0);
    const start = screen.getByRole('button', { name: 'Iniciar ligação ao Telegram' });
    fireEvent.click(start);
    await flushTimers(0);
    await flushTimers(0);
    expect(screen.getByRole('alert')).toHaveTextContent(
      'Demasiados pedidos. Tenta novamente dentro de 30 segundos.',
    );
    expect(start).toBeDisabled();
    await flushTimers(1000);
    expect(screen.getByRole('alert')).toHaveTextContent('dentro de 29 segundos');
    for (let index = 0; index < 29; index += 1) {
      await flushTimers(1000);
    }
    await flushTimers(0);
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    expect(start).toBeEnabled();
  });

  it('redirects to login when a mutation returns 401 and session refresh is anonymous', async () => {
    const fetchMock = stubApi({
      'GET /api/onboarding/status': () => jsonResponse(baseStatus()),
      'POST /api/onboarding/telegram/start': () =>
        jsonResponse(
          { error: { code: 'unauthenticated', message: 'Session expired' } },
          { status: 401 },
        ),
      'GET /api/auth/session': () => jsonResponse(anonymousSession),
    });
    const user = userEvent.setup();
    renderApp('/onboarding', { session: authenticatedSession() });
    await user.click(
      await screen.findByRole('button', { name: 'Iniciar ligação ao Telegram' }),
    );
    expect(
      await screen.findByRole('heading', { level: 1, name: 'Iniciar sessão' }),
    ).toBeInTheDocument();
    expect(
      fetchMock.mock.calls.some(([url]) => String(url) === '/api/auth/session'),
    ).toBe(true);
  });
});

describe('onboarding destination step', () => {
  it('checks and explicitly starts the bot, distinguishing start_requested and present', async () => {
    let checkBody: unknown;
    let startBody: unknown;
    let botStatus: 'not_started' | 'start_requested' | 'present' = 'not_started';
    stubApi({
      'GET /api/onboarding/status': () =>
        jsonResponse(
          baseStatus({
            state: 'pending_destination',
            telegramLinked: true,
            telegram: { status: 'ready', phoneMasked: '+351 *** 678' },
            bot: { username: 'mlib_bot', status: botStatus },
          }),
        ),
      'GET /api/onboarding/chats?role=destination&query=': () =>
        jsonResponse({ items: [] }),
      'POST /api/onboarding/bot/check': (init) => {
        checkBody = JSON.parse(String(init?.body));
        return jsonResponse(
          baseStatus({
            state: 'pending_destination',
            telegramLinked: true,
            telegram: { status: 'ready' },
            bot: { username: 'mlib_bot', status: 'start_requested' },
          }),
        );
      },
      'POST /api/onboarding/bot/start': (init) => {
        startBody = JSON.parse(String(init?.body));
        return jsonResponse(
          baseStatus({
            state: 'pending_destination',
            telegramLinked: true,
            telegram: { status: 'ready' },
            bot: { username: 'mlib_bot', status: 'present' },
          }),
        );
      },
    });
    const user = userEvent.setup();
    renderApp('/onboarding', { session: authenticatedSession({ setupState: 'pending_destination' }) });
    expect(await screen.findByText('Bot não iniciado')).toBeInTheDocument();
    expect(screen.getByText('@mlib_bot')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Verificar bot' }));
    expect(await screen.findByText(/Início pedido/)).toBeInTheDocument();
    expect(screen.getByText(/envia \/start para @mlib_bot/)).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Iniciar bot (/start)' }));
    expect(await screen.findByText('Bot presente')).toBeInTheDocument();
    expect(checkBody).toEqual({});
    expect(startBody).toEqual({});
  });

  it('searches chats, blocks canPost=false, handles bot_not_checked and saves a destination', async () => {
    let searchUrl = '';
    let saveCalls = 0;
    let destinationBody: unknown;
    stubApi({
      'GET /api/onboarding/status': () =>
        jsonResponse(
          baseStatus({
            state: 'pending_destination',
            telegramLinked: true,
            telegram: { status: 'ready' },
            bot: { username: 'mlib_bot', status: 'present' },
          }),
        ),
      'GET /api/onboarding/chats?role=destination&query=': () =>
        jsonResponse({
          items: [
            { id: 'c1', title: 'Canal Fado', type: 'channel', canPost: true },
            {
              id: 'c2',
              title: 'Canal Bloqueado',
              type: 'supergroup',
              canPost: false,
              isMember: true,
            },
            { id: 'c3', title: 'Grupo Duvidoso', type: 'group', canPost: null },
          ],
        }),
      'GET /api/onboarding/chats?role=destination&query=fado': () =>
        jsonResponse({
          items: [{ id: 'c4', title: 'Fado Pesquisa', type: 'channel', canPost: true }],
        }),
      'POST /api/onboarding/destination': (init) => {
        saveCalls += 1;
        destinationBody = JSON.parse(String(init?.body));
        if (saveCalls === 1) {
          return jsonResponse(
            { error: { code: 'bot_not_checked', message: 'Check the bot first' } },
            { status: 409 },
          );
        }
        return jsonResponse(
          baseStatus({
            state: 'pending_sources',
            telegramLinked: true,
            telegram: { status: 'ready' },
            bot: { username: 'mlib_bot', status: 'present' },
            destinationConfigured: true,
            destination: { id: 'c1', title: 'Canal Fado', canPost: true },
          }),
        );
      },
      'GET /api/onboarding/chats?role=source&query=': () =>
        jsonResponse({ items: [] }),
    });
    const user = userEvent.setup();
    renderApp('/onboarding', { session: authenticatedSession({ setupState: 'pending_destination' }) });

    expect(await screen.findByText('Canal Fado')).toBeInTheDocument();
    const blocked = screen.getByRole('radio', { name: /Canal Bloqueado/ });
    expect(blocked).toBeDisabled();
    expect(screen.getByText(/Sem permissão para publicar/)).toBeInTheDocument();
    expect(screen.getByRole('radio', { name: /Grupo Duvidoso/ })).toBeDisabled();
    expect(screen.getByText(/Permissão de publicação desconhecida/)).toBeInTheDocument();

    const search = screen.getByLabelText('Procurar chats de destino');
    await user.type(search, 'fado');
    await user.click(screen.getByRole('button', { name: 'Procurar chats' }));
    expect(await screen.findByText('Fado Pesquisa')).toBeInTheDocument();
    const chatCalls = vi
      .mocked(globalThis.fetch)
      .mock.calls.filter(([url]) => String(url).includes('/api/onboarding/chats'));
    searchUrl = String(chatCalls[chatCalls.length - 1]?.[0]);
    expect(searchUrl).toBe('/api/onboarding/chats?role=destination&query=fado');

    await user.click(screen.getByRole('radio', { name: /Fado Pesquisa/ }));
    await user.click(screen.getByRole('button', { name: 'Guardar destino' }));
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent(
      'Verifica primeiro se o bot está presente antes de guardar o destino.',
    );
    expect(destinationBody).toEqual({ chatId: 'c4' });

    await user.click(screen.getByRole('button', { name: 'Guardar destino' }));
    expect(
      await screen.findByText('Sincronização na nuvem (opcional)'),
    ).toBeInTheDocument();
    expect(
      screen.getByText('Escolhe pelo menos uma fonte de música para o perfil.'),
    ).toBeInTheDocument();
  });

  it('selects and saves the MLib Archive owner channel and disables missing permissions', async () => {
    let destinationBody: unknown;
    stubApi({
      'GET /api/onboarding/status': () =>
        jsonResponse(
          baseStatus({
            state: 'pending_destination',
            telegramLinked: true,
            telegram: { status: 'ready' },
            bot: { username: 'mlib_bot', status: 'present' },
          }),
        ),
      'GET /api/onboarding/chats?role=destination&query=': () =>
        jsonResponse({
          items: [
            {
              id: 'archive-1',
              title: 'MLib Archive',
              type: 'channel',
              canPost: true,
              isMember: true,
              isOwnerOrAdmin: true,
            },
            {
              id: 'unknown-1',
              title: 'Sem Permissão',
              type: 'channel',
              canPost: null,
              isMember: true,
              isOwnerOrAdmin: true,
            },
          ],
        }),
      'POST /api/onboarding/destination': (init) => {
        destinationBody = JSON.parse(String(init?.body));
        return jsonResponse(
          baseStatus({
            state: 'pending_sources',
            telegramLinked: true,
            telegram: { status: 'ready' },
            bot: { username: 'mlib_bot', status: 'present' },
            destinationConfigured: true,
            destination: { id: 'archive-1', title: 'MLib Archive', canPost: true },
          }),
        );
      },
      'GET /api/onboarding/chats?role=source&query=': () =>
        jsonResponse({ items: [] }),
    });
    const user = userEvent.setup();
    renderApp('/onboarding', {
      session: authenticatedSession({ setupState: 'pending_destination' }),
    });

    const archive = await screen.findByRole('radio', { name: /MLib Archive/ });
    expect(archive).toBeEnabled();
    expect(screen.getByRole('radio', { name: /Sem Permissão/ })).toBeDisabled();
    await user.click(archive);
    await user.click(screen.getByRole('button', { name: 'Guardar destino' }));
    expect(destinationBody).toEqual({ chatId: 'archive-1' });
  });
});

describe('onboarding sources, CloudSync and indexing', () => {
  it('shows optional CloudSync restore with recovery code and clears it', async () => {
    let restoreBody: unknown;
    stubApi({
      'GET /api/onboarding/status': () =>
        jsonResponse(
          baseStatus({
            state: 'pending_sources',
            telegramLinked: true,
            destinationConfigured: true,
            destination: { id: 'dest', title: 'Destino', canPost: true },
            cloudsync: { available: true, state: 'available', message: null },
            sources: [{ id: 's1', title: 'Fonte Um', selected: true }],
          }),
        ),
      'GET /api/onboarding/chats?role=source&query=': () =>
        jsonResponse({
          items: [
            { id: 's1', title: 'Fonte Um', type: 'channel', selected: true },
            { id: 's2', title: 'Fonte Dois', type: 'group' },
          ],
        }),
      'POST /api/onboarding/cloud-sync': (init) => {
        restoreBody = JSON.parse(String(init?.body));
        return jsonResponse(
          baseStatus({
            state: 'pending_sources',
            telegramLinked: true,
            destinationConfigured: true,
            destination: { id: 'dest', title: 'Destino', canPost: true },
            cloudsync: { available: true, state: 'restored', message: null },
            sources: [{ id: 's1', title: 'Fonte Um', selected: true }],
          }),
        );
      },
    });
    const user = userEvent.setup();
    renderApp('/onboarding', { session: authenticatedSession({ setupState: 'pending_sources' }) });
    expect(await screen.findByText('Sincronização na nuvem (opcional)')).toBeInTheDocument();
    expect(screen.getByText(/Está disponível uma cópia de segurança/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Ignorar sincronização' })).toBeInTheDocument();
    expect(await screen.findByText('Fonte Um')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Restaurar cópia' }));
    expect(await screen.findByText('Introduz o código de recuperação.')).toBeInTheDocument();
    expect(restoreBody).toBeUndefined();

    const recoveryInput = screen.getByLabelText('Código de recuperação');
    await user.type(recoveryInput, 'RECOVERY-SECRET-123');
    await user.click(screen.getByRole('button', { name: 'Restaurar cópia' }));
    expect(await screen.findByText('Sincronização na nuvem restaurada.')).toBeInTheDocument();
    expect(restoreBody).toEqual({ mode: 'restore', recoveryCode: 'RECOVERY-SECRET-123' });
    expect(screen.queryByLabelText('Código de recuperação')).not.toBeInTheDocument();
    expectNotStored('RECOVERY-SECRET-123');
  });

  it('shows skip when CloudSync is unavailable and sends mode skip', async () => {
    let skipBody: unknown;
    stubApi({
      'GET /api/onboarding/status': () =>
        jsonResponse(
          baseStatus({
            state: 'pending_sources',
            telegramLinked: true,
            cloudsync: { available: false, state: 'none', message: null },
          }),
        ),
      'GET /api/onboarding/chats?role=source&query=': () => jsonResponse({ items: [] }),
      'POST /api/onboarding/cloud-sync': (init) => {
        skipBody = JSON.parse(String(init?.body));
        return jsonResponse(
          baseStatus({
            state: 'pending_sources',
            telegramLinked: true,
            cloudsync: { available: false, state: 'none', message: null },
          }),
        );
      },
    });
    const user = userEvent.setup();
    renderApp('/onboarding', { session: authenticatedSession({ setupState: 'pending_sources' }) });
    expect(await screen.findByText(/Não existe nenhuma cópia de segurança/)).toBeInTheDocument();
    expect(screen.queryByLabelText('Código de recuperação')).not.toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Ignorar sincronização' }));
    expect(await screen.findByText('Sincronização na nuvem ignorada.')).toBeInTheDocument();
    expect(skipBody).toEqual({ mode: 'skip' });
  });

  it('searches and multi-selects sources, validates at least one and starts indexing', async () => {
    let sourcesBody: unknown;
    let sourceCalls = 0;
    let currentStatus = baseStatus({
      state: 'pending_sources',
      telegramLinked: true,
      cloudsync: { available: false, state: 'none', message: null },
      sources: [{ id: 's1', title: 'Fonte Um', selected: true }],
    });
    stubApi({
      'GET /api/onboarding/status': () => jsonResponse(currentStatus),
      'GET /api/onboarding/chats?role=source&query=': () => {
        sourceCalls += 1;
        return jsonResponse({
          items: [
            { id: 's1', title: 'Fonte Um', type: 'channel' },
            { id: 's2', title: 'Fonte Dois', type: 'group' },
          ],
        });
      },
      'GET /api/onboarding/chats?role=source&query=outra': () =>
        jsonResponse({
          items: [{ id: 's3', title: 'Fonte Pesquisa', type: 'channel' }],
        }),
      'POST /api/onboarding/sources': (init) => {
        sourcesBody = JSON.parse(String(init?.body));
        currentStatus = baseStatus({
          state: 'pending_sources',
          telegramLinked: true,
          cloudsync: { available: false, state: 'none', message: null },
          sources: [
            { id: 's1', title: 'Fonte Um', selected: true },
            { id: 's2', title: 'Fonte Dois', selected: true },
          ],
          indexing: {
            active: true,
            state: 'running',
            processed: 1,
            total: 3,
            currentTitle: 'Faixa A',
            message: 'A indexar',
          },
        });
        return jsonResponse(currentStatus);
      },
    });
    const user = userEvent.setup();
    renderApp('/onboarding', { session: authenticatedSession({ setupState: 'pending_sources' }) });
    const sourceOne = await screen.findByRole('checkbox', { name: /Fonte Um/ });
    expect(sourceOne).toBeChecked();
    const sourceTwo = screen.getByRole('checkbox', { name: /Fonte Dois/ });
    expect(sourceTwo).not.toBeChecked();

    await user.click(sourceOne);
    await user.click(screen.getByRole('button', { name: 'Guardar fontes e iniciar indexação' }));
    expect(await screen.findByText('Seleciona pelo menos uma fonte.')).toBeInTheDocument();
    expect(sourcesBody).toBeUndefined();

    await user.click(sourceOne);
    await user.click(sourceTwo);
    expect(screen.getByText('2 selecionada(s)')).toBeInTheDocument();
    await user.type(screen.getByLabelText('Procurar fontes'), 'outra');
    await user.click(screen.getByRole('button', { name: 'Procurar fontes' }));
    expect(await screen.findByText('Fonte Pesquisa')).toBeInTheDocument();
    expect(screen.getByText('2 selecionada(s)')).toBeInTheDocument();
    expect(sourceCalls).toBeGreaterThanOrEqual(1);
    const fetchMock = vi.mocked(globalThis.fetch);
    expect(
      fetchMock.mock.calls.some(
        ([url]) => String(url) === '/api/onboarding/chats?role=source&query=outra',
      ),
    ).toBe(true);

    await user.click(screen.getByRole('button', { name: 'Guardar fontes e iniciar indexação' }));
    expect(sourcesBody).toEqual({ sourceIds: ['s1', 's2'] });
    const progressbar = await screen.findByRole('progressbar', {
      name: 'Progresso da indexação',
    });
    expect(progressbar).toHaveAttribute('aria-valuemin', '0');
    expect(progressbar).toHaveAttribute('aria-valuemax', '3');
    expect(progressbar).toHaveAttribute('aria-valuenow', '1');
    expect(screen.getByText('A processar: Faixa A')).toBeInTheDocument();
    expect(screen.getAllByText('1 de 3').length).toBeGreaterThan(0);
  });

  it('polls indexing progress, surfaces poll errors and retries', async () => {
    vi.useFakeTimers();
    let statusCalls = 0;
    stubApi({
      'GET /api/onboarding/status': () => {
        statusCalls += 1;
        if (statusCalls === 1) {
          return jsonResponse(
            baseStatus({
              state: 'pending_sources',
              telegramLinked: true,
              cloudsync: { available: false, state: 'none', message: null },
              sources: [{ id: 's1', title: 'Fonte Um', selected: true }],
              indexing: {
                active: true,
                state: 'running',
                processed: 1,
                total: 4,
                currentTitle: 'Faixa 1',
                message: null,
              },
            }),
          );
        }
        if (statusCalls === 2) {
          throw new TypeError('network down');
        }
        return jsonResponse(
          baseStatus({
            state: 'pending_sources',
            telegramLinked: true,
            cloudsync: { available: false, state: 'none', message: null },
            sources: [{ id: 's1', title: 'Fonte Um', selected: true }],
            indexing: {
              active: false,
              state: 'done',
              processed: 4,
              total: 4,
              currentTitle: null,
              message: null,
            },
            canComplete: true,
          }),
        );
      },
      'GET /api/onboarding/chats?role=source&query=': () =>
        jsonResponse({ items: [{ id: 's1', title: 'Fonte Um', type: 'channel' }] }),
    });
    renderApp('/onboarding', { session: authenticatedSession({ setupState: 'pending_sources' }) });
    await flushTimers(0);
    await flushTimers(0);
    const progressbar = screen.getByRole('progressbar', { name: 'Progresso da indexação' });
    expect(progressbar).toHaveAttribute('aria-valuenow', '1');
    await flushTimers(1500);
    await flushTimers(0);
    expect(statusCalls).toBe(2);
    expect(
      screen.getByText('Não foi possível atualizar o progresso da indexação.'),
    ).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Tentar novamente' }));
    await flushTimers(0);
    await flushTimers(0);
    expect(
      screen.getByRole('progressbar', { name: 'Progresso da indexação' }),
    ).toHaveAttribute('aria-valuenow', '4');
    expect(screen.getByText('Indexação concluída.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Concluir configuração' })).toBeInTheDocument();
    await flushTimers(5000);
    expect(statusCalls).toBe(3);
  });

  it('completes onboarding, refreshes auth and continues home', async () => {
    let completeBody: unknown;
    let sessionCalls = 0;
    const fetchMock = stubApi({
      'GET /api/onboarding/status': () =>
        jsonResponse(
          baseStatus({
            state: 'pending_sources',
            telegramLinked: true,
            destinationConfigured: true,
            destination: { id: 'dest', title: 'Destino Musical', canPost: true },
            cloudsync: { available: false, state: 'none', message: null },
            sources: [{ id: 's1', title: 'Fonte Um', selected: true }],
            indexing: {
              active: false,
              state: 'done',
              processed: 3,
              total: 3,
              currentTitle: null,
              message: null,
            },
            canComplete: true,
          }),
        ),
      'GET /api/onboarding/chats?role=source&query=': () =>
        jsonResponse({ items: [{ id: 's1', title: 'Fonte Um', type: 'channel' }] }),
      'POST /api/onboarding/complete': (init) => {
        completeBody = JSON.parse(String(init?.body));
        return jsonResponse(
          baseStatus({
            state: 'ready',
            telegramLinked: true,
            telegram: { status: 'ready', phoneMasked: '+351 *** 678' },
            bot: { username: 'mlib_bot', status: 'present' },
            destinationConfigured: true,
            destination: { id: 'dest', title: 'Destino Musical', canPost: true },
            cloudsync: { available: false, state: 'restored', message: null },
            sources: [{ id: 's1', title: 'Fonte Um', selected: true }],
            indexing: {
              active: false,
              state: 'done',
              processed: 3,
              total: 3,
              currentTitle: null,
              message: null,
            },
            canComplete: true,
          }),
        );
      },
      'GET /api/auth/session': () => {
        sessionCalls += 1;
        return jsonResponse(readySession);
      },
      'GET /api/library/overview': () => jsonResponse(emptyOverview),
    });
    const user = userEvent.setup();
    renderApp('/onboarding', { session: authenticatedSession({ setupState: 'pending_sources' }) });
    const complete = await screen.findByRole('button', { name: 'Concluir configuração' });
    await user.click(complete);
    expect(
      await screen.findByRole('heading', { level: 2, name: 'Pronto' }),
    ).toBeInTheDocument();
    expect(sessionCalls).toBe(1);
    expect(completeBody).toEqual({});
    expect(screen.getByText('Destino Musical')).toBeInTheDocument();
    expect(screen.getByText('Fonte Um')).toBeInTheDocument();
    expect(screen.getAllByText('Ana Silva (@ana)').length).toBeGreaterThan(0);
    const completeCall = fetchMock.mock.calls.find(
      ([url, init]) =>
        String(url) === '/api/onboarding/complete' && (init?.method ?? 'GET') === 'POST',
    );
    expect((completeCall?.[1]?.headers as Record<string, string>)['X-CSRF-Token']).toBe(
      'csrf-onboarding',
    );

    await user.click(screen.getByRole('link', { name: 'Continuar para a aplicação' }));
    expect(
      await screen.findByRole('heading', { level: 1, name: 'A tua biblioteca' }),
    ).toBeInTheDocument();
  });

  it('reconfigures from ready, picks MLib Archive, saves sources and completes', async () => {
    let reconfigureBody: unknown;
    let reconfigureHeaders: Record<string, string> = {};
    let destinationBody: unknown;
    let sourcesBody: unknown;
    let completeBody: unknown;
    let sessionCalls = 0;
    let currentStatus = baseStatus({
      state: 'ready',
      telegramLinked: true,
      telegram: { status: 'ready', phoneMasked: '+351 *** 678' },
      bot: { username: 'mlib_bot', status: 'present' },
      destinationConfigured: true,
      destination: { id: 'old-dest', title: 'Destino Antigo', canPost: true },
      cloudsync: { available: true, state: 'restored', message: null },
      sources: [{ id: 'old-source', title: 'Fonte Antiga', selected: true }],
      indexing: {
        active: false,
        state: 'done',
        processed: 2,
        total: 2,
        currentTitle: null,
        message: null,
      },
      canComplete: false,
    });
    let currentSession = readySession;
    const fetchMock = stubApi({
      'GET /api/onboarding/status': () => jsonResponse(currentStatus),
      'GET /api/auth/session': () => {
        sessionCalls += 1;
        return jsonResponse(currentSession);
      },
      'POST /api/onboarding/reconfigure': (init) => {
        reconfigureBody = JSON.parse(String(init?.body));
        reconfigureHeaders = init?.headers as Record<string, string>;
        currentSession = authenticatedSession({
          setupRequired: true,
          setupState: 'pending_destination',
          csrfToken: 'csrf-pending',
        });
        currentStatus = baseStatus({
          state: 'pending_destination',
          telegramLinked: true,
          telegram: { status: 'ready', phoneMasked: '+351 *** 678' },
          bot: { username: 'mlib_bot', status: 'present' },
          destinationConfigured: true,
          destination: { id: 'old-dest', title: 'Destino Antigo', canPost: true },
          cloudsync: { available: true, state: 'restored', message: null },
          sources: [{ id: 'old-source', title: 'Fonte Antiga', selected: true }],
        });
        return jsonResponse(currentStatus);
      },
      'GET /api/onboarding/chats?role=destination&query=': () =>
        jsonResponse({
          items: [
            {
              id: 'archive-1',
              title: 'MLib Archive',
              type: 'channel',
              canPost: true,
              isMember: true,
              isOwnerOrAdmin: true,
            },
            {
              id: 'blocked-1',
              title: 'Canal Bloqueado',
              type: 'channel',
              canPost: false,
              isMember: true,
              isOwnerOrAdmin: true,
            },
          ],
        }),
      'POST /api/onboarding/destination': (init) => {
        destinationBody = JSON.parse(String(init?.body));
        currentSession = authenticatedSession({
          setupRequired: true,
          setupState: 'pending_sources',
          csrfToken: 'csrf-sources',
        });
        currentStatus = baseStatus({
          state: 'pending_sources',
          telegramLinked: true,
          telegram: { status: 'ready', phoneMasked: '+351 *** 678' },
          bot: { username: 'mlib_bot', status: 'present' },
          destinationConfigured: true,
          destination: { id: 'archive-1', title: 'MLib Archive', canPost: true },
          cloudsync: { available: true, state: 'restored', message: null },
          sources: [{ id: 'old-source', title: 'Fonte Antiga', selected: true }],
        });
        return jsonResponse(currentStatus);
      },
      'GET /api/onboarding/chats?role=source&query=': () =>
        jsonResponse({
          items: [
            {
              id: 'old-source',
              title: 'Fonte Antiga',
              type: 'channel',
              selected: true,
            },
            {
              id: 'archive-1',
              title: 'MLib Archive',
              type: 'channel',
              selected: false,
            },
          ],
        }),
      'POST /api/onboarding/sources': (init) => {
        sourcesBody = JSON.parse(String(init?.body));
        currentStatus = baseStatus({
          state: 'pending_sources',
          telegramLinked: true,
          telegram: { status: 'ready' },
          bot: { username: 'mlib_bot', status: 'present' },
          destinationConfigured: true,
          destination: { id: 'archive-1', title: 'MLib Archive', canPost: true },
          cloudsync: { available: true, state: 'restored', message: null },
          sources: [{ id: 'archive-1', title: 'MLib Archive', selected: true }],
          indexing: {
            active: false,
            state: 'done',
            processed: 1,
            total: 1,
            currentTitle: null,
            message: null,
          },
          canComplete: true,
        });
        return jsonResponse(currentStatus);
      },
      'POST /api/onboarding/complete': (init) => {
        completeBody = JSON.parse(String(init?.body));
        currentSession = readySession;
        currentStatus = baseStatus({
          state: 'ready',
          telegramLinked: true,
          telegram: { status: 'ready' },
          bot: { username: 'mlib_bot', status: 'present' },
          destinationConfigured: true,
          destination: { id: 'archive-1', title: 'MLib Archive', canPost: true },
          cloudsync: { available: true, state: 'restored', message: null },
          sources: [{ id: 'archive-1', title: 'MLib Archive', selected: true }],
          indexing: {
            active: false,
            state: 'done',
            processed: 1,
            total: 1,
            currentTitle: null,
            message: null,
          },
          canComplete: false,
        });
        return jsonResponse(currentStatus);
      },
    });
    const user = userEvent.setup();
    renderApp('/onboarding', { session: readySession });
    const reconfigure = await screen.findByRole('button', {
      name: 'Reconfigurar destino/origens',
    });
    expect(screen.getByText(/Reabre a escolha do destino/)).toBeInTheDocument();
    const sessionsBefore = sessionCalls;
    await user.click(reconfigure);

    const archive = await screen.findByRole('radio', { name: /MLib Archive/ });
    expect(archive).toBeEnabled();
    expect(screen.getByRole('radio', { name: /Canal Bloqueado/ })).toBeDisabled();
    expect(reconfigureBody).toEqual({});
    expect(reconfigureHeaders['X-CSRF-Token']).toBe('csrf-ready');
    expect(reconfigureHeaders['Content-Type']).toBe('application/json');
    const reconfigureCall = fetchMock.mock.calls.find(
      ([url, init]) =>
        String(url) === '/api/onboarding/reconfigure' && init?.method === 'POST',
    );
    expect(reconfigureCall?.[1]?.credentials).toBe('include');
    expect(sessionCalls).toBeGreaterThan(sessionsBefore);

    await user.click(archive);
    await user.click(screen.getByRole('button', { name: 'Guardar destino' }));
    expect(destinationBody).toEqual({ chatId: 'archive-1' });
    const oldSource = await screen.findByRole('checkbox', { name: /Fonte Antiga/ });
    expect(oldSource).toBeChecked();
    await user.click(oldSource);
    const sourceCheckbox = screen.getByRole('checkbox', { name: /MLib Archive/ });
    expect(sourceCheckbox).not.toBeChecked();
    await user.click(sourceCheckbox);
    expect(sourceCheckbox).toBeChecked();
    await user.click(
      screen.getByRole('button', { name: 'Guardar fontes e iniciar indexação' }),
    );
    expect(sourcesBody).toEqual({ sourceIds: ['archive-1'] });
    const complete = await screen.findByRole('button', { name: 'Concluir configuração' });
    await user.click(complete);
    expect(completeBody).toEqual({});
    expect(
      await screen.findByRole('heading', { level: 2, name: 'Pronto' }),
    ).toBeInTheDocument();
    expect(screen.getAllByText('MLib Archive').length).toBeGreaterThan(0);
    expect(sessionCalls).toBeGreaterThan(sessionsBefore + 1);
  });

  it('shows loading and indexing_busy errors when reconfiguring from ready', async () => {
    const pending = createDeferred<Response>();
    stubApi({
      'GET /api/onboarding/status': () =>
        jsonResponse(
          baseStatus({
            state: 'ready',
            telegramLinked: true,
            telegram: { status: 'ready' },
            bot: { username: 'mlib_bot', status: 'present' },
            destinationConfigured: true,
            destination: { id: 'dest', title: 'Destino', canPost: true },
            cloudsync: { available: true, state: 'none', message: null },
            sources: [{ id: 's1', title: 'Fonte', selected: true }],
            indexing: {
              active: false,
              state: 'done',
              processed: 1,
              total: 1,
              currentTitle: null,
              message: null,
            },
          }),
        ),
      'GET /api/auth/session': () => jsonResponse(readySession),
      'POST /api/onboarding/reconfigure': () => pending.promise,
    });
    const user = userEvent.setup();
    renderApp('/onboarding', { session: readySession });
    await user.click(
      await screen.findByRole('button', { name: 'Reconfigurar destino/origens' }),
    );
    const busy = screen.getByRole('button', { name: 'A reconfigurar…' });
    expect(busy).toBeDisabled();
    expect(busy).toHaveAttribute('aria-busy', 'true');
    await act(async () => {
      pending.resolve(
        jsonResponse(
          { error: { code: 'indexing_busy', message: 'Indexing is running.' } },
          { status: 409 },
        ),
      );
    });
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent(
      'A indexação está em curso. Aguarda que termine antes de reconfigurar.',
    );
    expect(
      await screen.findByRole('button', { name: 'Reconfigurar destino/origens' }),
    ).toBeEnabled();
  });

  it('refreshes auth when polling transitions the status to ready', async () => {
    vi.useFakeTimers();
    let statusCalls = 0;
    let sessionCalls = 0;
    stubApi({
      'GET /api/onboarding/status': () => {
        statusCalls += 1;
        if (statusCalls === 1) {
          return jsonResponse(
            baseStatus({
              state: 'pending_sources',
              telegramLinked: true,
              sources: [{ id: 's1', title: 'Fonte Um', selected: true }],
              indexing: {
                active: true,
                state: 'running',
                processed: 1,
                total: 2,
                currentTitle: 'Faixa',
                message: null,
              },
            }),
          );
        }
        return jsonResponse(
          baseStatus({
            state: 'ready',
            telegramLinked: true,
            destinationConfigured: true,
            destination: { id: 'dest', title: 'Destino', canPost: true },
            sources: [{ id: 's1', title: 'Fonte Um', selected: true }],
            indexing: {
              active: false,
              state: 'done',
              processed: 2,
              total: 2,
              currentTitle: null,
              message: null,
            },
            canComplete: true,
          }),
        );
      },
      'GET /api/onboarding/chats?role=source&query=': () =>
        jsonResponse({ items: [{ id: 's1', title: 'Fonte Um', type: 'channel' }] }),
      'GET /api/auth/session': () => {
        sessionCalls += 1;
        return jsonResponse(readySession);
      },
    });
    renderApp('/onboarding', { session: authenticatedSession({ setupState: 'pending_sources' }) });
    await flushTimers(0);
    expect(sessionCalls).toBe(0);
    await flushTimers(1500);
    expect(statusCalls).toBe(2);
    await flushTimers(0);
    expect(sessionCalls).toBe(1);
    expect(
      screen.getByRole('heading', { level: 2, name: 'Pronto' }),
    ).toBeInTheDocument();
  });
});

describe('onboarding i18n, errors and accessibility', () => {
  it('maps onboarding error codes in PT-PT and EN', () => {
    const pt = (key: Parameters<typeof translate>[1], params?: Record<string, string | number>) =>
      translate('pt-PT', key, params);
    const en = (key: Parameters<typeof translate>[1], params?: Record<string, string | number>) =>
      translate('en', key, params);
    const make = (code: string, status?: number, retryAfter?: number) => ({
      code,
      status,
      retryAfter,
    });

    expect(onboardingErrorMessage(pt, make('invalid_password'))).toContain('dois fatores');
    expect(onboardingErrorMessage(pt, make('telegram_busy'))).toContain('ocupada');
    expect(onboardingErrorMessage(pt, make('expired'))).toContain('expirou');
    expect(onboardingErrorMessage(pt, make('rate_limited'))).toContain('Demasiados pedidos');
    expect(onboardingErrorMessage(pt, make('rate_limited', 429, 12))).toContain('12 segundos');
    expect(onboardingErrorMessage(pt, make('flood_wait', 429, 9))).toContain('9 segundos');
    expect(onboardingErrorMessage(pt, make('bot_not_checked'))).toContain('bot');
    expect(onboardingErrorMessage(pt, make('setup_required', 403))).toContain(
      'concluir a configuração inicial',
    );
    expect(onboardingErrorMessage(pt, make('invalid_state', 409))).toContain('mudou no servidor');
    expect(onboardingErrorMessage(pt, make('indexing_busy', 409))).toContain('indexação');
    expect(onboardingErrorMessage(en, make('indexing_busy', 409))).toContain('Indexing is running');
    expect(onboardingErrorMessage(pt, make('invalid_source'))).toContain('fontes');
    expect(onboardingErrorMessage(pt, make('invalid_destination'))).toContain('destino');
    expect(onboardingErrorMessage(pt, make('source_not_accessible'))).toContain('fontes');
    expect(onboardingErrorMessage(pt, make('chat_not_found'))).toContain('não foi encontrado');
    expect(onboardingErrorMessage(pt, make('cloud_sync_failed'))).toContain('sincronização');
    expect(onboardingErrorMessage(pt, make('Telegram is unavailable.'))).toBe(
      'Telegram is unavailable.',
    );
    expect(onboardingErrorMessage(pt, make('unauthenticated', 401))).toContain('sessão expirou');
    expect(onboardingErrorMessage(en, make('invalid_phone'))).toContain('Invalid phone number');
    expect(onboardingErrorMessage(en, make('invalid_code'))).toContain('Invalid code');
    expect(onboardingErrorMessage(en, make('rate_limited', 429, 5))).toContain('5 seconds');
  });

  it('normalizes legacy onboarding status shapes safely', () => {
    const legacy = normalizeOnboardingStatus({
      profile: { id: 'p1', name: 'Perfil' },
      state: 'pending_telegram',
      telegramLinked: false,
      destinationConfigured: false,
      sources: null,
      indexing: { active: false },
    });
    expect(legacy.telegram).toBeNull();
    expect(legacy.bot).toBeNull();
    expect(legacy.destination).toBeNull();
    expect(legacy.sources).toEqual([]);
    expect(legacy.cloudsync).toEqual({ available: false, state: 'none', message: null });
    expect(legacy.indexing).toMatchObject({
      active: false,
      state: 'idle',
      processed: 0,
      total: 0,
      currentTitle: null,
      message: null,
    });
    expect(legacy.canComplete).toBe(false);
  });

  it('renders the Telegram wizard in English', async () => {
    window.localStorage.setItem('mlib.locale', 'en');
    stubApi({
      'GET /api/onboarding/status': () =>
        jsonResponse(baseStatus({ telegram: { status: 'waiting_phone' } })),
    });
    const user = userEvent.setup();
    renderApp('/onboarding', { session: authenticatedSession() });
    expect(
      screen.getByRole('heading', { level: 1, name: 'Account onboarding' }),
    ).toBeInTheDocument();
    expect(await screen.findByText('Waiting for phone number')).toBeInTheDocument();
    const phone = screen.getByLabelText('Phone number');
    expect(phone).toHaveAttribute('type', 'tel');
    expect(screen.getByRole('group', { name: 'Linking method' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Phone' })).toHaveAttribute(
      'aria-pressed',
      'true',
    );
    expect(screen.getByRole('button', { name: 'QR code' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Send code' })).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Send code' }));
    expect(await screen.findByText('Enter your phone number.')).toBeInTheDocument();
  });

  it('exposes accessible landmarks, labels, status roles and keyboard mode switching', async () => {
    let qrBody: unknown;
    stubApi({
      'GET /api/onboarding/status': () =>
        jsonResponse(baseStatus({ telegram: { status: 'waiting_phone' } })),
      'POST /api/onboarding/telegram/qr': (init) => {
        qrBody = JSON.parse(String(init?.body));
        return jsonResponse(
          baseStatus({
            telegram: { status: 'waiting_qr', qr: { link: 'tg://login?token=keyboard' } },
          }),
        );
      },
    });
    const user = userEvent.setup();
    renderApp('/onboarding', { session: authenticatedSession() });
    expect(screen.getByRole('main')).toHaveAttribute('id', 'main-content');
    expect(screen.getAllByRole('heading', { level: 1 })).toHaveLength(1);
    expect(await screen.findByLabelText('Número de telefone')).toBeInTheDocument();
    const steps = screen.getByRole('region', { name: 'Passos da configuração inicial' });
    expect(within(steps).getAllByRole('listitem')).toHaveLength(4);
    expect(within(steps).getByText('Ligar o Telegram').closest('li')).toHaveAttribute(
      'aria-current',
      'step',
    );
    for (const button of screen.getAllByRole('button')) {
      expect(button).toHaveAccessibleName();
    }
    const modeGroup = screen.getByRole('group', { name: 'Método de ligação' });
    expect(modeGroup).toBeInTheDocument();
    const qrButton = within(modeGroup).getByRole('button', { name: 'Código QR' });
    qrButton.focus();
    await user.keyboard('{Enter}');
    expect(await screen.findByText('Ligar com código QR')).toBeInTheDocument();
    expect(qrBody).toEqual({});
  });
});
