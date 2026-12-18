import { Link } from 'react-router-dom';
import type { Album } from '../../api/types';
import { useI18n } from '../../i18n/I18nProvider';
import { Artwork } from './Artwork';

export function AlbumCard({ album }: { album: Album }) {
  const { t } = useI18n();
  return (
    <Link to={`/library/albums/${encodeURIComponent(album.id)}`} className="library-card">
      <Artwork
        src={album.artworkUrl}
        alt={t('library.artworkAlt', { title: album.title })}
        size="lg"
      />
      <div className="library-card-body">
        <h3>{album.title}</h3>
        <p className="library-card-meta">{album.artist}</p>
        <div className="badge-row">
          {album.year && <span className="pill">{album.year}</span>}
          <span className="pill">{t('library.card.tracks', { count: album.trackCount })}</span>
        </div>
      </div>
    </Link>
  );
}
