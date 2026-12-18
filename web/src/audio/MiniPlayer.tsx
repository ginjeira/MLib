import { useEffect, useState } from 'react';
import {
  AlertCircle,
  ListMusic,
  Loader2,
  Maximize2,
  Music2,
  Pause,
  Play,
  Repeat,
  Repeat1,
  Shuffle,
  SkipBack,
  SkipForward,
} from 'lucide-react';
import { Link } from 'react-router-dom';
import { Artwork } from '../components/library/Artwork';
import { useI18n } from '../i18n/I18nProvider';
import { PlayerMixButton } from './PlayerMixButton';
import { PlayerProgress } from './PlayerProgress';
import { usePlayer } from './PlayerProvider';
import { PlayerPanel } from './PlayerPanel';
import { PlayerVolume } from './PlayerVolume';
import { QueuePanel } from './QueuePanel';
import {
  cueStatusBadgeClass,
  cueStatusLabelKey,
  playbackErrorLabelKey,
  repeatModeLabelKey,
} from './playerUi';

type PlayerPanelKind = 'player' | 'queue' | null;

export function MiniPlayer() {
  const { t } = useI18n();
  const { snapshot, actions } = usePlayer();
  const [panel, setPanel] = useState<PlayerPanelKind>(null);
  const current = snapshot.currentTrack;

  useEffect(() => {
    if (!current) setPanel(null);
  }, [current]);

  if (!current) {
    return (
      <aside className="mini-player" aria-label={t('player.dockLabel')}>
        <div className="player-art" aria-hidden="true">
          <Music2 size={22} />
        </div>
        <div className="player-meta">
          <strong>{t('player.idleTitle')}</strong>
          <span>{t('player.idleSubtitle')}</span>
        </div>
        <div className="player-controls" role="group" aria-label={t('player.controlsLabel')}>
          <button type="button" className="icon-button" disabled aria-label={t('player.previous')}>
            <SkipBack size={18} aria-hidden="true" />
          </button>
          <button type="button" className="icon-button" disabled aria-label={t('player.play')}>
            <Play size={18} aria-hidden="true" />
          </button>
          <button type="button" className="icon-button" disabled aria-label={t('player.next')}>
            <SkipForward size={18} aria-hidden="true" />
          </button>
        </div>
      </aside>
    );
  }

  const title = current.title || current.id;
  const busy = snapshot.isLoading || snapshot.isBuffering;
  const repeatLabel = t(repeatModeLabelKey(snapshot.repeat));
  const cueLabel = t(cueStatusLabelKey(snapshot.cue.status));
  const errorKey = playbackErrorLabelKey(snapshot.error);
  const transitionProgress = Math.round(
    Math.max(0, Math.min(1, snapshot.crossfade.progress)) * 100,
  );
  const announcement = snapshot.interaction.isPending
    ? t('player.mixPendingSecondTap')
    : snapshot.crossfade.active || snapshot.interaction.isRunning
      ? t('player.transition.active', { progress: transitionProgress })
      : snapshot.cue.isAvailable
        ? t('player.announce.cue', { status: cueLabel })
        : snapshot.isPlaying
          ? t('player.announce.track', { title })
          : t('player.announce.paused', { title });
  const titleNode = current.album ? (
    <Link
      to={`/library?tab=albums&q=${encodeURIComponent(current.album)}`}
      className="player-track-title"
      aria-current={snapshot.isPlaying ? 'true' : undefined}
    >
      {title}
    </Link>
  ) : (
    <strong className="player-track-title" aria-current={snapshot.isPlaying ? 'true' : undefined}>
      {title}
    </strong>
  );

  return (
    <>
      <aside
        className="mini-player mini-player-active"
        aria-label={t('player.dockLabel')}
        data-playback-state={snapshot.playbackState}
      >
        <div className="mini-player-main">
          <Artwork
            src={current.artworkUrl}
            alt={t('library.artworkAlt', { title })}
            size="sm"
            className="player-artwork"
          />
          <div className="player-meta">
            {titleNode}
            <span className="player-artist">
              {current.artist ? (
                <Link
                  to={`/library?tab=artists&q=${encodeURIComponent(current.artist)}`}
                  aria-label={t('library.track.artistLink', { artist: current.artist })}
                >
                  {current.artist}
                </Link>
              ) : (
                '—'
              )}
            </span>
            <span className="player-meta-badges">
              <span className={cueStatusBadgeClass(snapshot.cue.status)} title={cueLabel}>
                {t('player.cue.next')}: {cueLabel}
              </span>
              {snapshot.crossfade.active && (
                <span className="badge badge-accent">
                  {t('player.transition.active', { progress: transitionProgress })}
                </span>
              )}
            </span>
          </div>

          <PlayerProgress className="player-progress-mini" />

          <div className="player-controls" role="group" aria-label={t('player.controlsLabel')}>
            <button
              type="button"
              className="icon-button"
              aria-label={t('player.previous')}
              onClick={() => actions.previous()}
            >
              <SkipBack size={18} aria-hidden="true" />
            </button>
            <button
              type="button"
              className="icon-button player-play-button"
              aria-label={snapshot.isPlaying ? t('player.pause') : t('player.play')}
              aria-busy={busy ? 'true' : undefined}
              onClick={() => (snapshot.isPlaying ? actions.pause() : actions.play())}
            >
              {busy ? (
                <Loader2 size={18} className="spin-icon" aria-hidden="true" />
              ) : snapshot.isPlaying ? (
                <Pause size={18} aria-hidden="true" />
              ) : (
                <Play size={18} aria-hidden="true" />
              )}
            </button>
            <button
              type="button"
              className="icon-button"
              aria-label={t('player.next')}
              onClick={() => actions.next()}
            >
              <SkipForward size={18} aria-hidden="true" />
            </button>
            <PlayerMixButton />
          </div>

          <div className="player-quick-controls">
            <PlayerVolume compact />
            <button
              type="button"
              className="icon-button"
              aria-label={t('player.repeat', { mode: repeatLabel })}
              aria-pressed={snapshot.repeat !== 'off'}
              title={t('player.repeat', { mode: repeatLabel })}
              onClick={() => actions.cycleRepeat()}
            >
              {snapshot.repeat === 'one' ? (
                <Repeat1 size={18} aria-hidden="true" />
              ) : (
                <Repeat size={18} aria-hidden="true" />
              )}
            </button>
            <button
              type="button"
              className="icon-button"
              aria-label={t('player.shuffle')}
              aria-pressed={snapshot.shuffle}
              title={t('player.shuffle')}
              onClick={() => actions.toggleShuffle()}
            >
              <Shuffle size={18} aria-hidden="true" />
            </button>
            <button
              type="button"
              className="icon-button"
              aria-label={t('player.queue.open')}
              title={t('player.queue.open')}
              aria-haspopup="dialog"
              aria-expanded={panel === 'queue'}
              onClick={() => setPanel('queue')}
            >
              <ListMusic size={18} aria-hidden="true" />
              <span className="player-count-badge" aria-hidden="true">
                {snapshot.queue.length}
              </span>
            </button>
            <button
              type="button"
              className="icon-button"
              aria-label={t('player.full.open')}
              title={t('player.full.open')}
              aria-haspopup="dialog"
              aria-expanded={panel === 'player'}
              onClick={() => setPanel('player')}
            >
              <Maximize2 size={18} aria-hidden="true" />
            </button>
          </div>
        </div>

        {snapshot.error && errorKey && panel === null && (
          <div className="alert alert-danger player-error" role="alert">
            <AlertCircle size={18} aria-hidden="true" />
            <div>
              <strong>{t('player.error.title')}</strong>
              <span>{t(errorKey)}</span>
            </div>
          </div>
        )}

        <div className="visually-hidden" aria-live="polite">
          {announcement}
        </div>
      </aside>

      <PlayerPanel
        open={panel === 'player'}
        onClose={() => setPanel(null)}
        onOpenQueue={() => setPanel('queue')}
      />
      <QueuePanel open={panel === 'queue'} onClose={() => setPanel(null)} />
    </>
  );
}
