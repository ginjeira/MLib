import { act, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import { apiClient } from '../api/client';
import type {
  AuthenticatedSessionResponse,
  OnboardingStatusResponse,
  SessionResponse,
  SetupState,
} from '../api/types';
import { generateTotpCode } from '../utils/totp';
import {
  createDeferred,
  emptyOverview,
  jsonResponse,
  renderApp,
} from './testUtils';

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
    role?: 'admin' | 'listener';
    setupRequired?: boolean;
    setupState?: SetupState;
    csrfToken?: string;
    displayName?: string;
    username?: string;
    id?: string;
  } = {},
): AuthenticatedSessionResponse {
  const role = options.role ?? 'listener';
  const id = options.id ?? 'acct-1';
  const username = options.username ?? 'ana';
  const displayName = options.displayName ?? 'Ana Silva';
  const setupRequired = options.setupRequired ?? false;
  return {
    authenticated: true,
    bootstrapRequired: false,
    account: {
      id,
      username,
      displayName,
      role,
      status: 'active',
      totpEnabled: true,
    },
    profile: {
      id: 'profile-1',
      name: 'Perfil principal',
      setupState: options.setupState ?? (setupRequired ? 'pending_telegram' : 'ready'),
    },
    csrfToken: options.csrfToken ?? 'csrf-session',
    setupRequired,
  };
}

const anonymousSession: SessionResponse = {
  authenticated: false,
  bootstrapRequired: false,
};

const bootstrapSession: SessionResponse = {
  authenticated: false,
  bootstrapRequired: true,
};

const pendingOnboarding: OnboardingStatusResponse = {
  profile: { id: 'profile-1', name: 'Perfil principal' },
  state: 'pending_telegram',
  telegramLinked: false,
  destinationConfigured: false,
  sources: null,
  indexing: null,
};

function renderFresh(initialPath = '/') {
  return renderApp(initialPath, { session: undefined });
}

function dumpStorage(storage: Storage): Array<[string, string | null]> {
  const entries: Array<[string, string | null]> = [];
  for (let index = 0; index < storage.length; index += 1) {
    const key = storage.key(index);
    if (key !== null) entries.push([key, storage.getItem(key)]);
  }
  return entries;
}

