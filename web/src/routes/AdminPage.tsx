import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react';
import { AlertTriangle, Plus, RefreshCw } from 'lucide-react';
import { apiClient } from '../api/client';
import {
  ApiError,
  isApiError,
  type AccountRole,
  type AdminAccountListItem,
  type AdminCreateAccountResponse,
  type InviteInfo,
} from '../api/types';
import { ConfirmDialog } from '../components/ConfirmDialog';
import { CopyButton } from '../components/CopyButton';
import { FormField } from '../components/FormField';
import { useI18n } from '../i18n/I18nProvider';
import type { TranslationKey } from '../i18n/translations';
import { formatDateTime, roleLabel, setupStateLabel } from '../utils/labels';
import { buildInviteUrl } from '../utils/url';

type LoadState =
  | { status: 'loading' }
  | { status: 'success'; accounts: AdminAccountListItem[] }
  | { status: 'error'; error: ApiError };

function toApiError(error: unknown): ApiError {
  return isApiError(error)
    ? error
    : new ApiError('Unexpected server error.', { code: 'unknown', cause: error });
}

function adminErrorTitle(
  t: (key: TranslationKey, params?: Record<string, string | number>) => string,
  error: ApiError,
): string {
  const code = error.code.toLowerCase();
  if (code.includes('last_admin')) return t('admin.error.lastAdmin');
  if (code.includes('self')) return t('admin.error.self');
  if (code === 'forbidden' || error.status === 403) return t('admin.error.forbidden');
  return t('admin.actionErrorTitle');
}

function toListItem(
  account: AdminCreateAccountResponse['account'],
  invite?: InviteInfo,
): AdminAccountListItem {
  return {
    ...account,
    setupState: account.setupState ?? 'pending_telegram',
    profileId: account.profileId ?? '',
    createdAt: account.createdAt ?? new Date().toISOString(),
    lastLoginAt: account.lastLoginAt ?? null,
    inviteExpiresAt: account.inviteExpiresAt ?? invite?.expiresAt ?? null,
  };
}

