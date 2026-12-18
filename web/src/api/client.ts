import {
  ApiError,
  type AccountActionResponse,
  type AdminAccountsResponse,
  type AlbumDetailResponse,
  type AlbumListQuery,
  type AlbumResponse,
  type ArtistDetailResponse,
  type ArtistListQuery,
  type CreatePlaylistRequest,
  type DeleteLibraryTrackRequest,
  type DeleteLibraryTracksRequest,
  type LibraryOverviewResponse,
  type LibraryRemovalSummary,
  type LibrarySearchResponse,
  type LibrarySourcesResponse,
  type PlaylistDetailResponse,
  type PlaylistListQuery,
  type PlaylistOrderRequest,
  type PlaylistResponse,
  type PlaylistTracksRequest,
  type SearchQuery,
  type TrackFavoriteRequest,
  type TrackFavoriteResponse,
  type TrackListQuery,
  type TrackResponse,
  type UpdateAlbumRequest,
  type UpdatePlaylistRequest,
  type AdminCreateAccountRequest,
  type AdminCreateAccountResponse,
  type ApiErrorEnvelope,
  type BootstrapRequest,
  type BootstrapResponse,
  type CloudSyncImportRequest,
  type CloudSyncRecoveryCodeResponse,
  type CloudSyncStatus,
  type CloudSyncStatusResponse,
  type HealthResponse,
  type InviteAcceptRequest,
  type InviteAcceptResponse,
  type LoginRequest,
  type LoginResponse,
  type LogoutResponse,
  type OkResponse,
  type OnboardingChatsResponse,
  type OnboardingCloudSyncRequest,
  type OnboardingDestinationRequest,
  type OnboardingReconfigureRequest,
  type OnboardingSourcesRequest,
  type OnboardingStatusResponse,
  type Paged as PagedResponse,
  type PageQuery,
  type Playlist,
  type Album,
  type Artist,
  type Track,
  type SessionResponse,
  type TelegramCodeRequest,
  type TelegramPasswordRequest,
  type TelegramPhoneRequest,
  type VersionResponse,
} from './types';

const DEFAULT_TIMEOUT_MS = 10_000;
const DEFAULT_BASE_URL = import.meta.env.VITE_API_BASE ?? '';
const SAFE_METHODS = new Set(['GET', 'HEAD', 'OPTIONS']);

export interface ApiClientOptions {
  baseUrl?: string;
  timeoutMs?: number;
  fetchImpl?: typeof fetch;
}

export interface RequestOptions {
  method?: 'GET' | 'HEAD' | 'POST' | 'PUT' | 'PATCH' | 'DELETE';
  signal?: AbortSignal;
  body?: BodyInit | null;
  headers?: Record<string, string>;
  csrf?: boolean;
}

