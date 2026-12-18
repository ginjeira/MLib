import { useCallback, useEffect, useRef, useState } from 'react';
import { LogOut, RefreshCw } from 'lucide-react';
import { apiClient } from '../api/client';
import type { ApiError, OnboardingStatusResponse } from '../api/types';
import { useAuth } from '../auth/AuthProvider';
import { DestinationPanel } from '../components/onboarding/DestinationPanel';
import { OnboardingSteps } from '../components/onboarding/OnboardingSteps';
import { ReadyPanel } from '../components/onboarding/ReadyPanel';
import { SourcesPanel } from '../components/onboarding/SourcesPanel';
import { TelegramPanel } from '../components/onboarding/TelegramPanel';
import { useI18n } from '../i18n/I18nProvider';
import {
  normalizeOnboardingStatus,
  onboardingErrorMessage,
  toApiError,
  type NormalizedOnboardingStatus,
} from '../utils/onboarding';
import { setupStateLabel } from '../utils/labels';
import { dispatchLibraryChanged } from '../utils/library';

type LoadState =
  | { status: 'loading' }
  | { status: 'success'; data: NormalizedOnboardingStatus }
  | { status: 'error'; error: ApiError };

function useStatusPolling(
  enabled: boolean,
  intervalMs: number,
  onStatus: (status: OnboardingStatusResponse) => void,
  onError: (error: ApiError) => void,
) {
  const onStatusRef = useRef(onStatus);
  const onErrorRef = useRef(onError);
  onStatusRef.current = onStatus;
  onErrorRef.current = onError;

  useEffect(() => {
    if (!enabled) return undefined;
    let cancelled = false;
    let timer: ReturnType<typeof setTimeout> | undefined;
    let delay = intervalMs;
    const controller = new AbortController();

    const tick = async () => {
      try {
        const raw = await apiClient.getOnboardingStatus(controller.signal);
        if (cancelled) return;
        delay = intervalMs;
        onStatusRef.current(raw);
      } catch (error: unknown) {
        if (cancelled) return;
        const apiError = toApiError(error);
        if (apiError.code === 'aborted') return;
        onErrorRef.current(apiError);
        delay = Math.min(Math.max(delay * 2, intervalMs), 15_000);
      } finally {
        if (!cancelled) {
          timer = setTimeout(() => {
            void tick();
          }, delay);
        }
      }
    };

    timer = setTimeout(() => {
      void tick();
    }, intervalMs);

    return () => {
      cancelled = true;
      controller.abort();
      if (timer) clearTimeout(timer);
    };
  }, [enabled, intervalMs]);
}

