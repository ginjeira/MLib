import { useState } from 'react';
import { Link } from 'react-router-dom';
import { LogOut } from 'lucide-react';
import { useAuth } from '../auth/AuthProvider';
import { useI18n } from '../i18n/I18nProvider';
import { roleLabel, setupStateLabel } from '../utils/labels';

export function AccountDetails() {
  const { account, profile, logout } = useAuth();
  const { t } = useI18n();
  const [busy, setBusy] = useState(false);

  if (!account) return null;

  const handleLogout = async () => {
    setBusy(true);
    try {
      await logout();
    } finally {
      setBusy(false);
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
      <div className="actions">
        <Link to="/onboarding" className="button">
          {t('account.onboardingLink')}
        </Link>
        <button type="button" className="button" onClick={handleLogout} disabled={busy}>
          <LogOut size={18} aria-hidden="true" />
          {busy ? t('auth.logoutPending') : t('auth.logout')}
        </button>
      </div>
    </div>
  );
}
