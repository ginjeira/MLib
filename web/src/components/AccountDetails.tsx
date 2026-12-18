import { useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { LogOut, RefreshCw } from 'lucide-react';
import { apiClient } from '../api/client';
import type { ApiError } from '../api/types';
import { useAuth } from '../auth/AuthProvider';
import { useI18n } from '../i18n/I18nProvider';
import { onboardingErrorMessage, toApiError } from '../utils/onboarding';
import { roleLabel, setupStateLabel } from '../utils/labels';

export function AccountDetails() {
  const { account, profile, logout, refresh, status } = useAuth();
  const { t } = useI18n();
  const navigate = useNavigate();
  const [busy, setBusy] = useState(false);
  const [reconfigureBusy, setReconfigureBusy] = useState(false);
  const [reconfigureError, setReconfigureError] = useState<ApiError | null>(null);

  if (!account) return null;

  const handleLogout = async () => {
    setBusy(true);
    try {
      await logout();
    } finally {
      setBusy(false);
    }
  };

  const canReconfigure =
    status === 'authenticated' && profile?.setupState === 'ready';

  const handleReconfigure = async () => {
    if (reconfigureBusy) return;
    setReconfigureBusy(true);
    setReconfigureError(null);
    try {
      await apiClient.reconfigureOnboarding();
      await refresh();
      setReconfigureBusy(false);
      navigate('/onboarding');
    } catch (error: unknown) {
      setReconfigureError(toApiError(error));
      setReconfigureBusy(false);
    }
  };

  return (
    <div className="stack">
      <dl className="status-list">
        <div className="status-row">
          <dt>{t('account.displayName')}</dt>
          <dd>{account.displayName}</dd>
        </div>
        <div className="status-row">
          <dt>{t('account.username')}</dt>
          <dd>{account.username}</dd>
        </div>
        <div className="status-row">
          <dt>{t('account.role')}</dt>
          <dd>{roleLabel(t, account.role)}</dd>
        </div>
        <div className="status-row">
          <dt>{t('account.profile')}</dt>
          <dd>{profile?.name ?? t('admin.noValue')}</dd>
        </div>
        <div className="status-row">
          <dt>{t('account.setupState')}</dt>
          <dd>{setupStateLabel(t, profile?.setupState)}</dd>
        </div>
      </dl>
      {reconfigureError && (
        <div className="alert alert-danger" role="alert" aria-live="assertive">
          <p>{onboardingErrorMessage(t, reconfigureError)}</p>
          <p className="error-code">
            {t('settings.errorCode')}: {reconfigureError.code}
          </p>
        </div>
      )}
      <div className="actions">
        <Link to="/onboarding" className="button">
          {t('account.onboardingLink')}
        </Link>
        {canReconfigure && (
          <button
            type="button"
            className="button"
            onClick={() => void handleReconfigure()}
            disabled={reconfigureBusy}
            aria-busy={reconfigureBusy}
          >
            <RefreshCw size={18} aria-hidden="true" />
            {reconfigureBusy ? t('onboarding.reconfiguring') : t('onboarding.reconfigure')}
          </button>
        )}
        <button type="button" className="button" onClick={handleLogout} disabled={busy}>
          <LogOut size={18} aria-hidden="true" />
          {busy ? t('auth.logoutPending') : t('auth.logout')}
        </button>
      </div>
    </div>
  );
}
