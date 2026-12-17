import { act, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { createDeferred, jsonResponse, renderApp } from './testUtils';

describe('settings server status', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it('shows loading, then version and health on success', async () => {
    const version = createDeferred<Response>();
    const health = createDeferred<Response>();
    const fetchMock = vi.fn((input: RequestInfo | URL) => {
      const url = String(input);
      return url.endsWith('/api/version') ? version.promise : health.promise;
    });
    vi.stubGlobal('fetch', fetchMock);

    renderApp('/settings');
    expect(screen.getByRole('heading', { level: 1, name: 'Definições' })).toBeInTheDocument();
    expect(screen.getByRole('status')).toHaveTextContent('A consultar o servidor…');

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
      attempts += 1;
      if (attempts <= 2) {
        return jsonResponse(
          { error: { code: 'unavailable', message: 'Servidor ocupado' } },
          { status: 503 },
        );
      }
      return String(input).endsWith('/api/version')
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
    expect(fetchMock).toHaveBeenCalledTimes(4);
  });
});
