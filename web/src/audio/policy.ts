export const ALLOWED_CROSSFADE_SECONDS = [0, 2, 4, 6, 8, 12, 15, 20, 30, 45, 60] as const;

export type AllowedCrossfadeSeconds = (typeof ALLOWED_CROSSFADE_SECONDS)[number];

export const DEFAULT_CROSSFADE_SECONDS = 0;
export const DEFAULT_MIX_CROSSFADE_SECONDS = 8;
export const DEFAULT_MANUAL_MIX_FADE_SECONDS = DEFAULT_MIX_CROSSFADE_SECONDS;
export const MANUAL_MIX_MAX_FADE_SECONDS = 12;
export const MANUAL_MIX_READY_WAIT_MS = 8_000;
export const CUE_STALL_TIMEOUT_MS = 10_000;
export const QUEUE_BLEND_READY_WAIT_MS = 750;
export const CROSSFADE_STEP_MS = 50;
export const PREVIOUS_RESTART_THRESHOLD_SECONDS = 3;

export const CUE_STATUSES = ['UNAVAILABLE', 'PREPARING', 'READY', 'FAILED', 'STALLED'] as const;

export type CueStatus = (typeof CUE_STATUSES)[number];

export type CrossfadeCurve = 'EQUAL_POWER' | 'MIX';

export interface CrossfadeGains {
  outgoing: number;
  incoming: number;
}

export type RepeatMode = 'off' | 'all' | 'one';

export const MIX_PLATEAU_GAIN = 0.85;
export const MIX_RISE_END = 0.32;
export const MIX_FALL_START = 0.65;

const f32 = Math.fround;

function finiteOr(value: number, fallback: number): number {
  return Number.isFinite(value) ? value : fallback;
}

function clamp(value: number, min: number, max: number): number {
  if (!Number.isFinite(value)) return min;
  return value < min ? min : value > max ? max : value;
}

function positiveSpeed(speed: number): number {
  return Number.isFinite(speed) && speed > 0 ? speed : 1;
}

function sanitizeSeconds(seconds: number): number {
  if (!Number.isFinite(seconds) || seconds <= 0) return 0;
  return Math.trunc(seconds);
}

export function allowedCrossfadeSeconds(seconds: number): number {
  const requested = sanitizeSeconds(seconds);
  if (requested <= 0) return 0;
  let best: number = ALLOWED_CROSSFADE_SECONDS[0];
  let bestDistance = Number.POSITIVE_INFINITY;
  for (const enabled of ALLOWED_CROSSFADE_SECONDS) {
    if (enabled <= 0) continue;
    const distance = Math.abs(enabled - requested);
    if (distance < bestDistance || (distance === bestDistance && enabled < best)) {
      best = enabled;
      bestDistance = distance;
    }
  }
  return best;
}

export function manualMixFadeSeconds(configuredSeconds: number): number {
  const normalized = allowedCrossfadeSeconds(configuredSeconds);
  const effective = normalized > 0 ? normalized : DEFAULT_MANUAL_MIX_FADE_SECONDS;
  return Math.min(effective, MANUAL_MIX_MAX_FADE_SECONDS);
}

export function trueCrossfadeFadeMs(
  durationMs: number,
  positionMs: number,
  configuredFadeMs: number,
  speed = 1,
): number {
  if (!Number.isFinite(configuredFadeMs) || configuredFadeMs <= 0) return 0;
  if (!Number.isFinite(durationMs) || durationMs <= 0) return configuredFadeMs;
  const safeSpeed = positiveSpeed(speed);
  const remainingMedia = Math.max(0, durationMs - (Number.isFinite(positionMs) ? positionMs : 0));
  const remainingWall = Math.floor(remainingMedia / safeSpeed);
  if (remainingWall <= 0) return 0;
  return Math.min(configuredFadeMs, remainingWall);
}

export function manualMixFadeMs(
  configuredSeconds: number,
  durationMs: number,
  positionMs: number,
  speed = 1,
): number {
  return trueCrossfadeFadeMs(
    durationMs,
    positionMs,
    manualMixFadeSeconds(configuredSeconds) * 1_000,
    speed,
  );
}

export function autoCrossfadeFadeMs(
  configuredSeconds: number,
  durationMs: number,
  positionMs: number,
  speed = 1,
): number {
  const normalized = allowedCrossfadeSeconds(configuredSeconds);
  if (normalized <= 0) return 0;
  return trueCrossfadeFadeMs(durationMs, positionMs, normalized * 1_000, speed);
}

export function crossfadeDelayMs(
  durationMs: number,
  positionMs: number,
  speed: number,
  fadeMs: number,
): number {
  const remaining = Math.max(0, durationMs - positionMs);
  const safeSpeed = positiveSpeed(speed);
  return Math.floor(remaining / safeSpeed) - fadeMs;
}

export function crossfadeStartDelayMs(
  durationMs: number,
  positionMs: number,
  speed: number,
  fadeMs: number,
): number {
  if (!Number.isFinite(fadeMs) || fadeMs <= 0 || !Number.isFinite(durationMs) || durationMs <= 0) {
    return -1;
  }
  const safeSpeed = positiveSpeed(speed);
  const remainingMedia = Math.max(0, durationMs - (Number.isFinite(positionMs) ? positionMs : 0));
  const remainingWall = Math.floor(remainingMedia / safeSpeed);
  if (remainingWall <= 0) return -1;
  return Math.max(0, remainingWall - fadeMs);
}

