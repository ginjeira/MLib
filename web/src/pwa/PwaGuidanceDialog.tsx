import { useId } from 'react';
import { Share2 } from 'lucide-react';
import { useI18n } from '../i18n/I18nProvider';
import { getIosInstallSteps, type InstallMode } from './install';
import { Modal } from '../components/Modal';

interface PwaGuidanceDialogProps {
  open: boolean;
  mode: InstallMode;
  onClose: () => void;
}

export function PwaGuidanceDialog({ open, mode, onClose }: PwaGuidanceDialogProps) {
  const { t } = useI18n();
  const titleId = useId();

  return (
    <Modal open={open} titleId={titleId} closeLabel={t('pwa.close')} onClose={onClose}>
      <div className="stack">
        <div className="modal-header">
          <h2 id={titleId}>{t('pwa.guidanceTitle')}</h2>
          <p>{mode === 'ios-guide' ? t('pwa.iosIntro') : t('pwa.browserIntro')}</p>
        </div>
        {mode === 'ios-guide' ? (
          <ol className="install-steps">
            {getIosInstallSteps().map((key) => (
              <li key={key}>
                <span>{t(key as Parameters<typeof t>[0])}</span>
              </li>
            ))}
          </ol>
        ) : (
          <p className="muted">{t('pwa.browserHint')}</p>
        )}
        <p className="install-note">
          {mode === 'ios-guide' && (
            <span className="badge badge-accent">
              <Share2 size={16} aria-hidden="true" />
              {t('pwa.iosShareName')}
            </span>
          )}{' '}
          {t('pwa.offlineNote')}
        </p>
        <div className="modal-actions">
          <button type="button" className="button button-primary" onClick={onClose}>
            {t('pwa.close')}
          </button>
        </div>
      </div>
    </Modal>
  );
}
