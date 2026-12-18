import { describe, expect, it, vi } from 'vitest';
import { createApiClient } from '../api/client';
import { ApiError } from '../api/types';
import { libraryErrorKey, removalReasonKey } from '../utils/library';
import { jsonResponse } from './testUtils';

describe('library API client contract', () => {
  it('builds encoded query strings for every list endpoint and omits empty values', async () => {
    const calls: Array<{ url: string; init?: RequestInit }> = [];
    const fetchImpl = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input);
      calls.push({ url, init });
      if (url === '/api/library/tracks' || url.startsWith('/api/library/tracks?')) {
        return jsonResponse({ items: [], total: 0, limit: 20, offset: 0, nextCursor: null });
      }
      if (url === '/api/library/playlists' || url.startsWith('/api/library/playlists?')) {
        return jsonResponse({ items: [], total: 0, limit: 10, offset: 5, nextCursor: null });
      }
      if (url.startsWith('/api/library/albums?')) {
        return jsonResponse({ items: [], total: 0, limit: 10, offset: 0, nextCursor: null });
      }
      if (url.startsWith('/api/library/artists?')) {
        return jsonResponse({ items: [], total: 0, limit: 10, offset: 0, nextCursor: null });
      }
      if (url.startsWith('/api/library/search?')) {
        return jsonResponse({
          query: 'fado',
          tracks: { items: [], total: 0 },
          albums: { items: [], total: 0 },
          artists: { items: [], total: 0 },
          playlists: { items: [], total: 0 },
        });
      }
      if (url === '/api/library/overview') {
        return jsonResponse({
          profile: { id: 'p', name: 'Perfil' },
          counts: { tracks: 0, favorites: 0, playlists: 0, albums: 0, artists: 0, sources: 0 },
          recent: [],
          playlists: [],
          albums: [],
          sources: [],
        });
      }
      if (url === '/api/library/sources') return jsonResponse({ items: [], total: 0 });
      if (url === '/api/library/tracks/track%201') return jsonResponse({ track: {} });
      if (url.startsWith('/api/library/playlists/p%201?')) {
        return jsonResponse({
          playlist: { id: 'p 1' },
          tracks: { items: [], total: 0, limit: 5, offset: 0, nextCursor: null },
        });
      }
      if (url.startsWith('/api/library/albums/a%201?')) {
        return jsonResponse({
          album: { id: 'a 1' },
          tracks: { items: [], total: 0, limit: 5, offset: 0, nextCursor: null },
        });
      }
      if (url.startsWith('/api/library/artists/ar%201?')) {
        return jsonResponse({
          artist: { id: 'ar 1' },
          albums: [],
          tracks: { items: [], total: 0, limit: 5, offset: 0, nextCursor: null },
        });
      }
      throw new Error(`Unexpected URL ${url}`);
    });
    const client = createApiClient({ fetchImpl: fetchImpl as unknown as typeof fetch });

    await client.getLibraryOverview();
    await client.getLibraryTracks({
      limit: 20,
      offset: 40,
      sort: 'artist',
      order: 'asc',
      q: 'fado & blues',
      source: 'src 1',
      favorite: true,
      offline: false,
      album: 'alb',
      artist: 'art',
    });
    await client.getLibraryTracks({ q: '', source: undefined });
    await client.getLibraryPlaylists({ limit: 10, offset: 5, sort: 'updated', order: 'desc', q: 'mix' });
    await client.getLibraryPlaylists();
    await client.getLibraryAlbums({ limit: 10, offset: 0, sort: 'year', order: 'desc', q: 'album' });
    await client.getLibraryArtists({ limit: 10, offset: 0, sort: 'tracks', order: 'desc', q: 'ana' });
    await client.searchLibrary({ q: 'fado', limit: 12 });
    await client.getLibrarySources();
    await client.getLibraryTrack('track 1');
    await client.getLibraryPlaylist('p 1', { limit: 5, offset: 0 });
    await client.getLibraryAlbum('a 1', { limit: 5, offset: 0 });
    await client.getLibraryArtist('ar 1', { limit: 5, offset: 0 });

    expect(calls.map((call) => call.url)).toEqual([
      '/api/library/overview',
      '/api/library/tracks?limit=20&offset=40&sort=artist&order=asc&q=fado+%26+blues&source=src+1&favorite=true&offline=false&album=alb&artist=art',
      '/api/library/tracks',
      '/api/library/playlists?limit=10&offset=5&sort=updated&order=desc&q=mix',
      '/api/library/playlists',
      '/api/library/albums?limit=10&offset=0&sort=year&order=desc&q=album',
      '/api/library/artists?limit=10&offset=0&sort=tracks&order=desc&q=ana',
      '/api/library/search?q=fado&limit=12',
      '/api/library/sources',
      '/api/library/tracks/track%201',
      '/api/library/playlists/p%201?limit=5&offset=0',
      '/api/library/albums/a%201?limit=5&offset=0',
      '/api/library/artists/ar%201?limit=5&offset=0',
    ]);
    expect(calls[1]?.init?.credentials).toBe('include');
    expect((calls[1]?.init?.headers as Record<string, string>)['X-CSRF-Token']).toBeUndefined();
  });

  it('uses CSRF-protected JSON writes for favorites, playlists and albums', async () => {
    const calls: Array<{ url: string; method: string; body: unknown; headers: Record<string, string> }> = [];
    const fetchImpl = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input);
      const method = (init?.method ?? 'GET').toUpperCase();
      calls.push({
        url,
        method,
        body: init?.body ? JSON.parse(String(init.body)) : null,
        headers: init?.headers as Record<string, string>,
      });
      if (url.endsWith('/favorite')) return jsonResponse({ trackId: 't1', liked: true });
      if (url === '/api/library/playlists' && method === 'POST') {
        return jsonResponse({ playlist: { id: 'p1' } }, { status: 201 });
      }
      if (url === '/api/library/playlists/p1' && method === 'PATCH') {
        return jsonResponse({ playlist: { id: 'p1' } });
      }
      if (url === '/api/library/playlists/p1' && method === 'DELETE') return jsonResponse({ ok: true });
      if (url === '/api/library/playlists/p1/tracks' && method === 'POST') {
        return jsonResponse({ playlist: { id: 'p1' } });
      }
      if (url === '/api/library/playlists/p1/tracks' && method === 'DELETE') {
        return jsonResponse({ playlist: { id: 'p1' } });
      }
      if (url === '/api/library/playlists/p1/order' && method === 'PUT') {
        return jsonResponse({ playlist: { id: 'p1' } });
      }
      if (url === '/api/library/albums/a1' && method === 'PATCH') {
        return jsonResponse({ album: { id: 'a1' } });
      }
      throw new Error(`Unexpected ${method} ${url}`);
    });
    const client = createApiClient({ fetchImpl: fetchImpl as unknown as typeof fetch });
    client.setCsrfToken('csrf-library');

    await client.setTrackFavorite('t1', { liked: true });
    await client.createPlaylist({
      name: 'Mix',
      description: 'Desc',
      coverUrl: 'https://example.com/cover.jpg',
      mixEnabled: true,
      trackIds: ['t1', 't2'],
    });
    await client.updatePlaylist('p1', { name: 'Novo', coverUrl: '' });
    await client.deletePlaylist('p1');
    await client.addPlaylistTracks('p1', { trackIds: ['t1'] });
    await client.removePlaylistTracks('p1', { trackIds: ['t1'] });
    await client.reorderPlaylistTracks('p1', { trackIds: ['t2', 't1'] });
    await client.updateAlbum('a1', { title: 'Título', coverUrl: '' });

    const expected: Array<[string, string, unknown]> = [
      ['/api/library/tracks/t1/favorite', 'PUT', { liked: true }],
      ['/api/library/playlists', 'POST', {
        name: 'Mix',
        description: 'Desc',
        coverUrl: 'https://example.com/cover.jpg',
        mixEnabled: true,
        trackIds: ['t1', 't2'],
      }],
      ['/api/library/playlists/p1', 'PATCH', { name: 'Novo', coverUrl: '' }],
      ['/api/library/playlists/p1', 'DELETE', null],
      ['/api/library/playlists/p1/tracks', 'POST', { trackIds: ['t1'] }],
      ['/api/library/playlists/p1/tracks', 'DELETE', { trackIds: ['t1'] }],
      ['/api/library/playlists/p1/order', 'PUT', { trackIds: ['t2', 't1'] }],
      ['/api/library/albums/a1', 'PATCH', { title: 'Título', coverUrl: '' }],
    ];
    expect(calls).toHaveLength(expected.length);
    expected.forEach(([url, method, body], index) => {
      const call = calls[index];
      expect(call?.url).toBe(url);
      expect(call?.method).toBe(method);
      expect(call?.body).toEqual(body);
      expect(call?.headers['X-CSRF-Token']).toBe('csrf-library');
      if (body !== null) expect(call?.headers['Content-Type']).toBe('application/json');
    });
  });

  it('sends CSRF-protected DELETE requests with JSON bodies for library track removal', async () => {
    const calls: Array<{ url: string; method: string; body: unknown; headers: Record<string, string> }> = [];
    const summary = {
      libraryRemoved: 2,
      importedDeleted: 0,
      copiesRemoved: 0,
      streamOnlyRemoved: 2,
      telegramMessagesDeleted: 1,
      profileAudioRemoved: 0,
      removedTrackIds: ['t1', 't2'],
      failed: [],
      skipped: [],
    };
    const fetchImpl = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const headers = init?.headers as Record<string, string>;
      calls.push({
        url: String(input),
        method: String(init?.method),
        body: init?.body ? JSON.parse(String(init.body)) : null,
        headers,
      });
      return jsonResponse(summary);
    });
    const client = createApiClient({ fetchImpl: fetchImpl as unknown as typeof fetch });
    client.setCsrfToken('csrf-library');

    const bulk = await client.deleteLibraryTracks({
      trackIds: ['t1', 't2'],
      deleteFromTelegram: true,
    });
    expect(bulk).toEqual(summary);
    const single = await client.deleteLibraryTrack('track/1', { deleteFromTelegram: false });
    expect(single).toEqual(summary);
    await client.deleteLibraryTrack('track 2');

    expect(calls).toEqual([
      {
        url: '/api/library/tracks',
        method: 'DELETE',
        body: { trackIds: ['t1', 't2'], deleteFromTelegram: true },
        headers: expect.objectContaining({
          'Content-Type': 'application/json',
          'X-CSRF-Token': 'csrf-library',
        }),
      },
      {
        url: '/api/library/tracks/track%2F1',
        method: 'DELETE',
        body: { deleteFromTelegram: false },
        headers: expect.objectContaining({
          'Content-Type': 'application/json',
          'X-CSRF-Token': 'csrf-library',
        }),
      },
      {
        url: '/api/library/tracks/track%202',
        method: 'DELETE',
        body: {},
        headers: expect.objectContaining({
          'Content-Type': 'application/json',
          'X-CSRF-Token': 'csrf-library',
        }),
      },
    ]);
  });

  it('maps removal failure reasons to translation keys', () => {
    expect(removalReasonKey('telegram_permission')).toBe(
      'library.removal.reason.telegramPermission',
    );
    expect(removalReasonKey('telegram_flood')).toBe('library.removal.reason.telegramFlood');
    expect(removalReasonKey('telegram_offline')).toBe('library.removal.reason.telegramOffline');
    expect(removalReasonKey('telegram_other')).toBe('library.removal.reason.telegramOther');
    expect(removalReasonKey('permission')).toBe('library.removal.reason.permission');
    expect(removalReasonKey('profile_not_owner')).toBe(
      'library.removal.reason.profileNotOwner',
    );
    expect(removalReasonKey('stream_only')).toBe('library.removal.reason.streamOnly');
    expect(removalReasonKey('path_outside_imports')).toBe(
      'library.removal.reason.pathOutsideImports',
    );
    expect(removalReasonKey('audio_delete_failed')).toBe(
      'library.removal.reason.audioDeleteFailed',
    );
    expect(removalReasonKey('file_delete_failed')).toBe(
      'library.removal.reason.fileDeleteFailed',
    );
    expect(removalReasonKey('unknown_new_reason')).toBe('library.removal.reason.other');
  });

  it('maps server error envelopes and statuses to PT/EN error keys', async () => {
    const cases: Array<[number, string, string]> = [
      [404, 'not_found', 'library.error.notFound'],
      [403, 'forbidden', 'library.error.forbidden'],
      [400, 'invalid_cover', 'library.error.badRequest'],
      [409, 'conflict', 'library.error.conflict'],
      [429, 'rate_limited', 'library.error.rateLimited'],
      [500, 'boom', 'library.error.generic'],
    ];
    for (const [status, code, expectedKey] of cases) {
      const fetchImpl = vi.fn(async () =>
        jsonResponse({ error: { code, message: `${code} message`, field: 'name' } }, { status }),
      );
      const client = createApiClient({ fetchImpl: fetchImpl as unknown as typeof fetch });
      const error = await client.getLibraryOverview().catch((reason: unknown) => reason);
      expect(error).toBeInstanceOf(ApiError);
      expect(error).toMatchObject({ code, status, field: 'name' });
      expect(libraryErrorKey(error as ApiError)).toBe(expectedKey);
    }
    const network = new ApiError('Network request failed.', { code: 'network_error' });
    expect(libraryErrorKey(network)).toBe('library.error.network');
    const timeout = new ApiError('Timed out', { code: 'timeout' });
    expect(libraryErrorKey(timeout)).toBe('library.error.timeout');
  });

  it('aborts library requests and invokes the unauthorized handler only for library 401s', async () => {
    const handler = vi.fn(async () => undefined);
    let invoked = false;
    const fetchImpl = vi.fn(async (_input: RequestInfo | URL, init?: RequestInit) => {
      if (!invoked) {
        invoked = true;
        return jsonResponse(
          { error: { code: 'unauthenticated', message: 'Session expired' } },
          { status: 401 },
        );
      }
      return new Promise<Response>((_resolve, reject) => {
        init?.signal?.addEventListener('abort', () => {
          reject(new DOMException('Aborted', 'AbortError'));
        });
      });
    });
    const client = createApiClient({ fetchImpl: fetchImpl as unknown as typeof fetch });
    client.setUnauthorizedHandler(handler);

    await expect(client.getLibraryOverview()).rejects.toMatchObject({
      code: 'unauthenticated',
      status: 401,
    });
    expect(handler).toHaveBeenCalledTimes(1);

    const controller = new AbortController();
    const pending = client.getLibraryTracks({ limit: 5 }, controller.signal).catch(
      (reason: unknown) => reason,
    );
    controller.abort();
    await expect(pending).resolves.toMatchObject({ code: 'aborted' });
  });
});
