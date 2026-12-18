import { act, fireEvent, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import type { LibrarySource, Playlist, Track } from '../api/types';
import { createDeferred, jsonResponse, renderApp } from './testUtils';

const trackZ: Track = {
  id: 't2',
  title: 'Zulu',
  artist: 'Ana',
  album: 'Primeiro',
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
  artist: 'Bruno',
  album: 'Segundo',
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

const playlist: Playlist = {
  id: 'p1',
  name: 'Playlist Um',
  description: 'Descrição original',
  artworkUrl: 'https://example.com/p1.jpg',
  mixEnabled: true,
  trackCount: 2,
  createdAt: '2026-01-01T10:00:00Z',
  updatedAt: '2026-01-02T10:00:00Z',
};

const sources: LibrarySource[] = [
  {
    id: 's1',
    title: 'Chat Um',
    kind: 'chat',
    profile: false,
    trackCount: 10,
    indexed: true,
    fullyIndexed: true,
  },
];

type Call = { url: string; method: string; init?: RequestInit };

function installPlaylistFetch(options: {
  detail?: () => Response | Promise<Response>;
  tracksPage?: (url: string) => Response | Promise<Response>;
  footer?: (url: string, method: string, init?: RequestInit) => Response | Promise<Response> | null;
} = {}) {
  const calls: Call[] = [];
  const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input);
    const method = (init?.method ?? 'GET').toUpperCase();
    calls.push({ url, method, init });
    if (url.startsWith('/api/library/playlists/p1?') && method === 'GET') {
      if (options.detail) return options.detail();
      return jsonResponse({
        playlist,
        tracks: { items: [trackZ, trackA], total: 2, limit: 20, offset: 0, nextCursor: null },
      });
    }
    if (url === '/api/library/sources' && method === 'GET') {
      return jsonResponse({ items: sources, total: sources.length });
    }
    if (url.startsWith('/api/library/tracks?') && method === 'GET') {
      if (options.tracksPage) return options.tracksPage(url);
      return jsonResponse({ items: [trackZ, trackA], total: 2, limit: 10, offset: 0, nextCursor: null });
    }
    if (options.footer) {
      const result = options.footer(url, method, init);
      if (result) return result;
    }
    if (url.startsWith('/api/library/playlists?') && method === 'GET') {
      return jsonResponse({ items: [playlist], total: 1, limit: 20, offset: 0, nextCursor: null });
    }
    throw new Error(`Unexpected ${method} ${url}`);
  });
  vi.stubGlobal('fetch', fetchMock);
  return { fetchMock, calls };
}

