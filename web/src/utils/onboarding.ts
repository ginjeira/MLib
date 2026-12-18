import {
  ApiError,
  isApiError,
  type BotOnboardingState,
  type BotOnboardingStatus,
  type CloudSyncState,
  type IndexingState,
  type OnboardingDestination,
  type OnboardingSource,
  type OnboardingStatusResponse,
  type TelegramOnboardingState,
  type TelegramOnboardingStatus,
} from '../api/types';
import type { TranslationKey } from '../i18n/translations';
import {
  cloudSyncErrorMessage,
  normalizeCloudSyncPhase,
} from './cloudSync';

export { cloudSyncErrorMessage, normalizeCloudSyncStatus } from './cloudSync';

type Translate = (key: TranslationKey, params?: Record<string, string | number>) => string;

const TELEGRAM_STATUSES: TelegramOnboardingStatus[] = [
  'closed',
  'waiting_phone',
  'waiting_code',
  'waiting_password',
  'waiting_qr',
  'ready',
  'error',
];

const BOT_STATUSES: BotOnboardingStatus[] = [
  'unknown',
  'checking',
  'present',
  'not_started',
  'start_requested',
  'error',
];

const CLOUDSYNC_STATES: CloudSyncState['state'][] = ['none', 'available', 'restored', 'enabled', 'error'];
const INDEXING_STATES: IndexingState['state'][] = ['idle', 'running', 'done', 'error'];

