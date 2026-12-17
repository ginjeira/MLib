import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import type {
  AdminAccountListItem,
  AuthenticatedSessionResponse,
} from '../api/types';
import { jsonResponse, renderApp } from './testUtils';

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

const adminSession: AuthenticatedSessionResponse = {
  authenticated: true,
  bootstrapRequired: false,
  account: {
    id: 'acct-admin',
    username: 'admin',
    displayName: 'Admin Geral',
    role: 'admin',
    status: 'active',
    totpEnabled: true,
  },
  profile: { id: 'profile-admin', name: 'Admin', setupState: 'ready' },
  csrfToken: 'csrf-admin-token',
  setupRequired: false,
};

const adminAccount: AdminAccountListItem = {
  id: 'acct-admin',
  username: 'admin',
  displayName: 'Admin Geral',
  role: 'admin',
  status: 'active',
  setupState: 'ready',
  profileId: 'profile-admin',
  createdAt: '2026-01-01T10:00:00Z',
  lastLoginAt: '2026-12-17T10:00:00Z',
  inviteExpiresAt: null,
};

const bobAccount: AdminAccountListItem = {
  id: 'acct-bob',
  username: 'bob',
  displayName: 'Bob Ouvinte',
  role: 'listener',
  status: 'active',
  setupState: 'pending_telegram',
  profileId: 'profile-bob',
  createdAt: '2026-02-01T10:00:00Z',
  lastLoginAt: null,
  inviteExpiresAt: null,
};

