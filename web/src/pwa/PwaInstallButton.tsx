import { useState } from 'react';
import { Check, Download } from 'lucide-react';
import { useI18n } from '../i18n/I18nProvider';
import { usePwaInstallContext } from './PwaInstallProvider';

export function PwaInstallButton({ variant = 'topbar' }: { variant?: 'topbar' | 'settings' }) {
  const { t } = useI18n();
  const { mode, promptInstall, openGuidance } = usePwaInstallContext();
  const [busy, setBusy] = useState(false);

  if (mode === 'installed') {
    if (variant === 'topbar') return null;
    return (
      <span className="badge badge-success">
        <Check size={16} aria-hidden="true" />
        {t('pwa.installed')}
      </span>
    );
  }

  const handleClick = async () => {
    if (mode !== 'prompt') {
      openGuidance();
      return;
    }
    setBusy(true);
    try {
      const outcome = await promptInstall();
      if (outcome === 'unavailable') openGuidance();
    } finally {
      setBusy(false);
    }
  };

  return (
    <button
      type="button"
      className={variant === 'topbar' ? 'button' : 'button button-primary'}
      onClick={handleClick}
      aria-label={t('pwa.install')}
      disabled={busy}
    >
      <Download size={18} aria-hidden="true" />
      <span className="button-label">
        {variant === 'topbar' ? t('pwa.installShort') : t('pwa.install')}
      </span>
    </button>
  );
}
