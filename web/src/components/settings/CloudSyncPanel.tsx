import {
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
  type FormEvent,
} from 'react';
import { AlertTriangle, CheckCircle2, CloudDownload, RefreshCw } from 'lucide-react';
import { apiClient } from '../../api/client';
import { ApiError, type CloudSyncStatus } from '../../api/types';
import { useI18n } from '../../i18n/I18nProvider';
import { CopyButton } from '../CopyButton';
import { FormField } from '../FormField';
import { Modal } from '../Modal';
import {
  cloudSyncErrorMessage,
  cloudSyncPhaseLabel,
  cloudSyncStatusError,
  formatCloudSyncLastSync,
  isRateLimitError,
  normalizeCloudSyncStatus,
  toCloudSyncError,
} from '../../utils/cloudSync';
import { dispatchLibraryChanged } from '../../utils/library';

const POLL_INTERVAL_MS = 2_000;
const MAX_POLL_INTERVAL_MS = 15_000;

type ActionKey = 'create' | 'import' | 'enable' | 'retry' | 'syncNow' | null;

function isTerminalPhase(phase: CloudSyncStatus['phase']): boolean {
  return phase === 'ready' || phase === 'error' || phase === 'disabled';
}

function phaseBadgeClass(phase: CloudSyncStatus['phase']): string {
  if (phase === 'ready') return 'badge badge-success';
  if (phase === 'error') return 'badge badge-danger';
  if (phase === 'disabled' || phase === 'offline') return 'badge';
  return 'badge badge-accent';
}

