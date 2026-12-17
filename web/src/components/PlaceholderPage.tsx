import type { LucideIcon } from 'lucide-react';
import type { ReactNode } from 'react';
import { useI18n } from '../i18n/I18nProvider';

interface PlaceholderPageProps {
  title: string;
  description: string;
  placeholder: string;
  icon: LucideIcon;
  children?: ReactNode;
}

export function PlaceholderPage({
  title,
  description,
  placeholder,
  icon: Icon,
  children,
}: PlaceholderPageProps) {
  const { t } = useI18n();
  return (
    <section className="page">
      <header className="page-header">
        <p className="eyebrow">{t('home.eyebrow')}</p>
        <h1>{title}</h1>
        <p className="lede">{description}</p>
      </header>
      <div className="placeholder">
        <div className="placeholder-header">
          <span className="feature-icon">
            <Icon size={24} aria-hidden="true" />
          </span>
          <span className="badge">{t('placeholder.badge')}</span>
        </div>
        <p>{placeholder}</p>
        <p>{t('placeholder.honest')}</p>
        {children}
      </div>
    </section>
  );
}
