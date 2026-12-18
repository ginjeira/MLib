import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import type {
  Album,
  Artist,
  LibrarySource,
  Playlist,
  Track,
} from '../api/types';
import { AddToPlaylistDialog } from '../components/library/AddToPlaylistDialog';
import { I18nProvider } from '../i18n/I18nProvider';
import { createPlayerEngine } from '../audio/engine';
import { FakeDeckFactory, MemoryStorage } from '../audio/__tests__/fakeDecks';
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
  liked: false,
  local: true,
  offline: false,
  available: true,
  year: '2023',
  genre: 'Pop',
  artworkUrl: null,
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

const playlists: Playlist[] = [
  {
    id: 'p1',
    name: 'Playlist Um',
    description: 'Descrição',
    artworkUrl: null,
    mixEnabled: true,
    trackCount: 2,
    createdAt: '2026-01-01T10:00:00Z',
    updatedAt: '2026-01-02T10:00:00Z',
  },
];

const albums: Album[] = [
  {
    id: 'a1',
    title: 'Álbum Um',
    artist: 'Ana',
    year: '2024',
    genre: 'Fado',
    artworkUrl: null,
    autoDetected: false,
    trackCount: 4,
    createdAt: '2026-01-01T10:00:00Z',
    updatedAt: '2026-01-01T10:00:00Z',
  },
];

const artists: Artist[] = [
  { id: 'ar1', name: 'Ana', trackCount: 4, albumCount: 1, artworkUrl: null },
];

type Call = { url: string; method: string; init?: RequestInit };

function installLibraryFetch(options: {
  tracks?: Track[];
  trackTotal?: number;
  playlists?: Playlist[];
  albums?: Album[];
  artists?: Artist[];
  sources?: LibrarySource[];
  onFavorite?: (url: string, init?: RequestInit) => Response | Promise<Response>;
  onPlaylistCreate?: (init?: RequestInit) => Response | Promise<Response>;
  onPlaylistAdd?: (init?: RequestInit) => Response | Promise<Response>;
  onTrackDelete?: (init?: RequestInit) => Response | Promise<Response>;
  onLibraryDelete?: (
    url: string,
    init?: RequestInit,
  ) => Response | Promise<Response>;
}) {
  const calls: Call[] = [];
  const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input);
    const method = (init?.method ?? 'GET').toUpperCase();
    calls.push({ url, method, init });
    if (url === '/api/library/sources' && method === 'GET') {
      const items = options.sources ?? sources;
      return jsonResponse({ items, total: items.length });
    }
    if (url.startsWith('/api/library/tracks?')) {
      const items = options.tracks ?? [trackZ, trackA];
      return jsonResponse({
        items,
        total: options.trackTotal ?? items.length,
        limit: 20,
        offset: Number(new URL(url, 'http://x').searchParams.get('offset') ?? '0'),
        nextCursor: null,
      });
    }
    if (url.includes('/favorite') && method === 'PUT') {
      if (options.onFavorite) return options.onFavorite(url, init);
      const body = JSON.parse(String(init?.body)) as { liked: boolean };
      const id = url.split('/').slice(-2)[0] ?? '';
      return jsonResponse({ trackId: id, liked: body.liked });
    }
    if (url.startsWith('/api/library/playlists?') && method === 'GET') {
      const items = options.playlists ?? playlists;
      return jsonResponse({
        items,
        total: items.length,
        limit: 20,
        offset: 0,
        nextCursor: null,
      });
    }
    if (url === '/api/library/playlists' && method === 'POST') {
      if (options.onPlaylistCreate) return options.onPlaylistCreate(init);
      return jsonResponse({ playlist: playlists[0] }, { status: 201 });
    }
    if (url.startsWith('/api/library/albums?')) {
      const items = options.albums ?? albums;
      return jsonResponse({ items, total: items.length, limit: 20, offset: 0, nextCursor: null });
    }
    if (url.startsWith('/api/library/artists?')) {
      const items = options.artists ?? artists;
      return jsonResponse({ items, total: items.length, limit: 20, offset: 0, nextCursor: null });
    }
    if (url.startsWith('/api/library/playlists/') && url.endsWith('/tracks')) {
      if (method === 'POST' && options.onPlaylistAdd) return options.onPlaylistAdd(init);
      if (method === 'DELETE' && options.onTrackDelete) return options.onTrackDelete(init);
      return jsonResponse({ playlist: { ...playlists[0], trackCount: 3 } });
    }
    if (
      method === 'DELETE' &&
      (url === '/api/library/tracks' || /^\/api\/library\/tracks\/[^/]+$/.test(url))
    ) {
      if (options.onLibraryDelete) return options.onLibraryDelete(url, init);
      const body = init?.body
        ? (JSON.parse(String(init.body)) as { trackIds?: string[] })
        : {};
      const ids =
        url === '/api/library/tracks'
          ? body.trackIds ?? []
          : [decodeURIComponent(url.split('/').pop() ?? '')];
      return jsonResponse({
        libraryRemoved: ids.length,
        importedDeleted: 0,
        copiesRemoved: 0,
        streamOnlyRemoved: ids.length,
        telegramMessagesDeleted: 0,
        profileAudioRemoved: 0,
        removedTrackIds: ids,
        failed: [],
        skipped: [],
      });
    }
    throw new Error(`Unexpected ${method} ${url}`);
  });
  vi.stubGlobal('fetch', fetchMock);
  return { fetchMock, calls };
}

