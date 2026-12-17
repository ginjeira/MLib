import type { ReactNode } from 'react';
import { useI18n } from '../i18n/I18nProvider';
import { Brand } from './Brand';
import { LanguageSwitcher } from './LanguageSwitcher';

interface AuthLayoutProps {
  eyebrow: string;
  title: string;
  description: string;
  children: ReactNode;
}

export function AuthLayout({ eyebrow, title, description, children }: AuthLayoutProps) {
  const { t } = useI18n();
  return (
    <div className="auth-page">
      <a className="skip-link" href="#main-content">
        {t('app.skipToContent')}
      </a>
      <header className="auth-header">
        <Brand compact />
        <LanguageSwitcher compact />
      </header>
      <main id="main-content" className="auth-main" tabIndex={-1}>
        <section className="auth-card card">
          <header className="auth-card-header">
            <p className="eyebrow">{eyebrow}</p>
            <h1>{title}</h1>
            <p className="lede">{description}</p>
          </header>
          {children}
        </section>
      </main>
    </div>
  );
}
