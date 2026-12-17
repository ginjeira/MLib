export const API_PATH_PREFIX = '/api';

export const HEALTH_PATH = '/healthz';

export const SHELL_ONLY_NAVIGATE_FALLBACK = '/index.html';

export const SHELL_ONLY_NAVIGATE_FALLBACK_DENYLIST: RegExp[] = [
  /^\/api(?:\/|$)/,
  /^\/healthz(?:\/|$)/,
];

export const SHELL_ONLY_RUNTIME_CACHING: never[] = [];

export function isShellOnlyExcludedPath(pathname: string): boolean {
  const normalized = pathname.split('?')[0] ?? pathname;
  return (
    normalized === API_PATH_PREFIX ||
    normalized.startsWith(`${API_PATH_PREFIX}/`) ||
    normalized === HEALTH_PATH ||
    normalized.startsWith(`${HEALTH_PATH}/`)
  );
}