describe('AuthProvider and route guards', () => {
  it('restores the session on load with loading and authenticated states', async () => {
    const pending = createDeferred<Response>();
    stubApi({
      'GET /api/auth/session': () => pending.promise,
      'GET /api/library/overview': () => jsonResponse(emptyOverview),
    });
    renderFresh('/');

    expect(screen.getByRole('status')).toHaveTextContent('A verificar a sessão…');

    await act(async () => {
      pending.resolve(jsonResponse(authenticatedSession({ csrfToken: 'csrf-restored' })));
    });

    expect(
      await screen.findByRole('heading', { level: 1, name: 'A tua biblioteca' }),
    ).toBeInTheDocument();
    expect(screen.getByText('Ana Silva')).toBeInTheDocument();
    expect(screen.getAllByText('Ouvinte').length).toBeGreaterThan(0);
    expect(apiClient.getCsrfToken()).toBe('csrf-restored');
    expect(window.sessionStorage.length).toBe(0);
    expect(JSON.stringify(dumpStorage(window.localStorage))).not.toContain('csrf-restored');
  });

  it('redirects anonymous routes to login and returns to the requested path and search', async () => {
    const fetchMock = stubApi({
      'GET /api/auth/session': () => jsonResponse(anonymousSession),
      'POST /api/auth/login': () =>
        jsonResponse(authenticatedSession({ csrfToken: 'csrf-login' })),
      'GET /api/library/search?q=fado&limit=20': () =>
        jsonResponse({
          query: 'fado',
          tracks: { items: [], total: 0 },
          albums: { items: [], total: 0 },
          artists: { items: [], total: 0 },
          playlists: { items: [], total: 0 },
        }),
    });
    const user = userEvent.setup();
    renderFresh('/search?q=fado');

    expect(
      await screen.findByRole('heading', { level: 1, name: 'Iniciar sessão' }),
    ).toBeInTheDocument();
    await user.type(screen.getByLabelText('Nome de utilizador'), 'ana');
    await user.type(screen.getByLabelText('Palavra-passe'), 'super-secret-pass');
    await user.click(screen.getByRole('button', { name: 'Entrar' }));

    expect(
      await screen.findByRole('heading', { level: 1, name: 'Procurar' }),
    ).toBeInTheDocument();
    expect(screen.getByText(/fado/)).toBeInTheDocument();

    const loginCall = fetchMock.mock.calls.find(
      ([url, init]) =>
        String(url) === '/api/auth/login' && (init?.method ?? 'GET').toUpperCase() === 'POST',
    );
    expect(JSON.parse(String(loginCall?.[1]?.body))).toEqual({
      username: 'ana',
      password: 'super-secret-pass',
    });
  });

  it('redirects to bootstrap when bootstrapRequired and links to it from login', async () => {
    stubApi({ 'GET /api/auth/session': () => jsonResponse(bootstrapSession) });
    const first = renderFresh('/');
    expect(
      await screen.findByRole('heading', { level: 1, name: 'Criar conta de administrador' }),
    ).toBeInTheDocument();
    first.unmount();

    renderFresh('/login');
    expect(
      await screen.findByRole('heading', { level: 1, name: 'Iniciar sessão' }),
    ).toBeInTheDocument();
    expect(
      screen.getByRole('link', { name: 'Ir para a configuração inicial' }),
    ).toHaveAttribute('href', '/bootstrap');
  });

  it('redirects setup-required accounts to onboarding but allows settings', async () => {
    stubApi({
      'GET /api/auth/session': () =>
        jsonResponse(
          authenticatedSession({ setupRequired: true, setupState: 'pending_telegram' }),
        ),
      'GET /api/onboarding/status': () => jsonResponse(pendingOnboarding),
      'GET /api/version': () => jsonResponse({ version: '0.2.9', format: 1 }),
      'GET /healthz': () => jsonResponse({ status: 'ok' }),
    });
    const first = renderFresh('/library');
    expect(
      await screen.findByRole('heading', {
        level: 1,
        name: 'Configuração inicial da conta',
      }),
    ).toBeInTheDocument();
    first.unmount();

    renderFresh('/settings');
    expect(
      await screen.findByRole('heading', { level: 1, name: 'Definições' }),
    ).toBeInTheDocument();
  });

  it('renders a forbidden state for listeners on /admin', () => {
    renderApp('/admin');
    expect(
      screen.getByRole('heading', { level: 1, name: 'Sem permissão' }),
    ).toBeInTheDocument();
    expect(
      screen.queryByRole('link', { name: 'Administração' }),
    ).not.toBeInTheDocument();
  });

  it('shows a friendly session error and retries', async () => {
    let attempts = 0;
    stubApi({
      'GET /api/auth/session': () => {
        attempts += 1;
        if (attempts === 1) throw new TypeError('Failed to fetch');
        return jsonResponse(anonymousSession);
      },
    });
    const user = userEvent.setup();
    renderFresh('/');

    expect(
      await screen.findByRole('heading', { level: 1, name: 'Iniciar sessão' }),
    ).toBeInTheDocument();
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('Não foi possível verificar a sessão.');

    await user.click(screen.getByRole('button', { name: 'Tentar novamente' }));
    await waitFor(() => {
      expect(screen.queryByText('Não foi possível verificar a sessão.')).not.toBeInTheDocument();
    });
    expect(attempts).toBe(2);
  });
});

