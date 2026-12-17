import { describe, expect, it } from 'vitest';
import {
  IOS_INSTALL_STEP_KEYS,
  getIosInstallSteps,
  isIosDevice,
  isStandaloneMode,
  resolveInstallMode,
} from '../pwa/install';
import {
  SHELL_ONLY_NAVIGATE_FALLBACK,
  SHELL_ONLY_NAVIGATE_FALLBACK_DENYLIST,
  SHELL_ONLY_RUNTIME_CACHING,
  isShellOnlyExcludedPath,
} from '../pwa/swPolicy';

describe('PWA install logic', () => {
  it('detects iOS phones, tablets and iPadOS desktop mode', () => {
    expect(
      isIosDevice({
        userAgent:
          'Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 Mobile/15E148',
      }),
    ).toBe(true);
    expect(
      isIosDevice({
        userAgent:
          'Mozilla/5.0 (iPad; CPU OS 18_0 like Mac OS X) AppleWebKit/605.1.15 Mobile/15E148',
        maxTouchPoints: 5,
      }),
    ).toBe(true);
    expect(
      isIosDevice({
        userAgent:
          'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 Safari/605.1.15',
        platform: 'MacIntel',
        maxTouchPoints: 5,
      }),
    ).toBe(true);
    expect(
      isIosDevice({
        userAgent: 'Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 Chrome/130.0 Mobile',
        maxTouchPoints: 5,
      }),
    ).toBe(false);
    expect(
      isIosDevice({
        userAgent:
          'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 Safari/605.1.15',
        platform: 'MacIntel',
        maxTouchPoints: 0,
      }),
    ).toBe(false);
  });

  it('detects standalone mode via navigator or display-mode media query', () => {
    expect(isStandaloneMode({ navigator: { standalone: true } })).toBe(true);
    expect(
      isStandaloneMode({
        navigator: {},
        matchMedia: (query) => ({ matches: query === '(display-mode: standalone)' }),
      }),
    ).toBe(true);
    expect(
      isStandaloneMode({
        navigator: {},
        matchMedia: () => ({ matches: false }),
      }),
    ).toBe(false);
  });

  it('chooses prompt, iOS or browser guidance from the environment', () => {
    expect(
      resolveInstallMode({ standalone: true, ios: true, promptAvailable: true }),
    ).toBe('installed');
    expect(
      resolveInstallMode({ standalone: false, ios: false, promptAvailable: true }),
    ).toBe('prompt');
    expect(
      resolveInstallMode({ standalone: false, ios: true, promptAvailable: false }),
    ).toBe('ios-guide');
    expect(
      resolveInstallMode({ standalone: false, ios: false, promptAvailable: false }),
    ).toBe('browser-guide');
  });

  it('provides the iOS Share -> Add to Home Screen steps', () => {
    expect(getIosInstallSteps()).toEqual([
      'pwa.iosStepShare',
      'pwa.iosStepAdd',
      'pwa.iosStepConfirm',
    ]);
    expect(getIosInstallSteps()).toBe(IOS_INSTALL_STEP_KEYS);
  });
});

describe('shell-only service worker policy', () => {
  it('never matches API, stream or health paths for offline shell handling', () => {
    expect(SHELL_ONLY_NAVIGATE_FALLBACK).toBe('/index.html');
    expect(SHELL_ONLY_RUNTIME_CACHING).toHaveLength(0);
    expect(isShellOnlyExcludedPath('/api')).toBe(true);
    expect(isShellOnlyExcludedPath('/api/version')).toBe(true);
    expect(isShellOnlyExcludedPath('/api/stream/track-1')).toBe(true);
    expect(isShellOnlyExcludedPath('/healthz')).toBe(true);
    expect(isShellOnlyExcludedPath('/healthz?probe=1')).toBe(true);
    expect(isShellOnlyExcludedPath('/library')).toBe(false);
    expect(isShellOnlyExcludedPath('/search?q=jazz')).toBe(false);
    expect(isShellOnlyExcludedPath('/apiary')).toBe(false);
    expect(SHELL_ONLY_NAVIGATE_FALLBACK_DENYLIST.some((rule) => rule.test('/api/version'))).toBe(
      true,
    );
    expect(SHELL_ONLY_NAVIGATE_FALLBACK_DENYLIST.some((rule) => rule.test('/healthz'))).toBe(true);
    expect(SHELL_ONLY_NAVIGATE_FALLBACK_DENYLIST.some((rule) => rule.test('/library'))).toBe(false);
  });
});
