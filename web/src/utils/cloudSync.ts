import { ApiError, isApiError, type CloudSyncPhase, type CloudSyncStatus } from '../api/types';
import type { TranslationKey } from '../i18n/translations';

type Translate = (key: TranslationKey, params?: Record<string, string | number>) => string;

const CLOUDSYNC_PHASES: CloudSyncPhase[] = [
  'offline',
  'key_required',
  'syncing',
  'ready',
  'error',
  'disabled',
];

const PHASE_KEYS: Record<CloudSyncPhase, TranslationKey> = {
  offline: 'cloudSync.phase.offline',
  key_required: 'cloudSync.phase.key_required',
  syncing: 'cloudSync.phase.syncing',
  ready: 'cloudSync.phase.ready',
  error: 'cloudSync.phase.error',
  disabled: 'cloudSync.phase.disabled',
};

const KNOWN_STATUS_ERRORS = new Set([
  'invalid_recovery_code',
  'recovery_code_invalid',
  'recovery_key_exists',
  'recovery_key_conflict',
  'sync_key_required',
  'telegram_required',
  'sync_disabled',
  'cloud_sync_unavailable',
  'rate_limited',
  'flood_wait',
]);

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function optionalNumber(value: unknown): number | null {
  return typeof value === 'number' && Number.isFinite(value) ? value : null;
}

export function normalizeCloudSyncPhase(value: unknown): CloudSyncPhase {
  return CLOUDSYNC_PHASES.includes(value as CloudSyncPhase)
    ? (value as CloudSyncPhase)
    : 'offline';
}

export function normalizeCloudSyncStatus(raw: unknown): CloudSyncStatus {
  if (!isRecord(raw)) {
    return {
      available: false,
      enabled: false,
      keyConfigured: false,
      phase: 'offline',
      lastSync: null,
      pending: 0,
      error: null,
      restoreOnly: false,
      active: false,
    };
  }
  const pendingRaw = optionalNumber(raw.pending);
  return {
    available: Boolean(raw.available),
    enabled: Boolean(raw.enabled),
    keyConfigured: Boolean(raw.keyConfigured),
    phase: normalizeCloudSyncPhase(raw.phase),
    lastSync: optionalNumber(raw.lastSync),
    pending: pendingRaw === null ? 0 : Math.max(0, Math.floor(pendingRaw)),
    error: typeof raw.error === 'string' ? raw.error : null,
    restoreOnly: Boolean(raw.restoreOnly),
    active: Boolean(raw.active),
  };
}

export function cloudSyncPhaseLabel(t: Translate, phase: CloudSyncPhase): string {
  return t(PHASE_KEYS[phase]);
}

export function cloudSyncErrorMessage(
  t: Translate,
  error: { code: string; status?: number; retryAfter?: number },
  rateRemaining = 0,
): string {
  const retryAfter =
    typeof error.retryAfter === 'number' && Number.isFinite(error.retryAfter)
      ? Math.max(0, Math.ceil(error.retryAfter))
      : 0;
  const seconds = rateRemaining > 0 ? rateRemaining : retryAfter;
  const code = (error.code ?? '').toLowerCase();
  switch (code) {
    case 'invalid_recovery_code':
    case 'recovery_code_invalid':
      return t('cloudSync.error.invalidRecoveryCode');
    case 'recovery_key_exists':
      return t('cloudSync.error.recoveryKeyExists');
    case 'recovery_key_conflict':
      return t('cloudSync.error.recoveryKeyConflict');
    case 'sync_key_required':
      return t('cloudSync.error.syncKeyRequired');
    case 'telegram_required':
      return t('cloudSync.error.telegramRequired');
    case 'sync_disabled':
      return t('cloudSync.error.syncDisabled');
    case 'cloud_sync_unavailable':
      return t('cloudSync.error.cloudSyncUnavailable');
    case 'rate_limited':
      return seconds > 0
        ? t('cloudSync.error.rateLimitedRetry', { seconds })
        : t('cloudSync.error.rateLimited');
    case 'flood_wait':
      return seconds > 0
        ? t('cloudSync.error.floodWaitRetry', { seconds })
        : t('cloudSync.error.floodWait');
    case 'network_error':
    case 'timeout':
      return t('cloudSync.error.network');
    default:
      if (error.status === 429) {
        return seconds > 0
          ? t('cloudSync.error.rateLimitedRetry', { seconds })
          : t('cloudSync.error.rateLimited');
      }
      return t('cloudSync.error.generic');
  }
}

const SAFE_STATUS_MESSAGE_CODES: Record<string, string> = {
  'sync payload is too large.': 'payload_too_large',
  'telegram rate limit reached.': 'rate_limited',
  'recovery key does not match existing sync data.': 'recovery_key_conflict',
  'recovery key is not configured.': 'sync_key_required',
  'the recovery code is invalid.': 'invalid_recovery_code',
  'cloud sync is unavailable.': 'cloud_sync_unavailable',
  'too many attempts; retry later.': 'rate_limited',
};

export function cloudSyncStatusError(t: Translate, errorCode: string | null): string {
  if (!errorCode) return t('cloudSync.error.generic');
  const raw = errorCode.trim();
  const lowered = raw.toLowerCase();
  const mapped = SAFE_STATUS_MESSAGE_CODES[lowered] ?? lowered;
  if (mapped === 'payload_too_large') return t('cloudSync.error.payloadTooLarge');
  if (!KNOWN_STATUS_ERRORS.has(mapped)) return t('cloudSync.error.generic');
  return cloudSyncErrorMessage(t, { code: mapped });
}

export function isRateLimitError(error: { code: string; status?: number }): boolean {
  return (
    error.status === 429 ||
    error.code === 'rate_limited' ||
    error.code === 'flood_wait'
  );
}

export function formatCloudSyncLastSync(value: number | null, locale: string): string | null {
  if (value === null || !Number.isFinite(value) || value <= 0) return null;
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return null;
  try {
    return new Intl.DateTimeFormat(locale, {
      dateStyle: 'medium',
      timeStyle: 'short',
    }).format(date);
  } catch {
    return date.toISOString();
  }
}

export function toCloudSyncError(error: unknown): ApiError {
  return isApiError(error)
    ? error
    : new ApiError('Unexpected sync error.', { code: 'unknown', cause: error });
}