export interface ApiClient {
  request<T>(path: string, options?: RequestOptions): Promise<T>;
  setCsrfToken(token: string | null): void;
  getCsrfToken(): string | null;
  setUnauthorizedHandler(handler: (() => void | Promise<void>) | null): void;
  getVersion(signal?: AbortSignal): Promise<VersionResponse>;
  getHealth(signal?: AbortSignal): Promise<HealthResponse>;
  getSession(signal?: AbortSignal): Promise<SessionResponse>;
  bootstrap(body: BootstrapRequest, signal?: AbortSignal): Promise<BootstrapResponse>;
  login(body: LoginRequest, signal?: AbortSignal): Promise<LoginResponse>;
  logout(signal?: AbortSignal): Promise<LogoutResponse>;
  acceptInvite(body: InviteAcceptRequest, signal?: AbortSignal): Promise<InviteAcceptResponse>;
  getAdminAccounts(signal?: AbortSignal): Promise<AdminAccountsResponse>;
  createAdminAccount(
    body: AdminCreateAccountRequest,
    signal?: AbortSignal,
  ): Promise<AdminCreateAccountResponse>;
  disableAccount(id: string, signal?: AbortSignal): Promise<AccountActionResponse>;
  enableAccount(id: string, signal?: AbortSignal): Promise<AccountActionResponse>;
  revokeAccountSessions(id: string, signal?: AbortSignal): Promise<OkResponse>;
  getOnboardingStatus(signal?: AbortSignal): Promise<OnboardingStatusResponse>;
  startTelegram(signal?: AbortSignal): Promise<OnboardingStatusResponse>;
  submitTelegramPhone(
    body: TelegramPhoneRequest,
    signal?: AbortSignal,
  ): Promise<OnboardingStatusResponse>;
  submitTelegramCode(
    body: TelegramCodeRequest,
    signal?: AbortSignal,
  ): Promise<OnboardingStatusResponse>;
  resendTelegramCode(signal?: AbortSignal): Promise<OnboardingStatusResponse>;
  submitTelegramPassword(
    body: TelegramPasswordRequest,
    signal?: AbortSignal,
  ): Promise<OnboardingStatusResponse>;
  startTelegramQr(signal?: AbortSignal): Promise<OnboardingStatusResponse>;
  cancelTelegramQr(signal?: AbortSignal): Promise<OnboardingStatusResponse>;
  logoutTelegram(signal?: AbortSignal): Promise<OnboardingStatusResponse>;
  checkBot(signal?: AbortSignal): Promise<OnboardingStatusResponse>;
  startBot(signal?: AbortSignal): Promise<OnboardingStatusResponse>;
  setOnboardingDestination(
    body: OnboardingDestinationRequest,
    signal?: AbortSignal,
  ): Promise<OnboardingStatusResponse>;
  updateCloudSync(
    body: OnboardingCloudSyncRequest,
    signal?: AbortSignal,
  ): Promise<OnboardingStatusResponse>;
  enableOnboardingCloudSync(signal?: AbortSignal): Promise<OnboardingStatusResponse>;
  setOnboardingSources(
    body: OnboardingSourcesRequest,
    signal?: AbortSignal,
  ): Promise<OnboardingStatusResponse>;
  completeOnboarding(signal?: AbortSignal): Promise<OnboardingStatusResponse>;
  reconfigureOnboarding(
    body?: OnboardingReconfigureRequest,
    signal?: AbortSignal,
  ): Promise<OnboardingStatusResponse>;
  getOnboardingChats(
    role: 'destination' | 'source',
    query?: string,
    signal?: AbortSignal,
  ): Promise<OnboardingChatsResponse>;
  getLibraryOverview(signal?: AbortSignal): Promise<LibraryOverviewResponse>;
  getLibraryTracks(query?: TrackListQuery, signal?: AbortSignal): Promise<PagedResponse<Track>>;
  getLibraryTrack(id: string, signal?: AbortSignal): Promise<TrackResponse>;
  setTrackFavorite(
    id: string,
    body: TrackFavoriteRequest,
    signal?: AbortSignal,
  ): Promise<TrackFavoriteResponse>;
  deleteLibraryTracks(
    body: DeleteLibraryTracksRequest,
    signal?: AbortSignal,
  ): Promise<LibraryRemovalSummary>;
  deleteLibraryTrack(
    id: string,
    body?: DeleteLibraryTrackRequest,
    signal?: AbortSignal,
  ): Promise<LibraryRemovalSummary>;
  getLibraryPlaylists(
    query?: PlaylistListQuery,
    signal?: AbortSignal,
  ): Promise<PagedResponse<Playlist>>;
  createPlaylist(
    body: CreatePlaylistRequest,
    signal?: AbortSignal,
  ): Promise<PlaylistResponse>;
  getLibraryPlaylist(
    id: string,
    query?: PageQuery,
    signal?: AbortSignal,
  ): Promise<PlaylistDetailResponse>;
  updatePlaylist(
    id: string,
    body: UpdatePlaylistRequest,
    signal?: AbortSignal,
  ): Promise<PlaylistResponse>;
  deletePlaylist(id: string, signal?: AbortSignal): Promise<OkResponse>;
  addPlaylistTracks(
    id: string,
    body: PlaylistTracksRequest,
    signal?: AbortSignal,
  ): Promise<PlaylistResponse>;
  removePlaylistTracks(
    id: string,
    body: PlaylistTracksRequest,
    signal?: AbortSignal,
  ): Promise<PlaylistResponse>;
  reorderPlaylistTracks(
    id: string,
    body: PlaylistOrderRequest,
    signal?: AbortSignal,
  ): Promise<PlaylistResponse>;
  getLibraryAlbums(
    query?: AlbumListQuery,
    signal?: AbortSignal,
  ): Promise<PagedResponse<Album>>;
  getLibraryAlbum(
    id: string,
    query?: PageQuery,
    signal?: AbortSignal,
  ): Promise<AlbumDetailResponse>;
  updateAlbum(
    id: string,
    body: UpdateAlbumRequest,
    signal?: AbortSignal,
  ): Promise<AlbumResponse>;
  getLibraryArtists(
    query?: ArtistListQuery,
    signal?: AbortSignal,
  ): Promise<PagedResponse<Artist>>;
  getLibraryArtist(
    id: string,
    query?: PageQuery,
    signal?: AbortSignal,
  ): Promise<ArtistDetailResponse>;
  getLibrarySources(signal?: AbortSignal): Promise<LibrarySourcesResponse>;
  searchLibrary(
    query: SearchQuery,
    signal?: AbortSignal,
  ): Promise<LibrarySearchResponse>;
  getCloudSyncStatus(signal?: AbortSignal): Promise<CloudSyncStatus>;
  createCloudSyncRecoveryCode(signal?: AbortSignal): Promise<CloudSyncRecoveryCodeResponse>;
  importCloudSyncRecoveryCode(
    body: CloudSyncImportRequest,
    signal?: AbortSignal,
  ): Promise<CloudSyncStatusResponse>;
  enableCloudSync(signal?: AbortSignal): Promise<CloudSyncStatusResponse>;
  retryCloudSync(signal?: AbortSignal): Promise<CloudSyncStatusResponse>;
}

