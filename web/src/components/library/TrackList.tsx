import { useEffect, useRef } from 'react';
import { AudioLines, ChevronDown, ChevronUp, ListEnd, ListMusic, ListPlus, Pause, Play, Trash2 } from 'lucide-react';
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
  onPlay?: (track: Track, index: number) => void;
  onAddToQueue?: (track: Track) => void;
  onPlayNext?: (track: Track) => void;
  currentTrackId?: string | null;
  isPlaying?: boolean;
  selectable?: boolean;
  selectedIds?: Set<string>;
  onToggleSelect?: (track: Track) => void;
  showSelectAll?: boolean;
  onToggleSelectAll?: (selected: boolean) => void;
  allSelected?: boolean;
  someSelected?: boolean;
  onDeleteTrack?: (track: Track) => void;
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
  onPlay,
  onAddToQueue,
  onPlayNext,
  currentTrackId,
  isPlaying = false,
  selectable = false,
  selectedIds,
  onToggleSelect,
  showSelectAll = false,
  onToggleSelectAll,
  allSelected = false,
  someSelected = false,
  onDeleteTrack,
  onMoveTrack,
}: TrackListProps) {
  const { t } = useI18n();
  const selectAllRef = useRef<HTMLInputElement>(null);

  useEffect(() => {
    if (selectAllRef.current) {
      selectAllRef.current.indeterminate = Boolean(someSelected && !allSelected);
    }
  }, [someSelected, allSelected, showSelectAll, selectable]);

  const ariaSort = (key: TrackSort): 'ascending' | 'descending' | 'none' => {
    if (sort !== key) return 'none';
    return order === 'desc' ? 'descending' : 'ascending';
  };

  const hasActions = Boolean(
    onToggleFavorite ||
      onAddToPlaylist ||
      onRemoveTrack ||
      onMoveTrack ||
      onAddToQueue ||
      onPlayNext ||
      onDeleteTrack,
  );

  return (
    <div className="table-wrap">
      <table className="track-table" aria-label={label}>
        <thead>
          <tr>
            {selectable && (
              <th scope="col" className="track-select-cell">
                {showSelectAll ? (
                  <label className="row-select-target select-all-target">
                    <input
                      ref={selectAllRef}
                      type="checkbox"
                      className="row-checkbox"
                      aria-label={t('library.track.selectAll')}
                      checked={allSelected}
                      disabled={tracks.length === 0}
                      onChange={(event) => onToggleSelectAll?.(event.target.checked)}
                    />
                  </label>
                ) : (
                  <span className="visually-hidden">{t('library.col.select')}</span>
                )}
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
            const isCurrent = currentTrackId === track.id;
            const isSelected = selectable && (selectedIds?.has(track.id) ?? false);
            const rowClasses = [
              track.available ? '' : 'track-unavailable',
              isCurrent ? 'track-current' : '',
              isSelected ? 'track-selected' : '',
            ]
              .filter(Boolean)
              .join(' ');
            return (
              <tr
                key={track.id}
                className={rowClasses || undefined}
                aria-current={isCurrent ? 'true' : undefined}
                data-selected={isSelected ? 'true' : undefined}
              >
                {selectable && (
                  <td className="track-select-cell">
                    <label className="row-select-target">
                      <input
                        type="checkbox"
                        className="row-checkbox"
                        aria-label={t('library.track.select', { title })}
                        checked={selectedIds?.has(track.id) ?? false}
                        onChange={() => onToggleSelect?.(track)}
                      />
                    </label>
                  </td>
                )}
                <th scope="row">
                  <div className="track-main">
                    {onPlay && (
                      <button
                        type="button"
                        className="icon-button track-play-button"
                        aria-label={t('library.track.play', { title })}
                        title={t('library.track.play', { title })}
                        onClick={() => onPlay(track, index)}
                      >
                        <Play size={18} aria-hidden="true" />
                      </button>
                    )}
                    <Artwork
                      src={track.artworkUrl}
                      alt={t('library.artworkAlt', { title })}
                      size="sm"
                    />
                    <div className="track-title-cell">
                      <span className="track-title-row">
                        <span className="track-title">{title}</span>
                        {isCurrent && (
                          <span
                            className="track-current-indicator"
                            data-playing={isPlaying ? 'true' : 'false'}
                          >
                            {isPlaying ? (
                              <AudioLines size={16} aria-hidden="true" />
                            ) : (
                              <Pause size={16} aria-hidden="true" />
                            )}
                            <span className="visually-hidden">
                              {isPlaying
                                ? t('library.track.current', { title })
                                : t('library.track.currentPaused', { title })}
                            </span>
                          </span>
                        )}
                      </span>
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
                      {onPlayNext && (
                        <button
                          type="button"
                          className="icon-button"
                          aria-label={t('player.queue.playNextAction', { title })}
                          title={t('player.queue.playNextAction', { title })}
                          onClick={() => onPlayNext(track)}
                        >
                          <ListEnd size={18} aria-hidden="true" />
                        </button>
                      )}
                      {onAddToQueue && (
                        <button
                          type="button"
                          className="icon-button"
                          aria-label={t('player.queue.addAction', { title })}
                          title={t('player.queue.addAction', { title })}
                          onClick={() => onAddToQueue(track)}
                        >
                          <ListMusic size={18} aria-hidden="true" />
                        </button>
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
                      {onDeleteTrack && (
                        <button
                          type="button"
                          className="icon-button"
                          aria-label={t('library.track.delete', { title })}
                          title={t('library.track.delete', { title })}
                          onClick={() => onDeleteTrack(track)}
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
