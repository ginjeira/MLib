import { APP_VERSION } from '../appInfo';
import { useI18n } from '../i18n/I18nProvider';
import { LanguageSwitcher } from '../components/LanguageSwitcher';
import { ServerStatusPanel } from '../components/ServerStatusPanel';
import { ThemeSwitcher } from '../components/ThemeSwitcher';
import { PwaInstallButton } from '../pwa/PwaInstallButton';
import { AccountDetails } from '../components/AccountDetails';

export function SettingsPage() {
  const { t } = useI18n();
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