function normaliseBaseUrl(baseUrl: string): string {
  return baseUrl.replace(/\/+$/, '');
}

function buildUrl(baseUrl: string, path: string): string {
  if (!baseUrl) return path;
  return `${baseUrl}${path.startsWith('/') ? path : `/${path}`}`;
}

type QueryValue = string | number | boolean | undefined | null;

function withQuery(path: string, params: Array<[string, QueryValue]>): string {
  const search = new URLSearchParams();
  for (const [key, value] of params) {
    if (value === undefined || value === null) continue;
    if (typeof value === 'string' && value.length === 0) continue;
    search.set(key, String(value));
  }
  const queryString = search.toString();
  return queryString.length > 0 ? `${path}?${queryString}` : path;
}

function parseEnvelope(payload: unknown): ApiErrorEnvelope | null {
  if (typeof payload !== 'object' || payload === null || !('error' in payload)) return null;
  const error = (payload as { error: unknown }).error;
  if (typeof error === 'string') {
    return { code: error, message: error };
  }
  if (typeof error === 'object' && error !== null) {
    const record = error as Record<string, unknown>;
    const code = typeof record.code === 'string' ? record.code : 'http_error';
    const message = typeof record.message === 'string' ? record.message : 'Request failed';
    const field = typeof record.field === 'string' ? record.field : undefined;
    return field === undefined ? { code, message } : { code, message, field };
  }
  return null;
}

function parseRetryAfter(value: string | null | undefined): number | undefined {
  if (!value) return undefined;
  const trimmed = value.trim();
  if (trimmed.length === 0) return undefined;
  const seconds = Number(trimmed);
  if (Number.isFinite(seconds) && seconds >= 0) return Math.ceil(seconds);
  const timestamp = Date.parse(trimmed);
  if (!Number.isNaN(timestamp)) {
    return Math.max(0, Math.ceil((timestamp - Date.now()) / 1000));
  }
  return undefined;
}

function extractCsrfToken(payload: unknown): string | null {
  if (typeof payload !== 'object' || payload === null) return null;
  const record = payload as Record<string, unknown>;
  return typeof record.csrfToken === 'string' && record.csrfToken.length > 0
    ? record.csrfToken
    : null;
}

function isAbortError(error: unknown): boolean {
  return (
    (error instanceof DOMException && error.name === 'AbortError') ||
    (error instanceof Error && error.name === 'AbortError')
  );
}

