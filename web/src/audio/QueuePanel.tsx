import { Play, Repeat, Repeat1, Shuffle, Trash2 } from 'lucide-react';
import { Modal } from '../components/Modal';
import { Artwork } from '../components/library/Artwork';
import { useI18n } from '../i18n/I18nProvider';
import { usePlayer } from './PlayerProvider';
import { repeatModeLabelKey } from './playerUi';

interface QueuePanelProps {
  open: boolean;
  onClose: () => void;
}

export function QueuePanel({ open, onClose }: QueuePanelProps) {
  const { t } = useI18n();
  const { snapshot, actions } = usePlayer();
  const repeatLabel = t(repeatModeLabelKey(snapshot.repeat));
  const crossfadeLabel =
    snapshot.crossfadeSeconds > 0
      ? t('player.queue.crossfadeValue', { seconds: snapshot.crossfadeSeconds })
      : t('player.queue.crossfadeOff');

  return (
    <Modal
      open={open}
      titleId="queue-panel-title"
      closeLabel={t('player.queue.close')}
      onClose={onClose}
      className="queue-panel-modal"
    >
      <div className="queue-panel">
        <div className="modal-header">
          <h2 id="queue-panel-title">{t('player.queue.title')}</h2>
          <p className="muted">
            {t('player.queue.crossfade')}: {crossfadeLabel}
          </p>
        </div>

        <div className="queue-panel-controls">
          <button
            type="button"
            className="button"
            aria-label={t('player.repeat', { mode: repeatLabel })}
            aria-pressed={snapshot.repeat !== 'off'}
            onClick={() => actions.cycleRepeat()}
          >
            {snapshot.repeat === 'one' ? (
              <Repeat1 size={18} aria-hidden="true" />
            ) : (
              <Repeat size={18} aria-hidden="true" />
            )}
            <span>
              {t('player.queue.repeat')}: {repeatLabel}
            </span>
          </button>
          <button
            type="button"
            className="button"
            aria-label={t('player.queue.shuffle')}
            aria-pressed={snapshot.shuffle}
            onClick={() => actions.toggleShuffle()}
          >
            <Shuffle size={18} aria-hidden="true" />
            <span>{t('player.queue.shuffle')}</span>
          </button>
        </div>

        {snapshot.queue.length === 0 ? (
          <p className="muted">{t('player.queue.empty')}</p>
        ) : (
          <ol className="queue-list" aria-label={t('player.queue.title')}>
            {snapshot.queue.map((track, index) => {
              const title = track.title || track.id;
              const isCurrent =
                snapshot.currentIndex === index ||
                (snapshot.currentIndex < 0 && snapshot.currentTrack?.id === track.id);
              const isNext =
                !isCurrent &&
                (snapshot.nextTrack?.id === track.id ||
                  (snapshot.currentIndex >= 0 && index === snapshot.currentIndex + 1));
              return (
                <li
                  key={`${track.id}-${index}`}
                  className={`queue-item${isCurrent ? ' queue-item-current' : ''}${isNext ? ' queue-item-next' : ''}`}
                  aria-current={isCurrent ? 'true' : undefined}
                >
                  <Artwork
                    src={track.artworkUrl}
                    alt={t('library.artworkAlt', { title })}
                    size="sm"
                  />
                  <div className="queue-item-meta">
                    <strong>{title}</strong>
                    <span className="muted">{track.artist || '—'}</span>
                    {(isCurrent || isNext) && (
                      <div className="badge-row">
                        {isCurrent && (
                          <span className="badge badge-accent">{t('player.queue.current')}</span>
                        )}
                        {isNext && <span className="badge">{t('player.queue.next')}</span>}
                      </div>
                    )}
                  </div>
                  <div className="queue-item-actions">
                    <button
                      type="button"
                      className="icon-button"
                      aria-label={t('player.queue.jump', { title })}
                      title={t('player.queue.jump', { title })}
                      onClick={() => actions.jumpTo(index)}
                    >
                      <Play size={18} aria-hidden="true" />
                    </button>
                    {!isCurrent && (
                      <button
                        type="button"
                        className="icon-button"
                        aria-label={t('player.queue.remove', { title })}
                        title={t('player.queue.remove', { title })}
                        onClick={() => actions.removeFromQueue(index)}
                      >
                        <Trash2 size={18} aria-hidden="true" />
                      </button>
                    )}
                  </div>
                </li>
              );
            })}
          </ol>
        )}

        <div className="queue-panel-footer">
          <button
            type="button"
            className="button button-danger"
            disabled={snapshot.queue.length === 0}
            onClick={() => actions.clearQueue()}
          >
            <Trash2 size={18} aria-hidden="true" />
            <span>{t('player.queue.clear')}</span>
          </button>
        </div>
      </div>
    </Modal>
  );
}