describe('library page tabs, server params and ordering', () => {
  it('deep-links tab, search, sort, order, offset, source and filters into server requests', async () => {
    const user = userEvent.setup();
    const { calls } = installLibraryFetch({ trackTotal: 55 });
    renderApp(
      '/library?tab=favorites&q=ana&sort=title&order=asc&offset=20&source=s1&offline=true',
    );

    const table = await screen.findByRole('table', { name: 'Faixas favoritas' });
    const rows = within(table).getAllByRole('row');
    expect(rows[1]).toHaveTextContent('Zulu');
    expect(rows[2]).toHaveTextContent('Alfa');

    const tracksCall = calls.find((call) => call.url.startsWith('/api/library/tracks?'));
    expect(tracksCall?.url).toBe(
      '/api/library/tracks?limit=20&offset=20&sort=title&order=asc&q=ana&source=s1&favorite=true&offline=true',
    );
    const sourcesCall = calls.find((call) => call.url === '/api/library/sources');
    expect(sourcesCall).toBeDefined();

    expect(screen.getByRole('tab', { name: 'Favoritas' })).toHaveAttribute(
      'aria-selected',
      'true',
    );
    expect(screen.getByRole('tabpanel')).toHaveAttribute(
      'aria-labelledby',
      'library-tab-favorites',
    );
    expect(screen.getByLabelText('Procurar faixas e coleções')).toHaveValue('ana');
    expect(screen.getByLabelText('Ordenar por')).toHaveValue('title');
    expect(screen.getByLabelText('Direção')).toHaveValue('asc');
    expect(screen.getByLabelText('Fonte')).toHaveValue('s1');
    expect(screen.getByLabelText('Apenas offline')).toBeChecked();
    expect(screen.getByRole('status')).toHaveTextContent('A mostrar 21–40 de 55');

    await user.click(screen.getByRole('button', { name: 'Seguinte' }));
    await waitFor(() => {
      expect(
        calls.some((call) => call.url.startsWith('/api/library/tracks?limit=20&offset=40')),
      ).toBe(true);
    });
  });

  it('loads playlists, albums, artists and sources tabs with server default ordering', async () => {
    const user = userEvent.setup();
    const { calls } = installLibraryFetch({});
    renderApp('/library');

    expect(await screen.findByRole('table', { name: 'Faixas' })).toBeInTheDocument();
    expect(calls.some((call) => call.url === '/api/library/tracks?limit=20&offset=0&sort=date&order=desc')).toBe(true);

    await user.click(screen.getByRole('tab', { name: 'Playlists' }));
    expect(await screen.findByRole('heading', { name: 'Playlist Um' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: /Playlist Um/ })).toHaveAttribute(
      'href',
      '/library/playlists/p1',
    );
    expect(calls.some((call) => call.url === '/api/library/playlists?limit=20&offset=0&sort=title&order=asc')).toBe(true);

    await user.click(screen.getByRole('tab', { name: 'Álbuns' }));
    expect(await screen.findByRole('heading', { name: 'Álbum Um' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: /Álbum Um/ })).toHaveAttribute(
      'href',
      '/library/albums/a1',
    );
    expect(calls.some((call) => call.url === '/api/library/albums?limit=20&offset=0&sort=artist&order=asc')).toBe(true);

    await user.click(screen.getByRole('tab', { name: 'Artistas' }));
    expect(await screen.findByRole('heading', { name: 'Ana' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: /Capa de Ana/ })).toHaveAttribute(
      'href',
      '/library/artists/ar1',
    );
    expect(calls.some((call) => call.url === '/api/library/artists?limit=20&offset=0&sort=name&order=asc')).toBe(true);

    await user.click(screen.getByRole('tab', { name: 'Fontes' }));
    const sourceList = await screen.findByRole('list', { name: 'Fontes da biblioteca' });
    expect(within(sourceList).getByText('Chat Um')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Reconfigurar fontes' })).toHaveAttribute(
      'href',
      '/onboarding',
    );
  });

  it('updates sort, direction, search and filters via server queries', async () => {
    const user = userEvent.setup();
    const { calls } = installLibraryFetch({});
    renderApp('/library');
    await screen.findByRole('table', { name: 'Faixas' });

    await user.selectOptions(screen.getByLabelText('Ordenar por'), 'title');
    await waitFor(() => {
      expect(calls.some((call) => call.url.includes('sort=title&order=asc'))).toBe(true);
    });
    await user.selectOptions(screen.getByLabelText('Direção'), 'desc');
    await waitFor(() => {
      expect(calls.some((call) => call.url.includes('sort=title&order=desc'))).toBe(true);
    });

    const librarySearchInput = screen.getByLabelText('Procurar faixas e coleções');
    await user.type(librarySearchInput, 'fado');
    const searchForm = librarySearchInput.closest('form') as HTMLFormElement;
    await user.click(within(searchForm).getByRole('button', { name: 'Procurar' }));
    await waitFor(() => {
      expect(
        calls.some((call) => call.url.includes('q=fado') && call.url.includes('offset=0')),
      ).toBe(true);
    });

    await user.selectOptions(screen.getByLabelText('Fonte'), 's1');
    await waitFor(() => {
      expect(calls.some((call) => call.url.includes('source=s1'))).toBe(true);
    });
    await user.click(screen.getByLabelText('Apenas offline'));
    await waitFor(() => {
      expect(calls.some((call) => call.url.includes('offline=true'))).toBe(true);
    });
    await user.click(screen.getByLabelText('Apenas favoritas'));
    await waitFor(() => {
      expect(
        calls.some((call) => call.url.includes('favorite=true') && call.url.includes('offline=true')),
      ).toBe(true);
    });
  });

  it('debounces library search input', async () => {
    const { calls } = installLibraryFetch({});
    renderApp('/library');
    await screen.findByRole('table', { name: 'Faixas' });
    fireEvent.change(screen.getByLabelText('Procurar faixas e coleções'), {
      target: { value: 'debounce' },
    });
    await waitFor(
      () => {
        expect(calls.some((call) => call.url.includes('q=debounce'))).toBe(true);
      },
      { timeout: 1500 },
    );
  });
});