export function createApiClient(options: ApiClientOptions = {}): ApiClient {
  const baseUrl = normaliseBaseUrl(options.baseUrl ?? DEFAULT_BASE_URL);
  const timeoutMs = options.timeoutMs ?? DEFAULT_TIMEOUT_MS;
  let csrfToken: string | null = null;
  let unauthorizedHandler: (() => void | Promise<void>) | null = null;

  const request = async <T>(path: string, requestOptions: RequestOptions = {}): Promise<T> => {
    const fetchImpl = options.fetchImpl ?? globalThis.fetch.bind(globalThis);
    const controller = new AbortController();
    let timedOut = false;

    const externalSignal = requestOptions.signal;
    const abortFromExternal = () => controller.abort();
    if (externalSignal) {
      if (externalSignal.aborted) {
        controller.abort();
      } else {
        externalSignal.addEventListener('abort', abortFromExternal, { once: true });
      }
    }

    const timer = globalThis.setTimeout(() => {
      timedOut = true;
      controller.abort();
    }, timeoutMs);

    const method = (requestOptions.method ?? 'GET').toUpperCase();
    const headers: Record<string, string> = {
      Accept: 'application/json',
      ...requestOptions.headers,
    };
    if (!SAFE_METHODS.has(method) && requestOptions.csrf !== false && csrfToken) {
      headers['X-CSRF-Token'] = csrfToken;
    }

    try {
      const response = await fetchImpl(buildUrl(baseUrl, path), {
        method,
        headers,
        credentials: 'include',
        body: requestOptions.body ?? null,
        signal: controller.signal,
      });

      const rawText = await response.text();
      let payload: unknown = null;
      if (rawText.length > 0) {
        try {
          payload = JSON.parse(rawText);
        } catch {
          if (response.ok) {
            throw new ApiError('The server returned invalid JSON.', {
              code: 'invalid_response',
              status: response.status,
            });
          }
        }
      }

      if (!response.ok) {
        const envelope = parseEnvelope(payload);
        if (response.status === 401 && path.startsWith('/api/library') && unauthorizedHandler) {
          void Promise.resolve(unauthorizedHandler()).catch(() => undefined);
        }
        const retryAfter = parseRetryAfter(response.headers?.get?.('Retry-After'));
        throw new ApiError(envelope?.message ?? `Request failed with status ${response.status}.`, {
          code: envelope?.code ?? 'http_error',
          status: response.status,
          retryAfter,
          field: envelope?.field,
        });
      }

      if (path === '/api/auth/logout') {
        csrfToken = null;
      } else {
        const nextCsrfToken = extractCsrfToken(payload);
        if (nextCsrfToken) {
          csrfToken = nextCsrfToken;
        } else if (
          path === '/api/auth/session' &&
          typeof payload === 'object' &&
          payload !== null &&
          (payload as { authenticated?: unknown }).authenticated === false
        ) {
          csrfToken = null;
        }
      }

      if (payload === null || typeof payload !== 'object') {
        throw new ApiError('The server returned an empty or invalid response.', {
          code: 'invalid_response',
          status: response.status,
        });
      }

      return payload as T;
    } catch (error) {
      if (error instanceof ApiError) throw error;
      if (timedOut) {
        throw new ApiError(`Request timed out after ${timeoutMs} ms.`, {
          code: 'timeout',
          cause: error,
        });
      }
      if (externalSignal?.aborted || (isAbortError(error) && !timedOut)) {
        throw new ApiError('The request was aborted.', { code: 'aborted', cause: error });
      }
      if (error instanceof TypeError) {
        throw new ApiError('Network request failed.', {
          code: 'network_error',
          cause: error,
        });
      }
      throw new ApiError('Unexpected API client failure.', { code: 'unknown', cause: error });
    } finally {
      globalThis.clearTimeout(timer);
      externalSignal?.removeEventListener('abort', abortFromExternal);
    }
  };

  const sendJson = <T>(
    path: string,
    method: 'POST' | 'PUT' | 'PATCH' | 'DELETE',
    body: unknown,
    requestOptions: { signal?: AbortSignal; csrf?: boolean } = {},
  ) =>
    request<T>(path, {
      method,
      body: JSON.stringify(body),
      headers: { 'Content-Type': 'application/json' },
      signal: requestOptions.signal,
      csrf: requestOptions.csrf,
    });

  return {
    request,
    setCsrfToken: (token: string | null) => {
      csrfToken = token && token.length > 0 ? token : null;
    },
    getCsrfToken: () => csrfToken,
    getVersion: (signal?: AbortSignal) => request<VersionResponse>('/api/version', { signal }),
    getHealth: (signal?: AbortSignal) => request<HealthResponse>('/healthz', { signal }),
    getSession: (signal?: AbortSignal) =>
      request<SessionResponse>('/api/auth/session', { signal }),
    bootstrap: (body: BootstrapRequest, signal?: AbortSignal) =>
      sendJson<BootstrapResponse>('/api/auth/bootstrap', 'POST', body, {
        signal,
        csrf: false,
      }),
    login: (body: LoginRequest, signal?: AbortSignal) =>
      sendJson<LoginResponse>('/api/auth/login', 'POST', body, {
        signal,
        csrf: false,
      }),
    logout: (signal?: AbortSignal) =>
      request<LogoutResponse>('/api/auth/logout', { method: 'POST', signal }),
    acceptInvite: (body: InviteAcceptRequest, signal?: AbortSignal) =>
      sendJson<InviteAcceptResponse>('/api/auth/invite/accept', 'POST', body, {
        signal,
        csrf: false,
      }),
    getAdminAccounts: (signal?: AbortSignal) =>
      request<AdminAccountsResponse>('/api/admin/accounts', { signal }),
    createAdminAccount: (body: AdminCreateAccountRequest, signal?: AbortSignal) =>
      sendJson<AdminCreateAccountResponse>('/api/admin/accounts', 'POST', body, { signal }),
    disableAccount: (id: string, signal?: AbortSignal) =>
      request<AccountActionResponse>(
        `/api/admin/accounts/${encodeURIComponent(id)}/disable`,
        { method: 'POST', signal },
      ),
    enableAccount: (id: string, signal?: AbortSignal) =>
      request<AccountActionResponse>(`/api/admin/accounts/${encodeURIComponent(id)}/enable`, {
        method: 'POST',
        signal,
      }),
    revokeAccountSessions: (id: string, signal?: AbortSignal) =>
      request<OkResponse>(`/api/admin/accounts/${encodeURIComponent(id)}/revoke-sessions`, {
        method: 'POST',
        signal,
      }),
    getOnboardingStatus: (signal?: AbortSignal) =>
      request<OnboardingStatusResponse>('/api/onboarding/status', { signal }),
    startTelegram: (signal?: AbortSignal) =>
      sendJson<OnboardingStatusResponse>('/api/onboarding/telegram/start', 'POST', {}, {
        signal,
      }),
    submitTelegramPhone: (body: TelegramPhoneRequest, signal?: AbortSignal) =>
      sendJson<OnboardingStatusResponse>('/api/onboarding/telegram/phone', 'POST', body, {
        signal,
      }),
    submitTelegramCode: (body: TelegramCodeRequest, signal?: AbortSignal) =>
      sendJson<OnboardingStatusResponse>('/api/onboarding/telegram/code', 'POST', body, {
        signal,
      }),
    resendTelegramCode: (signal?: AbortSignal) =>
      sendJson<OnboardingStatusResponse>(
        '/api/onboarding/telegram/code/resend',
        'POST',
        {},
        { signal },
      ),
    submitTelegramPassword: (body: TelegramPasswordRequest, signal?: AbortSignal) =>
      sendJson<OnboardingStatusResponse>('/api/onboarding/telegram/password', 'POST', body, {
        signal,
      }),
    startTelegramQr: (signal?: AbortSignal) =>
      sendJson<OnboardingStatusResponse>('/api/onboarding/telegram/qr', 'POST', {}, {
        signal,
      }),
    cancelTelegramQr: (signal?: AbortSignal) =>
      sendJson<OnboardingStatusResponse>('/api/onboarding/telegram/qr/cancel', 'POST', {}, {
        signal,
      }),
    logoutTelegram: (signal?: AbortSignal) =>
      sendJson<OnboardingStatusResponse>('/api/onboarding/telegram/logout', 'POST', {}, {
        signal,
      }),
    checkBot: (signal?: AbortSignal) =>
      sendJson<OnboardingStatusResponse>('/api/onboarding/bot/check', 'POST', {}, {
        signal,
      }),
    startBot: (signal?: AbortSignal) =>
      sendJson<OnboardingStatusResponse>('/api/onboarding/bot/start', 'POST', {}, {
        signal,
      }),
    setOnboardingDestination: (body: OnboardingDestinationRequest, signal?: AbortSignal) =>
      sendJson<OnboardingStatusResponse>('/api/onboarding/destination', 'POST', body, {
        signal,
      }),
    updateCloudSync: (body: OnboardingCloudSyncRequest, signal?: AbortSignal) =>
      sendJson<OnboardingStatusResponse>('/api/onboarding/cloud-sync', 'POST', body, {
        signal,
      }),
    enableOnboardingCloudSync: (signal?: AbortSignal) =>
      sendJson<OnboardingStatusResponse>('/api/onboarding/cloud-sync/enable', 'POST', {}, {
        signal,
      }),
    setOnboardingSources: (body: OnboardingSourcesRequest, signal?: AbortSignal) =>
      sendJson<OnboardingStatusResponse>('/api/onboarding/sources', 'POST', body, {
        signal,
      }),
    completeOnboarding: (signal?: AbortSignal) =>
      sendJson<OnboardingStatusResponse>('/api/onboarding/complete', 'POST', {}, {
        signal,
      }),
    reconfigureOnboarding: (
      body?: OnboardingReconfigureRequest,
      signal?: AbortSignal,
    ) =>
      sendJson<OnboardingStatusResponse>(
        '/api/onboarding/reconfigure',
        'POST',
        body ?? {},
        { signal },
      ),
    getOnboardingChats: (
      role: 'destination' | 'source',
      query?: string,
      signal?: AbortSignal,
    ) => {
      const params = new URLSearchParams({ role });
      if (query !== undefined) params.set('query', query);
      return request<OnboardingChatsResponse>(`/api/onboarding/chats?${params.toString()}`, {
        signal,
      });
    },
    setUnauthorizedHandler: (handler) => {
      unauthorizedHandler = handler;
    },
    getLibraryOverview: (signal?: AbortSignal) =>
      request<LibraryOverviewResponse>('/api/library/overview', { signal }),
    getLibraryTracks: (query: TrackListQuery = {}, signal?: AbortSignal) =>
      request<PagedResponse<Track>>(
        withQuery('/api/library/tracks', [
          ['limit', query.limit],
          ['offset', query.offset],
          ['sort', query.sort],
          ['order', query.order],
          ['q', query.q],
          ['source', query.source],
          ['favorite', query.favorite],
          ['offline', query.offline],
          ['album', query.album],
          ['artist', query.artist],
        ]),
        { signal },
      ),
    getLibraryTrack: (id: string, signal?: AbortSignal) =>
      request<TrackResponse>(`/api/library/tracks/${encodeURIComponent(id)}`, { signal }),
    setTrackFavorite: (
      id: string,
      body: TrackFavoriteRequest,
      signal?: AbortSignal,
    ) =>
      sendJson<TrackFavoriteResponse>(
        `/api/library/tracks/${encodeURIComponent(id)}/favorite`,
        'PUT',
        body,
        { signal },
      ),
    deleteLibraryTracks: (
      body: DeleteLibraryTracksRequest,
      signal?: AbortSignal,
    ) =>
      sendJson<LibraryRemovalSummary>('/api/library/tracks', 'DELETE', body, { signal }),
    deleteLibraryTrack: (
      id: string,
      body: DeleteLibraryTrackRequest = {},
      signal?: AbortSignal,
    ) =>
      sendJson<LibraryRemovalSummary>(
        `/api/library/tracks/${encodeURIComponent(id)}`,
        'DELETE',
        body,
        { signal },
      ),
    getLibraryPlaylists: (query: PlaylistListQuery = {}, signal?: AbortSignal) =>
      request<PagedResponse<Playlist>>(
        withQuery('/api/library/playlists', [
          ['limit', query.limit],
          ['offset', query.offset],
          ['sort', query.sort],
          ['order', query.order],
          ['q', query.q],
        ]),
        { signal },
      ),
    createPlaylist: (body: CreatePlaylistRequest, signal?: AbortSignal) =>
      sendJson<PlaylistResponse>('/api/library/playlists', 'POST', body, { signal }),
    getLibraryPlaylist: (id: string, query: PageQuery = {}, signal?: AbortSignal) =>
      request<PlaylistDetailResponse>(
        withQuery(`/api/library/playlists/${encodeURIComponent(id)}`, [
          ['limit', query.limit],
          ['offset', query.offset],
        ]),
        { signal },
      ),
    updatePlaylist: (id: string, body: UpdatePlaylistRequest, signal?: AbortSignal) =>
      sendJson<PlaylistResponse>(
        `/api/library/playlists/${encodeURIComponent(id)}`,
        'PATCH',
        body,
        { signal },
      ),
    deletePlaylist: (id: string, signal?: AbortSignal) =>
      request<OkResponse>(`/api/library/playlists/${encodeURIComponent(id)}`, {
        method: 'DELETE',
        signal,
      }),
    addPlaylistTracks: (id: string, body: PlaylistTracksRequest, signal?: AbortSignal) =>
      sendJson<PlaylistResponse>(
        `/api/library/playlists/${encodeURIComponent(id)}/tracks`,
        'POST',
        body,
        { signal },
      ),
    removePlaylistTracks: (id: string, body: PlaylistTracksRequest, signal?: AbortSignal) =>
      sendJson<PlaylistResponse>(
        `/api/library/playlists/${encodeURIComponent(id)}/tracks`,
        'DELETE',
        body,
        { signal },
      ),
    reorderPlaylistTracks: (id: string, body: PlaylistOrderRequest, signal?: AbortSignal) =>
      sendJson<PlaylistResponse>(
        `/api/library/playlists/${encodeURIComponent(id)}/order`,
        'PUT',
        body,
        { signal },
      ),
    getLibraryAlbums: (query: AlbumListQuery = {}, signal?: AbortSignal) =>
      request<PagedResponse<Album>>(
        withQuery('/api/library/albums', [
          ['limit', query.limit],
          ['offset', query.offset],
          ['sort', query.sort],
          ['order', query.order],
          ['q', query.q],
        ]),
        { signal },
      ),
    getLibraryAlbum: (id: string, query: PageQuery = {}, signal?: AbortSignal) =>
      request<AlbumDetailResponse>(
        withQuery(`/api/library/albums/${encodeURIComponent(id)}`, [
          ['limit', query.limit],
          ['offset', query.offset],
        ]),
        { signal },
      ),
    updateAlbum: (id: string, body: UpdateAlbumRequest, signal?: AbortSignal) =>
      sendJson<AlbumResponse>(`/api/library/albums/${encodeURIComponent(id)}`, 'PATCH', body, {
        signal,
      }),
    getLibraryArtists: (query: ArtistListQuery = {}, signal?: AbortSignal) =>
      request<PagedResponse<Artist>>(
        withQuery('/api/library/artists', [
          ['limit', query.limit],
          ['offset', query.offset],
          ['sort', query.sort],
          ['order', query.order],
          ['q', query.q],
        ]),
        { signal },
      ),
    getLibraryArtist: (id: string, query: PageQuery = {}, signal?: AbortSignal) =>
      request<ArtistDetailResponse>(
        withQuery(`/api/library/artists/${encodeURIComponent(id)}`, [
          ['limit', query.limit],
          ['offset', query.offset],
        ]),
        { signal },
      ),
    getLibrarySources: (signal?: AbortSignal) =>
      request<LibrarySourcesResponse>('/api/library/sources', { signal }),
    searchLibrary: (query: SearchQuery, signal?: AbortSignal) =>
      request<LibrarySearchResponse>(
        withQuery('/api/library/search', [
          ['q', query.q],
          ['limit', query.limit],
        ]),
        { signal },
      ),
    getCloudSyncStatus: (signal?: AbortSignal) =>
      request<CloudSyncStatus>('/api/library/cloud-sync/status', { signal }),
    createCloudSyncRecoveryCode: (signal?: AbortSignal) =>
      sendJson<CloudSyncRecoveryCodeResponse>(
        '/api/library/cloud-sync/recovery-code',
        'POST',
        {},
        { signal },
      ),
    importCloudSyncRecoveryCode: (body: CloudSyncImportRequest, signal?: AbortSignal) =>
      sendJson<CloudSyncStatusResponse>(
        '/api/library/cloud-sync/import',
        'POST',
        body,
        { signal },
      ),
    enableCloudSync: (signal?: AbortSignal) =>
      sendJson<CloudSyncStatusResponse>(
        '/api/library/cloud-sync/enable',
        'POST',
        {},
        { signal },
      ),
    retryCloudSync: (signal?: AbortSignal) =>
      sendJson<CloudSyncStatusResponse>(
        '/api/library/cloud-sync/retry',
        'POST',
        {},
        { signal },
      ),
  };
}

export const apiClient = createApiClient();
