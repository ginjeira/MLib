import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import { emptyOverview, jsonResponse, renderApp } from './testUtils';

function stubLibraryFetch() {
  const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
    const url = String(input);
    if (url === '/api/library/overview') return jsonResponse(emptyOverview);
    if (url.startsWith('/api/library/tracks')) {
      return jsonResponse({ items: [], total: 0, limit: 20, offset: 0, nextCursor: null });
    }
    if (url === '/api/library/sources') return jsonResponse({ items: [], total: 0 });
    if (url.startsWith('/api/library/search')) {
      return jsonResponse({
        query: 'fado',
        tracks: { items: [], total: 0 },
        albums: { items: [], total: 0 },
        artists: { items: [], total: 0 },
        playlists: { items: [], total: 0 },
      });
    }
    if (url.startsWith('/api/library/playlists')) {
      return jsonResponse({ items: [], total: 0, limit: 20, offset: 0, nextCursor: null });
    }
    if (url.startsWith('/api/library/albums')) {
      return jsonResponse({ items: [], total: 0, limit: 20, offset: 0, nextCursor: null });
    }
    if (url.startsWith('/api/library/artists')) {
      return jsonResponse({ items: [], total: 0, limit: 20, offset: 0, nextCursor: null });
    }
    throw new Error(`Unexpected request ${url}`);
  });
  vi.stubGlobal('fetch', fetchMock);
  return fetchMock;
}

describe('routes and navigation', () => {
  it('renders the home route inside the app shell with primary navigation', async () => {
    stubLibraryFetch();
    renderApp('/');
    expect(
      screen.getByRole('heading', { level: 1, name: 'A tua biblioteca' }),
    ).toBeInTheDocument();
    const nav = screen.getByRole('navigation', { name: 'Navegação principal' });
    const expectedLinks = [
      'Início',
      'Biblioteca',
      'Procurar',
      'SmartMix',
      'Rádio',
      'Podcasts',
      'Definições',
    ];
    for (const label of expectedLinks) {
      expect(within(nav).getByRole('link', { name: label })).toHaveAttribute('href');
    }
    expect(await screen.findByText('Faixas recentes')).toBeInTheDocument();
  });

  it.each([
    ['/smartmix', 'SmartMix'],
    ['/radio', 'Rádio'],
    ['/podcasts', 'Podcasts'],
  ])('renders the %s placeholder route', (path, title) => {
    renderApp(path);
    expect(screen.getByRole('heading', { level: 1, name: title })).toBeInTheDocument();
    expect(screen.getByText('Em preparação')).toBeInTheDocument();
  });

  it('navigates between routes from the sidebar and keeps Library active on nested routes', async () => {
    stubLibraryFetch();
    const user = userEvent.setup();
    renderApp('/');
    const nav = screen.getByRole('navigation', { name: 'Navegação principal' });
    await user.click(within(nav).getByRole('link', { name: 'Biblioteca' }));
    expect(
      await screen.findByRole('heading', { level: 1, name: 'Biblioteca' }),
    ).toBeInTheDocument();
    expect(within(nav).getByRole('link', { name: 'Biblioteca' })).toHaveAttribute(
      'aria-current',
      'page',
    );
  });

  it('matches Library navigation on detail routes', async () => {
    const fetchMock = vi.fn(async () => jsonResponse({ error: { code: 'not_found', message: 'Missing' } }, { status: 404 }));
    vi.stubGlobal('fetch', fetchMock);
    renderApp('/library/playlists/missing');
    const nav = screen.getByRole('navigation', { name: 'Navegação principal' });
    expect(within(nav).getByRole('link', { name: 'Biblioteca' })).toHaveAttribute(
      'aria-current',
      'page',
    );
    expect(await screen.findByRole('alert')).toHaveTextContent('Elemento não encontrado.');
  });

  it('shows the search route with the query from the top bar', async () => {
    stubLibraryFetch();
    const user = userEvent.setup();
    renderApp('/');
    const input = screen.getByRole('searchbox', { name: 'Procurar na biblioteca' });
    await user.type(input, 'fado{enter}');
    expect(
      await screen.findByRole('heading', { level: 1, name: 'Procurar' }),
    ).toBeInTheDocument();
    expect(screen.getByText(/Resultados para «fado»/)).toBeInTheDocument();
  });

  it('renders the not-found route for unknown addresses', () => {
    renderApp('/does-not-exist');
    expect(
      screen.getByRole('heading', { level: 1, name: 'Página não encontrada' }),
    ).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Voltar ao início' })).toHaveAttribute('href', '/');
  });
});
