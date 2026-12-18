import { ChevronDown, ChevronUp, ListPlus, Trash2 } from 'lucide-react';
import { Link } from 'react-router-dom';
import type { SortOrder, Track, TrackSort } from '../../api/types';
import { useI18n } from '../../i18n/I18nProvider';
import { formatDuration } from '../../utils/library';
import { Artwork } from './Artwork';
import { FavoriteButton } from './FavoriteButton';

export interface TrackListProps {
  tracks: Track[];
  label: string;
  sort?: TrackSort;
  order?: SortOrder;
  onToggleFavorite?: (track: Track) => void | Promise<void>;
  onAddToPlaylist?: (track: Track) => void;
  onRemoveTrack?: (track: Track) => void;
  selectable?: boolean;
  selectedIds?: Set<string>;
  onToggleSelect?: (track: Track) => void;
  onMoveTrack?: (track: Track, direction: -1 | 1) => void;
}

export function TrackList({
  tracks,
  label,
  sort,
  order,
  onToggleFavorite,
  onAddToPlaylist,
  onRemoveTrack,
  selectable = false,
  selectedIds,
  onToggleSelect,
  onMoveTrack,
}: TrackListProps) {
  const { t } = useI18n();

  const ariaSort = (key: TrackSort): 'ascending' | 'descending' | 'none' => {
    if (sort !== key) return 'none';
    return order === 'desc' ? 'descending' : 'ascending';
  };

  const hasActions = Boolean(onToggleFavorite || onAddToPlaylist || onRemoveTrack || onMoveTrack);

  return (
    <div className="table-wrap">
      <table className="track-table" aria-label={label}>
        <thead>
          <tr>
            {selectable && (
              <th scope="col">
                <span className="visually-hidden">{t('library.col.select')}</span>
              </th>
            )}
            <th scope="col" aria-sort={ariaSort('title')}>
              {t('library.col.title')}
            </th>
            <th scope="col" aria-sort={ariaSort('artist')}>
              {t('library.col.artist')}
            </th>
            <th scope="col" aria-sort={ariaSort('album')}>
              {t('library.col.album')}
            </th>
            <th scope="col" aria-sort={ariaSort('duration')}>
              {t('library.col.duration')}
            </th>
            <th scope="col" aria-sort={ariaSort('source')}>
              {t('library.col.source')}
            </th>
            {hasActions && (
              <th scope="col">
                <span className="visually-hidden">{t('library.col.actions')}</span>
              </th>
            )}
          </tr>
        </thead>
        <tbody>
          {tracks.map((track, index) => {
            const title = track.title || track.id;
            return (
              <tr key={track.id} className={track.available ? undefined : 'track-unavailable'}>
                {selectable && (
                  <td>
                    <input
                      type="checkbox"
                      className="row-checkbox"
                      aria-label={t('library.track.select', { title })}
                      checked={selectedIds?.has(track.id) ?? false}
                      onChange={() => onToggleSelect?.(track)}
                    />
                  </td>
                )}
                <th scope="row">
                  <div className="track-main">
                    <Artwork
                      src={track.artworkUrl}
                      alt={t('library.artworkAlt', { title })}
                      size="sm"
                    />
                    <div className="track-title-cell">
                      <span className="track-title">{title}</span>
                      <span className="badge-row">
                        {track.offline && (
                          <span className="badge badge-success">{t('library.badge.offline')}</span>
                        )}
                        {track.local && (
                          <span className="badge badge-accent">{t('library.badge.local')}</span>
                        )}
                        {!track.available && (
                          <span className="badge badge-danger">
                            {t('library.badge.unavailable')}
                          </span>
                        )}
                      </span>
                    </div>
                  </div>
                </th>
                <td>
                  {track.artist ? (
                    <Link
                      to={`/library?tab=artists&q=${encodeURIComponent(track.artist)}`}
                      aria-label={t('library.track.artistLink', { artist: track.artist })}
                    >
                      {track.artist}
                    </Link>
                  ) : (
                    '—'
                  )}
                </td>
                <td>
                  {track.album ? (
                    <Link
                      to={`/library?tab=albums&q=${encodeURIComponent(track.album)}`}
                      aria-label={t('library.track.albumLink', { album: track.album })}
                    >
                      {track.album}
                    </Link>
                  ) : (
                    '—'
                  )}
                </td>
                <td className="track-duration">{formatDuration(track.duration)}</td>
                <td>
                  <span className="pill track-source">{track.source}</span>
                </td>
                {hasActions && (
                  <td>
                    <div className="track-actions">
                      {onMoveTrack && (
                        <>
                          <button
                            type="button"
                            className="icon-button"
                            aria-label={t('library.playlist.moveUp', { title })}
                            disabled={index === 0}
                            onClick={() => onMoveTrack(track, -1)}
                          >
                            <ChevronUp size={18} aria-hidden="true" />
                          </button>
                          <button
                            type="button"
                            className="icon-button"
                            aria-label={t('library.playlist.moveDown', { title })}
                            disabled={index === tracks.length - 1}
                            onClick={() => onMoveTrack(track, 1)}
                          >
                            <ChevronDown size={18} aria-hidden="true" />
                          </button>
                        </>
                      )}
                      {onToggleFavorite && (
                        <FavoriteButton
                          liked={track.liked}
                          title={title}
                          onToggle={() => onToggleFavorite(track)}
                        />
                      )}
                      {onAddToPlaylist && (
                        <button
                          type="button"
                          className="icon-button"
                          aria-label={t('library.addToPlaylist.forTrack', { title })}
                          title={t('library.addToPlaylist.forTrack', { title })}
                          onClick={() => onAddToPlaylist(track)}
                        >
                          <ListPlus size={18} aria-hidden="true" />
                        </button>
                      )}
                      {onRemoveTrack && (
                        <button
                          type="button"
                          className="icon-button"
                          aria-label={t('library.playlist.removeTrack', { title })}
                          title={t('library.playlist.removeTrack', { title })}
                          onClick={() => onRemoveTrack(track)}
                        >
                          <Trash2 size={18} aria-hidden="true" />
                        </button>
                      )}
                    </div>
                  </td>
                )}
              </tr>
            );
          })}
        </tbody>
      </table>
    </div>
  );
}
