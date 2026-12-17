export interface BeforeInstallPromptEvent extends Event {
  readonly platforms: string[];
  readonly userChoice: Promise<{ outcome: 'accepted' | 'dismissed'; platform: string }>;
  prompt: () => Promise<void>;
}

export type InstallMode = 'installed' | 'prompt' | 'ios-guide' | 'browser-guide';

export interface PwaEnvironmentSnapshot {
  standalone: boolean;
  ios: boolean;
  promptAvailable: boolean;
}

export interface NavigatorLike {
  userAgent?: string;
  platform?: string;
  maxTouchPoints?: number;
  standalone?: boolean;
}

export interface StandaloneEnvironment {
  navigator?: NavigatorLike;
  matchMedia?: (query: string) => { matches: boolean };
}

export function resolveInstallMode(environment: PwaEnvironmentSnapshot): InstallMode {
  if (environment.standalone) return 'installed';
  if (environment.promptAvailable) return 'prompt';
  if (environment.ios) return 'ios-guide';
  return 'browser-guide';
}

export function isIosDevice(navigatorLike: NavigatorLike): boolean {
  const userAgent = navigatorLike.userAgent ?? '';
  const appleMobile = /iPad|iPhone|iPod/i.test(userAgent);
  const ipadDesktopMode =
    (navigatorLike.platform === 'MacIntel' || /Macintosh/i.test(userAgent)) &&
    (navigatorLike.maxTouchPoints ?? 0) > 1;
  return appleMobile || ipadDesktopMode;
}

export function isStandaloneMode(environment?: StandaloneEnvironment): boolean {
  if (typeof window === 'undefined' && !environment) return false;
  const env: StandaloneEnvironment =
    environment ??
    ({
      navigator: window.navigator,
      matchMedia:
        typeof window.matchMedia === 'function'
          ? window.matchMedia.bind(window)
          : undefined,
    } satisfies StandaloneEnvironment);
  if (env.navigator?.standalone === true) return true;
  return typeof env.matchMedia === 'function' && env.matchMedia('(display-mode: standalone)').matches;
}

export function detectIosFromBrowser(): boolean {
  if (typeof window === 'undefined') return false;
  return isIosDevice(window.navigator);
}

export const IOS_INSTALL_STEP_KEYS = [
  'pwa.iosStepShare',
  'pwa.iosStepAdd',
  'pwa.iosStepConfirm',
] as const;

export function getIosInstallSteps(): readonly string[] {
  return IOS_INSTALL_STEP_KEYS;
}