describe('login flow', () => {
  it('prompts for TOTP on totp_required and resubmits with the code', async () => {
    const bodies: Array<Record<string, unknown>> = [];
    stubApi({
      'GET /api/auth/session': () => jsonResponse(anonymousSession),
      'POST /api/auth/login': (init) => {
        const body = JSON.parse(String(init?.body)) as Record<string, unknown>;
        bodies.push(body);
        if (!body.totp) {
          return jsonResponse(
            { error: { code: 'totp_required', message: 'TOTP required' } },
            { status: 401 },
          );
        }
        return jsonResponse(authenticatedSession({ csrfToken: 'csrf-totp' }));
      },
      'GET /api/library/overview': () => jsonResponse(emptyOverview),
    });
    const user = userEvent.setup();
    renderFresh('/');
    await screen.findByRole('heading', { level: 1, name: 'Iniciar sessão' });

    await user.type(screen.getByLabelText('Nome de utilizador'), 'ana');
    await user.type(screen.getByLabelText('Palavra-passe'), 'super-secret-pass');
    await user.click(screen.getByRole('button', { name: 'Entrar' }));

    const totpInput = await screen.findByLabelText('Código de autenticação');
    expect(totpInput).toHaveFocus();
    expect(screen.getByText('Verificação em dois passos')).toBeInTheDocument();
    await user.type(totpInput, '654321');
    await user.click(screen.getByRole('button', { name: 'Confirmar código' }));

    expect(
      await screen.findByRole('heading', { level: 1, name: 'A tua biblioteca' }),
    ).toBeInTheDocument();
    expect(bodies).toHaveLength(2);
    expect(bodies[0]).toEqual({ username: 'ana', password: 'super-secret-pass' });
    expect(bodies[1]).toEqual({
      username: 'ana',
      password: 'super-secret-pass',
      totp: '654321',
    });
  });

  it('shows generic credential errors and rate-limit retry seconds', async () => {
    let rateLimited = false;
    stubApi({
      'GET /api/auth/session': () => jsonResponse(anonymousSession),
      'POST /api/auth/login': () =>
        rateLimited
          ? jsonResponse(
              { error: { code: 'rate_limited', message: 'Slow down' } },
              { status: 429, headers: { 'Retry-After': '30' } },
            )
          : jsonResponse(
              { error: { code: 'invalid_credentials', message: 'Nope' } },
              { status: 401 },
            ),
    });
    const user = userEvent.setup();
    renderFresh('/');
    await screen.findByRole('heading', { level: 1, name: 'Iniciar sessão' });
    await user.type(screen.getByLabelText('Nome de utilizador'), 'ana');
    await user.type(screen.getByLabelText('Palavra-passe'), 'wrong-password');
    await user.click(screen.getByRole('button', { name: 'Entrar' }));

    expect(await screen.findByRole('alert')).toHaveTextContent(
      'Nome de utilizador ou palavra-passe inválidos.',
    );

    rateLimited = true;
    await user.click(screen.getByRole('button', { name: 'Entrar' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('dentro de 30 segundos');
  });

  it('does not persist session or CSRF tokens in web storage', async () => {
    stubApi({
      'GET /api/auth/session': () => jsonResponse(anonymousSession),
      'POST /api/auth/login': () =>
        jsonResponse(authenticatedSession({ csrfToken: 'csrf-storage-secret' })),
      'GET /api/library/overview': () => jsonResponse(emptyOverview),
    });
    const user = userEvent.setup();
    renderFresh('/');
    await screen.findByRole('heading', { level: 1, name: 'Iniciar sessão' });
    await user.type(screen.getByLabelText('Nome de utilizador'), 'ana');
    await user.type(screen.getByLabelText('Palavra-passe'), 'super-secret-pass');
    await user.click(screen.getByRole('button', { name: 'Entrar' }));
    await screen.findByRole('heading', { level: 1, name: 'A tua biblioteca' });

    expect(window.sessionStorage.length).toBe(0);
    const localDump = JSON.stringify(dumpStorage(window.localStorage));
    expect(localDump).not.toContain('csrf-storage-secret');
    expect(localDump).not.toContain('super-secret-pass');
    expect(window.localStorage.getItem('mlib.csrf')).toBeNull();
    expect(window.localStorage.getItem('mlib.session')).toBeNull();
  });
});

const TEST_TOTP_SECRET = 'JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP';
const TEST_TOTP_URI = `otpauth://totp/MLib:admin?secret=${TEST_TOTP_SECRET}&issuer=MLib&algorithm=SHA1&digits=6&period=30`;

function bootstrapEnrollmentPayload() {
  return {
    account: {
      id: 'acct-admin',
      username: 'admin',
      displayName: 'Admin',
      role: 'admin',
      status: 'active',
      totpEnabled: true,
    },
    profile: { id: 'profile-admin', name: 'Admin', setupState: 'pending_telegram' },
    csrfToken: 'csrf-bootstrap-secret',
    setupRequired: true,
    totp: {
      secret: TEST_TOTP_SECRET,
      otpauthUri: TEST_TOTP_URI,
    },
  };
}

async function unusedTotpCode(secret: string): Promise<string> {
  const now = Date.now();
  const valid = new Set(
    await Promise.all(
      [-1, 0, 1].map((delta) =>
        generateTotpCode(secret, { timeMs: now + delta * 30_000 }),
      ),
    ),
  );
  for (let value = 0; value < 1_000_000; value += 1) {
    const candidate = String(value).padStart(6, '0');
    if (!valid.has(candidate)) return candidate;
  }
  throw new Error('Could not find an unused TOTP code');
}

async function fillBootstrapForm(user: ReturnType<typeof userEvent.setup>) {
  await user.type(screen.getByLabelText('Token de configuração'), 'setup-token');
  await user.type(screen.getByLabelText('Nome de utilizador'), 'admin');
  await user.type(screen.getByLabelText('Nome a apresentar'), 'Admin');
  await user.type(screen.getByLabelText('Palavra-passe'), 'a-very-long-password');
  await user.type(screen.getByLabelText('Confirmar palavra-passe'), 'a-very-long-password');
}

describe('bootstrap flow', () => {
  it('validates passwords, displays QR and TOTP once, verifies code and continues to onboarding', async () => {
    let bootstrapBody: Record<string, unknown> | null = null;
    stubApi({
      'GET /api/auth/session': () => jsonResponse(bootstrapSession),
      'POST /api/auth/bootstrap': (init) => {
        bootstrapBody = JSON.parse(String(init?.body)) as Record<string, unknown>;
        return jsonResponse(bootstrapEnrollmentPayload());
      },
      'GET /api/onboarding/status': () => jsonResponse(pendingOnboarding),
    });
    const user = userEvent.setup();
    const clipboard = { writeText: vi.fn(async () => undefined) };
    Object.defineProperty(navigator, 'clipboard', { value: clipboard, configurable: true });
    renderFresh('/');

    expect(
      await screen.findByRole('heading', { level: 1, name: 'Criar conta de administrador' }),
    ).toBeInTheDocument();
    await user.type(screen.getByLabelText('Token de configuração'), 'setup-token');
    await user.type(screen.getByLabelText('Nome de utilizador'), 'admin');
    await user.type(screen.getByLabelText('Nome a apresentar'), 'Admin');
    await user.type(screen.getByLabelText('Palavra-passe'), 'short');
    await user.type(screen.getByLabelText('Confirmar palavra-passe'), 'short');
    await user.click(screen.getByRole('button', { name: 'Criar conta' }));

    expect(
      screen.getByText('A palavra-passe deve ter pelo menos 12 caracteres.'),
    ).toBeInTheDocument();
    expect(screen.queryByLabelText('Segredo TOTP')).not.toBeInTheDocument();
    expect(bootstrapBody).toBeNull();

    await user.clear(screen.getByLabelText('Palavra-passe'));
    await user.type(screen.getByLabelText('Palavra-passe'), 'a-very-long-password');
    await user.clear(screen.getByLabelText('Confirmar palavra-passe'));
    await user.type(screen.getByLabelText('Confirmar palavra-passe'), 'a-very-long-password');
    await user.click(screen.getByRole('button', { name: 'Criar conta' }));

    expect(
      await screen.findByRole('heading', { level: 1, name: 'Conta de administrador criada' }),
    ).toBeInTheDocument();
    expect(screen.getByLabelText('Segredo TOTP')).toHaveValue(TEST_TOTP_SECRET);
    expect(screen.getByLabelText('URI otpauth')).toHaveValue(TEST_TOTP_URI);
    expect(screen.getByText(/mostrado apenas uma vez/)).toBeInTheDocument();
    expect(screen.getByText(/não voltará a ser apresentado/)).toBeInTheDocument();
    const qrImage = await screen.findByRole('img', {
      name: 'Código QR para adicionar a conta MLib à aplicação autenticadora',
    });
    expect(qrImage.getAttribute('src')).toMatch(/^data:image\/svg\+xml/);
    expect(bootstrapBody).toEqual({
      token: 'setup-token',
      username: 'admin',
      displayName: 'Admin',
      password: 'a-very-long-password',
    });

    await user.click(screen.getByRole('button', { name: 'Copiar Segredo TOTP' }));
    expect(clipboard.writeText).toHaveBeenCalledWith(TEST_TOTP_SECRET);
    expect(await screen.findByText('Copiado')).toBeInTheDocument();

    const continueButton = screen.getByRole('button', { name: 'Continuar' });
    expect(continueButton).toBeDisabled();

    const code = await generateTotpCode(TEST_TOTP_SECRET);
    await user.type(
      screen.getByLabelText('Código de verificação'),
      `${code.slice(0, 3)} ${code.slice(3)}`,
    );
    await user.click(screen.getByRole('button', { name: 'Verificar código' }));
    expect(
      await screen.findByText('Código verificado. Já podes continuar.'),
    ).toBeInTheDocument();
    expect(continueButton).toBeEnabled();

    const storageDump = JSON.stringify([
      ...dumpStorage(window.localStorage),
      ...dumpStorage(window.sessionStorage),
    ]);
    expect(storageDump).not.toContain(TEST_TOTP_SECRET);
    expect(storageDump).not.toContain(code);

    await user.click(continueButton);
    expect(
      await screen.findByRole('heading', {
        level: 1,
        name: 'Configuração inicial da conta',
      }),
    ).toBeInTheDocument();
    expect(screen.queryByLabelText('Segredo TOTP')).not.toBeInTheDocument();
  });

  it('rejects malformed, wrong and expired codes, blocks continue and stores nothing', async () => {
    stubApi({
      'GET /api/auth/session': () => jsonResponse(bootstrapSession),
      'POST /api/auth/bootstrap': () => jsonResponse(bootstrapEnrollmentPayload()),
    });
    const user = userEvent.setup();
    renderFresh('/bootstrap');
    await screen.findByRole('heading', { level: 1, name: 'Criar conta de administrador' });
    await fillBootstrapForm(user);
    await user.click(screen.getByRole('button', { name: 'Criar conta' }));

    expect(
      await screen.findByRole('heading', { level: 1, name: 'Conta de administrador criada' }),
    ).toBeInTheDocument();
    const continueButton = screen.getByRole('button', { name: 'Continuar' });
    expect(continueButton).toBeDisabled();
    const codeInput = screen.getByLabelText('Código de verificação');

    await user.type(codeInput, '12 34');
    await user.click(screen.getByRole('button', { name: 'Verificar código' }));
    expect(
      screen.getByText('O código tem de ter exatamente 6 dígitos.'),
    ).toBeInTheDocument();
    expect(continueButton).toBeDisabled();

    await user.clear(codeInput);
    const wrongCode = await unusedTotpCode(TEST_TOTP_SECRET);
    await user.type(codeInput, wrongCode);
    await user.click(screen.getByRole('button', { name: 'Verificar código' }));
    expect(
      await screen.findByText(/Código inválido ou expirado/),
    ).toBeInTheDocument();
    expect(continueButton).toBeDisabled();

    await user.clear(codeInput);
    const expiredCode = await generateTotpCode(TEST_TOTP_SECRET, {
      timeMs: Date.now() - 6 * 30_000,
    });
    await user.type(codeInput, expiredCode);
    await user.click(screen.getByRole('button', { name: 'Verificar código' }));
    expect(
      await screen.findByText(/Código inválido ou expirado/),
    ).toBeInTheDocument();
    expect(continueButton).toBeDisabled();

    const storageDump = JSON.stringify([
      ...dumpStorage(window.localStorage),
      ...dumpStorage(window.sessionStorage),
    ]);
    expect(storageDump).not.toContain(TEST_TOTP_SECRET);
    expect(storageDump).not.toContain(wrongCode);
    expect(storageDump).not.toContain(expiredCode);
  });

  it('handles bootstrap_already_completed with a server error message and login link', async () => {
    stubApi({
      'GET /api/auth/session': () => jsonResponse(bootstrapSession),
      'POST /api/auth/bootstrap': () =>
        jsonResponse(
          {
            error: {
              code: 'bootstrap_already_completed',
              message: 'Bootstrap already completed',
            },
          },
          { status: 409 },
        ),
    });
    const user = userEvent.setup();
    renderFresh('/bootstrap');
    await screen.findByRole('heading', { level: 1, name: 'Criar conta de administrador' });
    await user.type(screen.getByLabelText('Token de configuração'), 'setup-token');
    await user.type(screen.getByLabelText('Nome de utilizador'), 'admin');
    await user.type(screen.getByLabelText('Nome a apresentar'), 'Admin');
    await user.type(screen.getByLabelText('Palavra-passe'), 'a-very-long-password');
    await user.type(screen.getByLabelText('Confirmar palavra-passe'), 'a-very-long-password');
    await user.click(screen.getByRole('button', { name: 'Criar conta' }));

    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('A configuração inicial já foi concluída.');
    expect(within(alert).getByRole('link', { name: 'Voltar ao início de sessão' })).toHaveAttribute(
      'href',
      '/login',
    );
  });
});

describe('invite flow', () => {
  it('shows a missing token state for /invite without a token', () => {
    renderApp('/invite', { session: anonymousSession });
    expect(
      screen.getByRole('heading', { level: 1, name: 'Convite inválido' }),
    ).toBeInTheDocument();
    expect(screen.getAllByText(/não inclui um token válido/).length).toBeGreaterThan(0);
  });

  it('shows invalid or expired invite errors', async () => {
    stubApi({
      'GET /api/auth/session': () => jsonResponse(anonymousSession),
      'POST /api/auth/invite/accept': () =>
        jsonResponse(
          { error: { code: 'invalid_invite', message: 'Invite expired' } },
          { status: 401 },
        ),
    });
    const user = userEvent.setup();
    renderFresh('/invite?token=expired-token');
    await screen.findByRole('heading', { level: 1, name: 'Aceitar convite' });
    await user.type(screen.getByLabelText('Palavra-passe'), 'a-very-long-password');
    await user.type(screen.getByLabelText('Confirmar palavra-passe'), 'a-very-long-password');
    await user.click(screen.getByRole('button', { name: 'Ativar conta' }));

    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('O convite é inválido ou já expirou.');
  });

  it('accepts an invite, auto-logs in and continues to onboarding', async () => {
    let acceptBody: Record<string, unknown> | null = null;
    stubApi({
      'GET /api/auth/session': () => jsonResponse(anonymousSession),
      'POST /api/auth/invite/accept': (init) => {
        acceptBody = JSON.parse(String(init?.body)) as Record<string, unknown>;
        return jsonResponse(
          authenticatedSession({
            username: 'bob',
            displayName: 'Bob',
            id: 'acct-bob',
            setupRequired: true,
            setupState: 'pending_telegram',
            csrfToken: 'csrf-invite-session',
          }),
        );
      },
      'GET /api/onboarding/status': () => jsonResponse(pendingOnboarding),
    });
    const user = userEvent.setup();
    renderFresh('/invite?token=invite-secret');
    await screen.findByRole('heading', { level: 1, name: 'Aceitar convite' });
    await user.type(screen.getByLabelText('Nome a apresentar (opcional)'), 'Bob');
    await user.type(screen.getByLabelText('Palavra-passe'), 'a-very-long-password');
    await user.type(screen.getByLabelText('Confirmar palavra-passe'), 'a-very-long-password');
    await user.click(screen.getByRole('button', { name: 'Ativar conta' }));

    expect(
      await screen.findByRole('heading', {
        level: 1,
        name: 'Configuração inicial da conta',
      }),
    ).toBeInTheDocument();
    expect(acceptBody).toEqual({
      token: 'invite-secret',
      password: 'a-very-long-password',
      displayName: 'Bob',
    });
  });
});

describe('onboarding and logout', () => {
  it('shows onboarding state, steps and the Telegram wizard without browser Telegram credentials', async () => {
    const fetchMock = stubApi({
      'GET /api/onboarding/status': () => jsonResponse(pendingOnboarding),
    });
    const user = userEvent.setup();
    renderApp('/onboarding', {
      session: authenticatedSession({
        setupRequired: true,
        setupState: 'pending_telegram',
        csrfToken: 'csrf-onboarding',
      }),
    });

    expect(
      screen.getByRole('heading', { level: 1, name: 'Configuração inicial da conta' }),
    ).toBeInTheDocument();
    expect(
      await screen.findByText('Inicia a ligação para continuar a configuração do perfil.'),
    ).toBeInTheDocument();
    expect(
      screen.getByText(/O navegador nunca recebe nem guarda apiId, apiHash ou tokens de sessão/),
    ).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Iniciar ligação ao Telegram' })).toBeInTheDocument();
    expect(document.querySelector('input[name="apiId"], input[name="apiHash"]')).toBeNull();

    const stepsRegion = screen.getByRole('region', { name: 'Passos da configuração inicial' });
    const telegramHeading = within(stepsRegion).getByText('Ligar o Telegram');
    expect(telegramHeading.closest('li')).toHaveAttribute('aria-current', 'step');
    expect(within(stepsRegion).getAllByRole('listitem')).toHaveLength(4);
    expect(screen.queryAllByRole('textbox')).toHaveLength(0);

    const main = screen.getByRole('main');
    expect(within(main).getByRole('button', { name: 'Terminar sessão' })).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Atualizar estado' }));
    expect(
      await screen.findByText('Inicia a ligação para continuar a configuração do perfil.'),
    ).toBeInTheDocument();
    expect(fetchMock).toHaveBeenCalledTimes(2);
  });

  it('logs out with CSRF, clears tokens and navigates to login', async () => {
    const fetchMock = stubApi({
      'GET /api/auth/session': () =>
        jsonResponse(authenticatedSession({ csrfToken: 'csrf-logout-token' })),
      'POST /api/auth/logout': () => jsonResponse({ ok: true }),
      'GET /api/library/overview': () => jsonResponse(emptyOverview),
    });
    const user = userEvent.setup();
    renderFresh('/');

    expect(
      await screen.findByRole('heading', { level: 1, name: 'A tua biblioteca' }),
    ).toBeInTheDocument();
    expect(apiClient.getCsrfToken()).toBe('csrf-logout-token');
    await user.click(screen.getByRole('button', { name: 'Terminar sessão' }));

    expect(
      await screen.findByRole('heading', { level: 1, name: 'Iniciar sessão' }),
    ).toBeInTheDocument();
    const logoutCall = fetchMock.mock.calls.find(
      ([url, init]) =>
        String(url) === '/api/auth/logout' && (init?.method ?? 'GET').toUpperCase() === 'POST',
    );
    expect((logoutCall?.[1]?.headers as Record<string, string>)['X-CSRF-Token']).toBe(
      'csrf-logout-token',
    );
    expect(apiClient.getCsrfToken()).toBeNull();
    expect(JSON.stringify(dumpStorage(window.localStorage))).not.toContain('csrf-logout-token');
    expect(window.sessionStorage.length).toBe(0);
  });
});

describe('auth i18n and accessibility', () => {
  it('renders auth strings in English when selected', () => {
    window.localStorage.setItem('mlib.locale', 'en');
    renderApp('/login', { session: bootstrapSession });
    expect(
      screen.getByRole('heading', { level: 1, name: 'Sign in' }),
    ).toBeInTheDocument();
    expect(screen.getByLabelText('Username')).toBeInTheDocument();
    expect(screen.getByLabelText('Password')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Sign in' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Go to initial setup' })).toHaveAttribute(
      'href',
      '/bootstrap',
    );
  });

  it('renders onboarding status strings in English when selected', async () => {
    window.localStorage.setItem('mlib.locale', 'en');
    stubApi({ 'GET /api/onboarding/status': () => jsonResponse(pendingOnboarding) });
    renderApp('/onboarding', {
      session: authenticatedSession({
        setupRequired: true,
        setupState: 'pending_telegram',
      }),
    });
    expect(
      screen.getByRole('heading', { level: 1, name: 'Account onboarding' }),
    ).toBeInTheDocument();
    expect(
      await screen.findByText('Start linking to continue setting up your profile.'),
    ).toBeInTheDocument();
    expect(screen.getByText(/apiId, apiHash/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Start Telegram linking' })).toBeInTheDocument();
  });

  it('provides accessible labelled forms, 48px-ready inputs, skip link and focus management', async () => {
    const user = userEvent.setup();
    renderApp('/bootstrap', { session: bootstrapSession });

    expect(screen.getByRole('link', { name: 'Saltar para o conteúdo' })).toHaveAttribute(
      'href',
      '#main-content',
    );
    expect(screen.getByRole('main')).toHaveAttribute('id', 'main-content');
    expect(screen.getAllByRole('heading', { level: 1 })).toHaveLength(1);
    expect(screen.getByLabelText('Palavra-passe')).toHaveAttribute(
      'autocomplete',
      'new-password',
    );
    expect(screen.getByLabelText('Confirmar palavra-passe')).toHaveAttribute(
      'autocomplete',
      'new-password',
    );

    await user.click(screen.getByRole('button', { name: 'Criar conta' }));
    const tokenInput = screen.getByLabelText('Token de configuração');
    expect(tokenInput).toHaveAttribute('aria-invalid', 'true');
    expect(tokenInput).toHaveFocus();
    expect(tokenInput).toHaveAccessibleDescription(/Introduz o token de configuração/);
    for (const button of screen.getAllByRole('button')) {
      expect(button).toHaveAccessibleName();
    }
  });
});
