import { Link } from 'react-router-dom';
import { CheckCircle2, RefreshCw } from 'lucide-react';
import type { Account, ApiError, IndexingStatus } from '../../api/types';
import { useI18n } from '../../i18n/I18nProvider';
import type { TranslationKey } from '../../i18n/translations';
import {
  onboardingErrorMessage,
  type NormalizedOnboardingStatus,
} from '../../utils/onboarding';

const INDEXING_STATE_KEYS: Record<IndexingStatus, TranslationKey> = {
  idle: 'onboarding.indexing.state.idle',
  running: 'onboarding.indexing.state.running',
  done: 'onboarding.indexing.state.done',
  error: 'onboarding.indexing.state.error',
};

export function ReadyPanel({
  data,
  account,
  busy,
  actionError,
  rateRemaining,
  onReconfigure,
}: {
  data: NormalizedOnboardingStatus;
  account: Account | null;
  busy: boolean;
  actionError: ApiError | null;
  rateRemaining: number;
  onReconfigure: () => Promise<unknown>;
}) {
  const { t } = useI18n();
  const selectedSources = data.sources.filter((source) => source.selected);
  const indexing = data.indexing;

  return (
    <section className="card stack onboarding-panel" aria-labelledby="onboarding-ready-title">
      <div className="card-header">
        <h2 id="onboarding-ready-title" className="section-title">
          <CheckCircle2 size={20} aria-hidden="true" />
          {t('onboarding.step.ready.title')}
        </h2>
        <p>{t('onboarding.readyBody')}</p>
      </div>
      <dl className="status-list">
        <div className="status-row">
          <dt>{t('onboarding.ready.account')}</dt>
          <dd>
            {account
              ? `${account.displayName} (@${account.username})`
              : t('onboarding.ready.notConfigured')}
          </dd>
        </div>
        <div className="status-row">
          <dt>{t('onboarding.profileLabel')}</dt>
          <dd>{data.profile.name || t('onboarding.ready.notConfigured')}</dd>
        </div>
        <div className="status-row">
          <dt>{t('onboarding.telegramLinked')}</dt>
          <dd>{data.telegramLinked ? t('onboarding.yes') : t('onboarding.no')}</dd>
        </div>
        <div className="status-row">
          <dt>{t('onboarding.ready.destination')}</dt>
          <dd>
            {data.destination?.title ??
              (data.destinationConfigured
                ? t('onboarding.destinationConfigured')
                : t('onboarding.ready.notConfigured'))}
          </dd>
        </div>
        <div className="status-row">
          <dt>{t('onboarding.ready.sources')}</dt>
          <dd>
            {selectedSources.length > 0 ? (
              <ul className="onboarding-summary-list">
                {selectedSources.map((source) => (
                  <li key={source.id}>{source.title}</li>
                ))}
              </ul>
            ) : (
              t('onboarding.ready.noSources')
            )}
          </dd>
        </div>
        <div className="status-row">
          <dt>{t('onboarding.ready.indexing')}</dt>
          <dd>
            {t(INDEXING_STATE_KEYS[indexing.state])}
            {indexing.total > 0 && (
              <>
                {' · '}
                {t('onboarding.indexing.processed', {
                  processed: indexing.processed,
                  total: indexing.total,
                })}
              </>
            )}
          </dd>
        </div>
      </dl>
      {actionError && (
        <div className="alert alert-danger" role="alert" aria-live="assertive">
          <p>{onboardingErrorMessage(t, actionError, rateRemaining)}</p>
          <p className="error-code">
            {t('settings.errorCode')}: {actionError.code}
          </p>
        </div>
      )}
      <p className="muted">{t('onboarding.reconfigureHint')}</p>
      <div className="actions">
        <Link to="/" className="button button-primary">
          {t('onboarding.continue')}
        </Link>
        <button
          type="button"
          className="button"
          onClick={() => void onReconfigure()}
          disabled={busy || rateRemaining > 0}
          aria-busy={busy}
        >
          <RefreshCw size={18} aria-hidden="true" />
          {busy ? t('onboarding.reconfiguring') : t('onboarding.reconfigure')}
        </button>
      </div>
    </section>
  );
}
