import { act, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import type { Album, LibraryOverviewResponse, Playlist, Track } from '../api/types';
import {
  createDeferred,
  jsonResponse,
  renderApp,
  stubFetchRoutes,
} from './testUtils';

const tracks: Track[] = [
  {
    id: 't2',
    title: 'Zulu',
    artist: 'Ana',
    album: 'Primeiro',
    duration: 185,
    size: 1,
    source: 'Telegram',
    sourceId: 'chat-1',
    liked: false,
    local: false,
    offline: true,
    available: true,
    year: '2024',
    genre: 'Fado',
    artworkUrl: '/api/library/artwork/t2',
  },
  {
    id: 't1',
    title: 'Alfa',
    artist: 'Bruno',
    album: 'Segundo',
    duration: 65,
    size: 1,
    source: 'Local',
    sourceId: null,
    liked: true,
    local: true,
    offline: false,
    available: true,
    year: '2023',
    genre: 'Pop',
    artworkUrl: null,
  },
];

const playlists: Playlist[] = [
  {
    id: 'p2',
    name: 'Zebra',
    description: 'Segunda',
    artworkUrl: 'https://example.com/p2.jpg',
    mixEnabled: true,
    trackCount: 4,
    createdAt: '2026-01-02T10:00:00Z',
    updatedAt: '2026-01-03T10:00:00Z',
  },
  {
    id: 'p1',
    name: 'Alvorada',
    description: 'Primeira',
    artworkUrl: null,
    mixEnabled: false,
    trackCount: 2,
    createdAt: '2026-01-01T10:00:00Z',
    updatedAt: '2026-01-02T10:00:00Z',
  },
];

const albums: Album[] = [
  {
    id: 'a2',
    title: 'Zona',
    artist: 'Ana',
    year: '2024',
    genre: 'Fado',
    artworkUrl: null,
    autoDetected: false,
    trackCount: 8,
    createdAt: '2026-01-02T10:00:00Z',
    updatedAt: '2026-01-02T10:00:00Z',
  },
  {
    id: 'a1',
    title: 'Aurora',
    artist: 'Bruno',
    year: '2020',
    genre: 'Rock',
    artworkUrl: null,
    autoDetected: true,
    trackCount: 3,
    createdAt: '2026-01-01T10:00:00Z',
    updatedAt: '2026-01-01T10:00:00Z',
  },
];

const overview: LibraryOverviewResponse = {
  profile: { id: 'profile-1', name: 'Perfil da Ana' },
  counts: { tracks: 42, favorites: 7, playlists: 5, albums: 9, artists: 11, sources: 2 },
  recent: tracks,
  playlists,
  albums,
  sources: [
    {
      id: 's1',
      title: 'Fonte Z',
      kind: 'chat',
      profile: false,
      trackCount: 20,
      indexed: true,
      fullyIndexed: true,
    },
    {
      id: 's2',
      title: 'Fonte A',
      kind: 'profile',
      profile: true,
      trackCount: 5,
      indexed: false,
      fullyIndexed: false,
    },
  ],
};

describe('home overview', () => {
  it('shows server counts and shelves in server order with links', async () => {
    const fetchMock = stubFetchRoutes({
      'GET /api/library/overview': () => jsonResponse(overview),
    });
    renderApp('/');

    expect(
      screen.getByRole('heading', { level: 1, name: 'A tua biblioteca' }),
    ).toBeInTheDocument();
    expect(await screen.findByText('Perfil: Perfil da Ana')).toBeInTheDocument();
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/library/overview',
      expect.objectContaining({ method: 'GET', credentials: 'include' }),
    );

    expect(screen.getByRole('link', { name: /42\s*Faixas/ })).toHaveAttribute(
      'href',
      '/library?tab=tracks',
    );
    expect(screen.getByRole('link', { name: /7\s*Favoritas/ })).toHaveAttribute(
      'href',
      '/library?tab=favorites',
    );
    expect(screen.getByRole('link', { name: /5\s*Playlists/ })).toHaveAttribute(
      'href',
      '/library?tab=playlists',
    );
    expect(screen.getByRole('link', { name: /9\s*Álbuns/ })).toHaveAttribute(
      'href',
      '/library?tab=albums',
    );
    expect(screen.getByRole('link', { name: /11\s*Artistas/ })).toHaveAttribute(
      'href',
      '/library?tab=artists',
    );
    expect(screen.getByRole('link', { name: /2\s*Fontes/ })).toHaveAttribute(
      'href',
      '/library?tab=sources',
    );

    const recentTable = screen.getByRole('table', { name: 'Faixas recentes' });
    const rows = within(recentTable).getAllByRole('row');
    expect(rows[1]).toHaveTextContent('Zulu');
    expect(rows[2]).toHaveTextContent('Alfa');
    expect(within(recentTable).getByText('Offline')).toBeInTheDocument();
    expect(within(recentTable).getAllByText('Local').length).toBeGreaterThanOrEqual(1);
    const img = within(recentTable).getByRole('img', { name: 'Capa de Zulu' });
    expect(img).toHaveAttribute('loading', 'lazy');
    expect(img).toHaveAttribute('src', '/api/library/artwork/t2');

    const playlistLinks = screen.getByRole('link', { name: /Zebra/ });
    expect(playlistLinks).toHaveAttribute('href', '/library/playlists/p2');
    expect(screen.getByRole('link', { name: /Alvorada/ })).toHaveAttribute(
      'href',
      '/library/playlists/p1',
    );
    expect(screen.getByRole('link', { name: /Aurora/ })).toHaveAttribute(
      'href',
      '/library/albums/a1',
    );
    expect(screen.getByRole('link', { name: /Zona/ })).toHaveAttribute(
      'href',
      '/library/albums/a2',
    );

    const sourcesList = screen.getByRole('list', { name: 'Fontes da biblioteca' });
    const sourceItems = within(sourcesList).getAllByRole('listitem');
    expect(sourceItems[0]).toHaveTextContent('Fonte Z');
    expect(sourceItems[1]).toHaveTextContent('Fonte A');
    expect(within(sourceItems[0] as HTMLElement).getByText('Totalmente indexada')).toBeInTheDocument();
    expect(within(sourceItems[1] as HTMLElement).getByText('Não indexada')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Reconfigurar fontes' })).toHaveAttribute(
      'href',
      '/onboarding',
    );
  });

  it('shows loading then an error state and recovers on retry', async () => {
    const user = userEvent.setup();
    const deferred = createDeferred<Response>();
    let attempts = 0;
    const fetchMock = vi.fn(async () => {
      attempts += 1;
      if (attempts === 1) return deferred.promise;
      return jsonResponse(overview);
    });
    vi.stubGlobal('fetch', fetchMock);

    renderApp('/');
    expect(screen.getByRole('status')).toHaveTextContent('A carregar a visão geral…');
    await act(async () => {
      deferred.resolve(
        jsonResponse({ error: { code: 'network_error', message: 'Falha' } }, { status: 503 }),
      );
    });
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('Não foi possível contactar o servidor.');
    expect(alert).toHaveTextContent('network_error');

    await user.click(screen.getByRole('button', { name: 'Tentar novamente' }));
    expect(await screen.findByText('Perfil: Perfil da Ana')).toBeInTheDocument();
    expect(fetchMock).toHaveBeenCalledTimes(2);
  });

  it('shows empty shelf states when the overview has no items', async () => {
    stubFetchRoutes({
      'GET /api/library/overview': () =>
        jsonResponse({
          ...overview,
          counts: { tracks: 0, favorites: 0, playlists: 0, albums: 0, artists: 0, sources: 0 },
          recent: [],
          playlists: [],
          albums: [],
          sources: [],
        }),
    });
    renderApp('/');
    expect(await screen.findByText('Ainda não há faixas recentes.')).toBeInTheDocument();
    expect(screen.getByText('Ainda não há playlists.')).toBeInTheDocument();
    expect(screen.getByText('Ainda não há álbuns.')).toBeInTheDocument();
    expect(screen.getByText('Ainda não há fontes.')).toBeInTheDocument();
  });

  it('toggles favorites from recent tracks with PUT and rollback', async () => {
    const user = userEvent.setup();
    let rejectFavorite = true;
    let putBody: unknown = null;
    let putHeaders: Record<string, string> = {};
    stubFetchRoutes({
      'GET /api/library/overview': () => jsonResponse(overview),
      'PUT /api/library/tracks/t2/favorite': (init) => {
        putBody = JSON.parse(String(init?.body));
        putHeaders = init?.headers as Record<string, string>;
        if (rejectFavorite) {
          return jsonResponse(
            { error: { code: 'conflict', message: 'Conflict' } },
            { status: 409 },
          );
        }
        return jsonResponse({ trackId: 't2', liked: true });
      },
    });
    renderApp('/');
    const table = await screen.findByRole('table', { name: 'Faixas recentes' });
    const add = within(table).getByRole('button', { name: 'Adicionar aos favoritos: Zulu' });
    expect(add).toHaveAttribute('aria-pressed', 'false');
    await user.click(add);
    expect(await screen.findByRole('alert')).toHaveTextContent('Conflito com o estado atual.');
    expect(add).toHaveAttribute('aria-pressed', 'false');
    expect(putBody).toEqual({ liked: true });
    expect(putHeaders['X-CSRF-Token']).toBe('csrf-default-token');

    rejectFavorite = false;
    await user.click(add);
    expect(await within(table).findByRole('button', { name: 'Remover dos favoritos: Zulu' })).toHaveAttribute(
      'aria-pressed',
      'true',
    );
    expect(putBody).toEqual({ liked: true });
  });
});