export function shouldPreloadNext(
  remainingMediaMs: number,
  speed: number,
  fadeMs: number,
  marginMs: number,
): boolean {
  if (!Number.isFinite(fadeMs) || fadeMs <= 0) return false;
  const safeSpeed = positiveSpeed(speed);
  const remainingWall = Math.floor(Math.max(0, remainingMediaMs) / safeSpeed);
  return remainingWall <= fadeMs + marginMs;
}

export function equalPowerGains(progress: number): CrossfadeGains {
  const safe = Number.isFinite(progress) ? clamp(progress, 0, 1) : 0;
  const angle = (safe * Math.PI) / 2;
  return {
    outgoing: clamp(f32(Math.cos(angle)), 0, 1),
    incoming: clamp(f32(Math.sin(angle)), 0, 1),
  };
}

function smoothStep(t: number): number {
  const x = f32(clamp(t, 0, 1));
  const square = f32(x * x);
  const twoX = f32(f32(2) * x);
  const threeMinus = f32(f32(3) - twoX);
  return f32(square * threeMinus);
}

export function mixGains(progress: number): CrossfadeGains {
  const safe = Number.isFinite(progress) ? clamp(progress, 0, 1) : 0;
  const riseEnd = f32(MIX_RISE_END);
  const fallStart = f32(MIX_FALL_START);
  const plateau = f32(MIX_PLATEAU_GAIN);
  const oneMinusPlateau = f32(f32(1) - plateau);
  const fallSpan = f32(f32(1) - fallStart);

  let outgoing: number;
  let incoming: number;

  if (safe <= MIX_RISE_END) {
    const t = f32(safe / riseEnd);
    const step = smoothStep(t);
    outgoing = f32(f32(1) - f32(oneMinusPlateau * step));
    incoming = f32(plateau * step);
  } else if (safe <= MIX_FALL_START) {
    outgoing = plateau;
    incoming = plateau;
  } else {
    const t = f32(f32(safe - fallStart) / fallSpan);
    const step = smoothStep(t);
    outgoing = f32(plateau * f32(f32(1) - step));
    incoming = f32(plateau + f32(oneMinusPlateau * step));
  }

  return {
    outgoing: clamp(outgoing, 0, 1),
    incoming: clamp(incoming, 0, 1),
  };
}

export function mixCurve(mixQueueActive: boolean): CrossfadeCurve {
  return mixQueueActive ? 'MIX' : 'EQUAL_POWER';
}

export function gainsForCurve(curve: CrossfadeCurve, progress: number): CrossfadeGains {
  return curve === 'MIX' ? mixGains(progress) : equalPowerGains(progress);
}

export interface MixEligibility {
  isMusic?: boolean;
  isPlaying?: boolean;
  hasNext?: boolean;
  nextPlayable?: boolean;
  repeatOne?: boolean;
  supportsOverlap?: boolean;
  externalMode?: boolean;
  busyEditingOrRestoring?: boolean;
}

export function isMixEligible(eligibility: MixEligibility): boolean {
  return (
    eligibility.isMusic === true &&
    eligibility.isPlaying === true &&
    eligibility.hasNext === true &&
    eligibility.nextPlayable === true &&
    eligibility.repeatOne !== true &&
    eligibility.supportsOverlap === true &&
    eligibility.externalMode !== true &&
    eligibility.busyEditingOrRestoring !== true
  );
}

export function isCueEligible(eligibility: MixEligibility): boolean {
  return (
    eligibility.isMusic === true &&
    eligibility.hasNext === true &&
    eligibility.nextPlayable === true &&
    eligibility.repeatOne !== true &&
    eligibility.supportsOverlap === true &&
    eligibility.externalMode !== true &&
    eligibility.busyEditingOrRestoring !== true
  );
}

const MAX_ARTWORK_URL_CHARS = 4_096;

function parseRemoteUrl(value: string): URL | null {
  try {
    const url = new URL(value);
    if (url.protocol !== 'http:' && url.protocol !== 'https:') return null;
    if (!url.hostname || url.username || url.password) return null;
    if (/\s/.test(url.href)) return null;
    return url;
  } catch {
    return null;
  }
}

export function sanitizeCueArtwork(value: string | null | undefined): string | null {
  if (typeof value !== 'string') return null;
  const trimmed = value.trim();
  if (!trimmed || trimmed.length > MAX_ARTWORK_URL_CHARS) return null;
  const url = parseRemoteUrl(trimmed);
  return url ? url.href : null;
}

export function resolveSafeArtwork(
  value: string | null | undefined,
  baseUrl?: string,
): string | null {
  if (typeof value !== 'string') return null;
  const trimmed = value.trim();
  if (!trimmed || trimmed.length > MAX_ARTWORK_URL_CHARS) return null;
  const absolute = parseRemoteUrl(trimmed);
  if (absolute) return absolute.href;
  if (!trimmed.startsWith('/') || trimmed.startsWith('//')) return null;
  const base =
    baseUrl ??
    (typeof globalThis.location !== 'undefined' && globalThis.location?.origin
      ? globalThis.location.origin
      : undefined);
  if (!base) return null;
  const parsedBase = parseRemoteUrl(base);
  if (!parsedBase) return null;
  try {
    const resolved = new URL(trimmed, parsedBase.origin);
    return parseRemoteUrl(resolved.href)?.href ?? null;
  } catch {
    return null;
  }
}

export function clampVolume(volume: number): number {
  if (!Number.isFinite(volume)) return 0;
  return clamp(volume, 0, 1);
}

export function normalizeRepeatMode(value: unknown): RepeatMode {
  return value === 'all' || value === 'one' ? value : 'off';
}

export function sanitizeArtworkOrNull(value: unknown): string | null {
  return typeof value === 'string' ? resolveSafeArtwork(value) : null;
}

export { finiteOr };
