import { useI18n } from '../i18n/I18nProvider';
import { AccountDetails } from '../components/AccountDetails';

export function AccountPage() {
  const { t } = useI18n();
  return (
    <section className="page">
      <header className="page-header">
        <p className="eyebrow">{t('nav.account')}</p>
        <h1>{t('account.title')}</h1>
        <p className="lede">{t('account.description')}</p>
      </header>
      <section className="card stack" aria-labelledby="account-details-title">
        <div className="card-header">
          <h2 id="account-details-title">{t('settings.accountTitle')}</h2>
          <p>{t('settings.accountBody')}</p>
        </div>
        <AccountDetails />
      </section>
    </section>
  );
}