export function CloudSyncPanel() {
  const { t, locale } = useI18n();
  const [status, setStatus] = useState<CloudSyncStatus | null>(null);
  const statusRef = useRef<CloudSyncStatus | null>(null);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<ApiError | null>(null);
  const [action, setAction] = useState<ActionKey>(null);
  const [actionError, setActionError] = useState<ApiError | null>(null);
  const [rateRemaining, setRateRemaining] = useState(0);
  const [pollUntilSettled, setPollUntilSettled] = useState(false);
  const [importCode, setImportCode] = useState('');
  const [importError, setImportError] = useState<string | null>(null);
  const [issuedCode, setIssuedCode] = useState<string | null>(null);
  const [confirmCreateOpen, setConfirmCreateOpen] = useState(false);
  const [announcement, setAnnouncement] = useState('');
  const busyRef = useRef(false);
  const statusEpochRef = useRef(0);
  const hadRateLimitRef = useRef(false);
  const syncNowBaselineRef = useRef<{ lastSync: number | null; pending: number } | null>(null);
  const loadRequestRef = useRef<AbortController | null>(null);
  const importInputRef = useRef<HTMLInputElement>(null);

  const noteRateLimit = useCallback((error: ApiError) => {
    if (!isRateLimitError(error)) return;
    const seconds =
      typeof error.retryAfter === 'number' && Number.isFinite(error.retryAfter)
        ? Math.max(0, Math.ceil(error.retryAfter))
        : 0;
    if (seconds > 0) {
      hadRateLimitRef.current = true;
      setRateRemaining(seconds);
    }
  }, []);

  const applyStatus = useCallback((next: CloudSyncStatus, forceNotify = false) => {
    const previous = statusRef.current;
    statusRef.current = next;
    setStatus(next);
    if (isTerminalPhase(next.phase)) {
      const baseline = syncNowBaselineRef.current;
      if (baseline && next.phase === 'ready') {
        const progressed =
          next.lastSync !== baseline.lastSync || next.pending < baseline.pending;
        if (progressed) {
          syncNowBaselineRef.current = null;
          setPollUntilSettled(false);
        }
      } else {
        syncNowBaselineRef.current = null;
        setPollUntilSettled(false);
      }
    }
    const lastSyncChanged =
      previous !== null && next.lastSync !== null && next.lastSync !== previous.lastSync;
    const drained =
      previous !== null &&
      previous.pending > 0 &&
      next.pending === 0 &&
      next.phase === 'ready';
    if (
      forceNotify ||
      (lastSyncChanged && (next.phase === 'ready' || next.phase === 'syncing')) ||
      drained
    ) {
      dispatchLibraryChanged();
    }
  }, []);

  const armPolling = useCallback((next: CloudSyncStatus) => {
    const continues =
      next.active && (next.phase === 'syncing' || next.pending > 0);
    if (next.available && (!isTerminalPhase(next.phase) || continues)) {
      setPollUntilSettled(true);
    } else {
      setPollUntilSettled(false);
    }
  }, []);

  const loadStatus = useCallback(
    async (options: { silent?: boolean } = {}) => {
      loadRequestRef.current?.abort();
      const controller = new AbortController();
      loadRequestRef.current = controller;
      if (!options.silent) {
        setLoading(true);
        setLoadError(null);
      }
      try {
        const raw = await apiClient.getCloudSyncStatus(controller.signal);
        if (controller.signal.aborted) return;
        const next = normalizeCloudSyncStatus(raw);
        if (options.silent) {
          statusEpochRef.current += 1;
          applyStatus(next);
        } else {
          applyStatus(next);
        }
        setLoadError(null);
        setLoading(false);
      } catch (error: unknown) {
        if (controller.signal.aborted) return;
        const apiError = toCloudSyncError(error);
        if (apiError.code === 'aborted') return;
        noteRateLimit(apiError);
        setLoading(false);
        if (options.silent && statusRef.current) {
          setActionError(apiError);
        } else {
          setLoadError(apiError);
        }
      }
    },
    [applyStatus, noteRateLimit],
  );

  useEffect(() => {
    void loadStatus();
    return () => {
      loadRequestRef.current?.abort();
    };
  }, [loadStatus]);

  useEffect(() => {
    if (rateRemaining > 0) {
      const timer = setTimeout(() => {
        setRateRemaining((value) => Math.max(0, value - 1));
      }, 1000);
      return () => clearTimeout(timer);
    }
    if (hadRateLimitRef.current) {
      hadRateLimitRef.current = false;
      setActionError((current) =>
        current && isRateLimitError(current) ? null : current,
      );
      setLoadError((current) => (current && isRateLimitError(current) ? null : current));
    }
    return undefined;
  }, [rateRemaining]);

  const shouldPoll = Boolean(
    status &&
      (pollUntilSettled ||
        (status.active && (status.phase === 'syncing' || status.pending > 0)) ||
        (!isTerminalPhase(status.phase) &&
          (status.phase === 'syncing' || status.pending > 0 || status.active))),
  );

  useEffect(() => {
    if (!shouldPoll) return undefined;
    let cancelled = false;
    let timer: ReturnType<typeof setTimeout> | undefined;
    let delay = POLL_INTERVAL_MS;
    let inFlight = false;
    const controller = new AbortController();

    const tick = async () => {
      if (cancelled || inFlight) return;
      inFlight = true;
      const epoch = statusEpochRef.current;
      try {
        const raw = await apiClient.getCloudSyncStatus(controller.signal);
        if (cancelled) return;
        delay = POLL_INTERVAL_MS;
        if (epoch === statusEpochRef.current) {
          applyStatus(normalizeCloudSyncStatus(raw));
        }
      } catch (error: unknown) {
        if (cancelled) return;
        const apiError = toCloudSyncError(error);
        if (apiError.code === 'aborted') return;
        delay = Math.min(Math.max(delay * 2, POLL_INTERVAL_MS), MAX_POLL_INTERVAL_MS);
      } finally {
        inFlight = false;
        if (!cancelled && !controller.signal.aborted) {
          timer = setTimeout(() => {
            void tick();
          }, delay);
        }
      }
    };

    timer = setTimeout(() => {
      void tick();
    }, POLL_INTERVAL_MS);

    return () => {
      cancelled = true;
      controller.abort();
      if (timer) clearTimeout(timer);
    };
  }, [shouldPoll, applyStatus]);

  const beginAction = (next: ActionKey): boolean => {
    if (busyRef.current) return false;
    busyRef.current = true;
    setAction(next);
    setActionError(null);
    setAnnouncement('');
    return true;
  };

  const endAction = () => {
    busyRef.current = false;
    setAction(null);
  };

  const closeCreateDialog = useCallback(() => {
    if (busyRef.current) return;
    setConfirmCreateOpen(false);
  }, []);

  const dismissRecoveryCode = useCallback(() => {
    setIssuedCode(null);
  }, []);

  const openCreateConfirm = () => {
    if (busyRef.current || rateRemaining > 0) return;
    setActionError(null);
    setConfirmCreateOpen(true);
  };

  const handleCreateCode = async () => {
    if (!beginAction('create')) return;
    try {
      const raw = await apiClient.createCloudSyncRecoveryCode();
      const recoveryCode = typeof raw.recoveryCode === 'string' ? raw.recoveryCode : '';
      if (!recoveryCode) {
        throw new ApiError('The server returned an invalid recovery code.', {
          code: 'invalid_response',
        });
      }
      const next = normalizeCloudSyncStatus(raw.status);
      statusEpochRef.current += 1;
      applyStatus(next);
      armPolling(next);
      setConfirmCreateOpen(false);
      setIssuedCode(recoveryCode);
    } catch (error: unknown) {
      const apiError = toCloudSyncError(error);
      if (apiError.code !== 'aborted') {
        noteRateLimit(apiError);
        setActionError(apiError);
        setConfirmCreateOpen(false);
        if (apiError.code === 'recovery_key_exists') {
          await loadStatus({ silent: true });
        }
      }
    } finally {
      endAction();
    }
  };

  const handleImport = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (busyRef.current || rateRemaining > 0) return;
    const trimmed = importCode.trim();
    if (!trimmed) {
      setImportError(t('cloudSync.importRequired'));
      importInputRef.current?.focus();
      return;
    }
    if (!beginAction('import')) return;
    setImportError(null);
    try {
      const raw = await apiClient.importCloudSyncRecoveryCode({ recoveryCode: trimmed });
      const next = normalizeCloudSyncStatus(raw.status);
      statusEpochRef.current += 1;
      setImportCode('');
      setImportError(null);
      applyStatus(next, true);
      armPolling(next);
      setAnnouncement(t('cloudSync.importSuccess'));
    } catch (error: unknown) {
      const apiError = toCloudSyncError(error);
      if (apiError.code !== 'aborted') {
        noteRateLimit(apiError);
        setActionError(apiError);
      }
    } finally {
      endAction();
    }
  };

  const handleEnable = async () => {
    if (!beginAction('enable')) return;
    try {
      const raw = await apiClient.enableCloudSync();
      const next = normalizeCloudSyncStatus(raw.status);
      statusEpochRef.current += 1;
      applyStatus(next, true);
      armPolling(next);
      setAnnouncement(t('cloudSync.enabledSuccess'));
    } catch (error: unknown) {
      const apiError = toCloudSyncError(error);
      if (apiError.code !== 'aborted') {
        noteRateLimit(apiError);
        setActionError(apiError);
      }
    } finally {
      endAction();
    }
  };

  const handleRetry = async () => {
    if (busyRef.current || rateRemaining > 0) return;
    if (!beginAction('retry')) return;
    try {
      const raw = await apiClient.retryCloudSync();
      const next = normalizeCloudSyncStatus(raw.status);
      statusEpochRef.current += 1;
      applyStatus(next);
      armPolling(next);
    } catch (error: unknown) {
      const apiError = toCloudSyncError(error);
      if (apiError.code !== 'aborted') {
        noteRateLimit(apiError);
        setActionError(apiError);
      }
    } finally {
      endAction();
    }
  };

  const handleSyncNow = async () => {
    if (busyRef.current || rateRemaining > 0) return;
    if (!beginAction('syncNow')) return;
    const baseline = statusRef.current;
    try {
      const raw = await apiClient.retryCloudSync();
      const next = normalizeCloudSyncStatus(raw.status);
      statusEpochRef.current += 1;
      if (baseline) {
        syncNowBaselineRef.current = {
          lastSync: baseline.lastSync,
          pending: baseline.pending,
        };
      }
      applyStatus(next);
      setPollUntilSettled(syncNowBaselineRef.current !== null);
    } catch (error: unknown) {
      const apiError = toCloudSyncError(error);
      if (apiError.code !== 'aborted') {
        noteRateLimit(apiError);
        setActionError(apiError);
        syncNowBaselineRef.current = null;
        setPollUntilSettled(false);
      }
    } finally {
      endAction();
    }
  };

  const formattedLastSync = useMemo(
    () => (status ? formatCloudSyncLastSync(status.lastSync, locale) : null),
    [status, locale],
  );
  const busy = action !== null;
  const actionsDisabled = busy || rateRemaining > 0;
  const canSyncNow = Boolean(
    status && status.enabled && status.keyConfigured && status.phase !== 'syncing',
  );

  return (
    <section
      className="cloudsync-panel stack"
      aria-label={t('cloudSync.regionLabel')}
      aria-busy={loading || busy}
      data-phase={status?.phase}
    >
      {loading && !status && (
        <div className="spinner-row" role="status" aria-live="polite">
          <span className="spinner" aria-hidden="true" />
          <span>{t('cloudSync.loading')}</span>
        </div>
      )}

      {loadError && !status && (
        <div className="alert alert-danger" role="alert" aria-live="assertive">
          <strong>{t('cloudSync.loadError')}</strong>
          <p>{cloudSyncErrorMessage(t, loadError, rateRemaining)}</p>
          <div className="actions">
            <button
              type="button"
              className="button"
              onClick={() => void loadStatus()}
              disabled={loading || rateRemaining > 0}
              aria-busy={loading}
            >
              <RefreshCw size={18} aria-hidden="true" />
              {t('cloudSync.retry')}
            </button>
          </div>
        </div>
      )}

      {status && (
        <>
          <div className="section-heading-row cloudsync-header">
            <div className="cloudsync-status-label">
              <span className="field-label">{t('cloudSync.statusLabel')}</span>
              <span
                className={phaseBadgeClass(status.phase)}
                role="status"
                aria-live="polite"
                data-phase={status.phase}
              >
                {cloudSyncPhaseLabel(t, status.phase)}
              </span>
            </div>
          </div>

          {loadError && (
            <div className="alert alert-warning" role="alert">
              <p>{cloudSyncErrorMessage(t, loadError, rateRemaining)}</p>
              <div className="actions">
                <button
                  type="button"
                  className="button"
                  onClick={() => void loadStatus()}
                  disabled={loading || rateRemaining > 0}
                >
                  <RefreshCw size={18} aria-hidden="true" />
                  {t('cloudSync.retry')}
                </button>
              </div>
            </div>
          )}

          <dl className="status-list">
            <div className="status-row">
              <dt>{t('cloudSync.lastSyncLabel')}</dt>
              <dd>
                {formattedLastSync ?? t('cloudSync.lastSyncNever')}
              </dd>
            </div>
            <div className="status-row">
              <dt>{t('cloudSync.pendingLabel')}</dt>
              <dd>{t('cloudSync.pendingValue', { count: status.pending })}</dd>
            </div>
            <div className="status-row">
              <dt>{t('cloudSync.keyLabel')}</dt>
              <dd>
                {status.keyConfigured
                  ? t('cloudSync.keyConfiguredYes')
                  : t('cloudSync.keyConfiguredNo')}
              </dd>
            </div>
          </dl>

          {canSyncNow && (
            <div className="actions">
              <button
                type="button"
                className="button"
                onClick={() => void handleSyncNow()}
                disabled={actionsDisabled}
                aria-busy={action === 'syncNow'}
              >
                <RefreshCw size={18} aria-hidden="true" />
                {action === 'syncNow' ? t('cloudSync.syncingNow') : t('cloudSync.syncNow')}
              </button>
            </div>
          )}

          {!status.available && (
            <div className="alert alert-warning" role="note">
              <p>{t('cloudSync.unavailableNotice')}</p>
            </div>
          )}

          {status.restoreOnly && (
            <div className="alert alert-warning" role="note">
              <p>{t('cloudSync.restoreOnlyNotice')}</p>
            </div>
          )}

          {status.keyConfigured &&
            (status.restoreOnly || !status.enabled || status.phase === 'disabled') && (
            <div className="alert alert-warning stack" role="status" aria-live="polite">
              <p>
                {status.restoreOnly || status.phase === 'disabled'
                  ? t('cloudSync.enableRestoreOnlyBody')
                  : t('cloudSync.disabledNotice')}
              </p>
              <div className="actions">
                <button
                  type="button"
                  className="button button-primary"
                  onClick={() => void handleEnable()}
                  disabled={actionsDisabled}
                  aria-busy={action === 'enable'}
                >
                  <RefreshCw size={18} aria-hidden="true" />
                  {action === 'enable'
                    ? t('cloudSync.enabling')
                    : t('cloudSync.enableAction')}
                </button>
              </div>
            </div>
          )}

          {status.phase === 'error' && (
            <div className="alert alert-danger stack" role="alert" aria-live="assertive">
              <strong>{t('cloudSync.errorTitle')}</strong>
              <p>{cloudSyncStatusError(t, status.error)}</p>
              {actionError && (
                <p>{cloudSyncErrorMessage(t, actionError, rateRemaining)}</p>
              )}
              <div className="actions">
                <button
                  type="button"
                  className="button"
                  onClick={() => void handleRetry()}
                  disabled={actionsDisabled}
                  aria-busy={action === 'retry'}
                >
                  <RefreshCw size={18} aria-hidden="true" />
                  {action === 'retry' ? t('cloudSync.retrying') : t('cloudSync.retry')}
                </button>
              </div>
            </div>
          )}

          {!status.keyConfigured && (
            <section className="cloudsync-setup stack" aria-labelledby="cloudsync-setup-title">
              <div>
                <h3 id="cloudsync-setup-title" className="section-title">
                  {t('cloudSync.setupTitle')}
                </h3>
                <p className="muted">{t('cloudSync.setupBody')}</p>
              </div>
              <div className="actions">
                <button
                  type="button"
                  className="button button-primary"
                  onClick={openCreateConfirm}
                  disabled={actionsDisabled}
                  aria-busy={action === 'create'}
                >
                  <CloudDownload size={18} aria-hidden="true" />
                  {action === 'create'
                    ? t('cloudSync.creating')
                    : t('cloudSync.createAction')}
                </button>
              </div>
              <form className="form-stack" onSubmit={(event) => void handleImport(event)} noValidate>
                <FormField
                  ref={importInputRef}
                  id="cloudsync-import-code"
                  label={t('cloudSync.importLabel')}
                  hint={t('cloudSync.importHint')}
                  name="recoveryCode"
                  className="code-input"
                  autoComplete="off"
                  autoCapitalize="off"
                  spellCheck={false}
                  value={importCode}
                  onChange={(event) => {
                    setImportCode(event.target.value);
                    if (importError) setImportError(null);
                  }}
                  error={importError ?? undefined}
                  disabled={actionsDisabled}
                />
                <div className="actions">
                  <button
                    type="submit"
                    className="button"
                    disabled={actionsDisabled}
                    aria-busy={action === 'import'}
                  >
                    <CloudDownload size={18} aria-hidden="true" />
                    {action === 'import'
                      ? t('cloudSync.importing')
                      : t('cloudSync.importAction')}
                  </button>
                </div>
              </form>
            </section>
          )}

          {announcement && (
            <p className="alert alert-success" role="status" aria-live="polite">
              <CheckCircle2 size={18} aria-hidden="true" /> {announcement}
            </p>
          )}

          {actionError && status.phase !== 'error' && (
            <div className="alert alert-danger" role="alert" aria-live="assertive">
              <p>{cloudSyncErrorMessage(t, actionError, rateRemaining)}</p>
            </div>
          )}
        </>
      )}

      <Modal
        open={confirmCreateOpen}
        titleId="cloudsync-create-title"
        closeLabel={t('cloudSync.close')}
        onClose={closeCreateDialog}
      >
        <div className="modal-header">
          <h2 id="cloudsync-create-title">{t('cloudSync.createConfirmTitle')}</h2>
          <p>{t('cloudSync.createConfirmBody')}</p>
        </div>
        <div className="alert alert-warning" role="note">
          <p>
            <AlertTriangle size={18} aria-hidden="true" /> {t('cloudSync.createWarning')}
          </p>
        </div>
        <div className="modal-actions">
          <button
            type="button"
            className="button button-primary"
            onClick={() => void handleCreateCode()}
            disabled={action !== null || rateRemaining > 0}
            aria-busy={action === 'create'}
          >
            <CloudDownload size={18} aria-hidden="true" />
            {action === 'create'
              ? t('cloudSync.creating')
              : t('cloudSync.createConfirmAction')}
          </button>
          <button
            type="button"
            className="button"
            onClick={closeCreateDialog}
            disabled={action === 'create'}
          >
            {t('cloudSync.cancel')}
          </button>
        </div>
      </Modal>

      {issuedCode !== null && (
        <Modal
          open
          titleId="cloudsync-code-title"
          closeLabel={t('cloudSync.close')}
          onClose={dismissRecoveryCode}
        >
          <div className="modal-header">
            <h2 id="cloudsync-code-title">{t('cloudSync.codeTitle')}</h2>
            <p>{t('cloudSync.codeBody')}</p>
          </div>
          <div className="alert alert-warning" role="alert" id="cloudsync-code-warning">
            <p>
              <AlertTriangle size={18} aria-hidden="true" /> {t('cloudSync.codeWarning')}
            </p>
          </div>
          <div className="field">
            <label className="field-label" htmlFor="cloudsync-issued-code">
              {t('cloudSync.codeLabel')}
            </label>
            <div className="secret-row">
              <input
                id="cloudsync-issued-code"
                className="input code-input"
                readOnly
                value={issuedCode}
                aria-describedby="cloudsync-code-warning"
                autoComplete="off"
                spellCheck={false}
                onFocus={(event) => event.currentTarget.select()}
              />
              <CopyButton
                text={issuedCode}
                label={t('cloudSync.copyCode')}
                ariaLabel={t('auth.copyLabel', { label: t('cloudSync.codeLabel') })}
              />
            </div>
          </div>
          <div className="modal-actions">
            <button
              type="button"
              className="button button-primary"
              onClick={dismissRecoveryCode}
            >
              {t('cloudSync.codeClose')}
            </button>
          </div>
        </Modal>
      )}
    </section>
  );
}
