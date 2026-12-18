import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react';
import { CheckCircle2, CloudDownload, RefreshCw, Search, Save } from 'lucide-react';
import { apiClient } from '../../api/client';
import { isApiError, type ApiError, type IndexingStatus } from '../../api/types';
import type { OnboardingChat } from '../../api/types';
import { FormField } from '../FormField';
import { useI18n } from '../../i18n/I18nProvider';
import type { TranslationKey } from '../../i18n/translations';
import {
  chatTypeLabel,
  onboardingErrorMessage,
  type NormalizedOnboardingStatus,
} from '../../utils/onboarding';

const INDEXING_STATE_KEYS: Record<IndexingStatus, TranslationKey> = {
  idle: 'onboarding.indexing.state.idle',
  running: 'onboarding.indexing.state.running',
  done: 'onboarding.indexing.state.done',
  error: 'onboarding.indexing.state.error',
};

export interface SourcesPanelProps {
  data: NormalizedOnboardingStatus;
  busy: boolean;
  actionError: ApiError | null;
  pollError: ApiError | null;
  rateRemaining: number;
  onCloudSync: (mode: 'skip' | 'restore', recoveryCode?: string) => Promise<boolean>;
  onEnableCloudSync: () => Promise<boolean>;
  onSaveSources: (sourceIds: string[]) => Promise<boolean>;
  onComplete: () => Promise<boolean>;
  onRefreshStatus: () => Promise<unknown>;
}

