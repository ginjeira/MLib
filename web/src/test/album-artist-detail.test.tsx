import { act, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import type { Album, Artist, Playlist, Track } from '../api/types';
import { createDeferred, jsonResponse, renderApp } from './testUtils';

const trackZ: Track = {
  id: 't2',
  title: 'Zulu',
  artist: 'Ana',
  album: 'Álbum Um',
  duration: 185,
  size: 10,
  source: 'Telegram',
  sourceId: 's1',
  liked: false,
  local: false,
  offline: true,
  available: true,
  year: '2024',
  genre: 'Fado',
  artworkUrl: '/api/library/artwork/t2',
};

const trackA: Track = {
  id: 't1',
  title: 'Alfa',
  artist: 'Ana',
  album: 'Álbum Um',
  duration: 65,
  size: 10,
  source: 'Local',
  sourceId: null,
  liked: true,
  local: true,
  offline: false,
  available: true,
  year: '2023',
  genre: 'Pop',
  artworkUrl: null,
};

const album: Album = {
  id: 'a1',
  title: 'Álbum Um',
  artist: 'Ana',
  year: '2024',
  genre: 'Fado',
  artworkUrl: '/api/library/artwork/a1',
  autoDetected: true,
  trackCount: 4,
  createdAt: '2026-01-01T10:00:00Z',
  updatedAt: '2026-01-01T10:00:00Z',
};

const artist: Artist = {
  id: 'ar1',
  name: 'Ana',
  trackCount: 4,
  albumCount: 1,
  artworkUrl: '/api/library/artwork/ar1',
};

const playlist: Playlist = {
  id: 'p1',
  name: 'Playlist Um',
  description: '',
  artworkUrl: null,
  mixEnabled: false,
  trackCount: 1,
  createdAt: '2026-01-01T10:00:00Z',
  updatedAt: '2026-01-01T10:00:00Z',
};

type Call = { url: string; method: string; init?: RequestInit };

function installDetailFetch(options: {
  albumDetail?: () => Response | Promise<Response>;
  artistDetail?: () => Response | Promise<Response>;
  footer?: (url: string, method: string, init?: RequestInit) => Response | Promise<Response> | null;
} = {}) {
  const calls: Call[] = [];
  const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input);
    const method = (init?.method ?? 'GET').toUpperCase();
    calls.push({ url, method, init });
    if (url.startsWith('/api/library/albums/a1?') && method === 'GET') {
      if (options.albumDetail) return options.albumDetail();
      return jsonResponse({
        album,
        tracks: { items: [trackZ, trackA], total: 25, limit: 20, offset: 0, nextCursor: null },
      });
    }
    if (url.startsWith('/api/library/artists/ar1?') && method === 'GET') {
      if (options.artistDetail) return options.artistDetail();
      return jsonResponse({
        artist,
        albums: [album, { ...album, id: 'a2', title: 'Outro Álbum' }],
        tracks: { items: [trackZ, trackA], total: 25, limit: 20, offset: 0, nextCursor: null },
      });
    }
    if (url === '/api/library/sources' && method === 'GET') {
      return jsonResponse({ items: [], total: 0 });
    }
    if (url === '/api/library/playlists?limit=100' && method === 'GET') {
      return jsonResponse({ items: [playlist], total: 1, limit: 100, offset: 0, nextCursor: null });
    }
    if (url.includes('/favorite') && method === 'PUT') {
      const body = JSON.parse(String(init?.body)) as { liked: boolean };
      return jsonResponse({ trackId: 't2', liked: body.liked });
    }
    if (options.footer) {
      const result = options.footer(url, method, init);
      if (result) return result;
    }
    throw new Error(`Unexpected ${method} ${url}`);
  });
  vi.stubGlobal('fetch', fetchMock);
  return { fetchMock, calls };
}

