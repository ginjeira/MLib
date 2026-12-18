import type { CueStatus } from './policy';
import type { TranslationKey } from '../i18n/translations';

export function cueStatusLabelKey(status: CueStatus): TranslationKey {
  switch (status) {
    case 'PREPARING':
      return 'player.cue.PREPARING';
    case 'READY':
      return 'player.cue.READY';
    case 'FAILED':
      return 'player.cue.FAILED';
    case 'STALLED':
      return 'player.cue.STALLED';
    case 'UNAVAILABLE':
    default:
      return 'player.cue.UNAVAILABLE';
  }
}

export function cueStatusBadgeClass(status: CueStatus): string {
  switch (status) {
    case 'READY':
      return 'badge badge-success';
    case 'FAILED':
    case 'STALLED':
      return 'badge badge-danger';
    case 'PREPARING':
      return 'badge badge-accent';
    case 'UNAVAILABLE':
    default:
      return 'badge';
  }
}

export function cueReasonLabelKey(reason: string | null): TranslationKey | null {
  if (!reason) return null;
  if (reason === 'timeout') return 'player.cue.reason.timeout';
  if (reason === 'ended') return 'player.cue.reason.ended';
  if (reason === 'error' || reason === 'playback_error') return 'player.cue.reason.error';
  return 'player.cue.reason.generic';
}

export function playbackErrorLabelKey(error: string | null): TranslationKey | null {
  if (!error) return null;
  if (error === 'autoplay_blocked') return 'player.error.autoplayBlocked';
  return 'player.error.playback';
}

export function transitionKindLabelKey(kind: 'auto' | 'manual' | 'blend' | null): TranslationKey {
  if (kind === 'auto') return 'player.transition.auto';
  if (kind === 'manual') return 'player.transition.manual';
  if (kind === 'blend') return 'player.transition.blend';
  return 'player.transition';
}

export function repeatModeLabelKey(mode: 'off' | 'all' | 'one'): TranslationKey {
  if (mode === 'all') return 'player.repeat.all';
  if (mode === 'one') return 'player.repeat.one';
  return 'player.repeat.off';
}
