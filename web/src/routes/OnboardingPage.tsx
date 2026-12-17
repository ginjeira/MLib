import { useCallback, useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { CheckCircle2, Circle, Clock, LogOut, RefreshCw } from 'lucide-react';
import { apiClient } from '../api/client';
import {
  ApiError,
  isApiError,
  type OnboardingState,
  type OnboardingStatusResponse,
} from '../api/types';
import { useAuth } from '../auth/AuthProvider';
import { useI18n } from '../i18n/I18nProvider';
import type { TranslationKey } from '../i18n/translations';
import { setupStateLabel } from '../utils/labels';

const STEPS: Array<{
  state: OnboardingState;
  titleKey: TranslationKey;
  descriptionKey: TranslationKey;
}> = [
  {
    state: 'pending_telegram',
    titleKey: 'onboarding.step.telegram.title',
    descriptionKey: 'onboarding.step.telegram.description',
  },
  {
    state: 'pending_destination',
    titleKey: 'onboarding.step.destination.title',
    descriptionKey: 'onboarding.step.destination.description',
  },
  {
    state: 'pending_sources',
    titleKey: 'onboarding.step.sources.title',
    descriptionKey: 'onboarding.step.sources.description',
  },
  {
    state: 'ready',
    titleKey: 'onboarding.step.ready.title',
    descriptionKey: 'onboarding.step.ready.description',
  },
];

type LoadState =
  | { status: 'loading' }
  | { status: 'success'; data: OnboardingStatusResponse }
  | { status: 'error'; error: ApiError };

export function OnboardingPage() {
  const { t } = useI18n();
  const { logout } = useAuth();
  const [state, setState] = useState<LoadState>({ status: 'loading' });
  const [loggingOut, setLoggingOut] = useState(false);
  const requestRef = useRef<AbortController | null>(null);

  const load = useCallback(() => {
    requestRef.current?.abort();
    const controller = new AbortController();
    requestRef.current = controller;
    setState({ status: 'loading' });
    apiClient
      .getOnboardingStatus(controller.signal)
      .then((data) => {
        if (!controller.signal.aborted) setState({ status: 'success', data });
      })
      .catch((error: unknown) => {
        if (controller.signal.aborted) return;
        if (isApiError(error) && error.code === 'aborted') return;
        setState({
          status: 'error',
          error: isApiError(error)
            ? error
            : new ApiError('Could not load onboarding status.', { code: 'unknown', cause: error }),
        });
      });
  }, []);

  useEffect(() => {
    load();
    return () => requestRef.current?.abort();
  }, [load]);

  const handleLogout = async () => {
    setLoggingOut(true);
    try {
      await logout();
    } finally {
      setLoggingOut(false);
    }
  };

  const data = state.status === 'success' ? state.data : null;
  const currentIndex = data
    ? data.state === 'ready'
      ? STEPS.length - 1
      : Math.max(
          0,
          STEPS.findIndex((step) => step.state === data.state),
        )
    : 0;

  return (
    <section className="page">
      <header className="page-header">
        <p className="eyebrow">{t('nav.onboarding')}</p>
        <h1>{t('onboarding.title')}</h1>
        <p className="lede">{t('onboarding.description')}</p>
      </header>

      {state.status === 'loading' && (
        <div className="card">
          <div className="spinner-row" role="status">
            <span className="spinner" aria-hidden="true" />
            <span>{t('onboarding.loading')}</span>
          </div>
        </div>
      )}

      {state.status === 'error' && (
        <div className="alert alert-danger" role="alert">
          <strong>{t('onboarding.errorTitle')}</strong>
          <p>{state.error.message}</p>
          <p className="muted">{t('onboarding.errorHint')}</p>
          <p className="error-code">
            {t('settings.errorCode')}: {state.error.code}
          </p>
          <div className="actions">
            <button type="button" className="button" onClick={load}>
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

      {state.status === 'success' && data && (
        <>
          <div className="card stack">
            <dl className="status-list">
              <div className="status-row">
                <dt>{t('onboarding.profileLabel')}</dt>
                <dd>{data.profile.name}</dd>
              </div>
              <div className="status-row">
                <dt>{t('onboarding.stateLabel')}</dt>
                <dd>
                  <span className="badge badge-accent">{setupStateLabel(t, data.state)}</span>
                </dd>
              </div>
              <div className="status-row">
                <dt>{t('onboarding.telegramLinked')}</dt>
                <dd>{data.telegramLinked ? t('onboarding.yes') : t('onboarding.no')}</dd>
              </div>
              <div className="status-row">
                <dt>{t('onboarding.destinationConfigured')}</dt>
                <dd>{data.destinationConfigured ? t('onboarding.yes') : t('onboarding.no')}</dd>
              </div>
            </dl>
            <div className="actions">
              <button type="button" className="button" onClick={load}>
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
              {data.state === 'ready' && (
                <Link to="/" className="button button-primary">
                  {t('onboarding.continue')}
                </Link>
              )}
            </div>
          </div>

          <section className="card stack" aria-labelledby="onboarding-steps-title">
            <h2 id="onboarding-steps-title">{t('onboarding.stepsLabel')}</h2>
            <ol className="onboarding-steps">
              {STEPS.map((step, index) => {
                const isDone = data.state === 'ready' || index < currentIndex;
                const isCurrent = !isDone && index === currentIndex;
                const status = isDone ? 'done' : isCurrent ? 'current' : 'upcoming';
                const Icon = isDone ? CheckCircle2 : isCurrent ? Clock : Circle;
                return (
                  <li
                    key={step.state}
                    className={`onboarding-step onboarding-step-${status}`}
                    aria-current={isCurrent ? 'step' : undefined}
                  >
                    <span className="onboarding-step-icon" aria-hidden="true">
                      <Icon size={20} />
                    </span>
                    <div className="onboarding-step-body">
                      <div className="onboarding-step-heading">
                        <h3>{t(step.titleKey)}</h3>
                        <span
                          className={`badge ${
                            isDone ? 'badge-success' : isCurrent ? 'badge-accent' : ''
                          }`}
                        >
                          {isDone
                            ? t('onboarding.step.done')
                            : isCurrent
                              ? t('onboarding.step.current')
                              : t('onboarding.step.upcoming')}
                        </span>
                      </div>
                      <p>{t(step.descriptionKey)}</p>
                    </div>
                  </li>
                );
              })}
            </ol>
          </section>

          <section className="card stack" aria-labelledby="onboarding-current-title">
            <h2 id="onboarding-current-title">
              {data.state === 'pending_telegram'
                ? t('onboarding.pendingTelegramTitle')
                : data.state === 'ready'
                  ? t('onboarding.step.ready.title')
                  : t('onboarding.stateLabel')}
            </h2>
            <p className="muted">
              {data.state === 'pending_telegram'
                ? t('onboarding.pendingTelegramBody')
                : data.state === 'ready'
                  ? t('onboarding.readyBody')
                  : t('onboarding.pendingNextBody')}
            </p>
            <p className="muted">{t('onboarding.serverManaged')}</p>
          </section>
        </>
      )}
    </section>
  );
}