describe('album detail', () => {
  it('shows loading, metadata, ordered tracks, favorites, add-to-playlist and pagination', async () => {
    const user = userEvent.setup();
    const deferred = createDeferred<Response>();
    let resolved = false;
    let added: unknown = null;
    const { calls } = installDetailFetch({
      albumDetail: () => {
        if (!resolved) return deferred.promise;
        return jsonResponse({
          album,
          tracks: { items: [trackZ, trackA], total: 25, limit: 20, offset: 0, nextCursor: null },
        });
      },
      footer: (url, method, init) => {
        if (url === '/api/library/playlists/p1/tracks' && method === 'POST') {
          added = JSON.parse(String(init?.body));
          return jsonResponse({ playlist });
        }
        return null;
      },
    });
    renderApp('/library/albums/a1');
    expect(screen.getByRole('status')).toHaveTextContent('A carregar…');
    resolved = true;
    await act(async () => {
      deferred.resolve(
        jsonResponse({
          album,
          tracks: { items: [trackZ, trackA], total: 25, limit: 20, offset: 0, nextCursor: null },
        }),
      );
    });

    expect(await screen.findByRole('heading', { level: 1, name: 'Álbum Um' })).toBeInTheDocument();
    expect(screen.getAllByRole('link', { name: 'Artista: Ana' })[0]).toHaveAttribute(
      'href',
      '/library?tab=artists&q=Ana',
    );
    expect(screen.getByText(/2024/)).toBeInTheDocument();
    expect(screen.getByText(/Fado/)).toBeInTheDocument();
    expect(screen.getByText('Detetado automaticamente')).toBeInTheDocument();
    expect(screen.getByText('4 faixas')).toBeInTheDocument();

    const table = screen.getByRole('table', { name: 'Faixas do álbum' });
    const rows = within(table).getAllByRole('row');
    expect(rows[1]).toHaveTextContent('Zulu');
    expect(rows[2]).toHaveTextContent('Alfa');

    await user.click(within(table).getByRole('button', { name: 'Adicionar aos favoritos: Zulu' }));
    await waitFor(() => {
      expect(
        within(table).getByRole('button', { name: 'Remover dos favoritos: Zulu' }),
      ).toHaveAttribute('aria-pressed', 'true');
    });

    await user.click(within(table).getByRole('button', { name: 'Adicionar Zulu a playlist' }));
    const dialog = await screen.findByRole('dialog', { name: 'Adicionar a playlist' });
    await user.selectOptions(within(dialog).getByLabelText('Playlist'), 'p1');
    await user.click(within(dialog).getByRole('button', { name: 'Adicionar' }));
    await waitFor(() => {
      expect(added).toEqual({ trackIds: ['t2'] });
    });

    await user.click(screen.getByRole('button', { name: 'Seguinte' }));
    await waitFor(() => {
      expect(calls.some((call) => call.url === '/api/library/albums/a1?limit=20&offset=20')).toBe(
        true,
      );
    });
  });

  it('edits album metadata with PATCH including a changed cover URL', async () => {
    const user = userEvent.setup();
    let patchBody: unknown = null;
    let patchHeaders: Record<string, string> = {};
    installDetailFetch({
      albumDetail: () =>
        jsonResponse({
          album,
          tracks: { items: [trackZ, trackA], total: 2, limit: 20, offset: 0, nextCursor: null },
        }),
      footer: (url, method, init) => {
        if (url === '/api/library/albums/a1' && method === 'PATCH') {
          patchBody = JSON.parse(String(init?.body));
          patchHeaders = init?.headers as Record<string, string>;
          return jsonResponse({
            album: {
              ...album,
              title: 'Álbum Novo',
              artist: 'Ana Nova',
              year: '2025',
              genre: 'Rock',
              artworkUrl: 'https://example.com/a.jpg',
            },
          });
        }
        return null;
      },
    });
    renderApp('/library/albums/a1');
    await screen.findByRole('heading', { level: 1, name: 'Álbum Um' });
    await user.click(screen.getByRole('button', { name: 'Editar álbum' }));
    const dialog = screen.getByRole('dialog', { name: 'Editar álbum' });
    expect(within(dialog).getByLabelText('URL da capa (opcional)')).toHaveValue('');

    const titleInput = within(dialog).getByLabelText('Título');
    await user.clear(titleInput);
    await user.type(titleInput, 'Álbum Novo');
    const artistInput = within(dialog).getByLabelText('Artista');
    await user.clear(artistInput);
    await user.type(artistInput, 'Ana Nova');
    const yearInput = within(dialog).getByLabelText('Ano');
    await user.clear(yearInput);
    await user.type(yearInput, '2025');
    const genreInput = within(dialog).getByLabelText('Género');
    await user.clear(genreInput);
    await user.type(genreInput, 'Rock');
    await user.type(
      within(dialog).getByLabelText('URL da capa (opcional)'),
      'https://example.com/a.jpg',
    );
    await user.click(within(dialog).getByRole('button', { name: 'Guardar' }));

    await waitFor(() => {
      expect(patchBody).toEqual({
        title: 'Álbum Novo',
        artist: 'Ana Nova',
        year: '2025',
        genre: 'Rock',
        coverUrl: 'https://example.com/a.jpg',
      });
    });
    expect(patchHeaders['X-CSRF-Token']).toBe('csrf-default-token');
    expect(
      await screen.findByRole('heading', { level: 1, name: 'Álbum Novo' }),
    ).toBeInTheDocument();
    expect(await screen.findByText('Álbum atualizado.')).toBeInTheDocument();
  });

  it('shows empty tracks and handles 404 with retry', async () => {
    const user = userEvent.setup();
    let attempts = 0;
    installDetailFetch({
      albumDetail: () => {
        attempts += 1;
        if (attempts === 1) {
          return jsonResponse(
            { error: { code: 'not_found', message: 'Missing album' } },
            { status: 404 },
          );
        }
        return jsonResponse({
          album,
          tracks: { items: [], total: 0, limit: 20, offset: 0, nextCursor: null },
        });
      },
    });
    renderApp('/library/albums/a1');
    expect(await screen.findByRole('alert')).toHaveTextContent('Elemento não encontrado.');
    expect(screen.getByRole('link', { name: 'Voltar aos álbuns' })).toHaveAttribute(
      'href',
      '/library?tab=albums',
    );
    await user.click(screen.getByRole('button', { name: 'Tentar novamente' }));
    expect(await screen.findByText('Este álbum não tem faixas.')).toBeInTheDocument();
  });

  it('shows empty track state when album has no tracks', async () => {
    installDetailFetch({
      albumDetail: () =>
        jsonResponse({
          album,
          tracks: { items: [], total: 0, limit: 20, offset: 0, nextCursor: null },
        }),
    });
    renderApp('/library/albums/a1');
    expect(await screen.findByText('Este álbum não tem faixas.')).toBeInTheDocument();
  });
});

