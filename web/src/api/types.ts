export interface ServerErrorEnvelope {
  error: {
    code: string;
    message: string;
    field?: string;
  };
}

export interface VersionResponse {
  version: string;
  format: number;
  capabilities?: string[];
}

export interface HealthResponse {
  status: string;
}

export interface ApiErrorEnvelope {
  code: string;
  message: string;
  field?: string;
}

export type ApiErrorCode =
  | 'http_error'
  | 'network_error'
  | 'timeout'
  | 'aborted'
  | 'invalid_response'
  | 'unknown';

export class ApiError extends Error {
  readonly code: ApiErrorCode | string;
  readonly status: number | undefined;
  readonly retryAfter: number | undefined;
  readonly field: string | undefined;

  constructor(
    message: string,
    options: {
      code: ApiErrorCode | string;
      status?: number;
      retryAfter?: number;
      field?: string;
      cause?: unknown;
    },
  ) {
    super(message, options.cause === undefined ? undefined : { cause: options.cause });
    this.name = 'ApiError';
    this.code = options.code;
    this.status = options.status;
    this.retryAfter = options.retryAfter;
    this.field = options.field;
  }
}

export function isApiError(error: unknown): error is ApiError {
  return error instanceof ApiError;
}

export type AccountRole = 'admin' | 'listener';
export type AccountStatus = 'active' | 'invited' | 'disabled' | string;
export type SetupState =
  | 'pending_telegram'
  | 'pending_destination'
  | 'pending_sources'
  | 'ready'
  | string;

export interface Account {
  id: string;
  username: string;
  displayName: string;
  role: AccountRole | string;
  status: AccountStatus;
  totpEnabled?: boolean;
}

export interface Profile {
  id: string;
  name: string;
  setupState?: SetupState;
}

export interface AuthenticatedProfile extends Profile {
  setupState: SetupState;
}

export interface AnonymousSessionResponse {
  authenticated: false;
  bootstrapRequired: boolean;
}

export interface AuthenticatedSessionResponse {
  authenticated: true;
  bootstrapRequired: false;
  account: Account;
  profile: AuthenticatedProfile;
  csrfToken: string;
  setupRequired: boolean;
}

export type SessionResponse = AnonymousSessionResponse | AuthenticatedSessionResponse;

export interface AuthPayload {
  account: Account;
  profile: AuthenticatedProfile;
  csrfToken: string;
  setupRequired: boolean;
}

export interface BootstrapRequest {
  token: string;
  username: string;
  displayName: string;
  password: string;
}

export interface TotpEnrollment {
  secret: string;
  otpauthUri: string;
}

export interface BootstrapResponse extends AuthPayload {
  totp: TotpEnrollment;
}

export interface LoginRequest {
  username: string;
  password: string;
  totp?: string;
}

export type LoginResponse = AuthPayload;

export interface LogoutResponse {
  ok: true;
}

export interface InviteAcceptRequest {
  token: string;
  password: string;
  displayName?: string;
}

export type InviteAcceptResponse = AuthPayload;

export interface AdminAccountListItem extends Account {
  setupState: SetupState;
  profileId: string;
  createdAt: string;
  lastLoginAt: string | null;
  inviteExpiresAt: string | null;
}

export interface AdminAccountsResponse {
  accounts: AdminAccountListItem[];
}

export interface AdminCreateAccountRequest {
  username: string;
  displayName: string;
  role?: AccountRole;
}

export interface InviteInfo {
  token: string;
  expiresAt: string;
  acceptPath: string;
}

export interface AdminCreateAccountResponse {
  account: Account &
    Partial<
      Pick<
        AdminAccountListItem,
        'setupState' | 'profileId' | 'createdAt' | 'lastLoginAt' | 'inviteExpiresAt'
      >
    >;
  invite: InviteInfo;
}

export interface AccountActionResponse {
  account: Account &
    Partial<
      Pick<
        AdminAccountListItem,
        'setupState' | 'profileId' | 'createdAt' | 'lastLoginAt' | 'inviteExpiresAt'
      >
    >;
}

export interface OkResponse {
  ok: true;
}

export type OnboardingState =
  | 'pending_telegram'
  | 'pending_destination'
  | 'pending_sources'
  | 'ready'
  | string;

export type TelegramOnboardingStatus =
  | 'closed'
  | 'waiting_phone'
  | 'waiting_code'
  | 'waiting_password'
  | 'waiting_qr'
  | 'ready'
  | 'error';

export interface TelegramQrLink {
  link: string;
}

export interface TelegramOnboardingState {
  status: TelegramOnboardingStatus;
  phoneMasked?: string | null;
  codeLength?: number | null;
  resendSeconds?: number | null;
  qr?: TelegramQrLink | null;
  error?: string | null;
}

