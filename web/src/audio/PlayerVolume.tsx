import { Volume2, VolumeX } from 'lucide-react';
import { useI18n } from '../i18n/I18nProvider';
import { usePlayer } from './PlayerProvider';

export function PlayerVolume({ compact = false }: { compact?: boolean }) {
  const { t } = useI18n();
  const { snapshot, actions } = usePlayer();
  const percent = Math.round(snapshot.volume * 100);

  return (
    <div className={`player-volume${compact ? ' player-volume-compact' : ''}`}>
      <button
        type="button"
        className="icon-button"
        aria-label={snapshot.muted ? t('player.unmute') : t('player.mute')}
        aria-pressed={snapshot.muted}
        title={snapshot.muted ? t('player.unmute') : t('player.mute')}
        onClick={() => actions.toggleMuted()}
      >
        {snapshot.muted ? (
          <VolumeX size={18} aria-hidden="true" />
        ) : (
          <Volume2 size={18} aria-hidden="true" />
        )}
      </button>
      <input
        type="range"
        className="player-slider player-volume-slider"
        min={0}
        max={1}
        step={0.05}
        value={snapshot.volume}
        aria-label={t('player.volume')}
        aria-valuetext={snapshot.muted ? t('settings.playback.mutedStatus') : t('settings.playback.volumeValue', { percent })}
        onChange={(event) => actions.setVolume(Number(event.target.value))}
      />
    </div>
  );
}
