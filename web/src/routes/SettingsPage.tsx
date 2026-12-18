import { APP_VERSION } from '../appInfo';
import { useI18n } from '../i18n/I18nProvider';
import { LanguageSwitcher } from '../components/LanguageSwitcher';
import { ServerStatusPanel } from '../components/ServerStatusPanel';
import { CloudSyncPanel } from '../components/settings/CloudSyncPanel';
import { ThemeSwitcher } from '../components/ThemeSwitcher';
import { PwaInstallButton } from '../pwa/PwaInstallButton';
import { AccountDetails } from '../components/AccountDetails';
import { ALLOWED_CROSSFADE_SECONDS } from '../audio/engine';
import { usePlayer } from '../audio/PlayerProvider';
import { PlayerVolume } from '../audio/PlayerVolume';

export function SettingsPage() {
  const { t } = useI18n();
  const { snapshot, actions } = usePlayer();
  const volumePercent = Math.round(snapshot.volume * 100);
  return (
    <section className="page">
      <header className="page-header">
        <p className="eyebrow">{t('home.eyebrow')}</p>
        <h1>{t('settings.title')}</h1>
        <p className="lede">{t('settings.description')}</p>
      </header>

      <div className="settings-grid">
        <section className="card stack" aria-labelledby="settings-account-title">
          <div className="card-header">
            <h2 id="settings-account-title">{t('settings.accountTitle')}</h2>
            <p>{t('settings.accountBody')}</p>
          </div>
          <AccountDetails />
        </section>

        <section className="card stack" aria-labelledby="settings-appearance-title">
          <div className="card-header">
            <h2 id="settings-appearance-title">{t('settings.appearanceTitle')}</h2>
            <p>{t('settings.appearanceBody')}</p>
          </div>
          <div className="control-group">
            <span className="control-label">{t('language.label')}</span>
            <LanguageSwitcher />
          </div>
          <div className="control-group">
            <span className="control-label">{t('theme.label')}</span>
            <ThemeSwitcher />
          </div>
        </section>

        <section className="card stack" aria-labelledby="settings-playback-title">
          <div className="card-header">
            <h2 id="settings-playback-title">{t('settings.playbackTitle')}</h2>
            <p>{t('settings.playbackBody')}</p>
          </div>
          <div className="control-group">
            <label className="control-label" htmlFor="settings-crossfade">
              {t('settings.playback.crossfadeLabel')}
            </label>
            <select
              id="settings-crossfade"
              className="input"
              value={snapshot.crossfadeSeconds}
              aria-describedby="settings-playback-crossfade-hint"
              onChange={(event) => actions.setCrossfadeSeconds(Number(event.target.value))}
            >
              {ALLOWED_CROSSFADE_SECONDS.map((seconds) => (
                <option key={seconds} value={seconds}>
                  {seconds === 0
                    ? t('settings.playback.crossfadeOff')
                    : t('settings.playback.crossfadeSeconds', { seconds })}
                </option>
              ))}
            </select>
            <p id="settings-playback-crossfade-hint" className="muted">
              {t('settings.playback.crossfadeHint')}
            </p>
          </div>
          <div className="control-group">
            <span className="control-label">{t('settings.playback.volumeLabel')}</span>
            <PlayerVolume />
            <p className="muted">
              {snapshot.muted
                ? t('settings.playback.mutedStatus')
                : t('settings.playback.volumeValue', { percent: volumePercent })}
            </p>
          </div>
        </section>

        <section className="card stack" aria-labelledby="settings-cloudsync-title">
          <div className="card-header">
            <h2 id="settings-cloudsync-title">{t('cloudSync.title')}</h2>
            <p>{t('cloudSync.description')}</p>
          </div>
          <CloudSyncPanel />
        </section>

        <section className="card stack" aria-labelledby="settings-install-title">
          <div className="card-header">
            <h2 id="settings-install-title">{t('settings.installTitle')}</h2>
            <p>{t('settings.installBody')}</p>
          </div>
          <div className="settings-section">
            <PwaInstallButton variant="settings" />
            <p className="muted">{t('pwa.offlineNote')}</p>
          </div>
        </section>

        <section className="card stack" aria-labelledby="settings-about-title">
          <div className="card-header">
            <h2 id="settings-about-title">{t('settings.aboutTitle')}</h2>
            <p>{t('settings.aboutBody')}</p>
          </div>
          <dl className="status-list">
            <div className="status-row">
              <dt>{t('settings.appVersion')}</dt>
              <dd>{APP_VERSION}</dd>
            </div>
            <div className="status-row">
              <dt>{t('settings.health')}</dt>
              <dd>{t('settings.serverStatus')}</dd>
            </div>
          </dl>
          <ServerStatusPanel />
        </section>
      </div>
    </section>
  );
}
