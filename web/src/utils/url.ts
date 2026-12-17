export function buildInviteUrl(acceptPath: string, origin: string): string {
  if (/^https?:\/\//i.test(acceptPath)) return acceptPath;
  const path = acceptPath.startsWith('/') ? acceptPath : `/${acceptPath}`;
  return `${origin.replace(/\/+$/, '')}${path}`;
}
