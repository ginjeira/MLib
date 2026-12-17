import { Music2, Play, SkipBack, SkipForward } from 'lucide-react';
import { useI18n } from '../i18n/I18nProvider';

export function MiniPlayer() {
  const { t } = useI18n();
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