describe('library favorites and add-to-playlist', () => {
  it('toggles favorite optimistically with PUT and rolls back on error', async () => {
    const user = userEvent.setup();
    const first = createDeferred<Response>();
    let calls = 0;
    let putBody: unknown = null;
    let putHeaders: Record<string, string> = {};
    installLibraryFetch({
      onFavorite: (_url, init) => {
        calls += 1;
        putBody = JSON.parse(String(init?.body));
        putHeaders = init?.headers as Record<string, string>;
        if (calls === 1) return first.promise;
        return jsonResponse({ trackId: 't2', liked: true });
      },
    });
    renderApp('/library');
    const table = await screen.findByRole('table', { name: 'Faixas' });
    const button = within(table).getByRole('button', { name: 'Adicionar aos favoritos: Zulu' });
    expect(button).toHaveAttribute('aria-pressed', 'false');

    await user.click(button);
    expect(button).toHaveAttribute('aria-pressed', 'true');
    await act(async () => {
      first.resolve(
        jsonResponse({ error: { code: 'conflict', message: 'Conflict' } }, { status: 409 }),
      );
    });
    expect(await screen.findByRole('alert')).toHaveTextContent('Conflito com o estado atual.');
    expect(button).toHaveAttribute('aria-pressed', 'false');
    expect(putBody).toEqual({ liked: true });
    expect(putHeaders['X-CSRF-Token']).toBe('csrf-default-token');

    await user.click(button);
    expect(
      await within(table).findByRole('button', { name: 'Remover dos favoritos: Zulu' }),
    ).toHaveAttribute('aria-pressed', 'true');
  });

  it('removes tracks from Favorites with PUT liked=false and restores on failure', async () => {
    const user = userEvent.setup();
    const first = createDeferred<Response>();
    let calls = 0;
    const putBodies: unknown[] = [];
    installLibraryFetch({
      tracks: [{ ...trackZ, liked: true }],
      onFavorite: (_url, init) => {
        calls += 1;
        const body = JSON.parse(String(init?.body)) as { liked: boolean };
        putBodies.push(body);
        if (calls === 1) return first.promise;
        return jsonResponse({ trackId: 't2', liked: body.liked });
      },
    });
    renderApp('/library?tab=favorites');
    const table = await screen.findByRole('table', { name: 'Faixas favoritas' });
    const remove = within(table).getByRole('button', { name: 'Remover dos favoritos: Zulu' });
    await user.click(remove);
    expect(within(table).queryByText('Zulu')).not.toBeInTheDocument();
    await act(async () => {
      first.resolve(
        jsonResponse({ error: { code: 'conflict', message: 'Conflict' } }, { status: 409 }),
      );
    });
    expect(await screen.findByRole('alert')).toHaveTextContent('Conflito com o estado atual.');
    const restoredTable = await screen.findByRole('table', { name: 'Faixas favoritas' });
    expect(within(restoredTable).getByText('Zulu')).toBeInTheDocument();
    expect(putBodies[0]).toEqual({ liked: false });

    await user.click(
      within(restoredTable).getByRole('button', { name: 'Remover dos favoritos: Zulu' }),
    );
    expect(await screen.findByText('Ainda não tens faixas favoritas.')).toBeInTheDocument();
    expect(putBodies[1]).toEqual({ liked: false });
    expect(putBodies[1]).toEqual({ liked: false });
  });

  it('adds a track to a playlist from the row action', async () => {
    const user = userEvent.setup();
    let addBody: unknown = null;
    let addHeaders: Record<string, string> = {};
    const { calls } = installLibraryFetch({});
    const baseFetch = globalThis.fetch as unknown as ReturnType<typeof vi.fn>;
    const originalImpl = baseFetch.getMockImplementation() as
      | ((input: RequestInfo | URL, init?: RequestInit) => Promise<Response>)
      | undefined;
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
        const url = String(input);
        const method = (init?.method ?? 'GET').toUpperCase();
        if (url === '/api/library/playlists/p1/tracks' && method === 'POST') {
          addBody = JSON.parse(String(init?.body));
          addHeaders = init?.headers as Record<string, string>;
          return jsonResponse({ playlist: { ...playlists[0], trackCount: 3 } });
        }
        if (originalImpl) return originalImpl(input, init);
        throw new Error('missing impl');
      }),
    );
    renderApp('/library');
    const table = await screen.findByRole('table', { name: 'Faixas' });
    await user.click(within(table).getByRole('button', { name: 'Adicionar Zulu a playlist' }));
    const dialog = await screen.findByRole('dialog', { name: 'Adicionar a playlist' });
    await user.selectOptions(within(dialog).getByLabelText('Playlist'), 'p1');
    await user.click(within(dialog).getByRole('button', { name: 'Adicionar' }));
    await waitFor(() => {
      expect(addBody).toEqual({ trackIds: ['t2'] });
    });
    expect(addHeaders['X-CSRF-Token']).toBe('csrf-default-token');
    expect(
      await screen.findByText('Faixa adicionada à playlist «Playlist Um».'),
    ).toBeInTheDocument();
    expect(calls.some((call) => call.url === '/api/library/playlists?limit=100')).toBe(true);
  });

  it('creates a new playlist inline from the row action and adds the track', async () => {
    const user = userEvent.setup();
    let createBody: unknown = null;
    let createInit: RequestInit | undefined;
    installLibraryFetch({
      onPlaylistCreate: (init) => {
        createInit = init;
        createBody = JSON.parse(String(init?.body));
        const body = createBody as { name: string };
        return jsonResponse(
          { playlist: { ...playlists[0], id: 'p2', name: body.name, trackCount: 1 } },
          { status: 201 },
        );
      },
    });
    renderApp('/library');
    const table = await screen.findByRole('table', { name: 'Faixas' });
    await user.click(within(table).getByRole('button', { name: 'Adicionar Zulu a playlist' }));
    const dialog = await screen.findByRole('dialog', { name: 'Adicionar a playlist' });
    expect(within(dialog).getByLabelText('Playlist')).toBeInTheDocument();

    await user.click(within(dialog).getByRole('button', { name: 'Criar nova playlist' }));
    expect(within(dialog).getByRole('heading', { name: 'Nova playlist' })).toBeInTheDocument();
    const nameInput = within(dialog).getByLabelText('Nome');
    expect(nameInput).toHaveAttribute('maxlength', '80');
    await user.type(nameInput, '  Nova Mix  ');
    await user.click(within(dialog).getByRole('button', { name: 'Criar e adicionar' }));

    await waitFor(() => {
      expect(createBody).toEqual({ name: 'Nova Mix', trackIds: ['t2'] });
    });
    expect(createInit?.credentials).toBe('include');
    expect((createInit?.headers as Record<string, string>)['X-CSRF-Token']).toBe(
      'csrf-default-token',
    );
    await waitFor(() => {
      expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    });
    expect(
      await screen.findByText('Faixa adicionada à playlist «Nova Mix».'),
    ).toBeInTheDocument();
  });

  it('offers inline creation when the user has no playlists', async () => {
    const user = userEvent.setup();
    let createBody: unknown = null;
    installLibraryFetch({
      playlists: [],
      onPlaylistCreate: (init) => {
        createBody = JSON.parse(String(init?.body));
        const body = createBody as { name: string };
        return jsonResponse(
          { playlist: { ...playlists[0], id: 'p-new', name: body.name, trackCount: 1 } },
          { status: 201 },
        );
      },
    });
    renderApp('/library');
    const table = await screen.findByRole('table', { name: 'Faixas' });
    await user.click(within(table).getByRole('button', { name: 'Adicionar Zulu a playlist' }));
    const dialog = await screen.findByRole('dialog', { name: 'Adicionar a playlist' });
    expect(within(dialog).getByText('Ainda não tens playlists.')).toBeInTheDocument();
    expect(
      within(dialog).getByText('Cria uma playlist nova para adicionar já as faixas selecionadas.'),
    ).toBeInTheDocument();
    expect(within(dialog).queryByLabelText('Playlist')).not.toBeInTheDocument();

    await user.click(within(dialog).getByRole('button', { name: 'Criar nova playlist' }));
    await user.type(within(dialog).getByLabelText('Nome'), 'Primeira Mix');
    await user.type(within(dialog).getByLabelText('Descrição'), 'Descrição da primeira');
    await user.click(within(dialog).getByLabelText('Ativar mistura (SmartMix)'));
    await user.click(within(dialog).getByRole('button', { name: 'Criar e adicionar' }));

    await waitFor(() => {
      expect(createBody).toEqual({
        name: 'Primeira Mix',
        description: 'Descrição da primeira',
        mixEnabled: true,
        trackIds: ['t2'],
      });
    });
    expect(
      await screen.findByText('Faixa adicionada à playlist «Primeira Mix».'),
    ).toBeInTheDocument();
  });

  it('blocks blank names, surfaces API errors, clears them on edit and supports back/cancel', async () => {
    const user = userEvent.setup();
    let createCalls = 0;
    installLibraryFetch({
      onPlaylistCreate: () => {
        createCalls += 1;
        return jsonResponse(
          { error: { code: 'validation_error', message: 'Field name is invalid.' } },
          { status: 400 },
        );
      },
    });
    renderApp('/library');
    const table = await screen.findByRole('table', { name: 'Faixas' });
    await user.click(within(table).getByRole('button', { name: 'Adicionar Zulu a playlist' }));
    const dialog = await screen.findByRole('dialog', { name: 'Adicionar a playlist' });
    await user.click(within(dialog).getByRole('button', { name: 'Criar nova playlist' }));

    await user.click(within(dialog).getByRole('button', { name: 'Criar e adicionar' }));
    expect(
      within(dialog).getByText('Introduz um nome para a playlist.'),
    ).toBeInTheDocument();
    expect(within(dialog).getByLabelText('Nome')).toHaveFocus();
    expect(createCalls).toBe(0);

    await user.type(within(dialog).getByLabelText('Nome'), '   ');
    await user.click(within(dialog).getByRole('button', { name: 'Criar e adicionar' }));
    expect(
      within(dialog).getByText('Introduz um nome para a playlist.'),
    ).toBeInTheDocument();
    expect(createCalls).toBe(0);

    await user.type(within(dialog).getByLabelText('Nome'), 'Erro');
    await user.click(within(dialog).getByRole('button', { name: 'Criar e adicionar' }));
    await waitFor(() => expect(createCalls).toBe(1));
    const alert = await within(dialog).findByRole('alert');
    expect(alert).toHaveTextContent('Pedido inválido.');
    expect(alert).toHaveTextContent('Field name is invalid.');

    await user.type(within(dialog).getByLabelText('Nome'), ' 2');
    expect(within(dialog).queryByRole('alert')).not.toBeInTheDocument();

    await user.click(within(dialog).getByRole('button', { name: 'Voltar' }));
    expect(within(dialog).getByLabelText('Playlist')).toBeInTheDocument();
    expect(
      within(dialog).getByRole('button', { name: 'Criar nova playlist' }),
    ).toBeInTheDocument();

    await user.click(within(dialog).getByRole('button', { name: 'Criar nova playlist' }));
    const cancelButtons = within(dialog).getAllByRole('button', { name: 'Cancelar' });
    await user.click(cancelButtons[cancelButtons.length - 1] as HTMLElement);
    await waitFor(() => {
      expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    });
  });

  it('disables submit with empty trackIds and creates with multiple trackIds', async () => {
    const user = userEvent.setup();
    let createBody: unknown = null;
    installLibraryFetch({
      onPlaylistCreate: (init) => {
        createBody = JSON.parse(String(init?.body));
        return jsonResponse({ playlist: playlists[0] }, { status: 201 });
      },
    });
    const { rerender } = render(
      <I18nProvider>
        <AddToPlaylistDialog open trackIds={[]} onClose={() => undefined} />
      </I18nProvider>,
    );
    const dialog = await screen.findByRole('dialog', { name: 'Adicionar a playlist' });
    await user.click(within(dialog).getByRole('button', { name: 'Criar nova playlist' }));
    await user.type(within(dialog).getByLabelText('Nome'), 'Multi');
    expect(within(dialog).getByRole('button', { name: 'Criar e adicionar' })).toBeDisabled();

    rerender(
      <I18nProvider>
        <AddToPlaylistDialog open trackIds={['t2', 't1', 't2']} onClose={() => undefined} />
      </I18nProvider>,
    );
    expect(within(dialog).getByRole('button', { name: 'Criar e adicionar' })).toBeEnabled();
    await user.click(within(dialog).getByRole('button', { name: 'Criar e adicionar' }));
    await waitFor(() => {
      expect(createBody).toEqual({ name: 'Multi', trackIds: ['t2', 't1', 't2'] });
    });
  });
});

