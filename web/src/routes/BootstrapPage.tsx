import { useEffect, useRef, useState, type FormEvent } from 'react';
import { Link, Navigate, useNavigate } from 'react-router-dom';
import { AlertTriangle } from 'lucide-react';
import { ApiError, isApiError, type BootstrapResponse } from '../api/types';
import { useAuth } from '../auth/AuthProvider';
import { AuthLoadingScreen } from '../auth/guards';
import { AuthLayout } from '../components/AuthLayout';
import { CopyButton } from '../components/CopyButton';
import { FormField } from '../components/FormField';
import { useI18n } from '../i18n/I18nProvider';
import type { TranslationKey } from '../i18n/translations';
import { renderQrDataUrl } from '../utils/qr';
import { isTotpCodeFormat, verifyTotpCode } from '../utils/totp';

const MIN_PASSWORD_LENGTH = 12;

function bootstrapErrorMessage(
  t: (key: TranslationKey, params?: Record<string, string | number>) => string,
  error: ApiError,
): string {
  switch (error.code) {
    case 'bootstrap_already_completed':
      return t('bootstrap.error.completed');
    case 'invalid_token':
    case 'invalid_bootstrap_token':
    case 'bootstrap_invalid_token':
      return t('bootstrap.error.invalidToken');
    default:
      return t('bootstrap.error.generic');
  }
}