export function SourcesPanel({
  data,
  busy,
  actionError,
  pollError,
  rateRemaining,
  onCloudSync,
  onEnableCloudSync,
  onSaveSources,
  onComplete,
  onRefreshStatus,
}: SourcesPanelProps) {
  const { t } = useI18n();
  const [pending, setPending] = useState<string | null>(null);
  const [recoveryCode, setRecoveryCode] = useState('');
  const [recoveryError, setRecoveryError] = useState<string | null>(null);
  const [cloudsyncNotice, setCloudsyncNotice] = useState<'skipped' | 'restored' | null>(
    null,
  );
  const [query, setQuery] = useState('');
  const [items, setItems] = useState<OnboardingChat[]>([]);
  const [loading, setLoading] = useState(false);
  const [loadError, setLoadError] = useState(false);
  const [selected, setSelected] = useState<Set<string>>(
    () => new Set(data.sources.filter((source) => source.selected).map((source) => source.id)),
  );
  const [selectionError, setSelectionError] = useState<string | null>(null);
  const requestRef = useRef<AbortController | null>(null);
  const recoveryRef = useRef<HTMLInputElement>(null);
  const listRef = useRef<HTMLDivElement>(null);

  const disabled = busy || pending !== null || rateRemaining > 0;
  const sourcesSignature = data.sources
    .map((source) => `${source.id}:${source.selected ? '1' : '0'}`)
    .join('|');

  useEffect(() => {
    setSelected(
      new Set(data.sources.filter((source) => source.selected).map((source) => source.id)),
    );
  }, [sourcesSignature]);

  const loadChats = useCallback((search: string) => {
    requestRef.current?.abort();
    const controller = new AbortController();
    requestRef.current = controller;
    setLoading(true);
    setLoadError(false);
    apiClient
      .getOnboardingChats('source', search.trim(), controller.signal)
      .then((response) => {
        if (controller.signal.aborted) return;
        const nextItems = Array.isArray(response.items) ? response.items : [];
        setItems(nextItems);
        setSelected((previous) => {
          let changed = false;
          const next = new Set(previous);
          for (const item of nextItems) {
            if (item.selected && !next.has(item.id)) {
              next.add(item.id);
              changed = true;
            }
          }
          return changed ? next : previous;
        });
      })
      .catch((error: unknown) => {
        if (controller.signal.aborted) return;
        if (isApiError(error) && error.code === 'aborted') return;
        setLoadError(true);
      })
      .finally(() => {
        if (!controller.signal.aborted) setLoading(false);
      });
  }, []);

  useEffect(() => {
    loadChats('');
    return () => requestRef.current?.abort();
  }, [loadChats]);

  const run = async (key: string, task: () => Promise<unknown>) => {
    if (pending !== null) return;
    setPending(key);
    try {
      await task();
    } finally {
      setPending(null);
    }
  };

  const handleSearch = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    loadChats(query);
  };

  const handleRestore = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    const value = recoveryCode.trim();
    if (!value) {
      setRecoveryError(t('onboarding.cloudsync.recoveryRequired'));
      recoveryRef.current?.focus();
      return;
    }
    setRecoveryError(null);
    setPending('restore');
    try {
      const ok = await onCloudSync('restore', value);
      if (ok) setCloudsyncNotice('restored');
    } finally {
      setRecoveryCode('');
      setPending(null);
    }
  };

  const handleSkipCloudSync = async () => {
    await run('skip', async () => {
      const ok = await onCloudSync('skip');
      if (ok) setCloudsyncNotice('skipped');
    });
  };

  const handleEnableCloudSync = async () => {
    await run('enable-cloudsync', async () => {
      await onEnableCloudSync();
    });
  };

  const handleSaveSources = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (selected.size === 0) {
      setSelectionError(t('onboarding.sources.validation'));
      listRef.current?.focus();
      return;
    }
    setSelectionError(null);
    await run('sources', async () => {
      const ok = await onSaveSources(Array.from(selected));
      if (ok) setSelectionError(null);
    });
  };

  const handleComplete = async () => {
    await run('complete', async () => {
      await onComplete();
    });
  };

  const sync = data.cloudsync;
  const restored = sync.state === 'restored' || cloudsyncNotice === 'restored';
  const enabledState = sync.state === 'enabled';
  const skipped = cloudsyncNotice === 'skipped';
  const restoreOnly = sync.restoreOnly === true;
  const outboundDisabled = sync.enabled === false;
  const needsOutboundEnable = Boolean(
    sync.keyConfigured === true && (restoreOnly || outboundDisabled),
  );
  const enablingOutbound =
    pending === 'enable-cloudsync' || (needsOutboundEnable && sync.phase === 'syncing');
  const indexing = data.indexing;
  const indexingActive = indexing.active;
  const showIndexing =
    indexingActive || indexing.state !== 'idle' || Boolean(indexing.message) || Boolean(pollError);
  const maxValue = indexing.total > 0 ? indexing.total : Math.max(indexing.processed, 1);
  const nowValue = Math.min(Math.max(indexing.processed, 0), maxValue);
  const percent = Math.min(100, Math.max(0, Math.round((nowValue / maxValue) * 100)));

  return (
    <section className="card stack onboarding-panel" aria-labelledby="onboarding-sources-title">
      <div className="card-header">
        <h2 id="onboarding-sources-title">{t('onboarding.step.sources.title')}</h2>
        <p>{t('onboarding.sources.description')}</p>
      </div>

      {actionError && (
        <div className="alert alert-danger" role="alert" aria-live="assertive">
          <p>{onboardingErrorMessage(t, actionError, rateRemaining)}</p>
          <p className="error-code">
            {t('settings.errorCode')}: {actionError.code}
          </p>
        </div>
      )}

      <section
        className="onboarding-subpanel stack"
        aria-labelledby="onboarding-cloudsync-title"
      >
        <div className="section-heading-row">
          <div className="card-header">
            <h3 id="onboarding-cloudsync-title" className="section-title">
              <CloudDownload size={18} aria-hidden="true" />
              {t('onboarding.cloudsync.title')}
            </h3>
            <p>
              {sync.available
                ? t('onboarding.cloudsync.availableBody')
                : t('onboarding.cloudsync.unavailableBody')}
            </p>
          </div>
          <div className="onboarding-status-badge">
            <span className="field-label">{t('onboarding.cloudsync.statusLabel')}</span>
            <span className="badge badge-accent" role="status">
              {t(`onboarding.cloudsync.state.${sync.state}`)}
            </span>
          </div>
        </div>
        {sync.message && <p className="muted">{sync.message}</p>}
        {sync.state === 'error' && (
          <div className="alert alert-warning" role="alert">
            <p>{t('onboarding.cloudsync.errorMessage')}</p>
          </div>
        )}
        {restored && (
          <p className="alert-success" role="status">
            <CheckCircle2 size={18} aria-hidden="true" /> {t('onboarding.cloudsync.restoredNotice')}
          </p>
        )}
        {!restored && enabledState && (
          <p className="alert-success" role="status">
            <CheckCircle2 size={18} aria-hidden="true" /> {t('onboarding.cloudsync.enabledNotice')}
          </p>
        )}
        {!restored && !enabledState && skipped && (
          <p className="alert-success" role="status">
            <CheckCircle2 size={18} aria-hidden="true" /> {t('onboarding.cloudsync.skippedNotice')}
          </p>
        )}
        {needsOutboundEnable && (
          <div className="alert alert-warning stack" role="status" aria-live="polite">
            <p>{t('onboarding.cloudsync.restoreOnlyNotice')}</p>
            <div className="actions">
              <button
                type="button"
                className="button button-primary"
                onClick={() => void handleEnableCloudSync()}
                disabled={disabled || enablingOutbound}
                aria-busy={enablingOutbound}
              >
                <RefreshCw size={18} aria-hidden="true" />
                {enablingOutbound
                  ? t('onboarding.cloudsync.enablingOutbound')
                  : t('onboarding.cloudsync.enableOutbound')}
              </button>
            </div>
          </div>
        )}
        {!restored && !enabledState && !skipped && sync.available && (
          <form className="form-stack" onSubmit={handleRestore} noValidate>
            <FormField
              ref={recoveryRef}
              id="onboarding-recovery-code"
              label={t('onboarding.cloudsync.recoveryLabel')}
              hint={t('onboarding.cloudsync.recoveryHint')}
              name="recoveryCode"
              autoComplete="off"
              value={recoveryCode}
              onChange={(event) => {
                setRecoveryCode(event.target.value);
                if (recoveryError) setRecoveryError(null);
              }}
              error={recoveryError ?? undefined}
              disabled={disabled}
            />
            <div className="actions">
              <button type="submit" className="button button-primary" disabled={disabled}>
                <CloudDownload size={18} aria-hidden="true" />
                {pending === 'restore'
                  ? t('onboarding.cloudsync.restoring')
                  : t('onboarding.cloudsync.restore')}
              </button>
              <button
                type="button"
                className="button"
                onClick={() => void handleSkipCloudSync()}
                disabled={disabled}
              >
                {pending === 'skip'
                  ? t('onboarding.cloudsync.skipping')
                  : t('onboarding.cloudsync.skip')}
              </button>
            </div>
          </form>
        )}
        {!restored && !enabledState && !skipped && !sync.available && (
          <div className="actions">
            <button
              type="button"
              className="button"
              onClick={() => void handleSkipCloudSync()}
              disabled={disabled}
            >
              {pending === 'skip'
                ? t('onboarding.cloudsync.skipping')
                : t('onboarding.cloudsync.skip')}
            </button>
          </div>
        )}
      </section>

      <section
        className="onboarding-subpanel stack"
        aria-labelledby="onboarding-source-picker-title"
      >
        <div className="section-heading-row">
          <h3 id="onboarding-source-picker-title" className="section-title">
            {t('onboarding.sources.listLabel')}
          </h3>
          <span className="badge badge-accent" role="status">
            {t('onboarding.sources.selectedCount', { count: selected.size })}
          </span>
        </div>
        <form className="form-stack" role="search" onSubmit={handleSearch}>
          <div className="field">
            <label className="field-label" htmlFor="onboarding-source-search">
              {t('onboarding.sources.searchLabel')}
            </label>
            <div className="secret-row">
              <input
                id="onboarding-source-search"
                className="input"
                type="search"
                placeholder={t('onboarding.sources.searchPlaceholder')}
                value={query}
                onChange={(event) => setQuery(event.target.value)}
                autoComplete="off"
                disabled={disabled}
              />
              <button type="submit" className="button" disabled={disabled || loading}>
                <Search size={18} aria-hidden="true" />
                {t('onboarding.sources.searchAction')}
              </button>
            </div>
          </div>
        </form>

        {loading && (
          <div className="spinner-row" role="status">
            <span className="spinner" aria-hidden="true" />
            <span>{t('onboarding.sources.loading')}</span>
          </div>
        )}

        {loadError && (
          <div className="alert alert-danger" role="alert">
            <p>{t('onboarding.sources.error')}</p>
            <div className="actions">
              <button type="button" className="button" onClick={() => loadChats(query)}>
                <RefreshCw size={18} aria-hidden="true" />
                {t('onboarding.retry')}
              </button>
            </div>
          </div>
        )}

        {!loading && !loadError && items.length === 0 && (
          <p className="muted" role="status">
            {t('onboarding.sources.empty')}
          </p>
        )}

        {!loading && !loadError && items.length > 0 && (
          <div
            ref={listRef}
            className="chat-list"
            role="group"
            aria-label={t('onboarding.sources.listLabel')}
            tabIndex={-1}
          >
            {items.map((source, index) => {
              const inputId = `onboarding-source-chat-${index}`;
              const checked = selected.has(source.id);
              return (
                <div key={source.id} className="chat-item">
                  <label className="chat-option" htmlFor={inputId}>
                    <input
                      id={inputId}
                      type="checkbox"
                      checked={checked}
                      disabled={disabled}
                      onChange={() => {
                        setSelected((previous) => {
                          const next = new Set(previous);
                          if (next.has(source.id)) next.delete(source.id);
                          else next.add(source.id);
                          return next;
                        });
                        setSelectionError(null);
                      }}
                    />
                    <span className="chat-option-body">
                      <span className="chat-title">{source.title}</span>
                      <span className="chat-meta">
                        <span className="pill">{chatTypeLabel(t, source.type)}</span>
                      </span>
                    </span>
                  </label>
                </div>
              );
            })}
          </div>
        )}

        <form className="form-stack" onSubmit={handleSaveSources} noValidate>
          {selectionError && (
            <p className="field-error" role="alert" aria-live="assertive">
              {selectionError}
            </p>
          )}
          <div className="actions">
            <button type="submit" className="button button-primary" disabled={disabled}>
              <Save size={18} aria-hidden="true" />
              {pending === 'sources'
                ? t('onboarding.sources.saving')
                : t('onboarding.sources.save')}
            </button>
          </div>
        </form>
      </section>

      {showIndexing && (
        <section
          className="onboarding-subpanel stack"
          aria-labelledby="onboarding-indexing-title"
        >
          <div className="section-heading-row">
            <h3 id="onboarding-indexing-title" className="section-title">
              {t('onboarding.indexing.title')}
            </h3>
            <span
              className={`badge ${
                indexing.state === 'done'
                  ? 'badge-success'
                  : indexing.state === 'error'
                    ? 'badge-danger'
                    : 'badge-accent'
              }`}
              role="status"
              aria-live="polite"
            >
              {t(INDEXING_STATE_KEYS[indexing.state])}
            </span>
          </div>
          <div
            className="progress-track"
            role="progressbar"
            aria-label={t('onboarding.indexing.progressLabel')}
            aria-valuemin={0}
            aria-valuemax={maxValue}
            aria-valuenow={nowValue}
            aria-valuetext={t('onboarding.indexing.processed', {
              processed: indexing.processed,
              total: indexing.total,
            })}
          >
            <div className="progress-bar" style={{ width: `${percent}%` }} />
          </div>
          <p className="muted">
            {t('onboarding.indexing.processed', {
              processed: indexing.processed,
              total: indexing.total,
            })}
          </p>
          {indexing.currentTitle && (
            <p>{t('onboarding.indexing.current', { title: indexing.currentTitle })}</p>
          )}
          {indexing.message && <p className="muted">{indexing.message}</p>}
          {indexing.state === 'done' && !indexingActive && (
            <p className="alert-success" role="status">
              {t('onboarding.indexing.done')}
            </p>
          )}
          {indexing.state === 'error' && (
            <div className="alert alert-danger" role="alert">
              <p>{t('onboarding.indexing.error')}</p>
              <div className="actions">
                <button
                  type="button"
                  className="button"
                  onClick={() => void run('index-retry', onRefreshStatus)}
                  disabled={disabled}
                >
                  <RefreshCw size={18} aria-hidden="true" />
                  {t('onboarding.indexing.retry')}
                </button>
              </div>
            </div>
          )}
          {pollError && (
            <div className="alert alert-warning" role="alert">
              <p>{t('onboarding.indexing.pollError')}</p>
              <div className="actions">
                <button
                  type="button"
                  className="button"
                  onClick={() => void run('poll-retry', onRefreshStatus)}
                  disabled={disabled}
                >
                  <RefreshCw size={18} aria-hidden="true" />
                  {t('onboarding.retry')}
                </button>
              </div>
            </div>
          )}
        </section>
      )}

      {data.canComplete && (
        <div className="onboarding-complete stack">
          <p className="muted">{t('onboarding.completeHint')}</p>
          <div className="actions">
            <button
              type="button"
              className="button button-primary"
              onClick={() => void handleComplete()}
              disabled={disabled}
            >
              <CheckCircle2 size={18} aria-hidden="true" />
              {pending === 'complete'
                ? t('onboarding.completing')
                : t('onboarding.complete')}
            </button>
          </div>
        </div>
      )}
    </section>
  );
}
