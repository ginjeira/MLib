import { ApiError, isApiError } from '../api/types';
import type { TranslationKey } from '../i18n/translations';
import { MAX_COVER_URL_LENGTH } from './artwork';

export type Translate = (key: TranslationKey, params?: Record<string, string | number>) => string;

export const LIBRARY_CHANGED_EVENT = 'mlib:library-changed';

export function dispatchLibraryChanged(): void {
  if (typeof window === 'undefined') return;
  window.dispatchEvent(new Event(LIBRARY_CHANGED_EVENT));
}

export function toApiError(error: unknown): ApiError {
  return isApiError(error)
    ? error
    : new ApiError('Unexpected server error.', { code: 'unknown', cause: error });
}

export function libraryErrorKey(error: ApiError): TranslationKey {
  const code = error.code.toLowerCase();
  if (
    error.status === 401 ||
    code === 'unauthenticated' ||
    code === 'unauthorized' ||
    code === 'session_expired'
  ) {
    return 'library.error.sessionExpired';
  }
  if (error.status === 404 || code === 'not_found') return 'library.error.notFound';
  if (error.status === 403 || code === 'forbidden') return 'library.error.forbidden';
  if (error.status === 409 || code.includes('conflict') || code.includes('exists')) {
    return 'library.error.conflict';
  }
  if (error.status === 429 || code === 'rate_limited') return 'library.error.rateLimited';
  if (
    error.status === 400 ||
    code === 'bad_request' ||
    code === 'validation_error' ||
    code.startsWith('invalid_') ||
    code === 'invalid'
  ) {
    return 'library.error.badRequest';
  }
  if (code === 'network_error') return 'library.error.network';
  if (code === 'timeout') return 'library.error.timeout';
  return 'library.error.generic';
}

export function libraryErrorMessage(t: Translate, error: ApiError): string {
  return t(libraryErrorKey(error));
}

export type CoverValidationResult =
  | { ok: true; value: string }
  | { ok: false; key: TranslationKey };

export function validateCoverUrl(raw: string): CoverValidationResult {
  const trimmed = raw.trim();
  if (trimmed.length === 0) return { ok: true, value: '' };
  if (trimmed.length > MAX_COVER_URL_LENGTH) {
    return { ok: false, key: 'library.cover.error.tooLarge' };
  }
  if (/^data:image\//i.test(trimmed)) {
    if (!/^data:image\/[a-z0-9.+-]+;base64,.+$/i.test(trimmed)) {
      return { ok: false, key: 'library.cover.error.invalid' };
    }
    return { ok: true, value: trimmed };
  }
  if (/^https:\/\//i.test(trimmed)) {
    try {
      const parsed = new URL(trimmed);
      if (parsed.protocol === 'https:' && parsed.hostname.length > 0) {
        return { ok: true, value: trimmed };
      }
    } catch {
      return { ok: false, key: 'library.cover.error.invalid' };
    }
  }
  return { ok: false, key: 'library.cover.error.invalid' };
}

export function fileToCoverDataUrl(file: File): Promise<CoverValidationResult> {
  return new Promise((resolve) => {
    const reader = new FileReader();
    reader.onload = () => {
      const result = typeof reader.result === 'string' ? validateCoverUrl(reader.result) : null;
      if (!result || !result.ok) {
        resolve(result ?? { ok: false, key: 'library.cover.error.invalid' });
        return;
      }
      if (!/^data:image\//i.test(result.value)) {
        resolve({ ok: false, key: 'library.cover.error.invalid' });
        return;
      }
      resolve(result);
    };
    reader.onerror = () => resolve({ ok: false, key: 'library.cover.error.invalid' });
    reader.readAsDataURL(file);
  });
}

export function formatDuration(seconds: number): string {
  if (!Number.isFinite(seconds) || seconds < 0) return '0:00';
  const total = Math.floor(seconds);
  const hours = Math.floor(total / 3600);
  const minutes = Math.floor((total % 3600) / 60);
  const secs = total % 60;
  const pad = (value: number) => String(value).padStart(2, '0');
  if (hours > 0) return `${hours}:${pad(minutes)}:${pad(secs)}`;
  return `${minutes}:${pad(secs)}`;
}

export function formatLibraryDate(value: string, locale: string): string {
  if (!value) return '';
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return value;
  try {
    return new Intl.DateTimeFormat(locale, { dateStyle: 'medium' }).format(date);
  } catch {
    return value;
  }
}

export { cloudSyncErrorMessage } from './cloudSync';