describe('library playlists tab creation', () => {
  it('validates and creates a playlist with CSRF then reloads server order', async () => {
    const user = userEvent.setup();
    let createBody: unknown = null;
    let createHeaders: Record<string, string> = {};
    const { calls } = installLibraryFetch({
      onPlaylistCreate: (init) => {
        createBody = JSON.parse(String(init?.body));
        createHeaders = init?.headers as Record<string, string>;
        return jsonResponse({ playlist: playlists[0] }, { status: 201 });
      },
    });
    renderApp('/library?tab=playlists');
    expect(await screen.findByRole('heading', { name: 'Playlist Um' })).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Criar playlist' }));
    const dialog = screen.getByRole('dialog', { name: 'Nova playlist' });
    await user.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    expect(within(dialog).getByText('Introduz um nome para a playlist.')).toBeInTheDocument();

    await user.type(within(dialog).getByLabelText('Nome'), 'Nova Mix');
    await user.type(within(dialog).getByLabelText('Descrição'), 'Descrição nova');
    await user.type(within(dialog).getByLabelText('URL da capa (opcional)'), 'ftp://bad');
    await user.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    expect(
      within(dialog).getByText('Introduz um URL https:// válido ou uma imagem data:image.'),
    ).toBeInTheDocument();

    fireEvent.change(within(dialog).getByLabelText('URL da capa (opcional)'), {
      target: { value: 'https://example.com/cover.jpg' },
    });
    await user.click(within(dialog).getByLabelText('Ativar mistura (SmartMix)'));
    await user.click(within(dialog).getByRole('button', { name: 'Guardar' }));

    await waitFor(() => {
      expect(createBody).toEqual({
        name: 'Nova Mix',
        description: 'Descrição nova',
        coverUrl: 'https://example.com/cover.jpg',
        mixEnabled: true,
      });
    });
    expect(createHeaders['X-CSRF-Token']).toBe('csrf-default-token');
    expect(await screen.findByText('Playlist criada.')).toBeInTheDocument();
    expect(
      calls.filter(
        (call) => call.method === 'GET' && call.url.startsWith('/api/library/playlists?'),
      ).length,
    ).toBeGreaterThanOrEqual(2);
  });
});

