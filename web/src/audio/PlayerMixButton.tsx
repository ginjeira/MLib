import { Loader2, Sparkles, Check } from 'lucide-react';
import { useI18n } from '../i18n/I18nProvider';
import { usePlayer } from './PlayerProvider';

interface PlayerMixButtonProps {
  showLabel?: boolean;
  className?: string;
}

export function PlayerMixButton({ showLabel = false, className }: PlayerMixButtonProps) {
  const { t } = useI18n();
  const { snapshot, actions } = usePlayer();
  const { interaction, crossfade, cue, hasNext, repeat, currentTrack, isPlaying } = snapshot;

  const pending = interaction.isPending;
  const transitionActive = crossfade.active || interaction.isRunning;
  const unavailable =
    !pending &&
    !transitionActive &&
    (!currentTrack ||
      !hasNext ||
      repeat === 'one' ||
      !isPlaying ||
      cue.status === 'UNAVAILABLE');

  const label = pending
    ? t('player.mixPending')
    : transitionActive
      ? t('player.mixFinish')
      : unavailable
        ? t('player.mixUnavailable')
        : t('player.mix');

  const tooltip = pending
    ? t('player.mixPendingSecondTap')
    : transitionActive
      ? t('player.mixFinish')
      : unavailable
        ? t('player.mixUnavailable')
        : t('player.mixNowHint');

  const classes = [
    'mix-button',
    showLabel ? 'button' : 'icon-button',
    pending ? 'mix-button-pending' : '',
    transitionActive ? 'mix-button-running' : '',
    className ?? '',
  ]
    .filter(Boolean)
    .join(' ');

  return (
    <button
      type="button"
      className={classes}
      aria-label={showLabel ? undefined : label}
      aria-busy={pending ? 'true' : undefined}
      disabled={unavailable}
      title={tooltip}
      onClick={() => actions.mixNextNow()}
    >
      {pending ? (
        <Loader2 size={18} className="spin-icon" aria-hidden="true" />
      ) : transitionActive ? (
        <Check size={18} aria-hidden="true" />
      ) : (
        <Sparkles size={18} aria-hidden="true" />
      )}
      {showLabel && <span>{label}</span>}
    </button>
  );
}
