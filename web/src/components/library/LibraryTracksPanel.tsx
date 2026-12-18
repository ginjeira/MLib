import { useEffect, useState } from 'react';
import { Trash2 } from 'lucide-react';
import { apiClient } from '../../api/client';
import type {
  LibraryRemovalFailure,
  LibraryRemovalSkip,
  SortOrder,
  Track,
  TrackSort,
} from '../../api/types';
import { useApiQuery } from '../../hooks/useApiQuery';
import { useI18n } from '../../i18n/I18nProvider';
import {
  dispatchLibraryChanged,
  libraryErrorMessage,
  removalReasonLabel,
  toApiError,
} from '../../utils/library';
import { AddToPlaylistDialog } from './AddToPlaylistDialog';
import { ConfirmDialog } from '../ConfirmDialog';
import { Pagination } from './Pagination';
import { TrackList } from './TrackList';
import { EmptyState, LibraryError, LibraryLoading } from './States';
import { usePlayer } from '../../audio/PlayerProvider';

export const LIBRARY_PAGE_SIZE = 20;

interface LibraryTracksPanelProps {
  mode: 'tracks' | 'favorites';
  q: string;
  sort: TrackSort;
  order: SortOrder;
  offset: number;
  source: string;
  offline: boolean;
  favoriteFilter: boolean;
  onOffsetChange: (offset: number) => void;
}

interface RemovalIssues {
  failed: LibraryRemovalFailure[];
  skipped: LibraryRemovalSkip[];
}

const NO_ISSUES: RemovalIssues = { failed: [], skipped: [] };

