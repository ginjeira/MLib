import { describe, expect, it } from 'vitest';
import {
  ALLOWED_CROSSFADE_SECONDS,
  CUE_STALL_TIMEOUT_MS,
  CUE_STATUSES,
  MANUAL_MIX_READY_WAIT_MS,
  allowedCrossfadeSeconds,
  autoCrossfadeFadeMs,
  crossfadeDelayMs,
  crossfadeStartDelayMs,
  equalPowerGains,
  gainsForCurve,
  isCueEligible,
  isMixEligible,
  manualMixFadeMs,
  manualMixFadeSeconds,
  mixCurve,
  mixGains,
  resolveSafeArtwork,
  sanitizeCueArtwork,
  trueCrossfadeFadeMs,
} from '../policy';

describe('policy math', () => {
  it('exposes the platform allowed crossfade table and constants', () => {
    expect(ALLOWED_CROSSFADE_SECONDS).toEqual([0, 2, 4, 6, 8, 12, 15, 20, 30, 45, 60]);
    expect(MANUAL_MIX_READY_WAIT_MS).toBe(8_000);
    expect(CUE_STALL_TIMEOUT_MS).toBe(10_000);
    expect(CUE_STATUSES).toEqual(['UNAVAILABLE', 'PREPARING', 'READY', 'FAILED', 'STALLED']);
  });

  it('normalizes crossfade seconds to the nearest allowed value, tie prefers shorter', () => {
    expect(allowedCrossfadeSeconds(0)).toBe(0);
    expect(allowedCrossfadeSeconds(-5)).toBe(0);
    expect(allowedCrossfadeSeconds(2)).toBe(2);
    expect(allowedCrossfadeSeconds(3)).toBe(2);
    expect(allowedCrossfadeSeconds(10)).toBe(8);
    expect(allowedCrossfadeSeconds(13)).toBe(12);
    expect(allowedCrossfadeSeconds(47)).toBe(45);
    expect(allowedCrossfadeSeconds(999)).toBe(60);
    expect(allowedCrossfadeSeconds(Number.NaN)).toBe(0);
  });

  it('uses 8s manual fallback, 12s cap, and clamps to remaining wall time', () => {
    expect(manualMixFadeSeconds(0)).toBe(8);
    expect(manualMixFadeSeconds(2)).toBe(2);
    expect(manualMixFadeSeconds(8)).toBe(8);
    expect(manualMixFadeSeconds(12)).toBe(12);
    expect(manualMixFadeSeconds(30)).toBe(12);
    expect(manualMixFadeSeconds(60)).toBe(12);

    expect(manualMixFadeMs(0, 100_000, 0, 1)).toBe(8_000);
    expect(manualMixFadeMs(0, 100_000, 97_000, 1)).toBe(3_000);
    expect(manualMixFadeMs(0, 100_000, 94_000, 2)).toBe(3_000);
    expect(manualMixFadeMs(30, 10_000, 0, 1)).toBe(10_000);
    expect(manualMixFadeMs(0, 100_000, 100_000, 1)).toBe(0);
    expect(manualMixFadeMs(0, 0, 0, 1)).toBe(8_000);
  });

  it('computes true crossfade fade and auto fade clamping', () => {
    expect(trueCrossfadeFadeMs(100_000, 95_000, 10_000, 1)).toBe(5_000);
    expect(trueCrossfadeFadeMs(100_000, 90_000, 10_000, 1)).toBe(10_000);
    expect(trueCrossfadeFadeMs(100_000, 0, 10_000, 2)).toBe(10_000);
    expect(trueCrossfadeFadeMs(10_000, 0, 10_000, 2)).toBe(5_000);
    expect(trueCrossfadeFadeMs(0, 0, 10_000, 1)).toBe(10_000);
    expect(trueCrossfadeFadeMs(100_000, 0, 0, 1)).toBe(0);
    expect(autoCrossfadeFadeMs(0, 100_000, 0, 1)).toBe(0);
    expect(autoCrossfadeFadeMs(30, 20_000, 5_000, 1)).toBe(15_000);
  });

  it('schedules crossfade start at the remaining-duration boundary', () => {
    expect(crossfadeDelayMs(100_000, 80_000, 1, 10_000)).toBe(10_000);
    expect(crossfadeStartDelayMs(100_000, 80_000, 1, 10_000)).toBe(10_000);
    expect(crossfadeStartDelayMs(100_000, 90_000, 1, 10_000)).toBe(0);
    expect(crossfadeStartDelayMs(100_000, 95_000, 1, 10_000)).toBe(0);
    expect(crossfadeStartDelayMs(100_000, 0, 1, 0)).toBe(-1);
  });

  it('matches equal-power golden vectors', () => {
    expect(equalPowerGains(0)).toEqual({ outgoing: 1, incoming: 0 });
    const quarter = equalPowerGains(0.25);
    expect(quarter.outgoing).toBeCloseTo(0.9238795, 5);
    expect(quarter.incoming).toBeCloseTo(0.38268343, 5);
    const middle = equalPowerGains(0.5);
    expect(middle.outgoing).toBeCloseTo(0.70710677, 5);
    expect(middle.incoming).toBeCloseTo(0.70710677, 5);
    const end = equalPowerGains(1);
    expect(end.outgoing).toBeCloseTo(0, 6);
    expect(end.incoming).toBe(1);
    expect(equalPowerGains(Number.NaN)).toEqual({ outgoing: 1, incoming: 0 });
    expect(equalPowerGains(5).outgoing).toBeCloseTo(0, 6);
    expect(equalPowerGains(-1).incoming).toBe(0);
  });

  it('matches MIX curve golden vectors', () => {
    expect(mixGains(0)).toEqual({ outgoing: 1, incoming: 0 });
    const rise = mixGains(0.16);
    expect(rise.outgoing).toBeCloseTo(0.925, 5);
    expect(rise.incoming).toBeCloseTo(0.425, 5);
    const plateau = mixGains(0.32);
    expect(plateau.outgoing).toBeCloseTo(0.85, 5);
    expect(plateau.incoming).toBeCloseTo(0.85, 5);
    expect(mixGains(0.5).outgoing).toBeCloseTo(0.85, 5);
    expect(mixGains(0.65).incoming).toBeCloseTo(0.85, 5);
    const fall = mixGains(0.825);
    expect(fall.outgoing).toBeCloseTo(0.425, 5);
    expect(fall.incoming).toBeCloseTo(0.925, 5);
    expect(mixGains(1)).toEqual({ outgoing: 0, incoming: 1 });
    expect(gainsForCurve('MIX', 0.16)).toEqual(mixGains(0.16));
    expect(gainsForCurve('EQUAL_POWER', 0.5)).toEqual(equalPowerGains(0.5));
    expect(mixCurve(true)).toBe('MIX');
    expect(mixCurve(false)).toBe('EQUAL_POWER');
  });

  it('evaluates mix/cue eligibility', () => {
    expect(
      isMixEligible({
        isMusic: true,
        isPlaying: true,
        hasNext: true,
        nextPlayable: true,
        repeatOne: false,
        supportsOverlap: true,
      }),
    ).toBe(true);
    expect(isMixEligible({})).toBe(false);
    expect(isMixEligible({ hasNext: true, repeatOne: true })).toBe(false);
    expect(isMixEligible({ hasNext: false })).toBe(false);
    const cueBase = {
      isMusic: true,
      hasNext: true,
      nextPlayable: true,
      repeatOne: false,
      supportsOverlap: true,
    };
    expect(isCueEligible(cueBase)).toBe(true);
    expect(isCueEligible({ ...cueBase, repeatOne: true })).toBe(false);
    expect(isCueEligible({ hasNext: true })).toBe(false);
  });

  it('sanitizes cue artwork and resolves safe absolute URLs', () => {
    expect(sanitizeCueArtwork('https://cdn.example/art.jpg')).toBe('https://cdn.example/art.jpg');
    expect(sanitizeCueArtwork('http://cdn.example/art.jpg')).toBe('http://cdn.example/art.jpg');
    expect(sanitizeCueArtwork('data:image/png;base64,abc')).toBeNull();
    expect(sanitizeCueArtwork('file:///tmp/a.jpg')).toBeNull();
    expect(sanitizeCueArtwork('/api/art/1')).toBeNull();
    expect(sanitizeCueArtwork('https://user:pass@cdn.example/a.jpg')).toBeNull();
    expect(sanitizeCueArtwork('javascript:alert(1)')).toBeNull();
    expect(sanitizeCueArtwork('   ')).toBeNull();

    expect(resolveSafeArtwork('https://cdn.example/art.jpg')).toBe('https://cdn.example/art.jpg');
    expect(resolveSafeArtwork('/api/art/1', 'https://app.example')).toBe(
      'https://app.example/api/art/1',
    );
    expect(resolveSafeArtwork('data:image/png;base64,abc', 'https://app.example')).toBeNull();
    expect(resolveSafeArtwork('//evil.example/a.jpg', 'https://app.example')).toBeNull();
  });
});
