import { useEffect, useRef, useState, type FormEvent } from 'react';
import {
  RefreshCw,
  RotateCcw,
  Send,
  ShieldCheck,
  Smartphone,
  QrCode as QrCodeIcon,
} from 'lucide-react';
import type { ApiError, TelegramOnboardingState, TelegramOnboardingStatus } from '../../api/types';
import { FormField } from '../FormField';
import { useI18n } from '../../i18n/I18nProvider';
import type { TranslationKey } from '../../i18n/translations';
import { onboardingErrorMessage } from '../../utils/onboarding';
import { renderQrDataUrl } from '../../utils/qr';

const STATUS_KEYS: Record<TelegramOnboardingStatus, TranslationKey> = {
  closed: 'onboarding.telegram.status.closed',
  waiting_phone: 'onboarding.telegram.status.waiting_phone',
  waiting_code: 'onboarding.telegram.status.waiting_code',
  waiting_password: 'onboarding.telegram.status.waiting_password',
  waiting_qr: 'onboarding.telegram.status.waiting_qr',
  ready: 'onboarding.telegram.status.ready',
  error: 'onboarding.telegram.status.error',
};

function QrCodeDisplay({ link }: { link: string | null }) {
  const { t } = useI18n();
  const [dataUrl, setDataUrl] = useState<string | null>(null);
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    let cancelled = false;
    setDataUrl(null);
    setFailed(false);
    if (!link) return undefined;
    renderQrDataUrl(link)
      .then((url) => {
        if (!cancelled) setDataUrl(url);
      })
      .catch(() => {
        if (!cancelled) setFailed(true);
      });
    return () => {
      cancelled = true;
    };
  }, [link]);

  return (
    <div className="qr-panel">
      {!link && (
        <p className="alert alert-warning" role="note">
          {t('onboarding.telegram.qrUnavailable')}
        </p>
      )}
      {dataUrl && (
        <img
          className="qr-image"
          src={dataUrl}
          alt={t('onboarding.telegram.qrAlt')}
          width={220}
          height={220}
        />
      )}
      {link && failed && (
        <p className="muted" role="note">
          {t('onboarding.telegram.qrFallback')}
        </p>
      )}
      {link && (
        <div className="qr-link-fallback">
          <p className="field-label">{t('onboarding.telegram.qrLinkLabel')}</p>
          <a href={link} target="_blank" rel="noreferrer noopener">
            {link}
          </a>
        </div>
      )}
    </div>
  );
}

export interface TelegramPanelProps {
  telegram: TelegramOnboardingState | null;
  busy: boolean;
  actionError: ApiError | null;
  pollError: ApiError | null;
  rateRemaining: number;
  onStart: () => Promise<unknown>;
  onPhone: (phone: string) => Promise<unknown>;
  onCode: (code: string) => Promise<unknown>;
  onResend: () => Promise<unknown>;
  onPassword: (password: string) => Promise<unknown>;
  onQrStart: () => Promise<unknown>;
  onQrCancel: () => Promise<unknown>;
  onLogoutTelegram: () => Promise<unknown>;
  onRefreshStatus: () => Promise<unknown>;
}

