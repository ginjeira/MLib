import { useEffect, useRef, useState, type FormEvent } from 'react';
import { Link, Navigate, useLocation } from 'react-router-dom';
import { ShieldCheck } from 'lucide-react';
import { ApiError, isApiError } from '../api/types';
import { useAuth } from '../auth/AuthProvider';
import { AuthLoadingScreen } from '../auth/guards';
import { AuthLayout } from '../components/AuthLayout';
import { FormField } from '../components/FormField';
import { useI18n } from '../i18n/I18nProvider';
import type { TranslationKey } from '../i18n/translations';

interface LoginLocationState {
  from?: string;
}

function loginErrorMessage(t: (key: TranslationKey, params?: Record<string, string | number>) => string, error: ApiError): string {
  switch (error.code) {
    case 'invalid_credentials':
      return t('login.error.invalidCredentials');
    case 'invalid_totp':
      return t('login.error.invalidTotp');
    case 'rate_limited':
      return error.retryAfter && error.retryAfter > 0
        ? t('login.error.rateLimitedRetry', { seconds: Math.ceil(error.retryAfter) })
        : t('login.error.rateLimited');
    case 'network_error':
    case 'timeout':
      return t('login.error.serverUnavailable');
    default:
      return error.status === 429 ? t('login.error.rateLimited') : t('login.error.generic');
  }
}

export function LoginPage() {
  const { t } = useI18n();
  const location = useLocation();
  const { status, bootstrapRequired, setupRequired, sessionError, login, refresh } = useAuth();
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [totp, setTotp] = useState('');
  const [totpRequired, setTotpRequired] = useState(false);
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({});
  const [formError, setFormError] = useState<ApiError | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const usernameRef = useRef<HTMLInputElement>(null);
  const passwordRef = useRef<HTMLInputElement>(null);
  const totpRef = useRef<HTMLInputElement>(null);

  useEffect(() => {
    if (totpRequired) totpRef.current?.focus();
  }, [totpRequired]);

  if (status === 'loading') return <AuthLoadingScreen />;

  const from = (location.state as LoginLocationState | null)?.from;
  if (status === 'authenticated' && !bootstrapRequired) {
    const target = setupRequired ? '/onboarding' : from && from !== '/login' ? from : '/';
    return <Navigate to={target} replace />;
  }

  const handleSubmit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    const errors: Record<string, string> = {};
    if (!username.trim()) errors.username = t('login.validation.usernameRequired');
    if (!password) errors.password = t('login.validation.passwordRequired');
    if (totpRequired && !totp.trim()) errors.totp = t('login.validation.totpRequired');
    setFieldErrors(errors);
    if (errors.username) {
      usernameRef.current?.focus();
      return;
    }
    if (errors.password) {
      passwordRef.current?.focus();
      return;
    }
    if (errors.totp) {
      totpRef.current?.focus();
      return;
    }

    setSubmitting(true);
    setFormError(null);
    try {
      await login({
        username: username.trim(),
        password,
        ...(totpRequired ? { totp: totp.trim() } : {}),
      });
    } catch (error) {
      if (isApiError(error)) {
        if (error.code === 'totp_required') {
          setTotpRequired(true);
          setFormError(null);
        } else {
          if (error.code === 'invalid_totp') setTotpRequired(true);
          setFormError(error);
        }
      } else {
        setFormError(new ApiError('Could not sign in.', { code: 'unknown', cause: error }));
      }
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <AuthLayout
      eyebrow={t('login.eyebrow')}
      title={t('login.title')}
      description={t('login.description')}
    >
      <div className="stack">
        {sessionError && (
          <div className="alert alert-danger" role="alert">
            <strong>{t('auth.sessionErrorTitle')}</strong>
            <p>{t('auth.sessionErrorHint')}</p>
            <div className="actions">
              <button type="button" className="button" onClick={() => void refresh()}>
                {t('auth.retry')}
              </button>
            </div>
          </div>
        )}

        {bootstrapRequired && (
          <div className="alert alert-info" role="status">
            <p>{t('login.bootstrapNotice')}</p>
            <div className="actions">
              <Link to="/bootstrap" className="button button-primary">
                {t('login.bootstrapLink')}
              </Link>
            </div>
          </div>
        )}

        <form className="form-stack" onSubmit={handleSubmit} noValidate>
          {formError && (
            <div className="alert alert-danger" role="alert" aria-live="assertive">
              <p>{loginErrorMessage(t, formError)}</p>
            </div>
          )}

          <FormField
            ref={usernameRef}
            id="login-username"
            label={t('login.username')}
            name="username"
            autoComplete="username"
            value={username}
            onChange={(event) => setUsername(event.target.value)}
            error={fieldErrors.username}
            required
          />
          <FormField
            ref={passwordRef}
            id="login-password"
            label={t('login.password')}
            name="password"
            type="password"
            autoComplete="current-password"
            value={password}
            onChange={(event) => setPassword(event.target.value)}
            error={fieldErrors.password}
            required
          />

          {totpRequired && (
            <div className="totp-panel" role="group" aria-labelledby="login-totp-title">
              <h2 id="login-totp-title" className="section-title">
                <ShieldCheck size={18} aria-hidden="true" />
                {t('login.totpTitle')}
              </h2>
              <FormField
                ref={totpRef}
                id="login-totp"
                label={t('login.totpLabel')}
                hint={t('login.totpHint')}
                name="totp"
                inputMode="numeric"
                autoComplete="one-time-code"
                value={totp}
                onChange={(event) => setTotp(event.target.value)}
                error={fieldErrors.totp}
                required
              />
            </div>
          )}

          <button type="submit" className="button button-primary" disabled={submitting}>
            {submitting
              ? t('login.submitting')
              : totpRequired
                ? t('login.totpSubmit')
                : t('login.submit')}
          </button>
        </form>
      </div>
    </AuthLayout>
  );
}
