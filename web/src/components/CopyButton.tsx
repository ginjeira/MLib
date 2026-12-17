import { useState } from 'react';
import { Check, Copy } from 'lucide-react';
import { useI18n } from '../i18n/I18nProvider';
import { copyTextToClipboard } from '../utils/clipboard';

interface CopyButtonProps {
  text: string;
  label?: string;
  ariaLabel?: string;
  className?: string;
}

export function CopyButton({ text, label, ariaLabel, className }: CopyButtonProps) {
  const { t } = useI18n();
  const [state, setState] = useState<'idle' | 'copied' | 'failed'>('idle');
  const visibleLabel = label ?? t('auth.copy');

  const handleCopy = async () => {
    const ok = await copyTextToClipboard(text);
    setState(ok ? 'copied' : 'failed');
  };

  return (
    <span className="copy-control">
      <button
        type="button"
        className={`button button-secondary${className ? ` ${className}` : ''}`}
        aria-label={ariaLabel ?? t('auth.copyLabel', { label: visibleLabel })}
        onClick={handleCopy}
      >
        {state === 'copied' ? (
          <Check size={18} aria-hidden="true" />
        ) : (
          <Copy size={18} aria-hidden="true" />
        )}
        <span>{visibleLabel}</span>
      </button>
      <span className="copy-status" aria-live="polite">
        {state === 'copied' && t('auth.copied')}
        {state === 'failed' && t('auth.copyFailed')}
      </span>
    </span>
  );
}