describe('artist detail', () => {
  it('shows artist counts, album grid links, ordered tracks and pagination', async () => {
    const user = userEvent.setup();
    const { calls } = installDetailFetch({});
    renderApp('/library/artists/ar1');
    const heading = await screen.findByRole('heading', { level: 1, name: 'Ana' });
    expect(heading).toBeInTheDocument();
    const header = heading.closest('header') as HTMLElement;
    expect(within(header).getByText('4 faixas')).toBeInTheDocument();
    expect(within(header).getByText('1 álbuns')).toBeInTheDocument();

    const albumsSection = screen.getByRole('region', { name: 'Álbuns' });
    expect(within(albumsSection).getByRole('link', { name: /Álbum Um/ })).toHaveAttribute(
      'href',
      '/library/albums/a1',
    );
    expect(within(albumsSection).getByRole('link', { name: /Outro Álbum/ })).toHaveAttribute(
      'href',
      '/library/albums/a2',
    );

    const table = screen.getByRole('table', { name: 'Faixas do artista' });
    const rows = within(table).getAllByRole('row');
    expect(rows[1]).toHaveTextContent('Zulu');
    expect(rows[2]).toHaveTextContent('Alfa');
    expect(within(table).getByRole('button', { name: 'Adicionar Zulu a playlist' })).toBeInTheDocument();
    await user.click(within(table).getByRole('button', { name: 'Adicionar aos favoritos: Zulu' }));
    await waitFor(() => {
      expect(
        within(table).getByRole('button', { name: 'Remover dos favoritos: Zulu' }),
      ).toHaveAttribute('aria-pressed', 'true');
    });

    await user.click(screen.getByRole('button', { name: 'Seguinte' }));
    await waitFor(() => {
      expect(calls.some((call) => call.url === '/api/library/artists/ar1?limit=20&offset=20')).toBe(
        true,
      );
    });
  });

  it('renders empty states for albums and tracks', async () => {
    installDetailFetch({
      artistDetail: () =>
        jsonResponse({
          artist: { ...artist, trackCount: 0, albumCount: 0 },
          albums: [],
          tracks: { items: [], total: 0, limit: 20, offset: 0, nextCursor: null },
        }),
    });
    renderApp('/library/artists/ar1');
    expect(await screen.findByText('Este artista não tem álbuns.')).toBeInTheDocument();
    expect(screen.getByText('Este artista não tem faixas.')).toBeInTheDocument();
  });

  it('shows forbidden and retry errors', async () => {
    const user = userEvent.setup();
    let attempts = 0;
    installDetailFetch({
      artistDetail: () => {
        attempts += 1;
        if (attempts === 1) {
          return jsonResponse(
            { error: { code: 'forbidden', message: 'No access' } },
            { status: 403 },
          );
        }
        return jsonResponse({
          artist,
          albums: [],
          tracks: { items: [], total: 0, limit: 20, offset: 0, nextCursor: null },
        });
      },
    });
    renderApp('/library/artists/ar1');
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'Não tens permissão para aceder a este elemento.',
    );
    await user.click(screen.getByRole('button', { name: 'Tentar novamente' }));
    expect(await screen.findByRole('heading', { level: 1, name: 'Ana' })).toBeInTheDocument();
  });
});
