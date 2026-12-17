import { CheckCircle2, Circle, Clock } from 'lucide-react';
import { useI18n } from '../../i18n/I18nProvider';
import type { TranslationKey } from '../../i18n/translations';

export const ONBOARDING_STEPS: Array<{
  state: string;
  titleKey: TranslationKey;
  descriptionKey: TranslationKey;
}> = [
  {
    state: 'pending_telegram',
    titleKey: 'onboarding.step.telegram.title',
    descriptionKey: 'onboarding.step.telegram.description',
  },
  {
    state: 'pending_destination',
    titleKey: 'onboarding.step.destination.title',
    descriptionKey: 'onboarding.step.destination.description',
  },
  {
    state: 'pending_sources',
    titleKey: 'onboarding.step.sources.title',
    descriptionKey: 'onboarding.step.sources.description',
  },
  {
    state: 'ready',
    titleKey: 'onboarding.step.ready.title',
    descriptionKey: 'onboarding.step.ready.description',
  },
];

export function onboardingStepIndex(state: string): number {
  if (state === 'ready') return ONBOARDING_STEPS.length - 1;
  const index = ONBOARDING_STEPS.findIndex((step) => step.state === state);
  return Math.max(0, index);
}

export function OnboardingSteps({ state }: { state: string }) {
  const { t } = useI18n();
  const currentIndex = onboardingStepIndex(state);

  return (
    <section className="card stack" aria-labelledby="onboarding-steps-title">
      <h2 id="onboarding-steps-title">{t('onboarding.stepsLabel')}</h2>
      <ol className="onboarding-steps">
        {ONBOARDING_STEPS.map((step, index) => {
          const isDone = state === 'ready' || index < currentIndex;
          const isCurrent = !isDone && index === currentIndex;
          const status = isDone ? 'done' : isCurrent ? 'current' : 'upcoming';
          const Icon = isDone ? CheckCircle2 : isCurrent ? Clock : Circle;
          return (
            <li
              key={step.state}
              className={`onboarding-step onboarding-step-${status}`}
              aria-current={isCurrent ? 'step' : undefined}
              data-state={step.state}
            >
              <span className="onboarding-step-icon" aria-hidden="true">
                <Icon size={20} />
              </span>
              <div className="onboarding-step-body">
                <div className="onboarding-step-heading">
                  <h3>{t(step.titleKey)}</h3>
                  <span
                    className={`badge ${
                      isDone ? 'badge-success' : isCurrent ? 'badge-accent' : ''
                    }`}
                  >
                    {isDone
                      ? t('onboarding.step.done')
                      : isCurrent
                        ? t('onboarding.step.current')
                        : t('onboarding.step.upcoming')}
                  </span>
                </div>
                <p>{t(step.descriptionKey)}</p>
              </div>
            </li>
          );
        })}
      </ol>
    </section>
  );
}
