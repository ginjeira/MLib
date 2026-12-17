import type { ReactNode } from 'react';
import { Navigate, useLocation } from 'react-router-dom';
import { AppShell } from '../components/AppShell';
import { useI18n } from '../i18n/I18nProvider';
import { ForbiddenPage } from '../routes/ForbiddenPage';
import { useAuth } from './AuthProvider';

const SETUP_ALLOWED_PATHS = ['/onboarding', '/settings', '/account', '/admin'];

function isSetupAllowedPath(pathname: string): boolean {
  return SETUP_ALLOWED_PATHS.some(
    (allowed) => pathname === allowed || pathname.startsWith(`${allowed}/`),
  );
}

export function AuthLoadingScreen() {
  const { t } = useI18n();
  return (
    <main id="main-content" className="auth-loading" tabIndex={-1}>
      <div className="spinner-row" role="status">
        <span className="spinner" aria-hidden="true" />
        <span>{t('auth.loadingSession')}</span>
      </div>
    </main>
  );
}

export function ProtectedLayout() {
  const { status, bootstrapRequired, setupRequired, profile } = useAuth();
  const location = useLocation();

  if (status === 'loading') return <AuthLoadingScreen />;
  if (bootstrapRequired) return <Navigate to="/bootstrap" replace />;
  if (status === 'anonymous') {
    return (
      <Navigate
        to="/login"
        replace
        state={{ from: `${location.pathname}${location.search}` }}
      />
    );
  }
  const needsSetup =
    setupRequired || (profile?.setupState !== undefined && profile.setupState !== 'ready');
  if (needsSetup && !isSetupAllowedPath(location.pathname)) {
    return <Navigate to="/onboarding" replace />;
  }
  return <AppShell />;
}

export function AdminRoute({ children }: { children: ReactNode }) {
  const { account } = useAuth();
  if (account?.role !== 'admin') return <ForbiddenPage />;
  return <>{children}</>;
}
