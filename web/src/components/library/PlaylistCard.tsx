import { Link } from 'react-router-dom';
import type { Playlist } from '../../api/types';
import { useI18n } from '../../i18n/I18nProvider';
import { formatLibraryDate } from '../../utils/library';
import { Artwork } from './Artwork';

export function PlaylistCard({ playlist }: { playlist: Playlist }) {
  const { t, locale } = useI18n();
  return (
    <Link
      to={`/library/playlists/${encodeURIComponent(playlist.id)}`}
      className="library-card"
    >
      <Artwork
        src={playlist.artworkUrl}
        alt={t('library.artworkAlt', { title: playlist.name })}
        size="lg"
      />
      <div className="library-card-body">
        <h3>{playlist.name}</h3>
        {playlist.description && <p className="library-card-meta">{playlist.description}</p>}
        <div className="badge-row">
          {playlist.mixEnabled && (
            <span className="badge badge-accent">{t('library.playlists.mixBadge')}</span>
          )}
          <span className="pill">{t('library.card.tracks', { count: playlist.trackCount })}</span>
        </div>
        <p className="library-card-meta">
          {t('library.playlists.updated', {
            date: formatLibraryDate(playlist.updatedAt, locale),
          })}
        </p>
      </div>
    </Link>
  );
}
