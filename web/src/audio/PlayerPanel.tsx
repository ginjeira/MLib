import { ListMusic, Pause, Play, RefreshCw, Repeat, Repeat1, Shuffle, SkipBack, SkipForward } from 'lucide-react';
import { Link } from 'react-router-dom';
import { Modal } from '../components/Modal';
import { Artwork } from '../components/library/Artwork';
import { useI18n } from '../i18n/I18nProvider';
import { PlayerMixButton } from './PlayerMixButton';
import { PlayerProgress } from './PlayerProgress';
import { usePlayer } from './PlayerProvider';
import { PlayerVolume } from './PlayerVolume';
import {
  cueReasonLabelKey,
  cueStatusBadgeClass,
  cueStatusLabelKey,
  playbackErrorLabelKey,
  repeatModeLabelKey,
  transitionKindLabelKey,
} from './playerUi';

interface PlayerPanelProps {
  open: boolean;
  onClose: () => void;
  onOpenQueue?: () => void;
}

export function PlayerPanel({ open, onClose, onOpenQueue }: PlayerPanelProps) {
  const { t } = useI18n();
  const { snapshot, actions } = usePlayer();
  const current = snapshot.currentTrack;
  const title = current?.title || current?.id || '';
  const cue = snapshot.cue;
  const errorKey = playbackErrorLabelKey(snapshot.error);
  const cueReasonKey = cueReasonLabelKey(cue.reason);
  const transition = snapshot.crossfade;
  const transitionActive = transition.active || snapshot.interaction.isRunning;
  const progressPercent = Math.round(Math.max(0, Math.min(1, transition.progress)) * 100);
  const nextTitle = cue.title ?? snapshot.nextTrack?.title ?? '';
  const nextArtist = cue.artist ?? snapshot.nextTrack?.artist ?? '';
  const nextArtwork = cue.artwork ?? snapshot.nextTrack?.artworkUrl ?? null;
  const hasNextPreview = Boolean(
    cue.nextTrackId || nextTitle || nextArtist || nextArtwork || snapshot.nextTrack,
  );

  return (
    <Modal
      open={open}
      titleId="player-panel-title"
      closeLabel={t('player.full.close')}
      onClose={onClose}
      className="player-panel-modal"
    >
      <div className="player-panel">
        <div className="modal-header">
          <h2 id="player-panel-title">{t('player.full.title')}</h2>
        </div>

        {!current ? (
          <p className="muted">{t('player.idleTitle')}</p>
        ) : (
          <>
            <div className="player-panel-hero">
              <div className="player-panel-artwork-wrap">
                <Artwork
                  src={current.artworkUrl}
                  alt={t('library.artworkAlt', { title })}
                  size="lg"
                />
              </div>
              <div className="player-panel-meta">
                <h3 className="player-panel-track-title">{title}</h3>
                <div className="player-panel-links">
                  {current.artist ? (
                    <Link
                      to={`/library?tab=artists&q=${encodeURIComponent(current.artist)}`}
                      aria-label={t('library.track.artistLink', { artist: current.artist })}
                    >
                      {current.artist}
                    </Link>
                  ) : (
                    <span>—</span>
                  )}
                  {current.album && (
                    <>
                      <span aria-hidden="true"> · </span>
                      <Link
                        to={`/library?tab=albums&q=${encodeURIComponent(current.album)}`}
                        aria-label={t('library.track.albumLink', { album: current.album })}
                      >
                        {current.album}
                      </Link>
                    </>
                  )}
                </div>
                <div className="badge-row">
                  <span className="badge badge-accent">
                    {snapshot.isPlaying ? t('player.nowPlaying') : t('player.pausedNow')}
                  </span>
                  {snapshot.isLoading && (
                    <span className="badge">{t('player.loading')}</span>
                  )}
                  {snapshot.isBuffering && (
                    <span className="badge">{t('player.buffering')}</span>
                  )}
                  <span className={cueStatusBadgeClass(cue.status)}>
                    {t('player.cue.status')}: {t(cueStatusLabelKey(cue.status))}
                  </span>
                </div>
                <div className="player-panel-transport" role="group" aria-label={t('player.controlsLabel')}>
                  <button
                    type="button"
                    className="icon-button"
                    aria-label={t('player.previous')}
                    onClick={() => actions.previous()}
                  >
                    <SkipBack size={20} aria-hidden="true" />
                  </button>
                  <button
                    type="button"
                    className="button button-primary player-play-button"
                    aria-label={snapshot.isPlaying ? t('player.pause') : t('player.play')}
                    aria-busy={snapshot.isLoading || snapshot.isBuffering ? 'true' : undefined}
                    onClick={() => (snapshot.isPlaying ? actions.pause() : actions.play())}
                  >
                    {snapshot.isPlaying ? (
                      <Pause size={20} aria-hidden="true" />
                    ) : (
                      <Play size={20} aria-hidden="true" />
                    )}
                    <span>{snapshot.isPlaying ? t('player.pause') : t('player.play')}</span>
                  </button>
                  <button
                    type="button"
                    className="icon-button"
                    aria-label={t('player.next')}
                    onClick={() => actions.next()}
                  >
                    <SkipForward size={20} aria-hidden="true" />
                  </button>
                  <PlayerMixButton showLabel />
                </div>
              </div>
            </div>

            <PlayerProgress />

            <div className="player-panel-tools">
              <PlayerVolume />
              <div className="player-panel-modes" role="group" aria-label={t('player.controlsLabel')}>
                <button
                  type="button"
                  className="button"
                  aria-label={t('player.repeat', {
                    mode: t(repeatModeLabelKey(snapshot.repeat)),
                  })}
                  aria-pressed={snapshot.repeat !== 'off'}
                  onClick={() => actions.cycleRepeat()}
                >
                  {snapshot.repeat === 'one' ? (
                    <Repeat1 size={18} aria-hidden="true" />
                  ) : (
                    <Repeat size={18} aria-hidden="true" />
                  )}
                  <span>{t(repeatModeLabelKey(snapshot.repeat))}</span>
                </button>
                <button
                  type="button"
                  className="button"
                  aria-label={t('player.shuffle')}
                  aria-pressed={snapshot.shuffle}
                  onClick={() => actions.toggleShuffle()}
                >
                  <Shuffle size={18} aria-hidden="true" />
                  <span>{t('player.shuffle')}</span>
                </button>
                {onOpenQueue && (
                  <button type="button" className="button" onClick={onOpenQueue}>
                    <ListMusic size={18} aria-hidden="true" />
                    <span>{t('player.queue.open')}</span>
                  </button>
                )}
              </div>
            </div>

            {snapshot.error && errorKey && (
              <div className="alert alert-danger" role="alert">
                <strong>{t('player.error.title')}</strong>
                <span>{t(errorKey)}</span>
              </div>
            )}

            <section className="player-cue-card" aria-labelledby="player-cue-title">
              <div className="player-cue-header">
                <h3 id="player-cue-title">{t('player.cue.title')}</h3>
                <span className={cueStatusBadgeClass(cue.status)}>
                  {t(cueStatusLabelKey(cue.status))}
                </span>
              </div>

              {hasNextPreview ? (
                <div className="player-cue-track">
                  <Artwork
                    src={nextArtwork}
                    alt={t('library.artworkAlt', {
                      title: nextTitle || t('player.cue.next'),
                    })}
                    size="sm"
                  />
                  <div className="player-cue-meta">
                    <span className="eyebrow">{t('player.cue.next')}</span>
                    <strong>{nextTitle || t('player.cue.next')}</strong>
                    {nextArtist && <span className="muted">{nextArtist}</span>}
                  </div>
                </div>
              ) : (
                <p className="muted">{t('player.cue.none')}</p>
              )}

              <dl className="player-cue-details">
                <div className="status-row">
                  <dt>{t('player.cue.status')}</dt>
                  <dd>{t(cueStatusLabelKey(cue.status))}</dd>
                </div>
                {cueReasonKey && (
                  <div className="status-row">
                    <dt>{t('player.cue.reasonLabel')}</dt>
                    <dd>{t(cueReasonKey)}</dd>
                  </div>
                )}
                {snapshot.interaction.isPending && (
                  <div className="status-row">
                    <dt>{t('player.mix')}</dt>
                    <dd>{t('player.mixPendingSecondTap')}</dd>
                  </div>
                )}
              </dl>

              {transitionActive && (
                <div className="player-transition" aria-live="polite">
                  <span className="badge badge-accent">
                    {t(transitionKindLabelKey(transition.kind ?? 'manual'))}
                  </span>
                  <span>
                    {t('player.transition.active', { progress: progressPercent })}
                  </span>
                  <progress max={100} value={progressPercent} aria-label={t('player.transition')} />
                </div>
              )}

              <div className="player-cue-actions">
                <PlayerMixButton showLabel />
                {(cue.isFailed || cue.isStalled) && (
                  <button
                    type="button"
                    className="button"
                    aria-label={t('player.cue.retryLabel')}
                    onClick={() => actions.retryCue()}
                  >
                    <RefreshCw size={18} aria-hidden="true" />
                    <span>{t('player.cue.retry')}</span>
                  </button>
                )}
              </div>

              <p className="muted player-cue-note">{t('player.cue.trueMixUnavailable')}</p>
            </section>
          </>
        )}
      </div>
    </Modal>
  );
}