describe('library accessibility and i18n', () => {
  it('supports keyboard tabs, aria-sort, labels and progress status', async () => {
    const user = userEvent.setup();
    installLibraryFetch({ trackTotal: 55 });
    renderApp('/library?sort=title&order=asc');
    const initialTable = await screen.findByRole('table', { name: 'Faixas' });
    expect(
      within(initialTable).getByRole('columnheader', { name: 'Título' }),
    ).toHaveAttribute('aria-sort', 'ascending');
    const tablist = screen.getByRole('tablist', { name: 'Separadores da biblioteca' });
    const tabs = within(tablist).getAllByRole('tab');
    expect(tabs).toHaveLength(6);
    expect(tabs[0]).toHaveAttribute('aria-selected', 'true');
    tabs[0]?.focus();
    await user.keyboard('{ArrowRight}');
    expect(screen.getByRole('tab', { name: 'Favoritas' })).toHaveAttribute(
      'aria-selected',
      'true',
    );
    expect(screen.getByRole('tab', { name: 'Favoritas' })).toHaveFocus();

    await screen.findByRole('table', { name: 'Faixas favoritas' });
    expect(screen.getByLabelText('Ordenar por')).toBeInTheDocument();
    expect(screen.getByLabelText('Direção')).toBeInTheDocument();
    expect(screen.getAllByLabelText(/Adicionar aos favoritos/)).toHaveLength(2);
    expect(screen.getByRole('navigation', { name: 'Paginação' })).toBeInTheDocument();
    expect(screen.getByRole('status')).toHaveTextContent('A mostrar 1–20 de 55');
  });

  it('renders library strings in English when selected', async () => {
    window.localStorage.setItem('mlib.locale', 'en');
    installLibraryFetch({});
    renderApp('/library');
    expect(await screen.findByRole('tab', { name: 'Tracks' })).toHaveAttribute(
      'aria-selected',
      'true',
    );
    expect(screen.getByRole('tab', { name: 'Favourites' })).toBeInTheDocument();
    expect(screen.getByLabelText('Search tracks and collections')).toBeInTheDocument();
    expect(screen.getByLabelText('Sort by')).toBeInTheDocument();
    expect(screen.getByLabelText('Offline only')).toBeInTheDocument();
    expect(await screen.findByRole('table', { name: 'Tracks' })).toBeInTheDocument();
  });

  it('does not persist library data or CSRF tokens in web storage', async () => {
    installLibraryFetch({});
    renderApp('/library');
    await screen.findByRole('table', { name: 'Faixas' });
    const dump = JSON.stringify(Object.entries(window.localStorage));
    expect(dump).not.toContain('csrf-default-token');
    expect(window.sessionStorage.length).toBe(0);
  });
});