export type BotOnboardingStatus =
  | 'unknown'
  | 'checking'
  | 'present'
  | 'not_started'
  | 'start_requested'
  | 'error';

export interface BotOnboardingState {
  username: string;
  status: BotOnboardingStatus;
}

export interface OnboardingDestination {
  id: string;
  title: string;
  canPost: boolean;
}

export interface OnboardingSource {
  id: string;
  title: string;
  selected: boolean;
}

export type CloudSyncPhase =
  | 'offline'
  | 'key_required'
  | 'syncing'
  | 'ready'
  | 'error'
  | 'disabled';

export interface CloudSyncState {
  available: boolean;
  state: 'none' | 'available' | 'restored' | 'enabled' | 'error';
  message?: string | null;
  enabled?: boolean;
  keyConfigured?: boolean;
  phase?: CloudSyncPhase;
  lastSync?: number | null;
  pending?: number;
  error?: string | null;
  restoreOnly?: boolean;
}

export interface CloudSyncStatus {
  available: boolean;
  enabled: boolean;
  keyConfigured: boolean;
  phase: CloudSyncPhase;
  lastSync: number | null;
  pending: number;
  error: string | null;
  restoreOnly: boolean;
  active: boolean;
}

export interface CloudSyncStatusResponse {
  status: CloudSyncStatus;
}

export type CloudSyncRecoveryCodeRequest = Record<string, never>;

export interface CloudSyncRecoveryCodeResponse {
  recoveryCode: string;
  status: CloudSyncStatus;
}

export interface CloudSyncImportRequest {
  recoveryCode: string;
}

export type CloudSyncEnableRequest = Record<string, never>;

export type CloudSyncRetryRequest = Record<string, never>;

export type OnboardingCloudSyncEnableRequest = Record<string, never>;

export type CloudSyncCreateRecoveryCodeRequest = CloudSyncRecoveryCodeRequest;
export type CloudSyncCreateRecoveryCodeResponse = CloudSyncRecoveryCodeResponse;
export type CloudSyncImportResponse = CloudSyncStatusResponse;
export type CloudSyncEnableResponse = CloudSyncStatusResponse;
export type CloudSyncRetryResponse = CloudSyncStatusResponse;

export type IndexingStatus = 'idle' | 'running' | 'done' | 'error';

export interface IndexingState {
  active: boolean;
  state: IndexingStatus;
  processed: number;
  total: number;
  currentTitle: string | null;
  message: string | null;
}

export interface OnboardingStatusResponse {
  profile: { id: string; name: string };
  state: OnboardingState;
  telegramLinked: boolean;
  telegram?: TelegramOnboardingState | null;
  bot?: BotOnboardingState | null;
  destinationConfigured: boolean;
  destination?: OnboardingDestination | null;
  sources?: OnboardingSource[] | null;
  cloudsync?: CloudSyncState | null;
  indexing?: Partial<IndexingState> | null;
  canComplete?: boolean;
}

export interface OnboardingChatsQuery {
  role: 'destination' | 'source';
  query?: string;
}

export interface OnboardingChat {
  id: string;
  title: string;
  type: string;
  canPost?: boolean | null;
  isMember?: boolean | null;
  isOwnerOrAdmin?: boolean | null;
  selected?: boolean;
}

export interface OnboardingChatsResponse {
  items: OnboardingChat[];
}

export interface TelegramPhoneRequest {
  phone: string;
}

export interface TelegramCodeRequest {
  code: string;
}

export interface TelegramPasswordRequest {
  password: string;
}

export interface OnboardingDestinationRequest {
  chatId: string;
}

export interface OnboardingReconfigureRequest {
  target?: 'destination' | 'sources';
}

export interface OnboardingCloudSyncRequest {
  mode: 'skip' | 'restore';
  recoveryCode?: string;
}

export interface OnboardingSourcesRequest {
  sourceIds: string[];
}

export interface Paged<T> {
  items: T[];
  total: number;
  limit: number;
  offset: number;
  nextCursor: string | null;
}

export interface Track {
  id: string;
  title: string;
  artist: string;
  album: string;
  duration: number;
  size: number;
  source: string;
  sourceId: string | null;
  liked: boolean;
  local: boolean;
  offline: boolean;
  available: boolean;
  year: string;
  genre: string;
  artworkUrl: string | null;
}

export interface Playlist {
  id: string;
  name: string;
  description: string;
  artworkUrl: string | null;
  mixEnabled: boolean;
  trackCount: number;
  createdAt: string;
  updatedAt: string;
}

export interface Album {
  id: string;
  title: string;
  artist: string;
  year: string;
  genre: string;
  artworkUrl: string | null;
  autoDetected: boolean;
  trackCount: number;
  createdAt: string;
  updatedAt: string;
}

