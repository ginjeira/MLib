import type { ReactNode } from 'react';
import { Modal } from './Modal';
import { useI18n } from '../i18n/I18nProvider';

interface ConfirmDialogProps {
  open: boolean;
  title: string;
  titleId: string;
  body: string;
  confirmLabel: string;
  cancelLabel?: string;
  destructive?: boolean;
  busy?: boolean;
  className?: string;
  children?: ReactNode;
  onConfirm: () => void;
  onCancel: () => void;
}

export function ConfirmDialog({
  open,
  title,
  titleId,
  body,
  confirmLabel,
  cancelLabel,
  destructive = false,
  busy = false,
  className,
  children,
  onConfirm,
  onCancel,
}: ConfirmDialogProps) {
  const { t } = useI18n();
  return (
    <Modal
      open={open}
      titleId={titleId}
      closeLabel={cancelLabel ?? t('admin.confirmRevokeCancel')}
      onClose={onCancel}
      className={className}
    >
      <div className="modal-header">
        <h2 id={titleId}>{title}</h2>
        <p>{body}</p>
      </div>
      {children}
      <div className="modal-actions">
        <button
          type="button"
          className={destructive ? 'button button-danger' : 'button button-primary'}
          onClick={onConfirm}
          disabled={busy}
        >
          {confirmLabel}
        </button>
        <button type="button" className="button" onClick={onCancel} disabled={busy}>
          {cancelLabel ?? t('admin.confirmRevokeCancel')}
        </button>
      </div>
    </Modal>
  );
}