export function AdminPage() {
  const { t, locale } = useI18n();
  const [loadState, setLoadState] = useState<LoadState>({ status: 'loading' });
  const [username, setUsername] = useState('');
  const [displayName, setDisplayName] = useState('');
  const [role, setRole] = useState<AccountRole>('listener');
  const [createErrors, setCreateErrors] = useState<Record<string, string>>({});
  const [createError, setCreateError] = useState<ApiError | null>(null);
  const [creating, setCreating] = useState(false);
  const [invite, setInvite] = useState<InviteInfo | null>(null);
  const [actionError, setActionError] = useState<ApiError | null>(null);
  const [busyAction, setBusyAction] = useState<string | null>(null);
  const [announcement, setAnnouncement] = useState('');
  const [confirming, setConfirming] = useState<AdminAccountListItem | null>(null);
  const usernameRef = useRef<HTMLInputElement>(null);
  const displayNameRef = useRef<HTMLInputElement>(null);
  const requestRef = useRef<AbortController | null>(null);

  const load = useCallback(() => {
    requestRef.current?.abort();
    const controller = new AbortController();
    requestRef.current = controller;
    setLoadState({ status: 'loading' });
    apiClient
      .getAdminAccounts(controller.signal)
      .then((response) => {
        if (!controller.signal.aborted) {
          setLoadState({ status: 'success', accounts: response.accounts });
        }
      })
      .catch((error: unknown) => {
        if (controller.signal.aborted) return;
        if (isApiError(error) && error.code === 'aborted') return;
        setLoadState({ status: 'error', error: toApiError(error) });
      });
  }, []);

  useEffect(() => {
    load();
    return () => requestRef.current?.abort();
  }, [load]);

  const handleCreate = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    const errors: Record<string, string> = {};
    if (!username.trim()) errors.username = t('admin.validation.usernameRequired');
    if (!displayName.trim()) errors.displayName = t('admin.validation.displayNameRequired');
    setCreateErrors(errors);
    if (errors.username) {
      usernameRef.current?.focus();
      return;
    }
    if (errors.displayName) {
      displayNameRef.current?.focus();
      return;
    }
    setCreating(true);
    setCreateError(null);
    setActionError(null);
    setAnnouncement('');
    try {
      const response = await apiClient.createAdminAccount({
        username: username.trim(),
        displayName: displayName.trim(),
        role,
      });
      setInvite(response.invite);
      const listItem = toListItem(response.account, response.invite);
      setLoadState((previous) =>
        previous.status === 'success'
          ? { status: 'success', accounts: [...previous.accounts, listItem] }
          : { status: 'success', accounts: [listItem] },
      );
      setUsername('');
      setDisplayName('');
      setRole('listener');
      setAnnouncement(t('admin.inviteTitle'));
    } catch (error) {
      setCreateError(toApiError(error));
    } finally {
      setCreating(false);
    }
  };

  const handleToggle = async (account: AdminAccountListItem) => {
    const disabling = account.status === 'active';
    setBusyAction(account.id);
    setActionError(null);
    setAnnouncement('');
    try {
      const response = disabling
        ? await apiClient.disableAccount(account.id)
        : await apiClient.enableAccount(account.id);
      setLoadState((previous) =>
        previous.status === 'success'
          ? {
              status: 'success',
              accounts: previous.accounts.map((item) =>
                item.id === account.id ? { ...item, ...response.account } : item,
              ),
            }
          : previous,
      );
      setAnnouncement(
        t(disabling ? 'admin.disableSuccess' : 'admin.enableSuccess', {
          username: account.username,
        }),
      );
    } catch (error) {
      setActionError(toApiError(error));
    } finally {
      setBusyAction(null);
    }
  };

  const handleRevoke = async () => {
    if (!confirming) return;
    const target = confirming;
    setBusyAction('revoke');
    setActionError(null);
    setAnnouncement('');
    try {
      await apiClient.revokeAccountSessions(target.id);
      setAnnouncement(t('admin.revokeSuccess', { username: target.username }));
    } catch (error) {
      setActionError(toApiError(error));
    } finally {
      setConfirming(null);
      setBusyAction(null);
    }
  };

  const accounts = loadState.status === 'success' ? loadState.accounts : [];
  const inviteUrl = invite
    ? buildInviteUrl(
        invite.acceptPath || `/invite?token=${encodeURIComponent(invite.token)}`,
        typeof window !== 'undefined' ? window.location.origin : '',
      )
    : '';

  return (
    <section className="page">
      <header className="page-header">
        <p className="eyebrow">{t('nav.admin')}</p>
        <h1>{t('admin.title')}</h1>
        <p className="lede">{t('admin.description')}</p>
      </header>

      <section className="card stack" aria-labelledby="admin-create-title">
        <div className="card-header">
          <h2 id="admin-create-title">{t('admin.createTitle')}</h2>
          <p>{t('admin.createDescription')}</p>
        </div>
        {createError && (
          <div className="alert alert-danger" role="alert">
            <strong>{t('admin.createError')}</strong>
            <p>{createError.message}</p>
            <p className="error-code">
              {t('settings.errorCode')}: {createError.code}
            </p>
          </div>
        )}
        <form className="form-grid" onSubmit={handleCreate} noValidate>
          <FormField
            ref={usernameRef}
            id="admin-create-username"
            label={t('admin.username')}
            name="username"
            autoComplete="off"
            value={username}
            onChange={(event) => setUsername(event.target.value)}
            error={createErrors.username}
            required
          />
          <FormField
            ref={displayNameRef}
            id="admin-create-display-name"
            label={t('admin.displayName')}
            name="displayName"
            autoComplete="off"
            value={displayName}
            onChange={(event) => setDisplayName(event.target.value)}
            error={createErrors.displayName}
            required
          />
          <div className="field">
            <label className="field-label" htmlFor="admin-create-role">
              {t('admin.role')}
            </label>
            <select
              id="admin-create-role"
              className="input"
              value={role}
              onChange={(event) => setRole(event.target.value as AccountRole)}
            >
              <option value="listener">{t('admin.roleListener')}</option>
            </select>
          </div>
          <div className="form-actions">
            <button type="submit" className="button button-primary" disabled={creating}>
              <Plus size={18} aria-hidden="true" />
              {creating ? t('admin.creating') : t('admin.createSubmit')}
            </button>
          </div>
        </form>
      </section>

      {invite && (
        <section className="card stack invite-panel" aria-labelledby="admin-invite-title">
          <div className="card-header">
            <h2 id="admin-invite-title">{t('admin.inviteTitle')}</h2>
            <p>{t('admin.inviteWarning')}</p>
          </div>
          <div className="alert alert-warning" role="note">
            <p>
              <AlertTriangle size={18} aria-hidden="true" /> {t('admin.inviteWarning')}
            </p>
            <p className="muted">{t('admin.inviteExpires', { date: formatDateTime(invite.expiresAt, locale) })}</p>
          </div>
          <div className="field">
            <label className="field-label" htmlFor="admin-invite-link">
              {t('admin.inviteLinkLabel')}
            </label>
            <div className="secret-row">
              <input
                id="admin-invite-link"
                className="input code-input"
                readOnly
                value={inviteUrl}
                onFocus={(event) => event.currentTarget.select()}
              />
              <CopyButton
                text={inviteUrl}
                ariaLabel={t('auth.copyLabel', { label: t('admin.inviteLinkLabel') })}
              />
            </div>
          </div>
          <div className="field">
            <span className="field-label">{t('admin.inviteTokenLabel')}</span>
            <code className="invite-token">{invite.token}</code>
          </div>
          <div className="actions">
            <button type="button" className="button" onClick={() => setInvite(null)}>
              {t('admin.dismiss')}
            </button>
          </div>
        </section>
      )}

      {announcement && (
        <p className="alert alert-success" role="status" aria-live="polite">
          {announcement}
        </p>
      )}

      {actionError && (
        <div className="alert alert-danger" role="alert">
          <strong>{adminErrorTitle(t, actionError)}</strong>
          <p>{actionError.message}</p>
          <p className="error-code">
            {t('settings.errorCode')}: {actionError.code}
          </p>
        </div>
      )}

      <section className="card stack" aria-labelledby="admin-accounts-title">
        <div className="section-heading-row">
          <div className="card-header">
            <h2 id="admin-accounts-title">{t('admin.title')}</h2>
          </div>
          <button type="button" className="button" onClick={load}>
            <RefreshCw size={18} aria-hidden="true" />
            {t('admin.refresh')}
          </button>
        </div>

        {loadState.status === 'loading' && (
          <div className="spinner-row" role="status">
            <span className="spinner" aria-hidden="true" />
            <span>{t('admin.loading')}</span>
          </div>
        )}

        {loadState.status === 'error' && (
          <div className="alert alert-danger" role="alert">
            <strong>{t('admin.errorTitle')}</strong>
            <p>{loadState.error.message}</p>
            <p className="muted">{t('admin.errorHint')}</p>
            <p className="error-code">
              {t('settings.errorCode')}: {loadState.error.code}
            </p>
            <div className="actions">
              <button type="button" className="button" onClick={load}>
                {t('admin.retry')}
              </button>
            </div>
          </div>
        )}

        {loadState.status === 'success' && accounts.length === 0 && (
          <div className="placeholder">
            <h3>{t('admin.emptyTitle')}</h3>
            <p>{t('admin.emptyBody')}</p>
          </div>
        )}

        {loadState.status === 'success' && accounts.length > 0 && (
          <div className="table-wrap">
            <table className="data-table">
              <caption className="visually-hidden">{t('admin.tableLabel')}</caption>
              <thead>
                <tr>
                  <th scope="col">{t('admin.colAccount')}</th>
                  <th scope="col">{t('admin.colRole')}</th>
                  <th scope="col">{t('admin.colStatus')}</th>
                  <th scope="col">{t('admin.colSetup')}</th>
                  <th scope="col">{t('admin.colActions')}</th>
                </tr>
              </thead>
              <tbody>
                {accounts.map((account) => {
                  const active = account.status === 'active';
                  const statusText = active
                    ? t('admin.statusActive')
                    : account.status === 'invited'
                      ? t('admin.statusInvited')
                      : account.status === 'disabled'
                        ? t('admin.statusDisabled')
                        : account.status;
                  return (
                    <tr key={account.id}>
                      <th scope="row">
                        <span className="account-cell">
                          <span className="account-cell-name">{account.displayName}</span>
                          <span className="muted">@{account.username}</span>
                        </span>
                      </th>
                      <td>{roleLabel(t, account.role)}</td>
                      <td>
                        <span className={`badge ${active ? 'badge-success' : 'badge-danger'}`}>
                          {statusText}
                        </span>
                      </td>
                      <td>{setupStateLabel(t, account.setupState)}</td>
                      <td>
                        <div className="row-actions">
                          {account.status !== 'invited' && (
                            <button
                              type="button"
                              className="button"
                              aria-label={
                                active
                                  ? t('admin.disableLabel', { username: account.username })
                                  : t('admin.enableLabel', { username: account.username })
                              }
                              onClick={() => void handleToggle(account)}
                              disabled={busyAction !== null}
                            >
                              {active ? t('admin.disable') : t('admin.enable')}
                            </button>
                          )}
                          <button
                            type="button"
                            className="button"
                            aria-label={t('admin.revokeLabel', { username: account.username })}
                            onClick={() => setConfirming(account)}
                            disabled={busyAction !== null}
                          >
                            {t('admin.revoke')}
                          </button>
                        </div>
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        )}
      </section>

      <ConfirmDialog
        open={confirming !== null}
        titleId="admin-confirm-revoke-title"
        title={t('admin.confirmRevokeTitle')}
        body={t('admin.confirmRevokeBody', { username: confirming?.username ?? '' })}
        confirmLabel={t('admin.confirmRevokeConfirm')}
        cancelLabel={t('admin.confirmRevokeCancel')}
        destructive
        busy={busyAction === 'revoke'}
        onConfirm={() => void handleRevoke()}
        onCancel={() => setConfirming(null)}
      />
    </section>
  );
}