describe('library multi-select and bulk track deletion', () => {
  function summary(overrides: Record<string, unknown> = {}) {
    return {
      libraryRemoved: 1,
      importedDeleted: 0,
      copiesRemoved: 0,
      streamOnlyRemoved: 1,
      telegramMessagesDeleted: 0,
      profileAudioRemoved: 0,
      removedTrackIds: ['t2'],
      failed: [],
      skipped: [],
      ...overrides,
    };
  }

  it('always exposes selection controls, select-all indeterminate state, live count and clearing on filter changes', async () => {
    const user = userEvent.setup();
    installLibraryFetch({});
    renderApp('/library');
    const table = await screen.findByRole('table', { name: 'Faixas' });
    expect(within(table).getAllByRole('checkbox')).toHaveLength(3);
    expect(screen.queryByRole('button', { name: 'Selecionar' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Cancelar seleção' })).not.toBeInTheDocument();
    const selectAll = within(table).getByRole('checkbox', {
      name: 'Selecionar todas as faixas da página',
    }) as HTMLInputElement;
    expect(selectAll.indeterminate).toBe(false);
    expect(screen.getByText('0 selecionada(s)')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Selecionar página' })).toBeEnabled();

    await user.click(within(table).getByRole('checkbox', { name: 'Selecionar faixa Zulu' }));
    expect(within(table).getByText('Zulu').closest('tr')).toHaveClass('track-selected');
    expect(screen.getByText('1 selecionada(s)')).toBeInTheDocument();
    expect(selectAll.indeterminate).toBe(true);
    expect(selectAll.closest('label')).toHaveClass('row-select-target');
    expect(
      within(table).getByRole('checkbox', { name: 'Selecionar faixa Zulu' }).closest('label'),
    ).toHaveClass('row-select-target');

    await user.click(selectAll);
    expect(selectAll).toBeChecked();
    expect(screen.getByText('2 selecionada(s)')).toBeInTheDocument();
    expect(within(table).getByText('Alfa').closest('tr')).toHaveClass('track-selected');

    await user.click(within(table).getByRole('checkbox', { name: 'Selecionar faixa Alfa' }));
    expect(screen.getByText('1 selecionada(s)')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Limpar seleção' }));
    expect(screen.getByText('0 selecionada(s)')).toBeInTheDocument();
    expect(within(table).queryByText('Zulu')?.closest('tr')).not.toHaveClass('track-selected');

    await user.click(within(table).getByRole('checkbox', { name: 'Selecionar faixa Zulu' }));
    await user.selectOptions(screen.getByLabelText('Ordenar por'), 'title');
    await waitFor(() => {
      expect(screen.getByText('0 selecionada(s)')).toBeInTheDocument();
    });
    const refreshedTable = await screen.findByRole('table', { name: 'Faixas' });
    expect(within(refreshedTable).queryByText('Zulu')?.closest('tr')).not.toHaveClass(
      'track-selected',
    );
    expect(
      within(refreshedTable).getByRole('checkbox', {
        name: 'Selecionar todas as faixas da página',
      }),
    ).toBeInTheDocument();
    expect(within(refreshedTable).getByRole('checkbox', { name: 'Selecionar faixa Zulu' })).toBeInTheDocument();
  });

  it('adds selected tracks to a playlist using the existing dialog with multiple ids', async () => {
    const user = userEvent.setup();
    let addBody: unknown = null;
    let addHeaders: Record<string, string> = {};
    installLibraryFetch({
      onPlaylistAdd: (init) => {
        addBody = JSON.parse(String(init?.body));
        addHeaders = init?.headers as Record<string, string>;
        return jsonResponse({ playlist: { ...playlists[0], trackCount: 4 } });
      },
    });
    renderApp('/library');
    const table = await screen.findByRole('table', { name: 'Faixas' });
    await user.click(screen.getByRole('button', { name: 'Selecionar página' }));
    expect(screen.getByText('2 selecionada(s)')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Adicionar à playlist (2)' }));
    const dialog = await screen.findByRole('dialog', { name: 'Adicionar a playlist' });
    await user.selectOptions(within(dialog).getByLabelText('Playlist'), 'p1');
    await user.click(within(dialog).getByRole('button', { name: 'Adicionar' }));
    await waitFor(() => {
      expect(addBody).toEqual({ trackIds: ['t2', 't1'] });
    });
    expect(addHeaders['X-CSRF-Token']).toBe('csrf-default-token');
    expect(
      await screen.findByText('2 faixas adicionadas à playlist «Playlist Um».'),
    ).toBeInTheDocument();
    void table;
  });

  it('adds selected tracks to the queue and play-next from the selection toolbar', async () => {
    const user = userEvent.setup();
    const engine = createPlayerEngine({
      profileId: 'profile-1',
      deckFactory: new FakeDeckFactory(),
      storage: new MemoryStorage(),
      mediaSession: null,
    });
    installLibraryFetch({});
    renderApp('/library', { playerEngine: engine });
    await screen.findByRole('table', { name: 'Faixas' });
    await user.click(screen.getByRole('button', { name: 'Selecionar página' }));
    await user.click(screen.getByRole('button', { name: 'Tocar a seguir' }));
    await waitFor(() => {
      expect(engine.getSnapshot().queue.map((track) => track.id)).toEqual(['t2', 't1']);
    });
    expect(screen.getByText('2 faixa(s) serão tocadas a seguir.')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Limpar seleção' }));
    await user.click(screen.getByRole('checkbox', { name: 'Selecionar faixa Zulu' }));
    await user.click(screen.getByRole('button', { name: 'Adicionar à fila' }));
    await waitFor(() => {
      expect(engine.getSnapshot().queue.map((track) => track.id)).toEqual(['t2', 't1', 't2']);
    });
    expect(screen.getByText('1 faixa(s) adicionada(s) à fila.')).toBeInTheDocument();
  });

  it('confirms bulk deletion with default Telegram off, partial failure cleanup and retry selection', async () => {
    const user = userEvent.setup();
    let deleteBody: unknown = null;
    let deleteHeaders: Record<string, string> = {};
    let changedEvents = 0;
    const changedListener = () => {
      changedEvents += 1;
    };
    window.addEventListener('mlib:library-changed', changedListener);
    const engine = createPlayerEngine({
      profileId: 'profile-1',
      deckFactory: new FakeDeckFactory(),
      storage: new MemoryStorage(),
      mediaSession: null,
    });
    engine.playQueue([trackZ, trackA], 0);
    installLibraryFetch({
      onLibraryDelete: (_url, init) => {
        deleteBody = JSON.parse(String(init?.body));
        deleteHeaders = init?.headers as Record<string, string>;
        return jsonResponse(
          summary({
            libraryRemoved: 1,
            streamOnlyRemoved: 1,
            telegramMessagesDeleted: 2,
            removedTrackIds: ['t2'],
            failed: [
              {
                trackIds: ['t1'],
                titles: ['Alfa'],
                reason: 'telegram_permission',
                message: 'Telegram denied message deletion',
              },
            ],
            skipped: [],
          }),
        );
      },
    });
    renderApp('/library', { playerEngine: engine });
    const table = await screen.findByRole('table', { name: 'Faixas' });
    await user.click(screen.getByRole('button', { name: 'Selecionar página' }));
    await user.click(screen.getByRole('button', { name: 'Eliminar selecionadas (2)' }));
    const dialog = await screen.findByRole('dialog', {
      name: 'Eliminar faixas da biblioteca',
    });
    expect(dialog).toHaveAttribute('aria-modal', 'true');
    expect(
      within(dialog).getByText(
        'Vais eliminar 2 faixa(s) da biblioteca. Esta ação é irreversível e não pode ser anulada.',
      ),
    ).toBeInTheDocument();
    expect(
      within(dialog).getByText(
        'As faixas são removidas da biblioteca, favoritas, playlists, álbuns, fila e cópias descarregadas.',
      ),
    ).toBeInTheDocument();
    expect(within(dialog).getByText(/tombstone permanente/)).toBeInTheDocument();
    expect(within(dialog).getByText(/noutros dispositivos/)).toBeInTheDocument();
    const telegram = within(dialog).getByRole('checkbox', {
      name: 'Eliminar também do Telegram',
    });
    expect(telegram).not.toBeChecked();
    expect(within(dialog).getByText(/Desmarcado:/)).toBeInTheDocument();
    await user.click(telegram);
    expect(telegram).toBeChecked();
    expect(within(dialog).getByText(/Marcado:/)).toBeInTheDocument();
    await user.click(within(dialog).getByRole('button', { name: 'Eliminar' }));

    await waitFor(() => {
      expect(deleteBody).toEqual({ trackIds: ['t2', 't1'], deleteFromTelegram: true });
    });
    expect(deleteHeaders['X-CSRF-Token']).toBe('csrf-default-token');
    expect(deleteHeaders['Content-Type']).toBe('application/json');
    expect(await screen.findByText(/Remoção concluída: 1 faixa\(s\) removida/)).toBeInTheDocument();
    const failureAlert = await screen.findByRole('alert');
    expect(failureAlert).toHaveTextContent('Alfa');
    expect(failureAlert).toHaveTextContent('O Telegram recusou a eliminação da mensagem.');
    await waitFor(() => {
      expect(screen.queryByText('Zulu')).not.toBeInTheDocument();
    });
    const refreshedTable = await screen.findByRole('table', { name: 'Faixas' });
    expect(within(refreshedTable).getByText('Alfa')).toBeInTheDocument();
    expect(screen.getByText('1 selecionada(s)')).toBeInTheDocument();
    expect(within(refreshedTable).getByText('Alfa').closest('tr')).toHaveClass(
      'track-selected',
    );
    expect(engine.getSnapshot().queue.map((track) => track.id)).toEqual(['t1']);
    await waitFor(() => expect(changedEvents).toBeGreaterThan(0));
    window.removeEventListener('mlib:library-changed', changedListener);
    void table;
  });

  it('disables double submits while deleting and keeps rows/selection on API error or 404', async () => {
    const user = userEvent.setup();
    const deferred = createDeferred<Response>();
    let deleteCalls = 0;
    const { calls } = installLibraryFetch({
      onLibraryDelete: () => {
        deleteCalls += 1;
        return deferred.promise;
      },
    });
    renderApp('/library');
    const table = await screen.findByRole('table', { name: 'Faixas' });
    await user.click(screen.getByRole('button', { name: 'Selecionar página' }));
    await user.click(screen.getByRole('button', { name: 'Eliminar selecionadas (2)' }));
    const dialog = await screen.findByRole('dialog', {
      name: 'Eliminar faixas da biblioteca',
    });
    const confirm = within(dialog).getByRole('button', { name: 'Eliminar' });
    await user.click(confirm);
    await waitFor(() => {
      expect(within(dialog).getByRole('button', { name: 'A eliminar…' })).toBeDisabled();
    });
    fireEvent.click(within(dialog).getByRole('button', { name: 'A eliminar…' }));
    expect(deleteCalls).toBe(1);
    await act(async () => {
      deferred.resolve(
        jsonResponse({ error: { code: 'conflict', message: 'Conflict' } }, { status: 409 }),
      );
    });
    expect(await screen.findByRole('alert')).toHaveTextContent('Conflito com o estado atual.');
    expect(within(table).getByText('Zulu')).toBeInTheDocument();
    expect(within(table).getByText('Alfa')).toBeInTheDocument();
    expect(screen.getByText('2 selecionada(s)')).toBeInTheDocument();
    expect(screen.queryByRole('dialog', { name: 'Eliminar faixas da biblioteca' })).not.toBeInTheDocument();

    expect(calls.length).toBeGreaterThan(0);
    const { calls: notFoundCalls } = installLibraryFetch({
      onLibraryDelete: () =>
        jsonResponse({ error: { code: 'not_found', message: 'Missing' } }, { status: 404 }),
    });
    await user.click(screen.getByRole('button', { name: 'Eliminar selecionadas (2)' }));
    const notFoundDialog = await screen.findByRole('dialog', {
      name: 'Eliminar faixas da biblioteca',
    });
    await user.click(within(notFoundDialog).getByRole('button', { name: 'Eliminar' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Elemento não encontrado.');
    await waitFor(() => {
      expect(
        notFoundCalls.some(
          (call) =>
            call.method === 'GET' && call.url.startsWith('/api/library/tracks?'),
        ),
      ).toBe(true);
    });
  });

  it('deletes a single track with deleteFromTelegram false and clamps empty page offset', async () => {
    const user = userEvent.setup();
    let deleteBody: unknown = null;
    const { calls } = installLibraryFetch({
      tracks: [trackZ],
      trackTotal: 21,
      onLibraryDelete: (url, init) => {
        expect(url).toBe('/api/library/tracks');
        deleteBody = init?.body ? JSON.parse(String(init.body)) : {};
        return jsonResponse(
          summary({ libraryRemoved: 1, removedTrackIds: ['t2'] }),
        );
      },
    });
    renderApp('/library?offset=20');
    const table = await screen.findByRole('table', { name: 'Faixas' });
    await user.click(
      within(table).getByRole('button', { name: 'Eliminar da biblioteca: Zulu' }),
    );
    const dialog = await screen.findByRole('dialog', {
      name: 'Eliminar faixas da biblioteca',
    });
    expect(within(dialog).getByRole('checkbox', { name: 'Eliminar também do Telegram' })).not.toBeChecked();
    await user.click(within(dialog).getByRole('button', { name: 'Eliminar' }));
    await waitFor(() => {
      expect(deleteBody).toEqual({ trackIds: ['t2'], deleteFromTelegram: false });
    });
    await waitFor(() => {
      expect(calls.some((call) => call.url.includes('offset=0'))).toBe(true);
    });
  });

  it('supports bulk deletion from the Favorites tab', async () => {
    const user = userEvent.setup();
    let deleteBody: unknown = null;
    installLibraryFetch({
      tracks: [{ ...trackZ, liked: true }, { ...trackA, liked: true }],
      onLibraryDelete: (_url, init) => {
        deleteBody = JSON.parse(String(init?.body));
        return jsonResponse(
          summary({ libraryRemoved: 2, removedTrackIds: ['t2', 't1'] }),
        );
      },
    });
    renderApp('/library?tab=favorites');
    await screen.findByRole('table', { name: 'Faixas favoritas' });
    await user.click(screen.getByRole('button', { name: 'Selecionar página' }));
    await user.click(screen.getByRole('button', { name: 'Eliminar selecionadas (2)' }));
    const dialog = await screen.findByRole('dialog', {
      name: 'Eliminar faixas da biblioteca',
    });
    await user.click(within(dialog).getByRole('button', { name: 'Eliminar' }));
    await waitFor(() => {
      expect(deleteBody).toEqual({ trackIds: ['t2', 't1'], deleteFromTelegram: false });
    });
    expect(await screen.findByText('Ainda não tens faixas favoritas.')).toBeInTheDocument();
  });

  it('keeps row and select-all checkboxes visible without a selection mode and reveals bulk actions once selected', async () => {
    const user = userEvent.setup();
    installLibraryFetch({});
    renderApp('/library?tab=favorites');
    const table = await screen.findByRole('table', { name: 'Faixas favoritas' });
    expect(within(table).getAllByRole('checkbox')).toHaveLength(3);
    expect(screen.queryByRole('button', { name: 'Selecionar' })).not.toBeInTheDocument();
    expect(within(table).getByRole('checkbox', { name: 'Selecionar todas as faixas da página' })).toBeEnabled();
    expect(screen.queryByRole('button', { name: 'Eliminar selecionadas (1)' })).not.toBeInTheDocument();

    const row = within(table).getByRole('checkbox', { name: 'Selecionar faixa Zulu' });
    await user.click(row);
    expect(row).toBeChecked();
    expect(within(table).getByText('Zulu').closest('tr')).toHaveClass('track-selected');
    expect(screen.getByRole('button', { name: 'Eliminar selecionadas (1)' })).toBeInTheDocument();
    await user.click(row);
    expect(row).not.toBeChecked();
    expect(screen.getByText('0 selecionada(s)')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Eliminar selecionadas (1)' })).not.toBeInTheDocument();
  });

  it('renders selection and deletion strings in English', async () => {
    const user = userEvent.setup();
    window.localStorage.setItem('mlib.locale', 'en');
    installLibraryFetch({});
    renderApp('/library');
    const table = await screen.findByRole('table', { name: 'Tracks' });
    expect(screen.queryByRole('button', { name: 'Select' })).not.toBeInTheDocument();
    expect(
      within(table).getByRole('checkbox', { name: 'Select all tracks on the page' }),
    ).toBeInTheDocument();
    expect(
      within(table).getByRole('checkbox', { name: 'Select track Zulu' }),
    ).toBeInTheDocument();
    expect(screen.getByText('0 selected')).toBeInTheDocument();
    await user.click(
      within(table).getByRole('button', { name: 'Delete from library: Zulu' }),
    );
    const dialog = await screen.findByRole('dialog', { name: 'Delete tracks from library' });
    expect(within(dialog).getByRole('checkbox', { name: 'Also delete from Telegram' })).not.toBeChecked();
    expect(within(dialog).getByText(/Unchecked:/)).toBeInTheDocument();
    expect(
      within(dialog).getByText(
        'Tracks are removed from the library, favourites, playlists, albums, queue and downloaded copies.',
      ),
    ).toBeInTheDocument();
    await user.click(within(dialog).getByRole('button', { name: 'Delete' }));
    await waitFor(() => {
      expect(screen.queryByRole('dialog', { name: 'Delete tracks from library' })).not.toBeInTheDocument();
    });
  });
});