export interface Artist {
  id: string;
  name: string;
  trackCount: number;
  albumCount: number;
  artworkUrl: string | null;
}

export interface LibrarySource {
  id: string;
  title: string;
  kind: 'profile' | 'chat';
  profile: boolean;
  trackCount: number;
  indexed: boolean;
  fullyIndexed: boolean;
}

export type Source = LibrarySource;

export interface LibraryOverviewResponse {
  profile: { id: string; name: string };
  counts: {
    tracks: number;
    favorites: number;
    playlists: number;
    albums: number;
    artists: number;
    sources: number;
  };
  recent: Track[];
  playlists: Playlist[];
  albums: Album[];
  sources: LibrarySource[];
}

export type TrackSort =
  | 'date'
  | 'title'
  | 'artist'
  | 'album'
  | 'duration'
  | 'year'
  | 'source';
export type PlaylistSort = 'title' | 'created' | 'updated' | 'tracks';
export type AlbumSort = 'artist' | 'title' | 'year' | 'date' | 'created' | 'tracks';
export type ArtistSort = 'name' | 'tracks' | 'albums';
export type SortOrder = 'asc' | 'desc';

export interface PageQuery {
  limit?: number;
  offset?: number;
}

export interface TrackListQuery extends PageQuery {
  sort?: TrackSort;
  order?: SortOrder;
  q?: string;
  source?: string;
  favorite?: boolean;
  offline?: boolean;
  album?: string;
  artist?: string;
}

export interface PlaylistListQuery extends PageQuery {
  sort?: PlaylistSort;
  order?: SortOrder;
  q?: string;
}

export interface AlbumListQuery extends PageQuery {
  sort?: AlbumSort;
  order?: SortOrder;
  q?: string;
}

export interface ArtistListQuery extends PageQuery {
  sort?: ArtistSort;
  order?: SortOrder;
  q?: string;
}

export interface SearchQuery {
  q: string;
  limit?: number;
}

export interface TrackResponse {
  track: Track;
}

export type TrackDetailResponse = TrackResponse;

export interface TrackFavoriteRequest {
  liked: boolean;
}

export interface TrackFavoriteResponse {
  trackId: string;
  liked: boolean;
}

export type FavoriteResponse = TrackFavoriteResponse;

export interface DeleteLibraryTracksRequest {
  trackIds: string[];
  deleteFromTelegram?: boolean;
}

export interface DeleteLibraryTrackRequest {
  deleteFromTelegram?: boolean;
}

export interface LibraryRemovalEntry {
  trackIds: string[];
  titles?: string[];
  reason: string;
  message?: string;
}

export type LibraryRemovalFailure = LibraryRemovalEntry;
export type LibraryRemovalSkip = LibraryRemovalEntry;

export interface LibraryRemovalSummary {
  libraryRemoved: number;
  importedDeleted: number;
  copiesRemoved: number;
  streamOnlyRemoved: number;
  telegramMessagesDeleted: number;
  profileAudioRemoved: number;
  removedTrackIds: string[];
  failed: LibraryRemovalFailure[];
  skipped: LibraryRemovalSkip[];
}

export type DeleteLibraryTracksResponse = LibraryRemovalSummary;
export type LibraryRemovalRequest = DeleteLibraryTracksRequest;

export interface CreatePlaylistRequest {
  name: string;
  description?: string;
  coverUrl?: string;
  mixEnabled?: boolean;
  trackIds?: string[];
}

export interface UpdatePlaylistRequest {
  name?: string;
  description?: string;
  coverUrl?: string;
  mixEnabled?: boolean;
}

export interface PlaylistResponse {
  playlist: Playlist;
}

export interface PlaylistDetailResponse {
  playlist: Playlist;
  tracks: Paged<Track>;
}

export interface PlaylistTracksRequest {
  trackIds: string[];
}

export interface PlaylistOrderRequest {
  trackIds: string[];
}

export interface AlbumResponse {
  album: Album;
}

export interface AlbumDetailResponse {
  album: Album;
  tracks: Paged<Track>;
}

export interface UpdateAlbumRequest {
  title?: string;
  artist?: string;
  year?: string;
  genre?: string;
  coverUrl?: string;
}

export interface ArtistDetailResponse {
  artist: Artist;
  albums: Album[];
  tracks: Paged<Track>;
}

export interface LibrarySourcesResponse {
  items: LibrarySource[];
  total: number;
}

export interface SearchGroup<T> {
  items: T[];
  total: number;
}

export interface LibrarySearchResponse {
  query: string;
  tracks: SearchGroup<Track>;
  albums: SearchGroup<Album>;
  artists: SearchGroup<Artist>;
  playlists: SearchGroup<Playlist>;
}