export function TelegramPanel({
  telegram,
  busy,
  actionError,
  pollError,
  rateRemaining,
  onStart,
  onPhone,
  onCode,
  onResend,
  onPassword,
  onQrStart,
  onQrCancel,
  onLogoutTelegram,
  onRefreshStatus,
}: TelegramPanelProps) {
  const { t } = useI18n();
  const status: TelegramOnboardingStatus = telegram?.status ?? 'closed';
  const [mode, setMode] = useState<'phone' | 'qr'>(status === 'waiting_qr' ? 'qr' : 'phone');
  const [phone, setPhone] = useState('');
  const [code, setCode] = useState('');
  const [password, setPassword] = useState('');
  const [localError, setLocalError] = useState<string | null>(null);
  const [pending, setPending] = useState<string | null>(null);
  const [resendRemaining, setResendRemaining] = useState(
    Math.max(0, telegram?.resendSeconds ?? 0),
  );
  const phoneRef = useRef<HTMLInputElement>(null);
  const codeRef = useRef<HTMLInputElement>(null);
  const passwordRef = useRef<HTMLInputElement>(null);

  const disabled = busy || pending !== null || rateRemaining > 0;

  useEffect(() => {
    if (status === 'waiting_phone') phoneRef.current?.focus();
    else if (status === 'waiting_code') codeRef.current?.focus();
    else if (status === 'waiting_password') passwordRef.current?.focus();
  }, [status]);

  useEffect(() => {
    if (!actionError) return;
    if (actionError.code === 'invalid_phone' || actionError.field === 'phone') {
      phoneRef.current?.focus();
    } else if (actionError.code === 'invalid_code' || actionError.field === 'code') {
      codeRef.current?.focus();
    } else if (
      actionError.code === 'invalid_password' ||
      actionError.field === 'password'
    ) {
      passwordRef.current?.focus();
    }
  }, [actionError]);

  useEffect(() => {
    setResendRemaining(Math.max(0, telegram?.resendSeconds ?? 0));
  }, [telegram]);

  useEffect(() => {
    if (resendRemaining <= 0) return undefined;
    const timer = setTimeout(() => {
      setResendRemaining((value) => Math.max(0, value - 1));
    }, 1000);
    return () => clearTimeout(timer);
  }, [resendRemaining]);

  const run = async (key: string, task: () => Promise<unknown>) => {
    if (pending !== null) return;
    setPending(key);
    try {
      await task();
    } finally {
      setPending(null);
    }
  };

  const handlePhoneSubmit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    const value = phone.trim();
    if (!value) {
      setLocalError(t('onboarding.telegram.phoneRequired'));
      phoneRef.current?.focus();
      return;
    }
    setLocalError(null);
    setPending('phone');
    try {
      await onPhone(value);
    } finally {
      setPhone('');
      setPending(null);
    }
  };

  const handleCodeSubmit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    const value = code.trim();
    if (!value) {
      setLocalError(t('onboarding.telegram.codeRequired'));
      codeRef.current?.focus();
      return;
    }
    setLocalError(null);
    setPending('code');
    try {
      await onCode(value);
    } finally {
      setCode('');
      setPending(null);
    }
  };

  const handlePasswordSubmit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (!password) {
      setLocalError(t('onboarding.telegram.passwordRequired'));
      passwordRef.current?.focus();
      return;
    }
    const value = password;
    setLocalError(null);
    setPending('password');
    try {
      await onPassword(value);
    } finally {
      setPassword('');
      setPending(null);
    }
  };

  const changeMode = async (nextMode: 'phone' | 'qr') => {
    if (nextMode === mode) return;
    setLocalError(null);
    if (nextMode === 'phone') {
      if (status === 'waiting_qr') {
        await run('qrcancel', async () => {
          await onQrCancel();
          setMode('phone');
        });
      } else {
        setMode('phone');
      }
      return;
    }
    setMode('qr');
    if (status === 'waiting_phone') {
      await run('qrstart', onQrStart);
    }
  };

  const errorMessage = actionError
    ? onboardingErrorMessage(t, actionError, rateRemaining)
    : status === 'error' && telegram?.error
      ? onboardingErrorMessage(
          t,
          { code: telegram.error, status: undefined, retryAfter: undefined },
          rateRemaining,
        )
      : null;

  const phoneFieldError =
    localError ??
    (actionError && (actionError.code === 'invalid_phone' || actionError.field === 'phone')
      ? onboardingErrorMessage(t, actionError, rateRemaining)
      : undefined);
  const codeFieldError =
    localError ??
    (actionError && (actionError.code === 'invalid_code' || actionError.field === 'code')
      ? onboardingErrorMessage(t, actionError, rateRemaining)
      : undefined);
  const passwordFieldError =
    localError ??
    (actionError &&
    (actionError.code === 'invalid_password' || actionError.field === 'password')
      ? onboardingErrorMessage(t, actionError, rateRemaining)
      : undefined);

  return (
    <section className="card stack onboarding-panel" aria-labelledby="onboarding-telegram-title">
      <div className="section-heading-row">
        <div className="card-header">
          <h2 id="onboarding-telegram-title">{t('onboarding.step.telegram.title')}</h2>
          <p>{t('onboarding.telegram.startHint')}</p>
        </div>
        <div className="onboarding-status-badge">
          <span className="field-label">{t('onboarding.telegram.statusLabel')}</span>
          <span className="badge badge-accent" role="status">
            {t(STATUS_KEYS[status])}
          </span>
        </div>
      </div>

      {errorMessage && (
        <div className="alert alert-danger" role="alert" aria-live="assertive">
          <p>{errorMessage}</p>
          {actionError && (
            <p className="error-code">
              {t('settings.errorCode')}: {actionError.code}
            </p>
          )}
        </div>
      )}

      {status === 'closed' && (
        <div className="stack">
          <p className="muted">{t('onboarding.telegram.closedBody')}</p>
          <div className="actions">
            <button
              type="button"
              className="button button-primary"
              onClick={() => void run('start', onStart)}
              disabled={disabled}
            >
              <Send size={18} aria-hidden="true" />
              {pending === 'start' || (busy && pending === null)
                ? t('onboarding.telegram.starting')
                : t('onboarding.telegram.start')}
            </button>
          </div>
        </div>
      )}

      {status === 'waiting_phone' && (
        <div className="stack">
          <p className="muted">{t('onboarding.telegram.waitingPhoneBody')}</p>
          {telegram?.phoneMasked && (
            <p className="onboarding-masked-phone">
              <span className="field-label">{t('onboarding.telegram.maskedPhone')}:</span>{' '}
              <strong>{telegram.phoneMasked}</strong>
            </p>
          )}
          <div className="segmented" role="group" aria-label={t('onboarding.telegram.modeLabel')}>
            <button
              type="button"
              aria-pressed={mode === 'phone'}
              onClick={() => void changeMode('phone')}
              disabled={disabled && pending !== 'qrstart'}
            >
              <Smartphone size={18} aria-hidden="true" />
              {t('onboarding.telegram.modePhone')}
            </button>
            <button
              type="button"
              aria-pressed={mode === 'qr'}
              onClick={() => void changeMode('qr')}
              disabled={disabled && pending !== 'qrstart'}
            >
              <QrCodeIcon size={18} aria-hidden="true" />
              {t('onboarding.telegram.modeQr')}
            </button>
          </div>

          {mode === 'phone' ? (
            <form className="form-stack" onSubmit={handlePhoneSubmit} noValidate>
              <FormField
                ref={phoneRef}
                id="onboarding-telegram-phone"
                label={t('onboarding.telegram.phoneLabel')}
                hint={t('onboarding.telegram.phoneHint')}
                name="phone"
                type="tel"
                inputMode="tel"
                autoComplete="tel"
                value={phone}
                onChange={(event) => {
                  setPhone(event.target.value);
                  if (localError) setLocalError(null);
                }}
                error={phoneFieldError}
                disabled={disabled}
                required
              />
              <div className="actions">
                <button type="submit" className="button button-primary" disabled={disabled}>
                  <Send size={18} aria-hidden="true" />
                  {pending === 'phone'
                    ? t('onboarding.telegram.phoneSending')
                    : t('onboarding.telegram.phoneSubmit')}
                </button>
              </div>
            </form>
          ) : (
            <div className="stack">
              <h3>{t('onboarding.telegram.qrTitle')}</h3>
              <p className="muted">{t('onboarding.telegram.qrHint')}</p>
              <div className="actions">
                <button
                  type="button"
                  className="button button-primary"
                  onClick={() => void run('qrstart', onQrStart)}
                  disabled={disabled}
                >
                  <QrCodeIcon size={18} aria-hidden="true" />
                  {pending === 'qrstart'
                    ? t('onboarding.telegram.qrStarting')
                    : t('onboarding.telegram.qrStart')}
                </button>
              </div>
            </div>
          )}
        </div>
      )}

      {status === 'waiting_code' && (
        <div className="stack">
          <h3>{t('onboarding.telegram.codeTitle')}</h3>
          <p className="muted">{t('onboarding.telegram.waitingCodeBody')}</p>
          <p className="onboarding-masked-phone">
            <span className="field-label">{t('onboarding.telegram.maskedPhone')}:</span>{' '}
            <strong>
              {telegram?.phoneMasked ?? t('onboarding.telegram.maskedPhoneUnknown')}
            </strong>
          </p>
          <form className="form-stack" onSubmit={handleCodeSubmit} noValidate>
            <FormField
              ref={codeRef}
              id="onboarding-telegram-code"
              label={t('onboarding.telegram.codeLabel')}
              hint={t('onboarding.telegram.codeHint')}
              name="code"
              inputMode="numeric"
              autoComplete="one-time-code"
              pattern="[0-9]*"
              maxLength={telegram?.codeLength ?? undefined}
              value={code}
              onChange={(event) => {
                setCode(event.target.value.replace(/[^0-9]/g, ''));
                if (localError) setLocalError(null);
              }}
              error={codeFieldError}
              disabled={disabled}
              required
            />
            <div className="actions">
              <button type="submit" className="button button-primary" disabled={disabled}>
                <ShieldCheck size={18} aria-hidden="true" />
                {pending === 'code'
                  ? t('onboarding.telegram.codeSubmitting')
                  : t('onboarding.telegram.codeSubmit')}
              </button>
              <button
                type="button"
                className="button"
                onClick={() => void run('resend', onResend)}
                disabled={disabled || resendRemaining > 0}
              >
                <RefreshCw size={18} aria-hidden="true" />
                {pending === 'resend'
                  ? t('onboarding.telegram.resending')
                  : resendRemaining > 0
                    ? t('onboarding.telegram.resendIn', { seconds: resendRemaining })
                    : t('onboarding.telegram.resend')}
              </button>
            </div>
          </form>
        </div>
      )}

      {status === 'waiting_password' && (
        <div className="stack">
          <h3>{t('onboarding.telegram.passwordTitle')}</h3>
          <p className="muted">{t('onboarding.telegram.waitingPasswordBody')}</p>
          {telegram?.phoneMasked && (
            <p className="onboarding-masked-phone">
              <span className="field-label">{t('onboarding.telegram.maskedPhone')}:</span>{' '}
              <strong>{telegram.phoneMasked}</strong>
            </p>
          )}
          <form className="form-stack" onSubmit={handlePasswordSubmit} noValidate>
            <FormField
              ref={passwordRef}
              id="onboarding-telegram-password"
              label={t('onboarding.telegram.passwordLabel')}
              hint={t('onboarding.telegram.passwordHint')}
              name="password"
              type="password"
              autoComplete="off"
              value={password}
              onChange={(event) => {
                setPassword(event.target.value);
                if (localError) setLocalError(null);
              }}
              error={passwordFieldError}
              disabled={disabled}
              required
            />
            <div className="actions">
              <button type="submit" className="button button-primary" disabled={disabled}>
                <ShieldCheck size={18} aria-hidden="true" />
                {pending === 'password'
                  ? t('onboarding.telegram.passwordSubmitting')
                  : t('onboarding.telegram.passwordSubmit')}
              </button>
            </div>
          </form>
        </div>
      )}

      {status === 'waiting_qr' && (
        <div className="stack">
          <div className="section-heading-row">
            <div className="card-header">
              <h3>{t('onboarding.telegram.qrTitle')}</h3>
              <p>{t('onboarding.telegram.qrHint')}</p>
            </div>
            <div className="segmented" role="group" aria-label={t('onboarding.telegram.modeLabel')}>
              <button
                type="button"
                aria-pressed={mode === 'phone'}
                onClick={() => void changeMode('phone')}
                disabled={disabled}
              >
                <Smartphone size={18} aria-hidden="true" />
                {t('onboarding.telegram.modePhone')}
              </button>
              <button type="button" aria-pressed={mode === 'qr'} disabled>
                <QrCodeIcon size={18} aria-hidden="true" />
                {t('onboarding.telegram.modeQr')}
              </button>
            </div>
          </div>
          <QrCodeDisplay link={telegram?.qr?.link ?? null} />
          <p className="muted" role="status" aria-live="polite">
            {t('onboarding.telegram.qrWaiting')}
          </p>
          {pollError && (
            <div className="alert alert-warning" role="alert">
              <p>{onboardingErrorMessage(t, pollError, rateRemaining)}</p>
              <div className="actions">
                <button
                  type="button"
                  className="button"
                  onClick={() => void run('poll', onRefreshStatus)}
                  disabled={disabled}
                >
                  <RefreshCw size={18} aria-hidden="true" />
                  {t('onboarding.retry')}
                </button>
              </div>
            </div>
          )}
          <div className="actions">
            <button
              type="button"
              className="button"
              onClick={() =>
                void run('qrcancel', async () => {
                  await onQrCancel();
                  setMode('phone');
                })
              }
              disabled={disabled}
            >
              <Smartphone size={18} aria-hidden="true" />
              {pending === 'qrcancel'
                ? t('onboarding.telegram.qrCancelling')
                : t('onboarding.telegram.qrCancel')}
            </button>
          </div>
        </div>
      )}

      {status === 'ready' && (
        <div className="stack">
          <p>{t('onboarding.telegram.linkedBody')}</p>
          <p className="onboarding-masked-phone">
            <span className="field-label">{t('onboarding.telegram.maskedPhone')}:</span>{' '}
            <strong>
              {telegram?.phoneMasked ?? t('onboarding.telegram.maskedPhoneUnknown')}
            </strong>
          </p>
        </div>
      )}

      {status === 'error' && (
        <div className="stack">
          <div className="actions">
            <button
              type="button"
              className="button button-primary"
              onClick={() => void run('start', onStart)}
              disabled={disabled}
            >
              <RotateCcw size={18} aria-hidden="true" />
              {pending === 'start'
                ? t('onboarding.telegram.starting')
                : t('onboarding.telegram.restart')}
            </button>
          </div>
        </div>
      )}

      <details className="advanced-panel">
        <summary>{t('onboarding.telegram.advanced')}</summary>
        <div className="stack">
          <p className="muted">{t('onboarding.telegram.sessionNote')}</p>
          <div className="actions">
            <button
              type="button"
              className="button"
              onClick={() => void run('reset', onLogoutTelegram)}
              disabled={disabled}
            >
              <RotateCcw size={18} aria-hidden="true" />
              {pending === 'reset'
                ? t('onboarding.telegram.resetting')
                : t('onboarding.telegram.reset')}
            </button>
          </div>
        </div>
      </details>
    </section>
  );
}