export function BootstrapPage() {
  const { t } = useI18n();
  const navigate = useNavigate();
  const { status, bootstrapRequired, setupRequired, bootstrap } = useAuth();
  const [token, setToken] = useState('');
  const [username, setUsername] = useState('');
  const [displayName, setDisplayName] = useState('');
  const [password, setPassword] = useState('');
  const [confirmPassword, setConfirmPassword] = useState('');
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({});
  const [formError, setFormError] = useState<ApiError | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [result, setResult] = useState<BootstrapResponse | null>(null);
  const [qrDataUrl, setQrDataUrl] = useState<string | null>(null);
  const [qrFailed, setQrFailed] = useState(false);
  const [verificationCode, setVerificationCode] = useState('');
  const [codeError, setCodeError] = useState<string | undefined>(undefined);
  const [verifyError, setVerifyError] = useState<string | null>(null);
  const [verifying, setVerifying] = useState(false);
  const [verified, setVerified] = useState(false);
  const resultRef = useRef<HTMLDivElement>(null);
  const codeRef = useRef<HTMLInputElement>(null);
  const tokenRef = useRef<HTMLInputElement>(null);
  const usernameRef = useRef<HTMLInputElement>(null);
  const displayNameRef = useRef<HTMLInputElement>(null);
  const passwordRef = useRef<HTMLInputElement>(null);
  const confirmRef = useRef<HTMLInputElement>(null);

  useEffect(() => {
    if (result) resultRef.current?.focus();
  }, [result]);

  useEffect(() => {
    let cancelled = false;
    setQrDataUrl(null);
    setQrFailed(false);
    if (!result) return undefined;
    renderQrDataUrl(result.totp.otpauthUri, { size: 220 })
      .then((url) => {
        if (!cancelled) setQrDataUrl(url);
      })
      .catch(() => {
        if (!cancelled) setQrFailed(true);
      });
    return () => {
      cancelled = true;
    };
  }, [result]);

  if (status === 'loading') return <AuthLoadingScreen />;

  const handleVerify = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (!result) return;
    setCodeError(undefined);
    setVerifyError(null);
    setVerified(false);
    if (!verificationCode.trim()) {
      setCodeError(t('bootstrap.validation.codeRequired'));
      codeRef.current?.focus();
      return;
    }
    if (!isTotpCodeFormat(verificationCode)) {
      setCodeError(t('bootstrap.validation.codeInvalid'));
      codeRef.current?.focus();
      return;
    }
    setVerifying(true);
    try {
      const valid = await verifyTotpCode(result.totp.secret, verificationCode);
      if (!valid) {
        setVerifyError(t('bootstrap.error.invalidCode'));
        codeRef.current?.focus();
        return;
      }
      setVerified(true);
    } catch {
      setVerifyError(t('bootstrap.error.verifyFailed'));
    } finally {
      setVerifying(false);
    }
  };

  const handleContinue = () => {
    if (!result || !verified) return;
    const destination = result.setupRequired ? '/onboarding' : '/';
    setVerificationCode('');
    setVerified(false);
    setResult(null);
    navigate(destination, { replace: true });
  };

  if (result) {
    return (
      <AuthLayout
        eyebrow={t('bootstrap.eyebrow')}
        title={t('bootstrap.successTitle')}
        description={t('bootstrap.successDescription')}
      >
        <div ref={resultRef} tabIndex={-1} className="stack bootstrap-result">
          <div className="alert alert-warning" role="note">
            <strong>
              <AlertTriangle size={18} aria-hidden="true" /> {t('bootstrap.warning')}
            </strong>
          </div>
          <div className="field">
            <p className="field-label">{t('bootstrap.qrLabel')}</p>
            <div className="qr-panel">
              {qrDataUrl ? (
                <img
                  className="qr-image"
                  src={qrDataUrl}
                  alt={t('bootstrap.qrAlt')}
                  width={220}
                  height={220}
                />
              ) : qrFailed ? (
                <p className="muted" role="note">
                  {t('bootstrap.qrUnavailable')}
                </p>
              ) : (
                <p className="muted" aria-live="polite">
                  {t('bootstrap.qrLoading')}
                </p>
              )}
            </div>
          </div>
          <div className="field">
            <label className="field-label" htmlFor="bootstrap-totp-secret">
              {t('bootstrap.secretLabel')}
            </label>
            <div className="secret-row">
              <input
                id="bootstrap-totp-secret"
                className="input code-input"
                readOnly
                value={result.totp.secret}
              />
              <CopyButton
                text={result.totp.secret}
                ariaLabel={t('auth.copyLabel', { label: t('bootstrap.secretLabel') })}
              />
            </div>
          </div>
          <div className="field">
            <label className="field-label" htmlFor="bootstrap-totp-uri">
              {t('bootstrap.uriLabel')}
            </label>
            <div className="secret-row">
              <input
                id="bootstrap-totp-uri"
                className="input code-input"
                readOnly
                value={result.totp.otpauthUri}
              />
              <CopyButton
                text={result.totp.otpauthUri}
                ariaLabel={t('auth.copyLabel', { label: t('bootstrap.uriLabel') })}
              />
            </div>
          </div>
          <div className="field">
            <p className="field-label">{t('bootstrap.verifyTitle')}</p>
            <p className="muted">{t('bootstrap.verifyHint')}</p>
          </div>
          <form className="form-stack" onSubmit={handleVerify} noValidate>
            <FormField
              ref={codeRef}
              id="bootstrap-totp-code"
              label={t('bootstrap.codeLabel')}
              hint={t('bootstrap.codeHint')}
              name="totpCode"
              className="code-input"
              inputMode="numeric"
              autoComplete="one-time-code"
              value={verificationCode}
              onChange={(event) => {
                setVerificationCode(event.target.value);
                setVerified(false);
                setCodeError(undefined);
                setVerifyError(null);
              }}
              error={codeError}
              required
            />
            {verifyError && (
              <div className="alert alert-danger" role="alert">
                <p>{verifyError}</p>
              </div>
            )}
            {verified && (
              <p className="alert alert-success" role="status">
                {t('bootstrap.verified')}
              </p>
            )}
            <button
              type="submit"
              className="button button-secondary"
              disabled={verifying || verified}
            >
              {verifying ? t('bootstrap.verifying') : t('bootstrap.verify')}
            </button>
          </form>
          <button
            type="button"
            className="button button-primary"
            disabled={!verified || verifying}
            onClick={handleContinue}
          >
            {t('bootstrap.continue')}
          </button>
        </div>
      </AuthLayout>
    );
  }

  if (status === 'authenticated' && !bootstrapRequired) {
    return <Navigate to={setupRequired ? '/onboarding' : '/'} replace />;
  }

  if (!bootstrapRequired) {
    return (
      <AuthLayout
        eyebrow={t('bootstrap.eyebrow')}
        title={t('bootstrap.alreadyCompletedTitle')}
        description={t('bootstrap.alreadyCompletedBody')}
      >
        <div className="actions">
          <Link to="/login" className="button button-primary">
            {t('bootstrap.loginLink')}
          </Link>
        </div>
      </AuthLayout>
    );
  }

  const handleSubmit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    const errors: Record<string, string> = {};
    if (!token.trim()) errors.token = t('bootstrap.validation.tokenRequired');
    if (!username.trim()) errors.username = t('bootstrap.validation.usernameRequired');
    if (!displayName.trim()) errors.displayName = t('bootstrap.validation.displayNameRequired');
    if (password.length < MIN_PASSWORD_LENGTH) {
      errors.password = t('bootstrap.validation.passwordShort');
    }
    if (confirmPassword !== password) {
      errors.confirmPassword = t('bootstrap.validation.passwordMismatch');
    }
    setFieldErrors(errors);
    if (errors.token) {
      tokenRef.current?.focus();
      return;
    }
    if (errors.username) {
      usernameRef.current?.focus();
      return;
    }
    if (errors.displayName) {
      displayNameRef.current?.focus();
      return;
    }
    if (errors.password) {
      passwordRef.current?.focus();
      return;
    }
    if (errors.confirmPassword) {
      confirmRef.current?.focus();
      return;
    }

    setSubmitting(true);
    setFormError(null);
    try {
      const response = await bootstrap({
        token: token.trim(),
        username: username.trim(),
        displayName: displayName.trim(),
        password,
      });
      setPassword('');
      setConfirmPassword('');
      setResult(response);
    } catch (error) {
      if (isApiError(error)) {
        setFormError(error);
      } else {
        setFormError(new ApiError('Could not complete setup.', { code: 'unknown', cause: error }));
      }
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <AuthLayout
      eyebrow={t('bootstrap.eyebrow')}
      title={t('bootstrap.title')}
      description={t('bootstrap.description')}
    >
      <form className="form-stack" onSubmit={handleSubmit} noValidate>
        {formError && (
          <div className="alert alert-danger" role="alert" aria-live="assertive">
            <p>{bootstrapErrorMessage(t, formError)}</p>
            {formError.code === 'bootstrap_already_completed' && (
              <div className="actions">
                <Link to="/login" className="button">
                  {t('bootstrap.loginLink')}
                </Link>
              </div>
            )}
          </div>
        )}
        <FormField
          ref={tokenRef}
          id="bootstrap-token"
          label={t('bootstrap.token')}
          hint={t('bootstrap.tokenHint')}
          name="token"
          autoComplete="off"
          value={token}
          onChange={(event) => setToken(event.target.value)}
          error={fieldErrors.token}
          required
        />
        <FormField
          ref={usernameRef}
          id="bootstrap-username"
          label={t('bootstrap.username')}
          name="username"
          autoComplete="username"
          value={username}
          onChange={(event) => setUsername(event.target.value)}
          error={fieldErrors.username}
          required
        />
        <FormField
          ref={displayNameRef}
          id="bootstrap-display-name"
          label={t('bootstrap.displayName')}
          name="displayName"
          autoComplete="name"
          value={displayName}
          onChange={(event) => setDisplayName(event.target.value)}
          error={fieldErrors.displayName}
          required
        />
        <FormField
          ref={passwordRef}
          id="bootstrap-password"
          label={t('bootstrap.password')}
          hint={t('bootstrap.passwordHint')}
          name="password"
          type="password"
          autoComplete="new-password"
          value={password}
          onChange={(event) => setPassword(event.target.value)}
          error={fieldErrors.password}
          required
          minLength={MIN_PASSWORD_LENGTH}
        />
        <FormField
          ref={confirmRef}
          id="bootstrap-confirm-password"
          label={t('bootstrap.confirmPassword')}
          name="confirmPassword"
          type="password"
          autoComplete="new-password"
          value={confirmPassword}
          onChange={(event) => setConfirmPassword(event.target.value)}
          error={fieldErrors.confirmPassword}
          required
        />
        <button type="submit" className="button button-primary" disabled={submitting}>
          {submitting ? t('bootstrap.submitting') : t('bootstrap.submit')}
        </button>
        <p className="muted">
          <Link to="/login">{t('bootstrap.loginLink')}</Link>
        </p>
      </form>
    </AuthLayout>
  );
}