export interface NormalizedOnboardingStatus {
  profile: { id: string; name: string };
  state: string;
  telegramLinked: boolean;
  telegram: TelegramOnboardingState | null;
  bot: BotOnboardingState | null;
  destinationConfigured: boolean;
  destination: OnboardingDestination | null;
  sources: OnboardingSource[];
  cloudsync: CloudSyncState;
  indexing: IndexingState;
  canComplete: boolean;
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function optionalString(value: unknown): string | null {
  return typeof value === 'string' ? value : null;
}

function optionalNumber(value: unknown): number | null {
  return typeof value === 'number' && Number.isFinite(value) ? value : null;
}

export function normalizeTelegramState(raw: unknown): TelegramOnboardingState | null {
  if (!isRecord(raw)) return null;
  const status = TELEGRAM_STATUSES.includes(raw.status as TelegramOnboardingStatus)
    ? (raw.status as TelegramOnboardingStatus)
    : 'closed';
  const qr = isRecord(raw.qr) && typeof raw.qr.link === 'string' ? { link: raw.qr.link } : null;
  return {
    status,
    phoneMasked: optionalString(raw.phoneMasked),
    codeLength: optionalNumber(raw.codeLength),
    resendSeconds: optionalNumber(raw.resendSeconds),
    qr,
    error: optionalString(raw.error),
  };
}

export function normalizeBotState(raw: unknown): BotOnboardingState | null {
  if (!isRecord(raw)) return null;
  const status = BOT_STATUSES.includes(raw.status as BotOnboardingStatus)
    ? (raw.status as BotOnboardingStatus)
    : 'unknown';
  return {
    username: typeof raw.username === 'string' ? raw.username : '',
    status,
  };
}

function normalizeDestination(raw: unknown): OnboardingDestination | null {
  if (!isRecord(raw)) return null;
  if (typeof raw.id !== 'string' || typeof raw.title !== 'string') return null;
  return { id: raw.id, title: raw.title, canPost: Boolean(raw.canPost) };
}

function normalizeSources(raw: unknown): OnboardingSource[] {
  if (!Array.isArray(raw)) return [];
  return raw.filter(isRecord).flatMap((item) => {
    if (typeof item.id !== 'string' || typeof item.title !== 'string') return [];
    return [{ id: item.id, title: item.title, selected: Boolean(item.selected) }];
  });
}

const CLOUDSYNC_EXTENDED_KEYS = [
  'enabled',
  'keyConfigured',
  'phase',
  'lastSync',
  'pending',
  'error',
  'restoreOnly',
] as const;

export function normalizeCloudSync(raw: unknown): CloudSyncState {
  if (!isRecord(raw)) {
    return { available: false, state: 'none', message: null };
  }
  const state = CLOUDSYNC_STATES.includes(raw.state as CloudSyncState['state'])
    ? (raw.state as CloudSyncState['state'])
    : 'none';
  const base: CloudSyncState = {
    available: Boolean(raw.available),
    state,
    message: optionalString(raw.message),
  };
  const hasExtended = CLOUDSYNC_EXTENDED_KEYS.some((key) => key in raw);
  if (!hasExtended) return base;
  const pendingRaw = optionalNumber(raw.pending);
  return {
    ...base,
    enabled: Boolean(raw.enabled),
    keyConfigured: Boolean(raw.keyConfigured),
    phase: normalizeCloudSyncPhase(raw.phase),
    lastSync: optionalNumber(raw.lastSync),
    pending: pendingRaw === null ? 0 : Math.max(0, Math.floor(pendingRaw)),
    error: optionalString(raw.error),
    restoreOnly: Boolean(raw.restoreOnly),
  };
}

export function normalizeIndexing(raw: unknown): IndexingState {
  if (!isRecord(raw)) {
    return {
      active: false,
      state: 'idle',
      processed: 0,
      total: 0,
      currentTitle: null,
      message: null,
    };
  }
  const active = Boolean(raw.active);
  const state = INDEXING_STATES.includes(raw.state as IndexingState['state'])
    ? (raw.state as IndexingState['state'])
    : active
      ? 'running'
      : 'idle';
  const processed = Math.max(0, optionalNumber(raw.processed) ?? 0);
  const total = Math.max(0, optionalNumber(raw.total) ?? 0);
  return {
    active,
    state,
    processed,
    total,
    currentTitle: optionalString(raw.currentTitle),
    message: optionalString(raw.message),
  };
}

export function normalizeOnboardingStatus(
  raw: OnboardingStatusResponse,
): NormalizedOnboardingStatus {
  const profile = isRecord(raw.profile)
    ? {
        id: typeof raw.profile.id === 'string' ? raw.profile.id : '',
        name: typeof raw.profile.name === 'string' ? raw.profile.name : '',
      }
    : { id: '', name: '' };
  return {
    profile,
    state: typeof raw.state === 'string' ? raw.state : 'pending_telegram',
    telegramLinked: Boolean(raw.telegramLinked),
    telegram: normalizeTelegramState(raw.telegram),
    bot: normalizeBotState(raw.bot),
    destinationConfigured: Boolean(raw.destinationConfigured),
    destination: normalizeDestination(raw.destination),
    sources: normalizeSources(raw.sources),
    cloudsync: normalizeCloudSync(raw.cloudsync),
    indexing: normalizeIndexing(raw.indexing),
    canComplete: Boolean(raw.canComplete),
  };
}

export function toApiError(error: unknown): ApiError {
  if (isApiError(error)) return error;
  return new ApiError('Unexpected onboarding error.', { code: 'unknown', cause: error });
}

export function chatTypeLabel(t: Translate, type: string): string {
  switch (type.toLowerCase()) {
    case 'channel':
      return t('onboarding.chatType.channel');
    case 'group':
      return t('onboarding.chatType.group');
    case 'supergroup':
      return t('onboarding.chatType.supergroup');
    case 'user':
    case 'private':
      return t('onboarding.chatType.user');
    case 'bot':
      return t('onboarding.chatType.bot');
    default:
      return type;
  }
}

export function onboardingErrorMessage(
  t: Translate,
  error: Pick<ApiError, 'code' | 'status' | 'retryAfter'>,
  rateRemaining = 0,
): string {
  const seconds = rateRemaining > 0 ? rateRemaining : (error.retryAfter ?? 0);
  switch (error.code) {
    case 'invalid_phone':
      return t('onboarding.error.invalidPhone');
    case 'invalid_code':
      return t('onboarding.error.invalidCode');
    case 'invalid_password':
      return t('onboarding.error.invalidPassword');
    case 'flood_wait':
      return seconds > 0
        ? t('onboarding.error.floodWaitRetry', { seconds })
        : t('onboarding.error.floodWait');
    case 'rate_limited':
      return seconds > 0
        ? t('onboarding.error.rateLimitedRetry', { seconds })
        : t('onboarding.error.rateLimited');
    case 'telegram_busy':
      return t('onboarding.error.telegramBusy');
    case 'indexing_busy':
      return t('onboarding.error.indexingBusy');
    case 'expired':
    case 'code_expired':
    case 'qr_expired':
    case 'telegram_expired':
    case 'session_expired':
      return t('onboarding.error.expired');
    case 'bot_not_checked':
      return t('onboarding.error.botNotChecked');
    case 'invalid_state':
      return t('onboarding.error.invalidState');
    case 'setup_required':
      return t('onboarding.error.setupRequired');
    case 'invalid_destination':
    case 'destination_not_found':
    case 'destination_required':
    case 'cannot_post':
      return t('onboarding.error.invalidDestination');
    case 'invalid_source':
    case 'source_not_accessible':
    case 'invalid_sources':
    case 'sources_required':
      return t('onboarding.error.invalidSources');
    case 'chat_not_found':
      return t('onboarding.error.chatNotFound');
    case 'recovery_key_exists':
      return cloudSyncErrorMessage(t, error);
    case 'recovery_key_conflict':
      return cloudSyncErrorMessage(t, error);
    case 'sync_key_required':
      return cloudSyncErrorMessage(t, error);
    case 'telegram_required':
      return cloudSyncErrorMessage(t, error);
    case 'sync_disabled':
      return cloudSyncErrorMessage(t, error);
    case 'cloud_sync_unavailable':
      return cloudSyncErrorMessage(t, error);
    case 'invalid_recovery_code':
    case 'recovery_code_invalid':
      return cloudSyncErrorMessage(t, error);
    case 'cloudsync_error':
    case 'cloud_sync_error':
    case 'cloud_sync_failed':
      return t('onboarding.error.cloudsync');
    case 'network_error':
    case 'timeout':
      return t('onboarding.error.network');
    case 'unauthorized':
    case 'unauthenticated':
      return t('onboarding.error.sessionExpired');
    default:
      if (error.status === 429) {
        return seconds > 0
          ? t('onboarding.error.rateLimitedRetry', { seconds })
          : t('onboarding.error.rateLimited');
      }
      if (error.code.includes(' ')) return error.code;
      return t('onboarding.error.generic');
  }
}
