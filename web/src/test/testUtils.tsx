import { render } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { vi } from 'vitest';
import { App } from '../App';
import { AuthProvider } from '../auth/AuthProvider';
import type { LibraryOverviewResponse, SessionResponse } from '../api/types';
import { I18nProvider } from '../i18n/I18nProvider';
import { ThemeProvider } from '../theme/ThemeProvider';
import { PwaInstallProvider } from '../pwa/PwaInstallProvider';
import { createPlayerEngine, type PlayerEngine } from '../audio/engine';
import { FakeDeckFactory } from '../audio/__tests__/fakeDecks';

export const defaultSession: SessionResponse = {
  authenticated: true,
  bootstrapRequired: false,
  account: {
    id: 'acct-1',
    username: 'ana',
    displayName: 'Ana Silva',
    role: 'listener',
    status: 'active',
    totpEnabled: true,
  },
  profile: {
    id: 'profile-1',
    name: 'Perfil principal',
    setupState: 'ready',
  },
  csrfToken: 'csrf-default-token',
  setupRequired: false,
};

export interface RenderAppOptions {
  session?: SessionResponse;
  playerEngine?: PlayerEngine;
  playerEngineFactory?: (profileId: string | null) => PlayerEngine;
}

export function renderApp(initialPath = '/', options: RenderAppOptions = {}) {
  const session = 'session' in options ? options.session : defaultSession;
  const engineFactory =
    options.playerEngineFactory ??
    ((profileId: string | null) =>
      createPlayerEngine({
        profileId,
        deckFactory: new FakeDeckFactory(),
        storage: window.localStorage,
        mediaSession: null,
      }));
  return render(
    <ThemeProvider>
      <I18nProvider>
        <PwaInstallProvider>
          <MemoryRouter initialEntries={[initialPath]}>
            <AuthProvider initialSession={session}>
              <App
                playerEngine={options.playerEngine}
                playerEngineFactory={engineFactory}
              />
            </AuthProvider>
          </MemoryRouter>
        </PwaInstallProvider>
      </I18nProvider>
    </ThemeProvider>,
  );
}

export function jsonResponse(
  payload: unknown,
  options: { status?: number; ok?: boolean; headers?: Record<string, string> } = {},
): Response {
  const status = options.status ?? 200;
  const ok = options.ok ?? (status >= 200 && status < 300);
  const headerMap = new Map(
    Object.entries(options.headers ?? {}).map(([key, value]) => [key.toLowerCase(), value]),
  );
  return {
    ok,
    status,
    headers: {
      get: (name: string) => headerMap.get(name.toLowerCase()) ?? null,
    },
    text: vi.fn(async () => JSON.stringify(payload)),
  } as unknown as Response;
}

export interface Deferred<T> {
  promise: Promise<T>;
  resolve: (value: T) => void;
  reject: (reason: unknown) => void;
}

export function createDeferred<T>(): Deferred<T> {
  let resolve!: (value: T) => void;
  let reject!: (reason: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

export interface MatchMediaController {
  matchMedia: (query: string) => MediaQueryList;
  setPrefersDark: (value: boolean) => void;
}

export function installMatchMedia(initialPrefersDark: boolean): MatchMediaController {
  let prefersDark = initialPrefersDark;
  const listeners = new Set<(event: MediaQueryListEvent) => void>();

  const matchMedia = (query: string): MediaQueryList => {
    const list = {
      get matches() {
        return query === '(prefers-color-scheme: dark)' ? prefersDark : false;
      },
      media: query,
      onchange: null,
      addEventListener: (_type: string, listener: EventListenerOrEventListenerObject) => {
        if (typeof listener === 'function') {
          listeners.add(listener as (event: MediaQueryListEvent) => void);
        }
      },
      removeEventListener: (_type: string, listener: EventListenerOrEventListenerObject) => {
        if (typeof listener === 'function') {
          listeners.delete(listener as (event: MediaQueryListEvent) => void);
        }
      },
      addListener: () => undefined,
      removeListener: () => undefined,
      dispatchEvent: () => true,
    };
    return list as unknown as MediaQueryList;
  };

  Object.defineProperty(window, 'matchMedia', {
    writable: true,
    configurable: true,
    value: vi.fn(matchMedia),
  });

  return {
    matchMedia,
    setPrefersDark(value: boolean) {
      prefersDark = value;
      listeners.forEach((listener) =>
        listener({ matches: value, media: '(prefers-color-scheme: dark)' } as MediaQueryListEvent),
      );
    },
  };
}


export const emptyOverview: LibraryOverviewResponse = {
  profile: { id: 'profile-1', name: 'Perfil principal' },
  counts: { tracks: 0, favorites: 0, playlists: 0, albums: 0, artists: 0, sources: 0 },
  recent: [],
  playlists: [],
  albums: [],
  sources: [],
};

export type ApiRouteHandler = (init?: RequestInit) => Response | Promise<Response>;

export function stubFetchRoutes(routes: Record<string, ApiRouteHandler>) {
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
