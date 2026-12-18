import { act, fireEvent, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import type {
  Album,
  Artist,
  LibrarySearchResponse,
  Playlist,
  Track,
} from '../api/types';
import { createDeferred, jsonResponse, renderApp } from './testUtils';

const trackZ: Track = {
  id: 't2',
  title: 'Zulu Track',
  artist: 'Ana',
  album: 'Zulu Album',
  duration: 185,
  size: 10,
  source: 'Telegram',
  sourceId: 's1',
  liked: false,
  local: false,
  offline: false,
  available: true,
  year: '2024',
  genre: 'Fado',
  artworkUrl: null,
};

const trackA: Track = {
  id: 't1',
  title: 'Alfa Track',
  artist: 'Bruno',
  album: 'Alfa Album',
  duration: 65,
  size: 10,
  source: 'Local',
  sourceId: null,
  liked: false,
  local: true,
  offline: false,
  available: true,
  year: '2023',
  genre: 'Pop',
  artworkUrl: null,
};

const albumZ: Album = {
  id: 'az',
  title: 'Zulu Album',
  artist: 'Ana',
  year: '2024',
  genre: 'Fado',
  artworkUrl: null,
  autoDetected: false,
  trackCount: 2,
  createdAt: '2026-01-01T10:00:00Z',
  updatedAt: '2026-01-01T10:00:00Z',
};

const albumA: Album = { ...albumZ, id: 'aa', title: 'Alfa Album' };

const artistZ: Artist = {
  id: 'arz',
  name: 'Zulu Artist',
  trackCount: 2,
  albumCount: 1,
  artworkUrl: null,
};

const artistA: Artist = { ...artistZ, id: 'ara', name: 'Alfa Artist' };

const playlistZ: Playlist = {
  id: 'pz',
  name: 'Zulu Mix',
  description: '',
  artworkUrl: null,
  mixEnabled: false,
  trackCount: 2,
  createdAt: '2026-01-01T10:00:00Z',
  updatedAt: '2026-01-01T10:00:00Z',
};

const playlistA: Playlist = { ...playlistZ, id: 'pa', name: 'Alfa Mix' };

const searchResponse: LibrarySearchResponse = {
  query: 'fado',
  tracks: { items: [trackZ, trackA], total: 2 },
  albums: { items: [albumZ, albumA], total: 2 },
  artists: { items: [artistZ, artistA], total: 2 },
  playlists: { items: [playlistZ, playlistA], total: 2 },
};

const emptyResponse: LibrarySearchResponse = {
  query: 'nada',
  tracks: { items: [], total: 0 },
  albums: { items: [], total: 0 },
  artists: { items: [], total: 0 },
  playlists: { items: [], total: 0 },
};

describe('search page', () => {
  it('shows a no-query state and debounces input into the URL and server request', async () => {
    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input);
      if (url.startsWith('/api/library/search?')) return jsonResponse(searchResponse);
      throw new Error(`Unexpected ${url}`);
    });
    vi.stubGlobal('fetch', fetchMock);
    renderApp('/search');
    expect(screen.getByRole('heading', { level: 1, name: 'Procurar' })).toBeInTheDocument();
    expect(screen.getByText('Começa a procurar')).toBeInTheDocument();
    expect(fetchMock).not.toHaveBeenCalled();

    fireEvent.change(screen.getByLabelText('Termo de pesquisa'), {
      target: { value: 'fado' },
    });
    expect(fetchMock).not.toHaveBeenCalled();
    await waitFor(
      () => {
        expect(fetchMock).toHaveBeenCalledWith(
          '/api/library/search?q=fado&limit=20',
          expect.objectContaining({ method: 'GET' }),
        );
      },
      { timeout: 1500 },
    );
  });

  it('syncs the q URL parameter and aborts or discards stale responses', async () => {
    const deferredByQuery = new Map<string, ReturnType<typeof createDeferred<Response>>>();
    const signalsByQuery = new Map<string, AbortSignal | undefined>();
    const fetchMock = vi.fn((input: RequestInfo | URL, init?: RequestInit) => {
      const url = new URL(String(input), 'http://x');
      const q = url.searchParams.get('q') ?? '';
      const deferred = createDeferred<Response>();
      deferredByQuery.set(q, deferred);
      signalsByQuery.set(q, init?.signal ?? undefined);
      return deferred.promise;
    });
    vi.stubGlobal('fetch', fetchMock);
    renderApp('/search?q=primeiro');
    expect(screen.getByLabelText('Termo de pesquisa')).toHaveValue('primeiro');
    await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(1));
    const firstSignal = signalsByQuery.get('primeiro');
    expect(firstSignal?.aborted).toBe(false);

    const input = screen.getByLabelText('Termo de pesquisa');
    fireEvent.change(input, { target: { value: 'segundo' } });
    const form = input.closest('form') as HTMLFormElement;
    fireEvent.submit(form);
    await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(2));
    expect(firstSignal?.aborted).toBe(true);

    const second = deferredByQuery.get('segundo');
    await act(async () => {
      second?.resolve(
        jsonResponse({
          ...emptyResponse,
          query: 'segundo',
          tracks: { items: [{ ...trackZ, id: 'new', title: 'Novo Resultado' }], total: 1 },
        }),
      );
    });
    expect(await screen.findByText('Novo Resultado')).toBeInTheDocument();
    const first = deferredByQuery.get('primeiro');
    await act(async () => {
      first?.resolve(
        jsonResponse({
          ...emptyResponse,
          query: 'primeiro',
          tracks: { items: [{ ...trackA, id: 'old', title: 'Resultado Antigo' }], total: 1 },
        }),
      );
    });
    expect(screen.queryByText('Resultado Antigo')).not.toBeInTheDocument();
    expect(screen.getByText('Novo Resultado')).toBeInTheDocument();
  });

  it('renders grouped results in server order with links', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => jsonResponse(searchResponse)),
    );
    renderApp('/search?q=fado');
    expect(await screen.findByRole('heading', { level: 2, name: 'Faixas' })).toBeInTheDocument();
    expect(screen.getByText('Resultados para «fado»')).toBeInTheDocument();

    const tracksTable = screen.getByRole('table', { name: 'Faixas' });
    const rows = within(tracksTable).getAllByRole('row');
    expect(rows[1]).toHaveTextContent('Zulu Track');
    expect(rows[2]).toHaveTextContent('Alfa Track');
    expect(within(tracksTable).getByRole('link', { name: 'Artista: Ana' })).toHaveAttribute(
      'href',
      '/library?tab=artists&q=Ana',
    );

    expect(screen.getByRole('heading', { level: 2, name: 'Álbuns' })).toBeInTheDocument();
    expect(screen.getAllByRole('link', { name: /Zulu Album/ }).some((link) => link.getAttribute('href') === '/library/albums/az')).toBe(true);
    expect(screen.getByRole('link', { name: /Zulu Mix/ })).toHaveAttribute(
      'href',
      '/library/playlists/pz',
    );
    expect(screen.getByRole('link', { name: /Zulu Artist/ })).toHaveAttribute(
      'href',
      '/library/artists/arz',
    );

    // Verify server order in album and playlist grids.
    const albumSection = screen.getByRole('region', { name: 'Álbuns' });
    const albumLinks = within(albumSection).getAllByRole('link');
    expect(albumLinks[0]).toHaveTextContent('Zulu Album');
    expect(albumLinks[1]).toHaveTextContent('Alfa Album');
    const playlistSection = screen.getByRole('region', { name: 'Playlists' });
    const playlistLinks = within(playlistSection).getAllByRole('link');
    expect(playlistLinks[0]).toHaveTextContent('Zulu Mix');
    expect(playlistLinks[1]).toHaveTextContent('Alfa Mix');
  });

  it('shows error with retry and an empty results state', async () => {
    const user = userEvent.setup();
    let attempts = 0;
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => {
        attempts += 1;
        if (attempts === 1) {
          return jsonResponse(
            { error: { code: 'rate_limited', message: 'Slow down' } },
            { status: 429 },
          );
        }
        return jsonResponse(emptyResponse);
      }),
    );
    renderApp('/search?q=nada');
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('Demasiados pedidos. Tenta novamente mais tarde.');
    await user.click(screen.getByRole('button', { name: 'Tentar novamente' }));
    expect(await screen.findByText('Sem resultados')).toBeInTheDocument();
    expect(screen.getByText('Não encontrámos resultados para «nada».')).toBeInTheDocument();
  });

  it('renders English search strings', async () => {
    window.localStorage.setItem('mlib.locale', 'en');
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => jsonResponse(searchResponse)),
    );
    renderApp('/search');
    expect(screen.getByRole('heading', { level: 1, name: 'Search' })).toBeInTheDocument();
    expect(screen.getByText('Start searching')).toBeInTheDocument();
    expect(screen.getByLabelText('Search term')).toBeInTheDocument();
  });
});
