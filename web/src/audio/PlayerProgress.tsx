import { useI18n } from '../i18n/I18nProvider';
import { formatDuration } from '../utils/library';
import { usePlayer } from './PlayerProvider';

export function PlayerProgress({ className }: { className?: string }) {
  const { t } = useI18n();
  const { snapshot, actions } = usePlayer();
  const trackDuration = snapshot.currentTrack?.duration ?? 0;
  const duration = snapshot.duration > 0 ? snapshot.duration : trackDuration;
  const max = duration > 0 ? duration : 1;
  const position = Math.max(0, Math.min(snapshot.position, max));
  const classes = ['player-progress', className ?? ''].filter(Boolean).join(' ');

  return (
    <div className={classes}>
      <span className="player-time" aria-hidden="true">
        {formatDuration(position)}
      </span>
      <input
        type="range"
        className="player-slider player-seek-slider"
        min={0}
        max={max}
        step={0.1}
        value={position}
        disabled={!snapshot.currentTrack}
        aria-label={t('player.seek')}
        aria-valuetext={`${formatDuration(position)} / ${formatDuration(duration)}`}
        onChange={(event) => actions.seek(Number(event.target.value))}
      />
      <span className="player-time" aria-hidden="true">
        {formatDuration(duration)}
      </span>
    </div>
  );
}