describe('admin accounts page', () => {
  it('lists accounts, creates a listener invite, builds an absolute link and copies it', async () => {
    let createBody: Record<string, unknown> | null = null;
    let createHeaders: Record<string, string> = {};
    const fetchMock = stubApi({
      'GET /api/admin/accounts': () => jsonResponse({ accounts: [adminAccount, bobAccount] }),
      'POST /api/admin/accounts': (init) => {
        createBody = JSON.parse(String(init?.body)) as Record<string, unknown>;
        createHeaders = init?.headers as Record<string, string>;
        return jsonResponse(
          {
            account: {
              id: 'acct-cara',
              username: 'cara',
              displayName: 'Cara Nova',
              role: 'listener',
              status: 'active',
              setupState: 'pending_telegram',
              profileId: 'profile-cara',
              createdAt: '2026-12-17T12:00:00Z',
              lastLoginAt: null,
              inviteExpiresAt: '2026-12-20T12:00:00Z',
            },
            invite: {
              token: 'INVITE-ONCE-TOKEN',
              expiresAt: '2026-12-20T12:00:00Z',
              acceptPath: '/invite?token=INVITE-ONCE-TOKEN',
            },
          },
          { status: 201 },
        );
      },
    });
    const user = userEvent.setup();
    const clipboard = { writeText: vi.fn(async () => undefined) };
    Object.defineProperty(navigator, 'clipboard', { value: clipboard, configurable: true });

    renderApp('/admin', { session: adminSession });
    expect(
      await screen.findByRole('heading', { level: 1, name: 'Administração de contas' }),
    ).toBeInTheDocument();

    const table = await screen.findByRole('table', { name: 'Contas do servidor' });
    const bobRow = within(table).getByText('@bob').closest('tr');
    expect(bobRow).not.toBeNull();
    if (bobRow) {
      expect(within(bobRow).getByText('Ouvinte')).toBeInTheDocument();
      expect(within(bobRow).getByText('Ativa')).toBeInTheDocument();
      expect(within(bobRow).getByText('Pendente: Telegram')).toBeInTheDocument();
    }
    const adminLinks = screen.getAllByRole('link', { name: 'Administração' });
    expect(adminLinks.length).toBeGreaterThanOrEqual(1);
    for (const link of adminLinks) expect(link).toHaveAttribute('href', '/admin');

    await user.type(screen.getByLabelText('Nome de utilizador'), 'cara');
    await user.type(screen.getByLabelText('Nome a apresentar'), 'Cara Nova');
    await user.click(screen.getByRole('button', { name: 'Criar conta e convite' }));

    expect(
      await screen.findByRole('heading', { level: 2, name: 'Convite criado' }),
    ).toBeInTheDocument();
    const expectedUrl = `${window.location.origin}/invite?token=INVITE-ONCE-TOKEN`;
    expect(screen.getByLabelText('Ligação de convite')).toHaveValue(expectedUrl);
    expect(screen.getByText('INVITE-ONCE-TOKEN')).toBeInTheDocument();
    expect(screen.getByText(/Expira em/)).toBeInTheDocument();
    expect(screen.getByText('@cara')).toBeInTheDocument();
    expect(createBody).toEqual({
      username: 'cara',
      displayName: 'Cara Nova',
      role: 'listener',
    });
    expect(createHeaders['X-CSRF-Token']).toBe('csrf-admin-token');

    await user.click(screen.getByRole('button', { name: 'Copiar Ligação de convite' }));
    expect(clipboard.writeText).toHaveBeenCalledWith(expectedUrl);
    expect(await screen.findByText('Copiado')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Fechar convite' }));
    expect(
      screen.queryByRole('heading', { level: 2, name: 'Convite criado' }),
    ).not.toBeInTheDocument();
    expect(
      screen.queryByLabelText('Ligação de convite'),
    ).not.toBeInTheDocument();
    expect(window.sessionStorage.length).toBe(0);
    expect(JSON.stringify(window.localStorage)).not.toContain('INVITE-ONCE-TOKEN');

    expect(
      fetchMock.mock.calls.some(
        ([url, init]) =>
          String(url) === '/api/admin/accounts' &&
          (init?.method ?? 'GET').toUpperCase() === 'POST',
      ),
    ).toBe(true);
  });

  it('disables, enables and revokes sessions with confirmation and CSRF', async () => {
    const fetchMock = stubApi({
      'GET /api/admin/accounts': () => jsonResponse({ accounts: [adminAccount, bobAccount] }),
      'POST /api/admin/accounts/acct-bob/disable': () =>
        jsonResponse({ account: { ...bobAccount, status: 'disabled' } }),
      'POST /api/admin/accounts/acct-bob/enable': () =>
        jsonResponse({ account: { ...bobAccount, status: 'active' } }),
      'POST /api/admin/accounts/acct-bob/revoke-sessions': () => jsonResponse({ ok: true }),
    });
    const user = userEvent.setup();
    renderApp('/admin', { session: adminSession });
    await screen.findByRole('table', { name: 'Contas do servidor' });

    await user.click(screen.getByRole('button', { name: 'Desativar conta bob' }));
    expect(await screen.findByText('Desativada')).toBeInTheDocument();
    expect(screen.getByText('Conta bob desativada.')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Ativar conta bob' }));
    await screen.findByText('Conta bob ativada.');
    const bobRow = screen.getByText('@bob').closest('tr');
    expect(bobRow).not.toBeNull();
    if (bobRow) expect(within(bobRow).getByText('Ativa')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Revogar sessões de bob' }));
    const dialog = screen.getByRole('dialog', { name: 'Revogar sessões' });
    expect(within(dialog).getByText(/Todas as sessões ativas de bob/)).toBeInTheDocument();
    await user.click(within(dialog).getByRole('button', { name: 'Revogar sessões' }));
    expect(await screen.findByText('Sessões de bob revogadas.')).toBeInTheDocument();
    expect(screen.queryByRole('dialog', { name: 'Revogar sessões' })).not.toBeInTheDocument();

    const actionCalls = fetchMock.mock.calls.filter(([url]) =>
      String(url).startsWith('/api/admin/accounts/acct-bob/'),
    );
    expect(actionCalls).toHaveLength(3);
    for (const [, init] of actionCalls) {
      expect((init?.headers as Record<string, string>)['X-CSRF-Token']).toBe('csrf-admin-token');
    }
  });

  it('surfaces last-admin and self protection errors from the server', async () => {
    stubApi({
      'GET /api/admin/accounts': () => jsonResponse({ accounts: [adminAccount] }),
      'POST /api/admin/accounts/acct-admin/disable': () =>
        jsonResponse(
          {
            error: {
              code: 'last_admin',
              message: 'Cannot disable the last admin account',
            },
          },
          { status: 409 },
        ),
    });
    const user = userEvent.setup();
    renderApp('/admin', { session: adminSession });
    await screen.findByRole('table', { name: 'Contas do servidor' });
    await user.click(screen.getByRole('button', { name: 'Desativar conta admin' }));

    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('Não é possível desativar a última conta de administrador.');
    expect(alert).toHaveTextContent('Cannot disable the last admin account');
    expect(alert).toHaveTextContent('last_admin');
  });

  it('shows a load error state and recovers on retry', async () => {
    let attempts = 0;
    stubApi({
      'GET /api/admin/accounts': () => {
        attempts += 1;
        if (attempts === 1) {
          return jsonResponse(
            { error: { code: 'unavailable', message: 'Servidor ocupado' } },
            { status: 503 },
          );
        }
        return jsonResponse({ accounts: [adminAccount, bobAccount] });
      },
    });
    const user = userEvent.setup();
    renderApp('/admin', { session: adminSession });
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('Não foi possível carregar as contas.');
    expect(alert).toHaveTextContent('Servidor ocupado');

    await user.click(screen.getByRole('button', { name: 'Tentar novamente' }));
    expect(await screen.findByRole('table', { name: 'Contas do servidor' })).toBeInTheDocument();
    expect(attempts).toBe(2);
  });
});
