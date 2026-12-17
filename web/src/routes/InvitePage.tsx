import { useState, type FormEvent } from 'react';
import { Link, Navigate, useLocation, useNavigate } from 'react-router-dom';
import { ApiError, isApiError } from '../api/types';
import { useAuth } from '../auth/AuthProvider';
import { AuthLoadingScreen } from '../auth/guards';
import { AuthLayout } from '../components/AuthLayout';
import { FormField } from '../components/FormField';
import { useI18n } from '../i18n/I18nProvider';
import type { TranslationKey } from '../i18n/translations';

const MIN_PASSWORD_LENGTH = 12;

function inviteErrorMessage(
  t: (key: TranslationKey, params?: Record<string, string | number>) => string,
  error: ApiError,
): string {
  if (error.code === 'invalid_invite') return t('invite.error.invalid');
  return t('invite.error.generic');
}

export function InvitePage() {
  const { t } = useI18n();
  const location = useLocation();
  const navigate = useNavigate();
  const { status, bootstrapRequired, setupRequired, acceptInvite } = useAuth();
  const token = new URLSearchParams(location.search).get('token')?.trim() ?? '';
  const [displayName, setDisplayName] = useState('');
  const [password, setPassword] = useState('');
  const [confirmPassword, setConfirmPassword] = useState('');
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({});
  const [formError, setFormError] = useState<ApiError | null>(null);
  const [submitting, setSubmitting] = useState(false);

  if (status === 'loading') return <AuthLoadingScreen />;

  if (status === 'authenticated' && !bootstrapRequired) {
    return <Navigate to={setupRequired ? '/onboarding' : '/'} replace />;
  }

  if (!token) {
    return (
      <AuthLayout
        eyebrow={t('invite.eyebrow')}
        title={t('invite.missingTitle')}
        description={t('invite.missingDescription')}
      >
        <div className="alert alert-danger" role="alert">
          <p>{t('invite.missingDescription')}</p>
        </div>
        <div className="actions">
          <Link to="/login" className="button button-primary">
            {t('invite.loginLink')}
          </Link>
        </div>
      </AuthLayout>
    );
  }

  const handleSubmit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    const errors: Record<string, string> = {};
    if (password.length < MIN_PASSWORD_LENGTH) {
      errors.password = t('invite.validation.passwordShort');
    }
    if (confirmPassword !== password) {
      errors.confirmPassword = t('invite.validation.passwordMismatch');
    }
    setFieldErrors(errors);
    if (errors.password || errors.confirmPassword) return;

    setSubmitting(true);
    setFormError(null);
    try {
      const response = await acceptInvite({
        token,
        password,
        ...(displayName.trim() ? { displayName: displayName.trim() } : {}),
      });
      navigate(response.setupRequired ? '/onboarding' : '/', { replace: true });
    } catch (error) {
      if (isApiError(error)) {
        setFormError(error);
      } else {
        setFormError(new ApiError('Could not activate account.', { code: 'unknown', cause: error }));
      }
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <AuthLayout
      eyebrow={t('invite.eyebrow')}
      title={t('invite.title')}
      description={t('invite.description')}
    >
      <form className="form-stack" onSubmit={handleSubmit} noValidate>
        {formError && (
          <div className="alert alert-danger" role="alert" aria-live="assertive">
            <strong>{t('invite.error.invalidTitle')}</strong>
            <p>{inviteErrorMessage(t, formError)}</p>
          </div>
        )}
        <FormField
          id="invite-display-name"
          label={t('invite.displayName')}
          hint={t('invite.displayNameHint')}
          name="displayName"
          autoComplete="name"
          value={displayName}
          onChange={(event) => setDisplayName(event.target.value)}
        />
        <FormField
          id="invite-password"
          label={t('invite.password')}
          hint={t('invite.passwordHint')}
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
          id="invite-confirm-password"
          label={t('invite.confirmPassword')}
          name="confirmPassword"
          type="password"
          autoComplete="new-password"
          value={confirmPassword}
          onChange={(event) => setConfirmPassword(event.target.value)}
          error={fieldErrors.confirmPassword}
          required
        />
        <button type="submit" className="button button-primary" disabled={submitting}>
          {submitting ? t('invite.submitting') : t('invite.submit')}
        </button>
        <p className="muted">
          <Link to="/login">{t('invite.loginLink')}</Link>
        </p>
      </form>
    </AuthLayout>
  );
}
