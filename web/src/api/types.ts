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

export interface CloudSyncState {
  available: boolean;
  state: 'none' | 'available' | 'restored' | 'error';
  message?: string | null;
}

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
