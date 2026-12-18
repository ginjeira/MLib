import { Link } from 'react-router-dom';
import type { Artist } from '../../api/types';
import { useI18n } from '../../i18n/I18nProvider';
import { Artwork } from './Artwork';

export function ArtistCard({ artist }: { artist: Artist }) {
  const { t } = useI18n();
  return (
    <Link
      to={`/library/artists/${encodeURIComponent(artist.id)}`}
      className="library-card"
    >
      <Artwork
        src={artist.artworkUrl}
        alt={t('library.artworkAlt', { title: artist.name })}
        size="lg"
      />
      <div className="library-card-body">
        <h3>{artist.name}</h3>
        <div className="badge-row">
          <span className="pill">{t('library.card.tracks', { count: artist.trackCount })}</span>
          <span className="pill">{t('library.card.albums', { count: artist.albumCount })}</span>
        </div>
      </div>
    </Link>
  );
}
