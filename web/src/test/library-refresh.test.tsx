import { act, screen, waitFor } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { LIBRARY_CHANGED_EVENT } from '../utils/library';
import { emptyOverview, jsonResponse, renderApp, stubFetchRoutes } from './testUtils';

const playlistTrack = {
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

describe('library change refresh event', () => {
  it('reloads a mounted Home query and removes its listener on unmount', async () => {
    let overviewCalls = 0;
    stubFetchRoutes({
      'GET /api/library/overview': () => {
        overviewCalls += 1;
        return jsonResponse(emptyOverview);
      },
    });
    const view = renderApp('/');
    expect(
      await screen.findByRole('heading', { level: 1, name: 'A tua biblioteca' }),
    ).toBeInTheDocument();
    await waitFor(() => expect(overviewCalls).toBe(1));

    act(() => {
      window.dispatchEvent(new Event(LIBRARY_CHANGED_EVENT));
    });
    await waitFor(() => expect(overviewCalls).toBe(2));

    view.unmount();
    act(() => {
      window.dispatchEvent(new Event(LIBRARY_CHANGED_EVENT));
    });
    expect(overviewCalls).toBe(2);
  });

  it('reloads a mounted Library query when the event fires', async () => {
    let trackCalls = 0;
    let sourceCalls = 0;
    const fetchMock = stubFetchRoutes({
      'GET /api/library/tracks?limit=20&offset=0&sort=date&order=desc': () => {
        trackCalls += 1;
        return jsonResponse({ items: [], total: 0, limit: 20, offset: 0, nextCursor: null });
      },
      'GET /api/library/sources': () => {
        sourceCalls += 1;
        return jsonResponse({ items: [], total: 0 });
      },
    });
    renderApp('/library');
    expect(
      await screen.findByRole('heading', { level: 1, name: 'Biblioteca' }),
    ).toBeInTheDocument();
    await waitFor(() => expect(trackCalls).toBe(1));
    const initialCalls = fetchMock.mock.calls.length;

    act(() => {
      window.dispatchEvent(new Event('mlib:library-changed'));
    });
    await waitFor(() => expect(trackCalls).toBe(2));
    expect(sourceCalls).toBeGreaterThanOrEqual(1);
    expect(fetchMock.mock.calls.length).toBeGreaterThan(initialCalls);
  });

  it('reloads a mounted Playlist detail query when the event fires', async () => {
    let detailCalls = 0;
    stubFetchRoutes({
      'GET /api/library/playlists/p1?limit=20&offset=0': () => {
        detailCalls += 1;
        return jsonResponse({
          playlist: {
            id: 'p1',
            name: 'Playlist Um',
            description: 'Descrição',
            artworkUrl: null,
            mixEnabled: false,
            trackCount: 1,
            createdAt: '2026-01-01T10:00:00Z',
            updatedAt: '2026-01-02T10:00:00Z',
          },
          tracks: {
            items: [playlistTrack],
            total: 1,
            limit: 20,
            offset: 0,
            nextCursor: null,
          },
        });
      },
      'GET /api/library/sources': () => jsonResponse({ items: [], total: 0 }),
    });
    renderApp('/library/playlists/p1');
    expect(
      await screen.findByRole('heading', { level: 1, name: 'Playlist Um' }),
    ).toBeInTheDocument();
    await waitFor(() => expect(detailCalls).toBe(1));

    act(() => {
      window.dispatchEvent(new Event(LIBRARY_CHANGED_EVENT));
    });
    await waitFor(() => expect(detailCalls).toBe(2));
  });
});