export function LibraryTracksPanel({
  mode,
  q,
  sort,
  order,
  offset,
  source,
  offline,
  favoriteFilter,
  onOffsetChange,
}: LibraryTracksPanelProps) {
  const { t } = useI18n();
  const { snapshot, actions } = usePlayer();
  const { state, reload } = useApiQuery(
    (signal) =>
      apiClient.getLibraryTracks(
        {
          limit: LIBRARY_PAGE_SIZE,
          offset,
          sort,
          order,
          q: q || undefined,
          source: source || undefined,
          favorite: mode === 'favorites' ? true : favoriteFilter || undefined,
          offline: offline || undefined,
        },
        signal,
      ),
    [mode, offset, sort, order, q, source, offline, favoriteFilter],
  );

  const [likedOverrides, setLikedOverrides] = useState<Record<string, boolean>>({});
  const [removedIds, setRemovedIds] = useState<Set<string>>(new Set());
  const [errorMessage, setErrorMessage] = useState('');
  const [announcement, setAnnouncement] = useState('');
  const [addTrackIds, setAddTrackIds] = useState<string[] | null>(null);
  const [selectionMode, setSelectionMode] = useState(false);
  const [selectedIds, setSelectedIds] = useState<Set<string>>(new Set());
  const [deleteIds, setDeleteIds] = useState<string[] | null>(null);
  const [deleteTelegram, setDeleteTelegram] = useState(false);
  const [deleting, setDeleting] = useState(false);
  const [removalIssues, setRemovalIssues] = useState<RemovalIssues>(NO_ISSUES);

  useEffect(() => {
    setLikedOverrides({});
    setRemovedIds(new Set());
    setErrorMessage('');
    setSelectedIds(new Set());
    setDeleteIds(null);
    setDeleteTelegram(false);
    setRemovalIssues(NO_ISSUES);
  }, [mode, offset, sort, order, q, source, offline, favoriteFilter]);

  const handleToggleFavorite = async (track: Track) => {
    const currentLiked = likedOverrides[track.id] ?? track.liked;
    const nextLiked = !currentLiked;
    setErrorMessage('');
    setAnnouncement('');
    setLikedOverrides((previous) => ({ ...previous, [track.id]: nextLiked }));
    if (mode === 'favorites' && !nextLiked) {
      setRemovedIds((previous) => new Set(previous).add(track.id));
      setSelectedIds((previous) => {
        if (!previous.has(track.id)) return previous;
        const next = new Set(previous);
        next.delete(track.id);
        return next;
      });
    }
    try {
      const response = await apiClient.setTrackFavorite(track.id, { liked: nextLiked });
      setLikedOverrides((previous) => ({ ...previous, [track.id]: response.liked }));
      if (mode === 'favorites' && !response.liked) {
        setRemovedIds((previous) => new Set(previous).add(track.id));
        setSelectedIds((previous) => {
          if (!previous.has(track.id)) return previous;
          const next = new Set(previous);
          next.delete(track.id);
          return next;
        });
      }
    } catch (error) {
      setLikedOverrides((previous) => ({ ...previous, [track.id]: currentLiked }));
      setRemovedIds((previous) => {
        const next = new Set(previous);
        next.delete(track.id);
        return next;
      });
      setErrorMessage(libraryErrorMessage(t, toApiError(error)));
    }
  };

  const openDelete = (ids: string[]) => {
    if (ids.length === 0) return;
    setErrorMessage('');
    setAnnouncement('');
    setRemovalIssues(NO_ISSUES);
    setDeleteIds(ids);
    setDeleteTelegram(false);
  };

  const handleCancelDelete = () => {
    if (deleting) return;
    setDeleteIds(null);
    setDeleteTelegram(false);
  };

  const handleConfirmDelete = async () => {
    if (!deleteIds || deleteIds.length === 0 || deleting) return;
    const targets = deleteIds.slice();
    const alreadyRemoved = removedIds;
    setDeleting(true);
    setErrorMessage('');
    try {
      const summary = await apiClient.deleteLibraryTracks({
        trackIds: targets,
        deleteFromTelegram: deleteTelegram,
      });
      const removed = Array.isArray(summary.removedTrackIds) ? summary.removedTrackIds : [];
      if (removed.length > 0) {
        setRemovedIds((previous) => {
          const next = new Set(previous);
          removed.forEach((id) => next.add(id));
          return next;
        });
        setSelectedIds((previous) => {
          const next = new Set(previous);
          removed.forEach((id) => next.delete(id));
          return next;
        });
        actions.removeTracks(removed);
      }
      setAnnouncement(
        t('library.removal.summary', {
          removed: summary.libraryRemoved,
          telegram: summary.telegramMessagesDeleted,
        }),
      );
      setRemovalIssues({
        failed: Array.isArray(summary.failed) ? summary.failed : [],
        skipped: Array.isArray(summary.skipped) ? summary.skipped : [],
      });
      setDeleteIds(null);
      setDeleteTelegram(false);
      dispatchLibraryChanged();
      if (state.status === 'success') {
        const nextRemoved = new Set(alreadyRemoved);
        removed.forEach((id) => nextRemoved.add(id));
        const remainingOnPage = state.data.items.filter((track) => !nextRemoved.has(track.id)).length;
        if (remainingOnPage === 0 && offset > 0) {
          onOffsetChange(Math.max(0, offset - LIBRARY_PAGE_SIZE));
        }
      }
    } catch (error) {
      const apiError = toApiError(error);
      setErrorMessage(libraryErrorMessage(t, apiError));
      setDeleteIds(null);
      setDeleteTelegram(false);
      if (apiError.status === 404 || apiError.code === 'not_found') reload();
    } finally {
      setDeleting(false);
    }
  };

  if (state.status === 'loading') return <LibraryLoading />;
  if (state.status === 'error') return <LibraryError error={state.error} onRetry={reload} />;

  const effectiveTracks = state.data.items
    .filter((track) => !removedIds.has(track.id))
    .map((track) =>
      likedOverrides[track.id] === undefined
        ? track
        : { ...track, liked: likedOverrides[track.id] as boolean },
    );
  const effectiveTotal = Math.max(0, state.data.total - removedIds.size);
  const selectedTracks = effectiveTracks.filter((track) => selectedIds.has(track.id));
  const allSelected =
    effectiveTracks.length > 0 && effectiveTracks.every((track) => selectedIds.has(track.id));
  const someSelected =
    !allSelected && effectiveTracks.some((track) => selectedIds.has(track.id));
  const selectedCount = selectedTracks.length;

  const notices = (
    <>
      {errorMessage && (
        <div className="alert alert-danger" role="alert">
          <strong>{errorMessage}</strong>
        </div>
      )}
      {announcement && (
        <p className="alert alert-success" role="status">
          {announcement}
        </p>
      )}
      {removalIssues.failed.length > 0 && (
        <div className="alert alert-danger" role="alert">
          <strong>{t('library.removal.failedTitle')}</strong>
          <ul className="removal-reason-list">
            {removalIssues.failed.map((failure, index) => {
              const title = failure.titles?.[0] || failure.trackIds?.[0] || '';
              return (
                <li key={`${failure.trackIds?.join(',') ?? ''}-${index}`}>
                  {t('library.removal.item', {
                    title,
                    reason: removalReasonLabel(t, failure.reason),
                  })}
                </li>
              );
            })}
          </ul>
        </div>
      )}
      {removalIssues.skipped.length > 0 && (
        <div className="alert alert-warning" role="alert">
          <strong>{t('library.removal.skippedTitle')}</strong>
          <ul className="removal-reason-list">
            {removalIssues.skipped.map((entry, index) => {
              const title = entry.titles?.[0] || entry.trackIds?.[0] || '';
              return (
                <li key={`${entry.trackIds?.join(',') ?? ''}-${index}`}>
                  {t('library.removal.item', {
                    title,
                    reason: removalReasonLabel(t, entry.reason),
                  })}
                </li>
              );
            })}
          </ul>
        </div>
      )}
    </>
  );

  const deleteDialog = (
    <ConfirmDialog
      open={deleteIds !== null}
      title={t('library.removal.title')}
      titleId="library-removal-title"
      body={t('library.removal.body', { count: deleteIds?.length ?? 0 })}
      confirmLabel={
        deleting ? t('library.removal.confirming') : t('library.removal.confirm')
      }
      cancelLabel={t('library.cancel')}
      destructive
      busy={deleting}
      className="modal-wide"
      onConfirm={() => void handleConfirmDelete()}
      onCancel={handleCancelDelete}
    >
      <div className="removal-dialog-content">
        <ul className="removal-warnings">
          <li>{t('library.removal.warning.library')}</li>
          <li>{t('library.removal.warning.sync')}</li>
          <li>{t('library.removal.warning.otherDevices')}</li>
        </ul>
        <label className="checkbox-field removal-telegram-option" htmlFor="library-removal-telegram">
          <input
            id="library-removal-telegram"
            type="checkbox"
            checked={deleteTelegram}
            disabled={deleting}
            aria-describedby="library-removal-telegram-note"
            onChange={(event) => setDeleteTelegram(event.target.checked)}
          />
          <span>{t('library.removal.telegramLabel')}</span>
        </label>
        <p className="muted removal-telegram-note" id="library-removal-telegram-note">
          {deleteTelegram
            ? t('library.removal.telegramOn')
            : t('library.removal.telegramOff')}
        </p>
      </div>
    </ConfirmDialog>
  );

  if (state.data.items.length === 0 || effectiveTracks.length === 0) {
    return (
      <div className="stack">
        {notices}
        <EmptyState
          titleKey={mode === 'favorites' ? 'library.empty.favorites' : 'library.empty.tracks'}
        />
        {deleteDialog}
      </div>
    );
  }

  return (
    <div className="stack">
      {notices}
      <div className="library-selection-bar">
        <button
          type="button"
          className="button"
          aria-pressed={selectionMode}
          onClick={() => {
            if (selectionMode) {
              setSelectedIds(new Set());
            }
            setSelectionMode((previous) => !previous);
          }}
        >
          {selectionMode ? t('library.selection.exit') : t('library.selection.enter')}
        </button>
        {selectionMode && (
          <div className="selection-toolbar">
            <p className="selection-count" role="status" aria-live="polite">
              {t('library.selection.count', { count: selectedCount })}
            </p>
            <div className="selection-toolbar-actions">
              <button
                type="button"
                className="button"
                disabled={allSelected}
                onClick={() =>
                  setSelectedIds(new Set(effectiveTracks.map((track) => track.id)))
                }
              >
                {t('library.selection.selectPage')}
              </button>
              <button
                type="button"
                className="button"
                disabled={selectedCount === 0}
                onClick={() => setSelectedIds(new Set())}
              >
                {t('library.selection.clear')}
              </button>
              <button
                type="button"
                className="button"
                disabled={selectedCount === 0}
                onClick={() =>
                  setAddTrackIds(selectedTracks.map((track) => track.id))
                }
              >
                {t('library.selection.addToPlaylist', { count: selectedCount })}
              </button>
              <button
                type="button"
                className="button"
                disabled={selectedCount === 0}
                onClick={() => {
                  if (selectedTracks.length === 0) return;
                  setErrorMessage('');
                  if (actions.addToQueue(selectedTracks)) {
                    setAnnouncement(
                      t('library.selection.addedToQueue', {
                        count: selectedTracks.length,
                      }),
                    );
                  }
                }}
              >
                {t('library.selection.addToQueue')}
              </button>
              <button
                type="button"
                className="button"
                disabled={selectedCount === 0}
                onClick={() => {
                  if (selectedTracks.length === 0) return;
                  setErrorMessage('');
                  if (actions.addToQueue(selectedTracks, { next: true })) {
                    setAnnouncement(
                      t('library.selection.playNextAdded', {
                        count: selectedTracks.length,
                      }),
                    );
                  }
                }}
              >
                {t('library.selection.playNext')}
              </button>
              <button
                type="button"
                className="button button-danger"
                disabled={selectedCount === 0}
                onClick={() => openDelete(selectedTracks.map((track) => track.id))}
              >
                <Trash2 size={18} aria-hidden="true" />
                {t('library.selection.delete', { count: selectedCount })}
              </button>
            </div>
          </div>
        )}
      </div>
      <TrackList
        label={mode === 'favorites' ? t('library.favoritesTable') : t('library.tracksTable')}
        tracks={effectiveTracks}
        sort={sort}
        order={order}
        currentTrackId={snapshot.currentTrack?.id}
        isPlaying={snapshot.isPlaying}
        selectable={selectionMode}
        selectedIds={selectedIds}
        onToggleSelect={(track) => {
          setSelectedIds((previous) => {
            const next = new Set(previous);
            if (next.has(track.id)) next.delete(track.id);
            else next.add(track.id);
            return next;
          });
        }}
        showSelectAll={selectionMode}
        onToggleSelectAll={(selected) => {
          setSelectedIds(
            selected ? new Set(effectiveTracks.map((track) => track.id)) : new Set(),
          );
        }}
        allSelected={allSelected}
        someSelected={someSelected}
        onPlay={(_track, index) => {
          actions.playQueue(effectiveTracks, index);
        }}
        onAddToQueue={(track) => {
          if (actions.addToQueue(track)) {
            setErrorMessage('');
            setAnnouncement(t('player.queue.added', { title: track.title || track.id }));
          }
        }}
        onPlayNext={(track) => {
          if (actions.addToQueue(track, { next: true })) {
            setErrorMessage('');
            setAnnouncement(t('player.queue.playNextAdded', { title: track.title || track.id }));
          }
        }}
        onToggleFavorite={handleToggleFavorite}
        onAddToPlaylist={(track) => setAddTrackIds([track.id])}
        onDeleteTrack={(track) => openDelete([track.id])}
      />
      <Pagination
        total={effectiveTotal}
        limit={LIBRARY_PAGE_SIZE}
        offset={offset}
        onOffsetChange={onOffsetChange}
      />
      <AddToPlaylistDialog
        open={addTrackIds !== null}
        trackIds={addTrackIds ?? []}
        onClose={() => setAddTrackIds(null)}
        onAdded={(playlist) => {
          const count = addTrackIds?.length ?? 1;
          setAnnouncement(
            count > 1
              ? t('library.addToPlaylist.bulkSuccess', { count, name: playlist.name })
              : t('library.addToPlaylist.success', { name: playlist.name }),
          );
        }}
      />
      {deleteDialog}
    </div>
  );
}