describe('playlist detail', () => {
  it('shows loading then header, ordered tracks and favorite toggle', async () => {
    const user = userEvent.setup();
    const deferred = createDeferred<Response>();
    let resolved = false;
    let favoriteBody: unknown = null;
    let favoriteHeaders: Record<string, string> = {};
    installPlaylistFetch({
      detail: () => {
        if (!resolved) return deferred.promise;
        return jsonResponse({
          playlist,
          tracks: { items: [trackZ, trackA], total: 2, limit: 20, offset: 0, nextCursor: null },
        });
      },
      footer: (url, method, init) => {
        if (url.includes('/favorite') && method === 'PUT') {
          favoriteBody = JSON.parse(String(init?.body));
          favoriteHeaders = init?.headers as Record<string, string>;
          return jsonResponse({ trackId: 't2', liked: true });
        }
        return null;
      },
    });
    renderApp('/library/playlists/p1');
    expect(screen.getByRole('status')).toHaveTextContent('A carregar…');
    resolved = true;
    await act(async () => {
      deferred.resolve(
        jsonResponse({
          playlist,
          tracks: { items: [trackZ, trackA], total: 2, limit: 20, offset: 0, nextCursor: null },
        }),
      );
    });

    expect(await screen.findByRole('heading', { level: 1, name: 'Playlist Um' })).toBeInTheDocument();
    expect(screen.getByText('Descrição original')).toBeInTheDocument();
    expect(screen.getByText('Mix')).toBeInTheDocument();
    expect(screen.getByText('2 faixas')).toBeInTheDocument();
    const table = screen.getByRole('table', { name: 'Faixas da playlist' });
    const rows = within(table).getAllByRole('row');
    expect(rows[1]).toHaveTextContent('Zulu');
    expect(rows[2]).toHaveTextContent('Alfa');

    await user.click(within(table).getByRole('button', { name: 'Adicionar aos favoritos: Zulu' }));
    await waitFor(() => {
      expect(favoriteBody).toEqual({ liked: true });
    });
    expect(favoriteHeaders['X-CSRF-Token']).toBe('csrf-default-token');
    expect(
      within(table).getByRole('button', { name: 'Remover dos favoritos: Zulu' }),
    ).toHaveAttribute('aria-pressed', 'true');
  });

  it('edits playlist metadata with PATCH and validates cover URL and size', async () => {
    const user = userEvent.setup();
    let patchBody: unknown = null;
    let patchHeaders: Record<string, string> = {};
    installPlaylistFetch({
      footer: (url, method, init) => {
        if (url === '/api/library/playlists/p1' && method === 'PATCH') {
          patchBody = JSON.parse(String(init?.body));
          patchHeaders = init?.headers as Record<string, string>;
          return jsonResponse({
            playlist: { ...playlist, name: 'Editada', description: 'Nova', mixEnabled: false },
          });
        }
        return null;
      },
    });
    renderApp('/library/playlists/p1');
    await screen.findByRole('heading', { level: 1, name: 'Playlist Um' });
    await user.click(screen.getByRole('button', { name: 'Editar' }));
    const dialog = screen.getByRole('dialog', { name: 'Editar playlist' });

    const cover = within(dialog).getByLabelText('URL da capa (opcional)');
    fireEvent.change(cover, { target: { value: 'http://insecure.example/cover.jpg' } });
    await user.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    expect(
      within(dialog).getByText('Introduz um URL https:// válido ou uma imagem data:image.'),
    ).toBeInTheDocument();

    fireEvent.change(cover, {
      target: { value: `data:image/png;base64,${'A'.repeat(41000)}` },
    });
    await user.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    expect(within(dialog).getByText('A imagem excede o limite de 40 KB.')).toBeInTheDocument();

    const nameInput = within(dialog).getByLabelText('Nome');
    await user.clear(nameInput);
    await user.type(nameInput, 'Editada');
    await user.type(within(dialog).getByLabelText('Descrição'), ' Nova');
    fireEvent.change(cover, { target: { value: 'https://example.com/new.jpg' } });
    await user.click(within(dialog).getByLabelText('Ativar mistura (SmartMix)'));
    await user.click(within(dialog).getByRole('button', { name: 'Guardar' }));

    await waitFor(() => {
      expect(patchBody).toEqual({
        name: 'Editada',
        description: 'Descrição original Nova',
        mixEnabled: false,
        coverUrl: 'https://example.com/new.jpg',
      });
    });
    expect(patchHeaders['X-CSRF-Token']).toBe('csrf-default-token');
    expect(await screen.findByRole('heading', { level: 1, name: 'Editada' })).toBeInTheDocument();
    expect(await screen.findByText('Playlist atualizada.')).toBeInTheDocument();
  });

  it('uploads a small cover image as a bounded data URI', async () => {
    const user = userEvent.setup();
    let patchBody: unknown = null;
    installPlaylistFetch({
      footer: (url, method, init) => {
        if (url === '/api/library/playlists/p1' && method === 'PATCH') {
          patchBody = JSON.parse(String(init?.body));
          return jsonResponse({ playlist });
        }
        return null;
      },
    });
    renderApp('/library/playlists/p1');
    await screen.findByRole('heading', { level: 1, name: 'Playlist Um' });
    await user.click(screen.getByRole('button', { name: 'Editar' }));
    const dialog = screen.getByRole('dialog', { name: 'Editar playlist' });
    const file = new File(['tiny'], 'cover.png', { type: 'image/png' });
    await user.upload(within(dialog).getByLabelText('Enviar imagem'), file);
    await waitFor(() => {
      const value = (within(dialog).getByLabelText('URL da capa (opcional)') as HTMLInputElement)
        .value;
      expect(value.startsWith('data:image/png;base64,')).toBe(true);
    });
    await user.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    await waitFor(() => {
      expect(patchBody).toMatchObject({
        coverUrl: expect.stringMatching(/^data:image\/png;base64,/),
      });
    });
  });

  it('rejects an oversized uploaded cover image', async () => {
    const user = userEvent.setup();
    installPlaylistFetch({});
    renderApp('/library/playlists/p1');
    await screen.findByRole('heading', { level: 1, name: 'Playlist Um' });
    await user.click(screen.getByRole('button', { name: 'Editar' }));
    const dialog = screen.getByRole('dialog', { name: 'Editar playlist' });
    const largeFile = new File(['a'.repeat(50000)], 'large.png', { type: 'image/png' });
    await user.upload(within(dialog).getByLabelText('Enviar imagem'), largeFile);
    expect(
      await within(dialog).findByText('A imagem excede o limite de 40 KB.'),
    ).toBeInTheDocument();
  });

  it('shows an empty state when the playlist has no tracks', async () => {
    installPlaylistFetch({
      detail: () =>
        jsonResponse({
          playlist: { ...playlist, trackCount: 0 },
          tracks: { items: [], total: 0, limit: 20, offset: 0, nextCursor: null },
        }),
    });
    renderApp('/library/playlists/p1');
    expect(await screen.findByText('Esta playlist não tem faixas.')).toBeInTheDocument();
  });

  it('deletes the playlist after confirmation and returns to the playlists tab', async () => {
    const user = userEvent.setup();
    let deleteCalled = false;
    installPlaylistFetch({
      footer: (url, method) => {
        if (url === '/api/library/playlists/p1' && method === 'DELETE') {
          deleteCalled = true;
          return jsonResponse({ ok: true });
        }
        return null;
      },
    });
    renderApp('/library/playlists/p1');
    await screen.findByRole('heading', { level: 1, name: 'Playlist Um' });
    await user.click(screen.getByRole('button', { name: 'Eliminar playlist' }));
    const dialog = screen.getByRole('dialog', { name: 'Eliminar playlist' });
    expect(within(dialog).getByText(/será eliminada/)).toBeInTheDocument();
    await user.click(within(dialog).getByRole('button', { name: 'Eliminar' }));
    await waitFor(() => {
      expect(deleteCalled).toBe(true);
    });
    expect(await screen.findByRole('heading', { level: 1, name: 'Biblioteca' })).toBeInTheDocument();
  });

  it('removes single and bulk tracks and reorders with server order update', async () => {
    const user = userEvent.setup();
    const removeBodies: unknown[] = [];
    const orderBodies: unknown[] = [];
    installPlaylistFetch({
      footer: (url, method, init) => {
        if (url === '/api/library/playlists/p1/tracks' && method === 'DELETE') {
          removeBodies.push(JSON.parse(String(init?.body)));
          return jsonResponse({ playlist: { ...playlist, trackCount: 1 } });
        }
        if (url === '/api/library/playlists/p1/order' && method === 'PUT') {
          orderBodies.push(JSON.parse(String(init?.body)));
          return jsonResponse({ playlist });
        }
        return null;
      },
    });
    renderApp('/library/playlists/p1');
    const table = await screen.findByRole('table', { name: 'Faixas da playlist' });

    await user.click(within(table).getByRole('button', { name: 'Remover faixa Zulu' }));
    await waitFor(() => {
      expect(removeBodies[0]).toEqual({ trackIds: ['t2'] });
    });
    expect(await screen.findByText('Faixa removida da playlist.')).toBeInTheDocument();
    const tableAfterSingle = await screen.findByRole('table', { name: 'Faixas da playlist' });

    await user.click(
      within(tableAfterSingle).getByRole('checkbox', { name: 'Selecionar faixa Zulu' }),
    );
    await user.click(
      within(tableAfterSingle).getByRole('checkbox', { name: 'Selecionar faixa Alfa' }),
    );
    await user.click(screen.getByRole('button', { name: 'Remover selecionadas (2)' }));
    await waitFor(() => {
      expect(removeBodies[1]).toEqual({ trackIds: ['t2', 't1'] });
    });
    expect(await screen.findByText('2 faixa(s) removida(s) da playlist.')).toBeInTheDocument();
    const tableAfterBulk = await screen.findByRole('table', { name: 'Faixas da playlist' });

    await user.click(within(tableAfterBulk).getByRole('button', { name: 'Mover Zulu para baixo' }));
    await waitFor(() => {
      expect(orderBodies[0]).toEqual({ trackIds: ['t1', 't2'] });
    });
    expect(await screen.findByText('Ordem da playlist atualizada.')).toBeInTheDocument();
  });

  it('opens add-tracks dialog with server search, source filter, pagination and POST', async () => {
    const user = userEvent.setup();
    let addBody: unknown = null;
    let addHeaders: Record<string, string> = {};
    const { calls } = installPlaylistFetch({
      tracksPage: (url) => {
        const params = new URL(url, 'http://x').searchParams;
        const q = params.get('q');
        const offset = params.get('offset') ?? '0';
        if (q === 'procurar') {
          return jsonResponse({
            items: [{ ...trackZ, id: 't5', title: 'Encontrada' }],
            total: 1,
            limit: 10,
            offset: 0,
            nextCursor: null,
          });
        }
        return jsonResponse({
          items: [{ ...trackZ, id: 't3', title: 'Primeira' }, { ...trackA, id: 't4', title: 'Segunda' }],
          total: 25,
          limit: 10,
          offset: Number(offset),
          nextCursor: null,
        });
      },
      footer: (url, method, init) => {
        if (url === '/api/library/playlists/p1/tracks' && method === 'POST') {
          addBody = JSON.parse(String(init?.body));
          addHeaders = init?.headers as Record<string, string>;
          return jsonResponse({ playlist: { ...playlist, trackCount: 3 } });
        }
        return null;
      },
    });
    renderApp('/library/playlists/p1');
    await screen.findByRole('heading', { level: 1, name: 'Playlist Um' });
    await user.click(screen.getByRole('button', { name: 'Adicionar faixas' }));
    const dialog = await screen.findByRole('dialog', { name: 'Adicionar faixas' });

    expect(await within(dialog).findByText('Primeira')).toBeInTheDocument();
    expect(calls.some((call) => call.url === '/api/library/tracks?limit=10&offset=0')).toBe(true);
    expect(calls.some((call) => call.url === '/api/library/sources')).toBe(true);

    const pagination = within(dialog).getByRole('navigation', { name: 'Paginação' });
    await user.click(within(pagination).getByRole('button', { name: 'Seguinte' }));
    await waitFor(() => {
      expect(calls.some((call) => call.url === '/api/library/tracks?limit=10&offset=10')).toBe(true);
    });

    await user.selectOptions(within(dialog).getByLabelText('Fonte'), 's1');
    await waitFor(() => {
      expect(
        calls.some((call) => call.url === '/api/library/tracks?limit=10&offset=0&source=s1'),
      ).toBe(true);
    });

    await user.type(within(dialog).getByLabelText('Procurar faixas'), 'procurar');
    await waitFor(
      () => {
        expect(
          calls.some(
            (call) => call.url === '/api/library/tracks?limit=10&offset=0&q=procurar&source=s1',
          ),
        ).toBe(true);
      },
      { timeout: 1500 },
    );
    expect(await within(dialog).findByText('Encontrada')).toBeInTheDocument();

    await user.click(within(dialog).getByRole('checkbox', { name: 'Selecionar faixa Encontrada' }));
    await user.click(within(dialog).getByRole('button', { name: 'Adicionar (1)' }));
    await waitFor(() => {
      expect(addBody).toEqual({ trackIds: ['t5'] });
    });
    expect(addHeaders['X-CSRF-Token']).toBe('csrf-default-token');
    expect(await screen.findByText('Faixas adicionadas à playlist.')).toBeInTheDocument();
  });

  it('shows 404/403 mapped errors and retries', async () => {
    const user = userEvent.setup();
    let attempts = 0;
    installPlaylistFetch({
      detail: () => {
        attempts += 1;
        if (attempts === 1) {
          return jsonResponse(
            { error: { code: 'not_found', message: 'Playlist missing' } },
            { status: 404 },
          );
        }
        return jsonResponse({
          playlist,
          tracks: { items: [trackZ, trackA], total: 2, limit: 20, offset: 0, nextCursor: null },
        });
      },
    });
    const first = renderApp('/library/playlists/p1');
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('Elemento não encontrado.');
    expect(screen.getByRole('link', { name: 'Voltar às playlists' })).toHaveAttribute(
      'href',
      '/library?tab=playlists',
    );
    await user.click(screen.getByRole('button', { name: 'Tentar novamente' }));
    expect(
      await screen.findByRole('heading', { level: 1, name: 'Playlist Um' }),
    ).toBeInTheDocument();
    first.unmount();

    installPlaylistFetch({
      detail: () =>
        jsonResponse({ error: { code: 'forbidden', message: 'No access' } }, { status: 403 }),
    });
    renderApp('/library/playlists/p1');
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'Não tens permissão para aceder a este elemento.',
    );
  });
});
