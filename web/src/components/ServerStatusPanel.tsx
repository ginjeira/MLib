import { useCallback, useEffect, useRef, useState } from 'react';
import { CheckCircle2, RefreshCw } from 'lucide-react';
import { apiClient } from '../api/client';
import { ApiError, isApiError, type HealthResponse, type VersionResponse } from '../api/types';
import { useI18n } from '../i18n/I18nProvider';

type LoadState =
  | { status: 'loading' }
  | { status: 'success'; version: VersionResponse; health: HealthResponse }
  | { status: 'error'; error: ApiError };

export function ServerStatusPanel() {
  const { t } = useI18n();
  const [state, setState] = useState<LoadState>({ status: 'loading' });
  const requestRef = useRef<AbortController | null>(null);

  const load = useCallback(() => {
    requestRef.current?.abort();
    const controller = new AbortController();
    requestRef.current = controller;
    setState({ status: 'loading' });
    Promise.all([
      apiClient.getVersion(controller.signal),
      apiClient.getHealth(controller.signal),
    ])
      .then(([version, health]) => {
        if (!controller.signal.aborted) {
          setState({ status: 'success', version, health });
        }
      })
      .catch((error: unknown) => {
        if (controller.signal.aborted) return;
        if (isApiError(error) && error.code === 'aborted') return;
        const apiError = isApiError(error)
          ? error
          : new ApiError('Unexpected server error.', { code: 'unknown', cause: error });
        setState({ status: 'error', error: apiError });
      });
  }, []);

  useEffect(() => {
    load();
    return () => requestRef.current?.abort();
  }, [load]);

  return (
    <div
      className="status-region"
      aria-label={t('settings.statusRegionLabel')}
      aria-live="polite"
    >
      {state.status === 'loading' && (
        <div className="spinner-row" role="status">
          <span className="spinner" aria-hidden="true" />
          <span>{t('settings.loading')}</span>
        </div>
      )}

      {state.status === 'success' && (
        <div className="stack">
          <div>
            <span className="badge badge-success">
              <CheckCircle2 size={16} aria-hidden="true" />
              {t('settings.success')}
            </span>
          </div>
          <dl className="status-list">
            <div className="status-row">
              <dt>{t('settings.version')}</dt>
              <dd>{state.version.version}</dd>
            </div>
            <div className="status-row">
              <dt>{t('settings.format')}</dt>
              <dd>{state.version.format}</dd>
            </div>
            <div className="status-row">
              <dt>{t('settings.health')}</dt>
              <dd>
                {state.health.status === 'ok' ? t('settings.healthOk') : state.health.status}
              </dd>
            </div>
          </dl>
          <button type="button" className="button" onClick={load}>
            <RefreshCw size={18} aria-hidden="true" />
            {t('settings.refresh')}
          </button>
        </div>
      )}

      {state.status === 'error' && (
        <div className="alert alert-danger" role="alert">
          <strong>{t('settings.errorTitle')}</strong>
          <p>{state.error.message}</p>
          <p className="muted">{t('settings.errorHint')}</p>
          <p className="error-code">
            {t('settings.errorCode')}: {state.error.code}
          </p>
          <div className="actions">
            <button type="button" className="button" onClick={load}>
              <RefreshCw size={18} aria-hidden="true" />
              {t('settings.retry')}
            </button>
          </div>
        </div>
      )}
    </div>
  );
}