export function OnboardingPage() {
  const { t } = useI18n();
  const { logout, refresh, account } = useAuth();
  const [loadState, setLoadState] = useState<LoadState>({ status: 'loading' });
  const [actionError, setActionError] = useState<ApiError | null>(null);
  const [pollError, setPollError] = useState<ApiError | null>(null);
  const [actionBusy, setActionBusy] = useState(false);
  const [rateRemaining, setRateRemaining] = useState(0);
  const [loggingOut, setLoggingOut] = useState(false);
  const [outboundEnablePolling, setOutboundEnablePolling] = useState(false);
  const loadRequestRef = useRef<AbortController | null>(null);
  const previousCloudSyncEnabledRef = useRef<boolean | undefined>(undefined);
  const actionBusyRef = useRef(false);
  const readyRefreshedRef = useRef(false);
  const hadRateLimitRef = useRef(false);
  const telegramReconcileRef = useRef<string | null>(null);

  const load = useCallback(
    (showLoading = true) => {
      loadRequestRef.current?.abort();
      const controller = new AbortController();
      loadRequestRef.current = controller;
      if (showLoading) {
        setLoadState({ status: 'loading' });
        setActionError(null);
        setPollError(null);
      }
      apiClient
        .getOnboardingStatus(controller.signal)
        .then((raw) => {
          if (controller.signal.aborted) return;
          setLoadState({ status: 'success', data: normalizeOnboardingStatus(raw) });
        })
        .catch((error: unknown) => {
          if (controller.signal.aborted) return;
          const apiError = toApiError(error);
          if (apiError.code === 'aborted') return;
          if (apiError.status === 401) void refresh();
          if (showLoading) {
            setLoadState({ status: 'error', error: apiError });
          } else {
            setPollError(apiError);
          }
        });
    },
    [refresh],
  );

  useEffect(() => {
    load(true);
    return () => loadRequestRef.current?.abort();
  }, [load]);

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
        current &&
        (current.status === 429 ||
          current.code === 'rate_limited' ||
          current.code === 'flood_wait')
          ? null
          : current,
      );
    }
    return undefined;
  }, [rateRemaining]);

  const data = loadState.status === 'success' ? loadState.data : null;

  useEffect(() => {
    if (!data) {
      readyRefreshedRef.current = false;
      return;
    }
    if (data.state === 'ready') {
      if (!readyRefreshedRef.current) {
        readyRefreshedRef.current = true;
        void refresh();
      }
    } else {
      readyRefreshedRef.current = false;
    }
  }, [data, refresh]);

  const runMutation = useCallback(
    async (
      operation: () => Promise<OnboardingStatusResponse>,
    ): Promise<NormalizedOnboardingStatus | null> => {
      if (actionBusyRef.current) return null;
      actionBusyRef.current = true;
      setActionBusy(true);
      setActionError(null);
      try {
        const raw = await operation();
        const next = normalizeOnboardingStatus(raw);
        setPollError(null);
        setLoadState({ status: 'success', data: next });
        return next;
      } catch (error: unknown) {
        const apiError = toApiError(error);
        if (apiError.code === 'aborted') return null;
        if (apiError.status === 401) void refresh();
        if (
          apiError.status === 429 ||
          apiError.code === 'rate_limited' ||
          apiError.code === 'flood_wait'
        ) {
          if (apiError.retryAfter && apiError.retryAfter > 0) {
            hadRateLimitRef.current = true;
            setRateRemaining(Math.ceil(apiError.retryAfter));
          }
        }
        setActionError(apiError);
        return null;
      } finally {
        actionBusyRef.current = false;
        setActionBusy(false);
      }
    },
    [refresh],
  );

  useEffect(() => {
    if (!data) {
      telegramReconcileRef.current = null;
      return;
    }
    const needsReconcile =
      data.state === 'pending_telegram' &&
      data.telegram?.status === 'ready' &&
      !data.telegramLinked;
    if (!needsReconcile) {
      telegramReconcileRef.current = null;
      return;
    }
    const key = `${data.profile.id}:${data.state}:${data.telegram?.status}`;
    if (telegramReconcileRef.current === key) return;
    telegramReconcileRef.current = key;
    void runMutation(() => apiClient.startTelegram()).then((result) => {
      if (result === null) telegramReconcileRef.current = null;
    });
  }, [data, runMutation]);

  const refreshSilently = useCallback(async (): Promise<boolean> => {
    try {
      const raw = await apiClient.getOnboardingStatus();
      setPollError(null);
      setLoadState({ status: 'success', data: normalizeOnboardingStatus(raw) });
      return true;
    } catch (error: unknown) {
      const apiError = toApiError(error);
      if (apiError.code === 'aborted') return false;
      if (apiError.status === 401) void refresh();
      setPollError(apiError);
      return false;
    }
  }, [refresh]);

  const handlePolledStatus = useCallback((raw: OnboardingStatusResponse) => {
    setPollError(null);
    setActionError(null);
    setLoadState({ status: 'success', data: normalizeOnboardingStatus(raw) });
  }, []);

  const handlePollError = useCallback(
    (error: ApiError) => {
      if (error.status === 401) void refresh();
      setPollError(error);
    },
    [refresh],
  );

  const telegramPolling = Boolean(
    data && data.state === 'pending_telegram' && data.telegram?.status === 'waiting_qr',
  );
  const indexingPolling = Boolean(data && data.indexing.active);
  const cloudSyncPolling = Boolean(
    data &&
      (data.cloudsync.phase === 'syncing' ||
        (data.cloudsync.pending ?? 0) > 0 ||
        (outboundEnablePolling &&
          data.cloudsync.enabled !== true &&
          data.cloudsync.phase !== 'error')),
  );

  useStatusPolling(telegramPolling, 1500, handlePolledStatus, handlePollError);
  useStatusPolling(indexingPolling, 1500, handlePolledStatus, handlePollError);
  useStatusPolling(cloudSyncPolling, 2000, handlePolledStatus, handlePollError);

  useEffect(() => {
    if (!data) return;
    if (data.cloudsync.enabled === true) {
      setOutboundEnablePolling(false);
    }
    const enabled = data.cloudsync.enabled;
    if (enabled === true && previousCloudSyncEnabledRef.current === false) {
      dispatchLibraryChanged();
    }
    previousCloudSyncEnabledRef.current = enabled;
  }, [data]);

  const handleLogout = async () => {
    setLoggingOut(true);
    try {
      await logout();
    } finally {
      setLoggingOut(false);
    }
  };

  const handleTelegramLogout = async () => {
    await runMutation(() => apiClient.logoutTelegram());
  };

  const handleCloudSync = async (
    mode: 'skip' | 'restore',
    recoveryCode?: string,
  ): Promise<boolean> => {
    const result = await runMutation(() =>
      apiClient.updateCloudSync(
        mode === 'restore' ? { mode, recoveryCode } : { mode },
      ),
    );
    if (result !== null && mode === 'restore') {
      dispatchLibraryChanged();
    }
    return result !== null;
  };

  const handleEnableOnboardingCloudSync = async (): Promise<boolean> => {
    const result = await runMutation(() => apiClient.enableOnboardingCloudSync());
    if (result === null) return false;
    dispatchLibraryChanged();
    const sync = result.cloudsync;
    const stillEnabling = Boolean(
      sync.enabled === false ||
        sync.phase === 'syncing' ||
        (sync.pending !== undefined && sync.pending > 0),
    );
    setOutboundEnablePolling(stillEnabling);
    return true;
  };

  const handleSaveSources = async (sourceIds: string[]): Promise<boolean> => {
    const result = await runMutation(() =>
      apiClient.setOnboardingSources({ sourceIds }),
    );
    return result !== null;
  };

  const handleComplete = async (): Promise<boolean> => {
    const result = await runMutation(() => apiClient.completeOnboarding());
    if (result !== null) {
      dispatchLibraryChanged();
    }
    return result !== null;
  };

  const handleReconfigure = async (): Promise<boolean> => {
    const result = await runMutation(() => apiClient.reconfigureOnboarding());
    if (result === null) return false;
    await refresh();
    return true;
  };

  return (
    <section className="page onboarding-page">
      <header className="page-header">
        <p className="eyebrow">{t('nav.onboarding')}</p>
        <h1>{t('onboarding.title')}</h1>
        <p className="lede">{t('onboarding.description')}</p>
      </header>

      {loadState.status === 'loading' && (
        <div className="card">
          <div className="spinner-row" role="status">
            <span className="spinner" aria-hidden="true" />
            <span>{t('onboarding.loading')}</span>
          </div>
        </div>
      )}

      {loadState.status === 'error' && (
        <div className="alert alert-danger" role="alert" aria-live="assertive">
          <strong>{t('onboarding.errorTitle')}</strong>
          <p>{onboardingErrorMessage(t, loadState.error, rateRemaining)}</p>
          <p className="muted">{t('onboarding.errorHint')}</p>
          <p className="error-code">
            {t('settings.errorCode')}: {loadState.error.code}
          </p>
          <div className="actions">
            <button type="button" className="button" onClick={() => load(true)}>
              <RefreshCw size={18} aria-hidden="true" />
              {t('onboarding.retry')}
            </button>
            <button
              type="button"
              className="button"
              onClick={() => void handleLogout()}
              disabled={loggingOut}
            >
              <LogOut size={18} aria-hidden="true" />
              {loggingOut ? t('auth.logoutPending') : t('auth.logout')}
            </button>
          </div>
        </div>
      )}

      {loadState.status === 'success' && data && (
        <>
          <section className="card stack onboarding-account-card">
            <div className="section-heading-row">
              <div className="card-header">
                <h2 id="onboarding-account-title">{t('onboarding.accountTitle')}</h2>
              </div>
              <div className="onboarding-status-badge">
                <span className="field-label">{t('onboarding.stateLabel')}</span>
                <span className="badge badge-accent" role="status">
                  {setupStateLabel(t, data.state)}
                </span>
              </div>
            </div>
            <dl className="status-list">
              <div className="status-row">
                <dt>{t('onboarding.profileLabel')}</dt>
                <dd>{data.profile.name}</dd>
              </div>
              {account && (
                <div className="status-row">
                  <dt>{t('onboarding.ready.account')}</dt>
                  <dd>
                    {account.displayName} (@{account.username})
                  </dd>
                </div>
              )}
            </dl>
            <div className="actions">
              <button type="button" className="button" onClick={() => load(true)}>
                <RefreshCw size={18} aria-hidden="true" />
                {t('onboarding.refresh')}
              </button>
              <button
                type="button"
                className="button"
                onClick={() => void handleLogout()}
                disabled={loggingOut}
              >
                <LogOut size={18} aria-hidden="true" />
                {loggingOut ? t('auth.logoutPending') : t('auth.logout')}
              </button>
            </div>
          </section>

          <OnboardingSteps state={data.state} />

          {data.state === 'pending_telegram' && (
            <>
              <TelegramPanel
                key={data.telegram?.status ?? 'closed'}
                telegram={data.telegram}
                busy={actionBusy}
                actionError={actionError}
                pollError={pollError}
                rateRemaining={rateRemaining}
                onStart={() => runMutation(() => apiClient.startTelegram())}
                onPhone={(phone) =>
                  runMutation(() => apiClient.submitTelegramPhone({ phone }))
                }
                onCode={(code) =>
                  runMutation(() => apiClient.submitTelegramCode({ code }))
                }
                onResend={() => runMutation(() => apiClient.resendTelegramCode())}
                onPassword={(password) =>
                  runMutation(() => apiClient.submitTelegramPassword({ password }))
                }
                onQrStart={() => runMutation(() => apiClient.startTelegramQr())}
                onQrCancel={() => runMutation(() => apiClient.cancelTelegramQr())}
                onLogoutTelegram={handleTelegramLogout}
                onRefreshStatus={refreshSilently}
              />
              {data.telegramLinked && (
                <DestinationPanel
                  data={data}
                  busy={actionBusy}
                  actionError={actionError}
                  rateRemaining={rateRemaining}
                  onCheckBot={() => runMutation(() => apiClient.checkBot())}
                  onStartBot={() => runMutation(() => apiClient.startBot())}
                  onSaveDestination={(chatId) =>
                    runMutation(() => apiClient.setOnboardingDestination({ chatId }))
                  }
                />
              )}
            </>
          )}

          {data.state === 'pending_destination' && (
            <DestinationPanel
              data={data}
              busy={actionBusy}
              actionError={actionError}
              rateRemaining={rateRemaining}
              onCheckBot={() => runMutation(() => apiClient.checkBot())}
              onStartBot={() => runMutation(() => apiClient.startBot())}
              onSaveDestination={(chatId) =>
                runMutation(() => apiClient.setOnboardingDestination({ chatId }))
              }
            />
          )}

          {data.state === 'pending_sources' && (
            <SourcesPanel
              data={data}
              busy={actionBusy}
              actionError={actionError}
              pollError={pollError}
              rateRemaining={rateRemaining}
              onCloudSync={handleCloudSync}
              onEnableCloudSync={handleEnableOnboardingCloudSync}
              onSaveSources={handleSaveSources}
              onComplete={handleComplete}
              onRefreshStatus={refreshSilently}
            />
          )}

          {data.state === 'ready' && (
            <ReadyPanel
              data={data}
              account={account}
              busy={actionBusy}
              actionError={actionError}
              rateRemaining={rateRemaining}
              onReconfigure={handleReconfigure}
            />
          )}

          {!['pending_telegram', 'pending_destination', 'pending_sources', 'ready'].includes(
            data.state,
          ) && (
            <section className="card stack">
              <p role="alert">{t('onboarding.error.invalidState')}</p>
              <div className="actions">
                <button type="button" className="button" onClick={() => load(true)}>
                  <RefreshCw size={18} aria-hidden="true" />
                  {t('onboarding.refresh')}
                </button>
              </div>
            </section>
          )}
        </>
      )}
    </section>
  );
}
