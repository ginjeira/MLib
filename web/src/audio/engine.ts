import type { Track } from '../api/types';
import {
  ALLOWED_CROSSFADE_SECONDS,
  CROSSFADE_STEP_MS,
  CUE_STALL_TIMEOUT_MS,
  MANUAL_MIX_READY_WAIT_MS,
  PREVIOUS_RESTART_THRESHOLD_SECONDS,
  QUEUE_BLEND_READY_WAIT_MS,
  allowedCrossfadeSeconds,
  clampVolume,
  crossfadeStartDelayMs,
  gainsForCurve,
  manualMixFadeMs,
  normalizeRepeatMode,
  resolveSafeArtwork,
  trueCrossfadeFadeMs,
  type CrossfadeCurve,
  type CueStatus,
  type RepeatMode,
} from './policy';
import {
  BrowserDeckFactory,
  streamUrl,
  type AudioDeck,
  type DeckEventType,
  type DeckFactory,
  type DeckEventListener,
} from './decks';

export { ALLOWED_CROSSFADE_SECONDS };
export type { CrossfadeCurve, CueStatus, RepeatMode };

export type MixInteractionKind = 'MANUAL_MIX' | 'QUICK_MIX_NEXT' | 'QUEUE_BLEND';
export type MixInteractionStatus = 'IDLE' | 'PENDING' | 'RUNNING' | 'FAILED';

export interface MixInteractionState {
  status: MixInteractionStatus;
  kind: MixInteractionKind | null;
  outgoingId: string | null;
  incomingId: string | null;
  deadlineMs: number | null;
  reason: string | null;
  isPending: boolean;
  isRunning: boolean;
  isFailed: boolean;
}

export interface CueState {
  status: CueStatus;
  nextTrackId: string | null;
  title: string | null;
  artist: string | null;
  album: string | null;
  artwork: string | null;
  trueMixPlanAvailable: boolean;
  reason: string | null;
  retryable: boolean;
  attempt: number;
  isReady: boolean;
  isAvailable: boolean;
  isFailed: boolean;
  isStalled: boolean;
}

export interface CrossfadeState {
  active: boolean;
  kind: 'auto' | 'manual' | 'blend' | null;
  curve: CrossfadeCurve | null;
  outgoingId: string | null;
  incomingId: string | null;
  progress: number;
  fadeMs: number;
  startedAtMs: number | null;
}

export interface PlayerSnapshot {
  queue: Track[];
  playOrder: Track[];
  currentIndex: number;
  currentTrack: Track | null;
  nextTrack: Track | null;
  previousTrack: Track | null;
  hasNext: boolean;
  hasPrevious: boolean;
  repeat: RepeatMode;
  shuffle: boolean;
  mixEnabled: boolean;
  isPlaying: boolean;
  isBuffering: boolean;
  isLoading: boolean;
  position: number;
  duration: number;
  volume: number;
  muted: boolean;
  crossfadeSeconds: number;
  cue: CueState;
  interaction: MixInteractionState;
  crossfade: CrossfadeState;
  error: string | null;
  playbackState: 'idle' | 'loading' | 'playing' | 'paused' | 'buffering' | 'ended' | 'error';
}

export interface PlayerPreferences {
  volume: number;
  muted: boolean;
  crossfadeSeconds: number;
  repeat: RepeatMode;
  shuffle: boolean;
}

export interface StorageLike {
  getItem(key: string): string | null;
  setItem(key: string, value: string): void;
}

export type SnapshotListener = (snapshot: PlayerSnapshot) => void;

export interface PlayQueueOptions {
  mixEnabled?: boolean;
  blendFromCurrent?: boolean;
}

export interface AddToQueueOptions {
  next?: boolean;
}

export interface PlayerEngineOptions {
  deckFactory?: DeckFactory;
  profileId?: string | null;
  storage?: StorageLike | null;
  now?: () => number;
  random?: () => number;
  mixReadyWaitMs?: number;
  cueStallTimeoutMs?: number;
  blendReadyWaitMs?: number;
  tickMs?: number;
  mediaSession?: MediaSessionLike | null;
}

export interface MediaSessionLike {
  metadata?: unknown;
  playbackState?: string;
  setActionHandler?(action: string, handler: ((details?: any) => void) | null): void;
  setPositionState?(state?: {
    duration?: number;
    playbackRate?: number;
    position?: number;
  }): void;
}

const DEFAULT_PREFERENCES: PlayerPreferences = {
  volume: 1,
  muted: false,
  crossfadeSeconds: 0,
  repeat: 'off',
  shuffle: false,
};

function defaultStorage(): StorageLike | null {
  try {
    if (typeof globalThis.localStorage !== 'undefined') return globalThis.localStorage;
  } catch {
    return null;
  }
  return null;
}

export function playerPreferencesKey(profileId?: string | null): string {
  const namespace =
    typeof profileId === 'string' && profileId.trim().length > 0 ? profileId.trim() : 'default';
  return `mlib.player.${namespace}`;
}

export function sanitizePlayerPreferences(input: unknown): PlayerPreferences {
  const source = input && typeof input === 'object' ? (input as Record<string, unknown>) : {};
  const volume = typeof source.volume === 'number' ? clampVolume(source.volume) : 1;
  const crossfadeSeconds =
    typeof source.crossfadeSeconds === 'number'
      ? allowedCrossfadeSeconds(source.crossfadeSeconds)
      : 0;
  return {
    volume,
    muted: source.muted === true,
    crossfadeSeconds,
    repeat: normalizeRepeatMode(source.repeat),
    shuffle: source.shuffle === true,
  };
}

export function loadPlayerPreferences(
  profileId?: string | null,
  storage?: StorageLike | null,
): PlayerPreferences {
  const store = storage === undefined ? defaultStorage() : storage;
  if (!store) return { ...DEFAULT_PREFERENCES };
  try {
    const raw = store.getItem(playerPreferencesKey(profileId));
    if (!raw) return { ...DEFAULT_PREFERENCES };
    return sanitizePlayerPreferences(JSON.parse(raw));
  } catch {
    return { ...DEFAULT_PREFERENCES };
  }
}

export function savePlayerPreferences(
  profileId: string | null | undefined,
  preferences: PlayerPreferences,
  storage?: StorageLike | null,
): void {
  const store = storage === undefined ? defaultStorage() : storage;
  if (!store) return;
  const sanitized = sanitizePlayerPreferences(preferences);
  try {
    store.setItem(playerPreferencesKey(profileId), JSON.stringify(sanitized));
  } catch {
    // storage may be unavailable or full
  }
}

function emptyCue(): CueState {
  return {
    status: 'UNAVAILABLE',
    nextTrackId: null,
    title: null,
    artist: null,
    album: null,
    artwork: null,
    trueMixPlanAvailable: false,
    reason: null,
    retryable: false,
    attempt: 0,
    isReady: false,
    isAvailable: false,
    isFailed: false,
    isStalled: false,
  };
}

function idleInteraction(): MixInteractionState {
  return {
    status: 'IDLE',
    kind: null,
    outgoingId: null,
    incomingId: null,
    deadlineMs: null,
    reason: null,
    isPending: false,
    isRunning: false,
    isFailed: false,
  };
}

function idleCrossfade(): CrossfadeState {
  return {
    active: false,
    kind: null,
    curve: null,
    outgoingId: null,
    incomingId: null,
    progress: 0,
    fadeMs: 0,
    startedAtMs: null,
  };
}

interface DeckSlotRuntime {
  slot: number;
  deck: AudioDeck;
  loadedTrackId: string | null;
  loadedUrl: string | null;
  ready: boolean;
  loading: boolean;
  failed: boolean;
  errorReason: string | null;
  loadedMetadata: boolean;
}

interface InternalFade {
  kind: 'auto' | 'manual' | 'blend';
  curve: CrossfadeCurve;
  fadeMs: number;
  startedAtMs: number;
  outgoingSlot: number;
  incomingSlot: number;
  outgoingId: string;
  incomingId: string;
  incomingTrack: Track;
  incomingCursor: number | null;
  progress: number;
}

interface PendingInteraction {
  kind: MixInteractionKind;
  outgoingId: string;
  incomingId: string;
  outgoingSlot: number;
  incomingSlot: number;
  targetCursor: number;
  deadlineMs: number;
  forBlend: boolean;
}

function errorReason(error: unknown): string {
  if (error && typeof error === 'object' && 'name' in error) {
    const name = String((error as { name?: unknown }).name ?? '');
    if (name === 'NotAllowedError') return 'autoplay_blocked';
  }
  return 'playback_error';
}

export class PlayerEngine {
  private readonly deckFactory: DeckFactory;
  private readonly slots: [DeckSlotRuntime, DeckSlotRuntime];
  private readonly now: () => number;
  private readonly random: () => number;
  private readonly storage: StorageLike | null;
  private readonly mixReadyWaitMs: number;
  private readonly cueStallTimeoutMs: number;
  private readonly blendReadyWaitMs: number;
  private readonly tickMs: number;
  private readonly hasMasterVolume: boolean;
  private readonly listeners = new Set<SnapshotListener>();
  private readonly deckCleanup: Array<() => void> = [];
  private profileId: string | null;
  private mediaSession: MediaSessionLike | null;
  private readonly mediaSessionDisabled: boolean;
  private mediaSessionHandlers: Array<[string, (details?: any) => void]> = [];
  private mediaSessionCleaned = false;

  private queue: Track[] = [];
  private order: number[] = [];
  private cursor = -1;
  private playbackTrack: Track | null = null;
  private activeSlot = 0;
  private repeat: RepeatMode;
  private shuffle: boolean;
  private mixEnabled = false;
  private volume: number;
  private muted: boolean;
  private crossfadeSeconds: number;
  private position = 0;
  private duration = 0;
  private isPlaying = false;
  private playIntent = false;
  private buffering = false;
  private loading = false;
  private error: string | null = null;
  private cueState: CueState = emptyCue();
  private interaction: MixInteractionState = idleInteraction();
  private fade: InternalFade | null = null;
  private pending: PendingInteraction | null = null;
  private slotGains: [number, number] = [1, 1];
  private cueTargetId: string | null = null;
  private cueAttempt = 0;
  private cueTimer: ReturnType<typeof setTimeout> | null = null;
  private pendingTimer: ReturnType<typeof setTimeout> | null = null;
  private tickTimer: ReturnType<typeof setTimeout> | null = null;
  private destroyed = false;

  constructor(options: PlayerEngineOptions = {}) {
    this.deckFactory = options.deckFactory ?? new BrowserDeckFactory();
    this.hasMasterVolume = typeof this.deckFactory.setMasterGain === 'function';
    this.now = options.now ?? (() => Date.now());
    this.random = options.random ?? Math.random;
    this.storage = options.storage === undefined ? defaultStorage() : options.storage;
    this.mixReadyWaitMs = options.mixReadyWaitMs ?? MANUAL_MIX_READY_WAIT_MS;
    this.cueStallTimeoutMs = options.cueStallTimeoutMs ?? CUE_STALL_TIMEOUT_MS;
    this.blendReadyWaitMs = options.blendReadyWaitMs ?? QUEUE_BLEND_READY_WAIT_MS;
    this.tickMs = options.tickMs ?? CROSSFADE_STEP_MS;
    this.profileId = options.profileId ?? null;
    this.mediaSessionDisabled = options.mediaSession === null;
    this.mediaSession = options.mediaSession === undefined ? resolveMediaSession() : options.mediaSession;

    const preferences = loadPlayerPreferences(this.profileId, this.storage);
    this.volume = preferences.volume;
    this.muted = preferences.muted;
    this.crossfadeSeconds = preferences.crossfadeSeconds;
    this.repeat = preferences.repeat;
    this.shuffle = preferences.shuffle;

    const firstDeck = this.deckFactory.createDeck(0);
    const secondDeck = this.deckFactory.createDeck(1);
    this.slots = [this.makeSlot(0, firstDeck), this.makeSlot(1, secondDeck)];
    this.bindDeck(0);
    this.bindDeck(1);
    this.applyVolume();
    this.setupMediaSession();
  }

  private makeSlot(slot: number, deck: AudioDeck): DeckSlotRuntime {
    return {
      slot,
      deck,
      loadedTrackId: null,
      loadedUrl: null,
      ready: false,
      loading: false,
      failed: false,
      errorReason: null,
      loadedMetadata: false,
    };
  }

  private bindDeck(slot: number): void {
    const deck = this.slotAt(slot).deck;
    const add = (type: DeckEventType, handler: DeckEventListener) => {
      try {
        deck.addEventListener(type, handler);
        this.deckCleanup.push(() => {
          try {
            deck.removeEventListener(type, handler);
          } catch {
            // ignore listener cleanup errors
          }
        });
      } catch {
        // ignore listener registration errors
      }
    };
    add('canplay', () => this.onDeckCanPlay(slot));
    add('playing', () => this.onDeckPlaying(slot));
    add('waiting', () => this.onDeckWaiting(slot));
    add('ended', () => this.onDeckEnded(slot));
    add('error', () => this.onDeckError(slot));
    add('loadedmetadata', () => this.onDeckLoadedMetadata(slot));
  }

  private get inactiveSlot(): number {
    return 1 - this.activeSlot;
  }

  private slotAt(slot: number): DeckSlotRuntime {
    return this.slots[slot === 0 ? 0 : 1];
  }

  private currentQueueIndex(): number {
    if (this.cursor < 0 || this.cursor >= this.order.length) return -1;
    const index = this.order[this.cursor];
    if (index === undefined) return -1;
    return index >= 0 && index < this.queue.length ? index : -1;
  }

  private currentQueueTrack(): Track | null {
    const index = this.currentQueueIndex();
    return index >= 0 ? this.queue[index] ?? null : null;
  }

  private logicalNextPosition(): number | null {
    if (this.cursor < 0 || this.order.length === 0) return null;
    if (this.cursor + 1 < this.order.length) return this.cursor + 1;
    if (this.repeat === 'all') return 0;
    return null;
  }

  private mixNextPosition(): number | null {
    if (this.repeat === 'one') return null;
    return this.logicalNextPosition();
  }

  private explicitNextPosition(): number | null {
    if (this.cursor < 0 || this.order.length === 0) return null;
    if (this.cursor + 1 < this.order.length) return this.cursor + 1;
    if (this.repeat === 'all' || this.repeat === 'one') return 0;
    return null;
  }

  private nextQueueTrack(): Track | null {
    const position = this.logicalNextPosition();
    if (position === null) return null;
    const index = this.order[position];
    if (index === undefined) return null;
    return index >= 0 && index < this.queue.length ? this.queue[index] ?? null : null;
  }

  private previousQueuePosition(): number | null {
    if (this.cursor < 0 || this.order.length === 0) return null;
    if (this.cursor > 0) return this.cursor - 1;
    if (this.repeat === 'all') return this.order.length - 1;
    return null;
  }

  private previousQueueTrack(): Track | null {
    const position = this.previousQueuePosition();
    if (position === null) return null;
    const index = this.order[position];
    if (index === undefined) return null;
    return index >= 0 && index < this.queue.length ? this.queue[index] ?? null : null;
  }

  private resetOrder(selectedBaseIndex: number): void {
    const count = this.queue.length;
    if (count === 0) {
      this.order = [];
      this.cursor = -1;
      return;
    }
    const selected =
      selectedBaseIndex >= 0 && selectedBaseIndex < count ? selectedBaseIndex : 0;
    if (this.shuffle) {
      const indices = Array.from({ length: count }, (_, index) => index);
      for (let i = indices.length - 1; i > 0; i -= 1) {
        const j = Math.floor(this.random() * (i + 1));
        const temp = indices[i]!;
        indices[i] = indices[j]!;
        indices[j] = temp;
      }
      const without = indices.filter((index) => index !== selected);
      this.order = [selected, ...without];
      this.cursor = 0;
      return;
    }
    this.order = Array.from({ length: count }, (_, index) => index);
    this.cursor = selected;
  }

  private isSlotReady(slot: number): boolean {
    const runtime = this.slotAt(slot);
    if (runtime.ready) return true;
    try {
      return runtime.deck.readyState >= 2;
    } catch {
      return false;
    }
  }

  private loadTrackOnSlot(slot: number, track: Track): void {
    const runtime = this.slotAt(slot);
    const url = streamUrl(track.id);
    runtime.loadedTrackId = track.id;
    runtime.loadedUrl = url;
    runtime.ready = false;
    runtime.loading = true;
    runtime.failed = false;
    runtime.errorReason = null;
    runtime.loadedMetadata = false;
    try {
      runtime.deck.load(url);
    } catch {
      this.onDeckError(slot);
    }
  }

  private playDeckSlot(slot: number, onFail?: (error: unknown) => void): void {
    const handleFailure = (error: unknown) => {
      if (this.destroyed) return;
      if (onFail) onFail(error);
      else this.handlePlayRejected(slot, error);
    };
    try {
      const result = this.slotAt(slot).deck.play();
      if (result && typeof result.then === 'function') {
        result.then(undefined, (error: unknown) => handleFailure(error));
      }
    } catch (error) {
      handleFailure(error);
    }
  }

  private applyGainToSlot(slot: number, crossfadeGain: number): void {
    const gain = Number.isFinite(crossfadeGain) ? Math.max(0, Math.min(1, crossfadeGain)) : 0;
    this.slotGains[slot] = gain;
    const effective = this.hasMasterVolume
      ? gain
      : gain * (this.muted ? 0 : this.volume);
    try {
      this.slotAt(slot).deck.setGain(effective);
    } catch {
      // ignore gain errors
    }
  }

  private applyVolume(): void {
    const effective = this.muted ? 0 : this.volume;
    if (this.hasMasterVolume) {
      try {
        this.deckFactory.setMasterGain?.(effective);
      } catch {
        // ignore master gain errors
      }
      return;
    }
    this.applyGainToSlot(0, this.slotGains[0]);
    this.applyGainToSlot(1, this.slotGains[1]);
  }

  private persistPreferences(): void {
    savePlayerPreferences(
      this.profileId,
      {
        volume: this.volume,
        muted: this.muted,
        crossfadeSeconds: this.crossfadeSeconds,
        repeat: this.repeat,
        shuffle: this.shuffle,
      },
      this.storage,
    );
  }

  private clearTimer(timer: ReturnType<typeof setTimeout> | null): null {
    if (timer !== null) clearTimeout(timer);
    return null;
  }

  private clearPendingTimer(): void {
    this.pendingTimer = this.clearTimer(this.pendingTimer);
  }

  private clearCueTimer(): void {
    this.cueTimer = this.clearTimer(this.cueTimer);
  }

  private clearPendingRuntime(): void {
    this.clearPendingTimer();
    this.pending = null;
  }

  private setInteractionIdle(): void {
    this.interaction = idleInteraction();
  }

  private setInteractionPending(
    kind: MixInteractionKind,
    outgoingId: string,
    incomingId: string,
    deadlineMs: number,
  ): void {
    this.interaction = {
      status: 'PENDING',
      kind,
      outgoingId,
      incomingId,
      deadlineMs,
      reason: null,
      isPending: true,
      isRunning: false,
      isFailed: false,
    };
  }

  private setInteractionRunning(kind: MixInteractionKind, outgoingId: string, incomingId: string): void {
    this.interaction = {
      status: 'RUNNING',
      kind,
      outgoingId,
      incomingId,
      deadlineMs: null,
      reason: null,
      isPending: false,
      isRunning: true,
      isFailed: false,
    };
  }

  private setInteractionFailed(
    kind: MixInteractionKind,
    outgoingId: string,
    incomingId: string,
    reason: string,
  ): void {
    this.interaction = {
      status: 'FAILED',
      kind,
      outgoingId,
      incomingId,
      deadlineMs: null,
      reason,
      isPending: false,
      isRunning: false,
      isFailed: true,
    };
  }

  private setCueUnavailable(): void {
    this.clearCueTimer();
    this.cueTargetId = null;
    this.cueState = emptyCue();
  }

  private cueMetadata(track: Track): CueState {
    return {
      status: 'PREPARING',
      nextTrackId: track.id,
      title: track.title || null,
      artist: track.artist || null,
      album: track.album || null,
      artwork: resolveSafeArtwork(track.artworkUrl),
      trueMixPlanAvailable: false,
      reason: null,
      retryable: false,
      attempt: this.cueAttempt,
      isReady: false,
      isAvailable: true,
      isFailed: false,
      isStalled: false,
    };
  }

  private buildCueState(
    metadata: CueState,
    status: CueStatus,
    reason: string | null,
    retryable: boolean,
  ): CueState {
    return {
      ...metadata,
      status,
      reason,
      retryable,
      attempt: this.cueAttempt,
      isReady: status === 'READY',
      isAvailable: status !== 'UNAVAILABLE',
      isFailed: status === 'FAILED',
      isStalled: status === 'STALLED',
    };
  }

  private startCueStallTimer(nextId: string): void {
    if (this.cueStallTimeoutMs <= 0) return;
    if (this.cueTimer !== null) return;
    this.cueTimer = setTimeout(() => {
      this.cueTimer = null;
      if (this.destroyed) return;
      if (this.cueTargetId !== nextId) return;
      if (this.cueState.status !== 'PREPARING') return;
      this.cueState = this.buildCueState(this.cueState, 'STALLED', 'timeout', true);
      this.emit();
    }, this.cueStallTimeoutMs);
  }

  private refreshCueState(options: { reload?: boolean; resetAttempt?: boolean } = {}): void {
    if (this.destroyed) return;
    if (options.resetAttempt) this.cueAttempt = 0;
    if (this.fade || (this.pending && this.pending.forBlend)) {
      this.setCueUnavailable();
      return;
    }
    if (this.repeat === 'one') {
      this.setCueUnavailable();
      return;
    }
    const next = this.nextQueueTrack();
    if (!next) {
      this.setCueUnavailable();
      return;
    }
    const slot = this.inactiveSlot;
    const runtime = this.slotAt(slot);
    const targetChanged = this.cueTargetId !== next.id;
    if (targetChanged && !options.resetAttempt) this.cueAttempt = 0;

    if (
      !options.reload &&
      !targetChanged &&
      (this.cueState.status === 'FAILED' || this.cueState.status === 'STALLED')
    ) {
      return;
    }

    const metadata = this.cueMetadata(next);
    this.cueTargetId = next.id;

    if (
      !options.reload &&
      runtime.loadedTrackId === next.id &&
      this.isSlotReady(slot) &&
      !runtime.failed
    ) {
      this.clearCueTimer();
      this.cueState = this.buildCueState(metadata, 'READY', null, false);
      return;
    }

    if (
      !options.reload &&
      runtime.loadedTrackId === next.id &&
      runtime.loading &&
      !runtime.failed
    ) {
      this.cueState = this.buildCueState(metadata, 'PREPARING', null, false);
      this.startCueStallTimer(next.id);
      return;
    }

    this.clearCueTimer();
    this.cueState = this.buildCueState(metadata, 'PREPARING', null, false);
    this.startCueStallTimer(next.id);
    this.loadTrackOnSlot(slot, next);
  }

  private preloadNextForPending(next: Track): void {
    const slot = this.inactiveSlot;
    const runtime = this.slotAt(slot);
    const previousStatus = this.cueState.status;
    const sameTarget = this.cueState.nextTrackId === next.id;
    const retrying = sameTarget && (previousStatus === 'FAILED' || previousStatus === 'STALLED');
    if (retrying) {
      this.cueAttempt += 1;
    } else if (!sameTarget) {
      this.cueAttempt = 0;
    }
    this.cueTargetId = next.id;
    const metadata = this.cueMetadata(next);
    const needLoad =
      runtime.loadedTrackId !== next.id ||
      runtime.failed ||
      (!runtime.ready && !runtime.loading) ||
      retrying;

    if (!needLoad && this.isSlotReady(slot)) {
      this.clearCueTimer();
      this.cueState = this.buildCueState(metadata, 'READY', null, false);
      return;
    }
    if (!needLoad && runtime.loading) {
      this.cueState = this.buildCueState(metadata, 'PREPARING', null, false);
      this.startCueStallTimer(next.id);
      return;
    }
    this.clearCueTimer();
    this.cueState = this.buildCueState(metadata, 'PREPARING', null, false);
    this.startCueStallTimer(next.id);
    this.loadTrackOnSlot(slot, next);
  }

  private onDeckCanPlay(slot: number): void {
    if (this.destroyed) return;
    const runtime = this.slotAt(slot);
    runtime.ready = true;
    runtime.loading = false;
    runtime.failed = false;
    runtime.errorReason = null;

    if (slot === this.activeSlot) {
      this.loading = false;
      this.buffering = false;
      this.syncDurationFromDeck(slot);
      this.emit();
      this.syncMediaSession();
      return;
    }

    if (this.fade && this.fade.incomingSlot === slot) {
      return;
    }

    if (
      this.pending &&
      this.pending.incomingSlot === slot &&
      this.pending.incomingId === runtime.loadedTrackId
    ) {
      if (this.pending.forBlend) this.startPendingBlendFade();
      else this.startPendingManualFade();
      return;
    }

    if (this.cueTargetId === runtime.loadedTrackId) {
      this.clearCueTimer();
      const track = this.cueTrackFromQueue(runtime.loadedTrackId);
      if (track) {
        this.cueState = this.buildCueState(this.cueMetadata(track), 'READY', null, false);
        this.emit();
      }
    }
  }

  private cueTrackFromQueue(trackId: string | null): Track | null {
    if (!trackId) return null;
    return this.queue.find((track) => track.id === trackId) ?? null;
  }

  private onDeckPlaying(slot: number): void {
    if (this.destroyed) return;
    const runtime = this.slotAt(slot);
    runtime.ready = true;
    runtime.loading = false;
    if (slot === this.activeSlot) {
      this.isPlaying = true;
      this.playIntent = true;
      this.buffering = false;
      this.loading = false;
      this.error = null;
      this.scheduleTick();
      this.emit();
      this.syncMediaSession();
    }
  }

  private onDeckWaiting(slot: number): void {
    if (this.destroyed) return;
    if (slot !== this.activeSlot) return;
    this.buffering = true;
    this.emit();
  }

  private onDeckLoadedMetadata(slot: number): void {
    if (this.destroyed) return;
    const runtime = this.slotAt(slot);
    runtime.loadedMetadata = true;
    if (slot !== this.activeSlot) return;
    if (this.syncDurationFromDeck(slot)) {
      this.emit();
      this.syncMediaSession();
    }
  }

  private syncDurationFromDeck(slot: number): boolean {
    try {
      const deckDuration = this.slotAt(slot).deck.duration;
      if (Number.isFinite(deckDuration) && deckDuration > 0) {
        if (Math.abs(deckDuration - this.duration) > 0.0005) {
          this.duration = deckDuration;
          return true;
        }
      }
    } catch {
      // ignore deck duration errors
    }
    return false;
  }

  private onDeckEnded(slot: number): void {
    if (this.destroyed) return;
    if (slot === this.activeSlot) {
      if (this.fade && this.fade.outgoingSlot === slot) {
        this.completeFadeHandoff();
        return;
      }
      this.handleEnded();
      return;
    }
    if (this.fade && this.fade.incomingSlot === slot) {
      return;
    }
    const runtime = this.slotAt(slot);
    if (
      this.pending &&
      this.pending.incomingSlot === slot &&
      this.pending.incomingId === runtime.loadedTrackId
    ) {
      this.handlePendingFailure('ended');
      return;
    }
    if (this.cueTargetId === runtime.loadedTrackId) {
      this.clearCueTimer();
      const track = this.cueTrackFromQueue(runtime.loadedTrackId);
      if (track) {
        this.cueState = this.buildCueState(
          this.cueMetadata(track),
          'FAILED',
          'ended',
          true,
        );
        this.emit();
      }
    }
  }

  private onDeckError(slot: number): void {
    if (this.destroyed) return;
    const runtime = this.slotAt(slot);
    runtime.loading = false;
    runtime.failed = true;
    runtime.errorReason = 'error';
    runtime.ready = false;

    if (slot === this.activeSlot) {
      if (this.fade) {
        if (this.fade.outgoingSlot === slot) {
          if (this.fade.incomingSlot === this.inactiveSlot && this.isSlotReady(this.inactiveSlot)) {
            this.completeFadeHandoff();
            return;
          }
        }
      }
      if (this.pending) {
        this.handlePendingFailure('error');
        return;
      }
      this.error = 'playback_error';
      this.isPlaying = false;
      this.playIntent = false;
      this.buffering = false;
      this.loading = false;
      this.stopTicker();
      this.emit();
      this.syncMediaSession();
      return;
    }

    if (this.fade && this.fade.incomingSlot === slot) {
      this.handleIncomingFadeFailure(this.fade, 'error');
      return;
    }

    if (
      this.pending &&
      this.pending.incomingSlot === slot &&
      this.pending.incomingId === runtime.loadedTrackId
    ) {
      this.handlePendingFailure('error');
      return;
    }

    if (this.cueTargetId === runtime.loadedTrackId) {
      this.clearCueTimer();
      const track = this.cueTrackFromQueue(runtime.loadedTrackId);
      if (track) {
        this.cueState = this.buildCueState(this.cueMetadata(track), 'FAILED', 'error', true);
        this.emit();
      }
    }
  }

  private handlePlayRejected(slot: number, error: unknown): void {
    if (this.destroyed) return;
    const reason = errorReason(error);
    if (slot === this.activeSlot) {
      this.isPlaying = false;
      this.playIntent = false;
      this.buffering = false;
      this.loading = false;
      this.stopTicker();
      this.error = reason;
      this.emit();
      this.syncMediaSession();
      return;
    }
    if (this.fade && this.fade.incomingSlot === slot) {
      this.handleIncomingFadeFailure(this.fade, reason);
      return;
    }
    if (this.pending && this.pending.incomingSlot === slot) {
      this.handlePendingFailure(reason);
    }
  }


  private stopTicker(): void {
    this.tickTimer = this.clearTimer(this.tickTimer);
  }

  private scheduleTick(): void {
    if (this.destroyed || this.tickTimer !== null) return;
    if (!this.isPlaying && !this.fade) return;
    this.tickTimer = setTimeout(() => {
      this.tickTimer = null;
      this.tick();
    }, this.tickMs);
  }

  private tick(): void {
    if (this.destroyed) return;
    if (this.fade) {
      this.syncActivePosition();
      this.stepFade(this.now());
    } else if (this.isPlaying) {
      const positionChanged = this.syncActivePosition();
      if (!this.pending) this.maybeStartAutoCrossfade();
      if (positionChanged && !this.fade) this.emit();
    }
    if (!this.destroyed && (this.isPlaying || this.fade)) this.scheduleTick();
  }

  private syncActivePosition(): boolean {
    if (!this.playbackTrack) return false;
    let changed = false;
    try {
      const runtime = this.slotAt(this.activeSlot);
      const current = runtime.deck.currentTime;
      if (Number.isFinite(current) && current >= 0) {
        if (Math.abs(current - this.position) > 0.0005) {
          this.position = current;
          changed = true;
        }
      }
      const deckDuration = runtime.deck.duration;
      if (Number.isFinite(deckDuration) && deckDuration > 0) {
        if (Math.abs(deckDuration - this.duration) > 0.0005) {
          this.duration = deckDuration;
          changed = true;
        }
      }
    } catch {
      // ignore deck state errors
    }
    return changed;
  }

  private stepFade(now: number): void {
    const fade = this.fade;
    if (!fade) return;
    const elapsed = Math.max(0, now - fade.startedAtMs);
    const progress = fade.fadeMs > 0 ? Math.min(1, elapsed / fade.fadeMs) : 1;
    if (progress >= 1) {
      this.completeFadeHandoff();
      return;
    }
    const gains = gainsForCurve(fade.curve, progress);
    this.applyGainToSlot(fade.outgoingSlot, gains.outgoing);
    this.applyGainToSlot(fade.incomingSlot, gains.incoming);
    if (Math.abs(progress - fade.progress) > 0.00001) {
      fade.progress = progress;
      this.emit();
    }
  }

  private maybeStartAutoCrossfade(): void {
    if (!this.isPlaying || this.fade || this.pending) return;
    if (this.repeat === 'one') return;
    const configured = allowedCrossfadeSeconds(this.crossfadeSeconds);
    if (configured <= 0) return;
    const nextPosition = this.mixNextPosition();
    if (nextPosition === null) return;
    const nextIndex = this.order[nextPosition];
    if (nextIndex === undefined) return;
    const nextTrack = this.queue[nextIndex];
    if (!nextTrack) return;
    const incomingSlot = this.inactiveSlot;
    const runtime = this.slotAt(incomingSlot);
    if (runtime.loadedTrackId !== nextTrack.id || !this.isSlotReady(incomingSlot)) return;
    if (this.duration <= 0) return;
    const durationMs = this.duration * 1_000;
    const positionMs = this.position * 1_000;
    if (durationMs - positionMs <= 0) return;
    const fadeMs = trueCrossfadeFadeMs(durationMs, positionMs, configured * 1_000, 1);
    if (fadeMs <= 0) return;
    if (crossfadeStartDelayMs(durationMs, positionMs, 1, fadeMs) > 0) return;
    const current = this.playbackTrack;
    if (!current) return;
    const curve: CrossfadeCurve = this.mixEnabled ? 'MIX' : 'EQUAL_POWER';
    this.startFade({
      kind: 'auto',
      curve,
      fadeMs,
      outgoingSlot: this.activeSlot,
      incomingSlot,
      incomingTrack: nextTrack,
      incomingCursor: nextPosition,
    });
  }

  private startFade(options: {
    kind: 'auto' | 'manual' | 'blend';
    curve: CrossfadeCurve;
    fadeMs: number;
    outgoingSlot: number;
    incomingSlot: number;
    incomingTrack: Track;
    incomingCursor: number | null;
    interactionKind?: MixInteractionKind;
  }): boolean {
    if (this.destroyed || this.fade) return false;
    if (!Number.isFinite(options.fadeMs) || options.fadeMs <= 0) return false;
    const outgoingSlot = options.outgoingSlot;
    const incomingSlot = options.incomingSlot;
    const outgoingRuntime = this.slotAt(outgoingSlot);
    const incomingRuntime = this.slotAt(incomingSlot);
    if (incomingRuntime.loadedTrackId !== options.incomingTrack.id) {
      this.loadTrackOnSlot(incomingSlot, options.incomingTrack);
    }
    this.clearPendingRuntime();
    this.clearCueTimer();
    this.cueTargetId = null;
    this.cueState = emptyCue();

    const fade: InternalFade = {
      kind: options.kind,
      curve: options.curve,
      fadeMs: options.fadeMs,
      startedAtMs: this.now(),
      outgoingSlot,
      incomingSlot,
      outgoingId: outgoingRuntime.loadedTrackId ?? this.playbackTrack?.id ?? '',
      incomingId: options.incomingTrack.id,
      incomingTrack: options.incomingTrack,
      incomingCursor: options.incomingCursor,
      progress: 0,
    };
    this.fade = fade;
    this.applyGainToSlot(outgoingSlot, 1);
    this.applyGainToSlot(incomingSlot, 0);
    try {
      if (incomingRuntime.deck.currentTime > 0.001) incomingRuntime.deck.seek(0);
    } catch {
      // ignore seek errors
    }
    if (options.interactionKind) {
      this.setInteractionRunning(options.interactionKind, fade.outgoingId, fade.incomingId);
    }
    this.playDeckSlot(incomingSlot, (error) =>
      this.handleIncomingFadeFailure(fade, errorReason(error)),
    );
    this.scheduleTick();
    this.emit();
    return true;
  }

  private handleIncomingFadeFailure(fade: InternalFade, reason: string): void {
    if (this.destroyed || this.fade !== fade) return;
    const targetCursor = fade.incomingCursor;
    const incomingTrack = fade.incomingTrack;
    this.fade = null;
    this.slotGains[fade.incomingSlot] = 1;
    try {
      this.slotAt(fade.incomingSlot).deck.pause();
    } catch {
      // ignore pause errors
    }
    try {
      this.slotAt(fade.incomingSlot).deck.setGain(
        this.hasMasterVolume ? 1 : this.muted ? 0 : this.volume,
      );
    } catch {
      // ignore gain errors
    }
    if (fade.kind === 'blend') {
      if (this.currentQueueTrack()) {
        this.startTrackAtCursor(this.cursor, true);
        this.setInteractionFailed('QUEUE_BLEND', fade.outgoingId, fade.incomingId, reason);
      } else {
        this.setInteractionIdle();
      }
      this.emit();
      return;
    }
    if (fade.kind === 'manual') {
      if (targetCursor !== null && targetCursor < this.order.length) {
        this.cursor = targetCursor;
        this.startTrackAtCursor(targetCursor, true, true);
      } else if (!this.hardSkipNext()) {
        this.setInteractionIdle();
      }
      this.setInteractionFailed('MANUAL_MIX', fade.outgoingId, fade.incomingId, reason);
      this.emit();
      return;
    }
    this.applyGainToSlot(fade.outgoingSlot, 1);
    const runtime = this.slotAt(fade.incomingSlot);
    runtime.failed = true;
    runtime.ready = false;
    runtime.errorReason = reason;
    if (this.cueTargetId === incomingTrack.id) {
      this.clearCueTimer();
      const track = this.cueTrackFromQueue(incomingTrack.id);
      if (track) {
        this.cueState = this.buildCueState(this.cueMetadata(track), 'FAILED', reason, true);
      }
    }
    this.emit();
  }

  private completeFadeHandoff(): void {
    const fade = this.fade;
    if (!fade) return;
    this.fade = null;
    const outgoingRuntime = this.slotAt(fade.outgoingSlot);
    try {
      outgoingRuntime.deck.pause();
    } catch {
      // ignore pause errors
    }
    this.applyGainToSlot(fade.outgoingSlot, 1);
    this.activeSlot = fade.incomingSlot;
    this.applyGainToSlot(this.activeSlot, 1);
    this.playbackTrack = fade.incomingTrack;
    if (fade.kind === 'blend') {
      const currentIndex = this.currentQueueIndex();
      if (currentIndex >= 0) {
        const track = this.queue[currentIndex];
        if (track && track.id === fade.incomingTrack.id) this.playbackTrack = track;
        else {
          const found = this.queue.findIndex((item) => item.id === fade.incomingTrack.id);
          if (found >= 0) {
            const position = this.order.indexOf(found);
            if (position >= 0) this.cursor = position;
            this.playbackTrack = this.queue[found] ?? fade.incomingTrack;
          }
        }
      }
    } else if (fade.incomingCursor !== null && fade.incomingCursor < this.order.length) {
      this.cursor = fade.incomingCursor;
      const orderIndex = this.order[this.cursor];
      const track = orderIndex === undefined ? undefined : this.queue[orderIndex];
      if (track && track.id === fade.incomingTrack.id) this.playbackTrack = track;
    }
    if (this.playIntent) {
      this.playDeckSlot(this.activeSlot);
    }
    this.position = 0;
    try {
      const deckTime = this.slotAt(this.activeSlot).deck.currentTime;
      if (Number.isFinite(deckTime) && deckTime >= 0) this.position = deckTime;
    } catch {
      // ignore
    }
    this.duration =
      fade.incomingTrack.duration > 0 ? fade.incomingTrack.duration : this.duration;
    this.isPlaying = this.playIntent;
    this.buffering = false;
    this.loading = !this.isSlotReady(this.activeSlot);
    this.error = null;
    this.clearPendingRuntime();
    this.setInteractionIdle();
    this.refreshCueState({ reload: true, resetAttempt: true });
    this.emit();
    this.syncMediaSession();
    if (this.isPlaying) this.scheduleTick();
  }

  private cancelFadeForControl(): void {
    const fade = this.fade;
    if (!fade) return;
    this.fade = null;
    if (fade.kind === 'blend') {
      const track = this.currentQueueTrack();
      const baseIndex = this.currentQueueIndex();
      if (track && baseIndex >= 0) {
        this.startTrack(track, baseIndex, { play: this.playIntent });
      } else {
        this.setCueUnavailable();
        this.emit();
      }
      return;
    }
    try {
      this.slotAt(fade.incomingSlot).deck.pause();
    } catch {
      // ignore
    }
    this.applyGainToSlot(fade.incomingSlot, 1);
    this.applyGainToSlot(fade.outgoingSlot, 1);
    this.activeSlot = fade.outgoingSlot;
    this.setInteractionIdle();
    this.clearPendingRuntime();
    this.emit();
  }

  private runMixNow(kind: MixInteractionKind = 'MANUAL_MIX'): boolean {
    if (this.destroyed) return false;
    if (this.fade) {
      this.completeFadeHandoff();
      return true;
    }
    if (this.pending) {
      this.secondTapPending();
      return true;
    }
    if (this.interaction.status === 'FAILED') this.setInteractionIdle();
    this.syncActivePosition();
    const current = this.playbackTrack ?? this.currentQueueTrack();
    if (!current || this.cursor < 0 || this.queue.length === 0) {
      this.emit();
      return false;
    }
    const nextPosition = this.mixNextPosition();
    const fadeMs =
      this.repeat !== 'one' && this.isPlaying && this.playIntent && nextPosition !== null
        ? manualMixFadeMs(
            this.crossfadeSeconds,
            this.duration * 1_000,
            this.position * 1_000,
            1,
          )
        : 0;
    if (this.repeat === 'one' || !this.isPlaying || !this.playIntent || nextPosition === null || fadeMs <= 0) {
      const advanced = this.hardSkipNext();
      this.emit();
      return advanced;
    }
    const nextIndex = this.order[nextPosition];
    const nextTrack = nextIndex === undefined ? undefined : this.queue[nextIndex];
    if (!nextTrack) {
      const advanced = this.hardSkipNext();
      this.emit();
      return advanced;
    }
    const incomingSlot = this.inactiveSlot;
    const runtime = this.slotAt(incomingSlot);
    if (
      runtime.loadedTrackId === nextTrack.id &&
      this.isSlotReady(incomingSlot) &&
      !runtime.failed
    ) {
      const started = this.startFade({
        kind: 'manual',
        curve: 'MIX',
        fadeMs,
        outgoingSlot: this.activeSlot,
        incomingSlot,
        incomingTrack: nextTrack,
        incomingCursor: nextPosition,
        interactionKind: kind,
      });
      if (started) return true;
      this.cursor = nextPosition;
      this.startTrackAtCursor(nextPosition, true, true);
      this.setInteractionFailed(kind, current.id, nextTrack.id, 'begin_failed');
      this.emit();
      return true;
    }
    const deadlineMs = this.now() + this.mixReadyWaitMs;
    this.pending = {
      kind,
      outgoingId: current.id,
      incomingId: nextTrack.id,
      outgoingSlot: this.activeSlot,
      incomingSlot,
      targetCursor: nextPosition,
      deadlineMs,
      forBlend: false,
    };
    this.setInteractionPending(kind, current.id, nextTrack.id, deadlineMs);
    this.pendingTimer = setTimeout(() => {
      this.pendingTimer = null;
      const pending = this.pending;
      if (!pending || pending.forBlend) return;
      if (
        pending.outgoingId === current.id &&
        pending.incomingId === nextTrack.id &&
        !this.fade
      ) {
        this.handlePendingFailure('timeout');
      }
    }, this.mixReadyWaitMs);
    this.preloadNextForPending(nextTrack);
    this.emit();
    return true;
  }

  private secondTapPending(): void {
    const pending = this.pending;
    if (!pending) return;
    this.clearPendingRuntime();
    this.setInteractionIdle();
    if (pending.forBlend) {
      const index = this.currentQueueIndex();
      if (index >= 0) {
        this.cursor = this.order.indexOf(index);
        this.startTrackAtCursor(this.cursor, true);
      } else {
        this.emit();
      }
      return;
    }
    if (pending.targetCursor < this.order.length) {
      this.cursor = pending.targetCursor;
      this.startTrackAtCursor(this.cursor, true, true);
    } else if (!this.hardSkipNext()) {
      this.emit();
    }
  }

  private startPendingManualFade(): void {
    const pending = this.pending;
    if (!pending || pending.forBlend) return;
    if (this.destroyed || this.fade) return;
    const current = this.playbackTrack;
    if (!current || current.id !== pending.outgoingId) {
      this.clearPendingRuntime();
      this.setInteractionIdle();
      this.emit();
      return;
    }
    const nextPosition = this.mixNextPosition();
    if (nextPosition === null || nextPosition !== pending.targetCursor) {
      this.clearPendingRuntime();
      this.setInteractionIdle();
      this.emit();
      return;
    }
    const nextOrderIndex = this.order[nextPosition];
    const nextTrack = nextOrderIndex === undefined ? undefined : this.queue[nextOrderIndex];
    if (!nextTrack || nextTrack.id !== pending.incomingId) {
      this.clearPendingRuntime();
      this.setInteractionIdle();
      this.emit();
      return;
    }
    this.clearPendingRuntime();
    this.syncActivePosition();
    const fadeMs = manualMixFadeMs(
      this.crossfadeSeconds,
      this.duration * 1_000,
      this.position * 1_000,
      1,
    );
    if (fadeMs <= 0) {
      this.cursor = nextPosition;
      this.startTrackAtCursor(nextPosition, true, true);
      this.setInteractionFailed(pending.kind, pending.outgoingId, pending.incomingId, 'fade_zero');
      this.emit();
      return;
    }
    const started = this.startFade({
      kind: 'manual',
      curve: 'MIX',
      fadeMs,
      outgoingSlot: pending.outgoingSlot,
      incomingSlot: pending.incomingSlot,
      incomingTrack: nextTrack,
      incomingCursor: nextPosition,
      interactionKind: pending.kind,
    });
    if (!started) {
      this.cursor = nextPosition;
      this.startTrackAtCursor(nextPosition, true, true);
      this.setInteractionFailed(
        pending.kind,
        pending.outgoingId,
        pending.incomingId,
        'begin_failed',
      );
      this.emit();
    }
  }

  private handlePendingFailure(reason: string): void {
    const pending = this.pending;
    if (!pending) return;
    this.clearPendingRuntime();
    if (pending.forBlend) {
      const index = this.currentQueueIndex();
      if (index >= 0) {
        this.cursor = this.order.indexOf(index);
        this.startTrackAtCursor(this.cursor, true);
      }
      this.setInteractionFailed(
        pending.kind,
        pending.outgoingId,
        pending.incomingId,
        reason,
      );
      this.emit();
      return;
    }
    if (pending.targetCursor >= 0 && pending.targetCursor < this.order.length) {
      this.cursor = pending.targetCursor;
      this.startTrackAtCursor(this.cursor, true, true);
    } else {
      this.hardSkipNext();
    }
    this.setInteractionFailed(
      pending.kind,
      pending.outgoingId,
      pending.incomingId,
      reason,
    );
    this.emit();
  }

  private startPendingBlendFade(): void {
    const pending = this.pending;
    if (!pending || !pending.forBlend) return;
    if (this.destroyed || this.fade) return;
    const track = this.currentQueueTrack();
    const index = this.currentQueueIndex();
    if (!track || index < 0) {
      this.clearPendingRuntime();
      this.setInteractionIdle();
      this.emit();
      return;
    }
    this.clearPendingRuntime();
    this.syncActivePosition();
    const fadeMs = manualMixFadeMs(
      this.crossfadeSeconds,
      this.duration * 1_000,
      this.position * 1_000,
      1,
    );
    if (fadeMs <= 0) {
      this.startTrack(track, index, { play: this.playIntent });
      this.setInteractionFailed(pending.kind, pending.outgoingId, pending.incomingId, 'fade_zero');
      this.emit();
      return;
    }
    const started = this.startFade({
      kind: 'blend',
      curve: 'MIX',
      fadeMs,
      outgoingSlot: this.activeSlot,
      incomingSlot: pending.incomingSlot,
      incomingTrack: track,
      incomingCursor: null,
      interactionKind: 'QUEUE_BLEND',
    });
    if (!started) {
      this.startTrack(track, index, { play: this.playIntent });
      this.setInteractionFailed(
        'QUEUE_BLEND',
        pending.outgoingId,
        pending.incomingId,
        'begin_failed',
      );
      this.emit();
    }
  }

  private startTrackAtCursor(
    cursorPosition: number,
    play: boolean,
    forceReload = false,
  ): void {
    if (cursorPosition < 0 || cursorPosition >= this.order.length) {
      this.emit();
      return;
    }
    this.cursor = cursorPosition;
    const baseIndex = this.order[cursorPosition];
    if (baseIndex === undefined) {
      this.emit();
      return;
    }
    const track = this.queue[baseIndex];
    if (!track) {
      this.emit();
      return;
    }
    this.startTrack(track, baseIndex, { play, forceReload });
  }

  private startTrack(
    track: Track,
    baseIndex: number,
    options: { play: boolean; forceReload?: boolean },
  ): void {
    if (this.destroyed) return;
    void baseIndex;
    const currentSlot = this.activeSlot;
    const targetSlot = this.inactiveSlot;
    const currentRuntime = this.slotAt(currentSlot);
    const targetRuntime = this.slotAt(targetSlot);
    this.fade = null;
    this.clearPendingRuntime();
    this.setInteractionIdle();
    try {
      currentRuntime.deck.pause();
    } catch {
      // ignore
    }
    try {
      targetRuntime.deck.pause();
    } catch {
      // ignore
    }
    this.applyGainToSlot(currentSlot, 1);
    this.applyGainToSlot(targetSlot, 1);
    const reusable =
      !options.forceReload &&
      targetRuntime.loadedTrackId === track.id &&
      !targetRuntime.failed;
    this.activeSlot = targetSlot;
    this.playbackTrack = track;
    this.position = 0;
    this.duration =
      reusable && targetRuntime.deck.duration > 0
        ? targetRuntime.deck.duration
        : track.duration > 0
          ? track.duration
          : 0;
    this.error = null;
    this.buffering = false;
    this.isPlaying = options.play;
    this.playIntent = options.play;
    if (reusable) {
      try {
        if (targetRuntime.deck.currentTime > 0.001) targetRuntime.deck.seek(0);
      } catch {
        // ignore
      }
      this.loading = !this.isSlotReady(targetSlot);
    } else {
      this.loadTrackOnSlot(targetSlot, track);
      this.loading = !this.isSlotReady(targetSlot);
    }
    this.clearCueTimer();
    this.cueTargetId = null;
    this.cueAttempt = 0;
    if (options.play) {
      this.playDeckSlot(targetSlot);
      this.scheduleTick();
    } else {
      this.stopTicker();
    }
    this.refreshCueState({ reload: true, resetAttempt: true });
    this.emit();
    this.syncMediaSession();
  }

  private hardSkipNext(): boolean {
    const position = this.explicitNextPosition();
    if (position === null) return false;
    this.cancelFadeForControl();
    if (this.pending) {
      const wasBlend = this.pending.forBlend;
      this.clearPendingRuntime();
      this.setInteractionIdle();
      if (wasBlend) {
        const index = this.currentQueueIndex();
        if (index < 0) return false;
        this.cursor = this.order.indexOf(index);
        this.startTrackAtCursor(this.cursor, true);
        return true;
      }
    }
    this.cursor = position;
    this.startTrackAtCursor(position, true);
    return true;
  }

  private handleEnded(): void {
    if (this.destroyed) return;
    this.syncActivePosition();
    if (this.pending) {
      this.handlePendingFailure('ended');
      return;
    }
    if (this.repeat === 'one') {
      this.position = 0;
      try {
        this.slotAt(this.activeSlot).deck.seek(0);
      } catch {
        // ignore
      }
      this.isPlaying = true;
      this.playIntent = true;
      this.playDeckSlot(this.activeSlot);
      this.scheduleTick();
      this.emit();
      this.syncMediaSession();
      return;
    }
    const nextPosition = this.logicalNextPosition();
    if (nextPosition === null) {
      this.position = this.duration;
      this.isPlaying = false;
      this.playIntent = false;
      this.buffering = false;
      try {
        this.slotAt(this.activeSlot).deck.pause();
      } catch {
        // ignore
      }
      this.stopTicker();
      this.refreshCueState({ reload: false });
      this.emit();
      this.syncMediaSession();
      return;
    }
    this.cursor = nextPosition;
    this.startTrackAtCursor(nextPosition, true);
  }

  private cancelPendingForControl(reason: string, fallbackBlendPlay?: boolean): void {
    const pending = this.pending;
    if (!pending) return;
    this.clearPendingRuntime();
    this.setInteractionIdle();
    if (pending.forBlend) {
      const track = this.currentQueueTrack();
      const index = this.currentQueueIndex();
      if (track && index >= 0) {
        const position = this.order.indexOf(index);
        if (position >= 0) this.cursor = position;
        this.startTrack(track, index, {
          play: fallbackBlendPlay ?? this.playIntent,
        });
      }
    }
    void reason;
  }

  private abortTransitionsForQueueEdit(): void {
    if (this.pending) {
      const play = this.playIntent;
      this.cancelPendingForControl('edit', play);
    }
    if (this.fade) {
      this.cancelFadeForControl();
    }
  }

  getSnapshot(): PlayerSnapshot {
    const currentIndex = this.currentQueueIndex();
    const nextTrack = this.nextQueueTrack();
    const previousTrack = this.previousQueueTrack();
    const currentTrack = this.playbackTrack ?? this.currentQueueTrack();
    let playbackState: PlayerSnapshot['playbackState'] = 'idle';
    if (currentTrack) {
      if (this.error) playbackState = 'error';
      else if (this.loading) playbackState = 'loading';
      else if (this.isPlaying) playbackState = this.buffering ? 'buffering' : 'playing';
      else if (this.duration > 0 && this.position >= this.duration) playbackState = 'ended';
      else playbackState = 'paused';
    }
    return {
      queue: this.queue.slice(),
      playOrder: this.order
        .map((index) => this.queue[index])
        .filter((track): track is Track => Boolean(track)),
      currentIndex,
      currentTrack,
      nextTrack,
      previousTrack,
      hasNext: nextTrack !== null,
      hasPrevious: previousTrack !== null,
      repeat: this.repeat,
      shuffle: this.shuffle,
      mixEnabled: this.mixEnabled,
      isPlaying: this.isPlaying,
      isBuffering: this.buffering,
      isLoading: this.loading,
      position: this.position,
      duration: this.duration,
      volume: this.volume,
      muted: this.muted,
      crossfadeSeconds: this.crossfadeSeconds,
      cue: { ...this.cueState },
      interaction: { ...this.interaction },
      crossfade: this.fade
        ? {
            active: true,
            kind: this.fade.kind,
            curve: this.fade.curve,
            outgoingId: this.fade.outgoingId,
            incomingId: this.fade.incomingId,
            progress: this.fade.progress,
            fadeMs: this.fade.fadeMs,
            startedAtMs: this.fade.startedAtMs,
          }
        : idleCrossfade(),
      error: this.error,
      playbackState,
    };
  }

  get snapshot(): PlayerSnapshot {
    return this.getSnapshot();
  }

  subscribe(listener: SnapshotListener): () => void {
    if (this.destroyed) return () => undefined;
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  }

  private emit(): void {
    if (this.listeners.size === 0) return;
    const snapshot = this.getSnapshot();
    for (const listener of Array.from(this.listeners)) {
      try {
        listener(snapshot);
      } catch {
        // listener failures must not break playback state
      }
    }
  }

  playQueue(tracks: Track[], startIndex = 0, options: PlayQueueOptions = {}): boolean {
    if (this.destroyed) return false;
    if (!Array.isArray(tracks) || tracks.length === 0) return false;
    if (!Number.isInteger(startIndex) || startIndex < 0 || startIndex >= tracks.length) return false;
    const incoming = tracks.slice();
    const inbound = incoming[startIndex];
    if (!inbound) return false;
    const blendRequested = options.blendFromCurrent === true && options.mixEnabled === true;
    if (blendRequested) {
      const current = this.playbackTrack ?? this.currentQueueTrack();
      if (current && this.isPlaying && this.playIntent && current.id !== inbound.id) {
        const outgoingInQueue = incoming.some((track) => track.id === current.id);
        if (!outgoingInQueue && !this.fade && !this.pending && this.cursor >= 0) {
          this.syncActivePosition();
          const fadeMs = manualMixFadeMs(
            this.crossfadeSeconds,
            this.duration * 1_000,
            this.position * 1_000,
            1,
          );
          if (fadeMs > 0) {
            this.clearCueTimer();
            this.setCueUnavailable();
            this.setInteractionIdle();
            this.queue = incoming;
            this.mixEnabled = true;
            this.resetOrder(startIndex);
            this.playbackTrack = current;
            const incomingSlot = this.inactiveSlot;
            this.loadTrackOnSlot(incomingSlot, inbound);
            this.syncMediaSession();
            if (this.isSlotReady(incomingSlot)) {
              const started = this.startFade({
                kind: 'blend',
                curve: 'MIX',
                fadeMs,
                outgoingSlot: this.activeSlot,
                incomingSlot,
                incomingTrack: inbound,
                incomingCursor: null,
                interactionKind: 'QUEUE_BLEND',
              });
              if (started) {
                this.emit();
                return true;
              }
            } else {
              const deadlineMs = this.now() + this.blendReadyWaitMs;
              this.pending = {
                kind: 'QUEUE_BLEND',
                outgoingId: current.id,
                incomingId: inbound.id,
                outgoingSlot: this.activeSlot,
                incomingSlot,
                targetCursor: this.cursor,
                deadlineMs,
                forBlend: true,
              };
              this.setInteractionPending(
                'QUEUE_BLEND',
                current.id,
                inbound.id,
                deadlineMs,
              );
              this.pendingTimer = setTimeout(() => {
                this.pendingTimer = null;
                if (this.pending && this.pending.forBlend) this.handlePendingFailure('timeout');
              }, this.blendReadyWaitMs);
              this.emit();
              return true;
            }
          }
        }
      }
    }
    return this.startQueueHard(incoming, startIndex, options.mixEnabled === true);
  }

  private startQueueHard(tracks: Track[], startIndex: number, mixEnabled: boolean): boolean {
    this.clearPendingRuntime();
    this.setInteractionIdle();
    if (this.fade) {
      const fade = this.fade;
      this.fade = null;
      try {
        this.slotAt(fade.incomingSlot).deck.pause();
      } catch {
        // ignore
      }
      this.applyGainToSlot(fade.incomingSlot, 1);
    }
    this.stopTicker();
    this.clearCueTimer();
    this.cueTargetId = null;
    this.cueAttempt = 0;
    this.cueState = emptyCue();
    this.queue = tracks.slice();
    this.mixEnabled = mixEnabled;
    this.resetOrder(startIndex);
    this.error = null;
    this.position = 0;
    const baseIndex = this.order[this.cursor];
    if (baseIndex === undefined) {
      this.emit();
      return false;
    }
    const track = this.queue[baseIndex];
    if (!track) {
      this.emit();
      return false;
    }
    this.startTrack(track, baseIndex, { play: true, forceReload: true });
    return true;
  }

  playTrack(
    track: Track,
    options: PlayQueueOptions & { queue?: Track[] } = {},
  ): boolean {
    if (!track) return false;
    const list = options.queue && options.queue.length > 0 ? options.queue.slice() : [track];
    let index = list.findIndex((item) => item.id === track.id);
    if (index < 0) {
      list.unshift(track);
      index = 0;
    }
    return this.playQueue(list, index, {
      mixEnabled: options.mixEnabled,
      blendFromCurrent: options.blendFromCurrent,
    });
  }

  addToQueue(tracksInput: Track | Track[], options: AddToQueueOptions = {}): boolean {
    if (this.destroyed) return false;
    const incoming = (Array.isArray(tracksInput) ? tracksInput : [tracksInput]).slice();
    if (incoming.length === 0) return false;
    this.cancelPendingForControl('edit', this.playIntent);
    if (this.fade) {
      const fade = this.fade;
      if (fade.kind === 'blend') {
        this.cancelFadeForControl();
      } else {
        this.fade = null;
        try {
          this.slotAt(fade.incomingSlot).deck.pause();
        } catch {
          // ignore
        }
        this.applyGainToSlot(fade.incomingSlot, 1);
        this.applyGainToSlot(fade.outgoingSlot, 1);
        this.setInteractionIdle();
      }
    }
    if (this.queue.length === 0) {
      this.queue = incoming;
      this.order = incoming.map((_, index) => index);
      this.cursor = 0;
      this.playbackTrack = null;
      this.position = 0;
      this.duration = this.queue[0]?.duration ?? 0;
      this.setCueUnavailable();
      this.emit();
      return true;
    }
    const currentBase = this.currentQueueIndex();
    const insertBase = options.next ? Math.max(0, currentBase + 1) : this.queue.length;
    const count = incoming.length;
    this.order = this.order.map((index) => (index >= insertBase ? index + count : index));
    const newIndices = Array.from({ length: count }, (_, offset) => insertBase + offset);
    this.queue.splice(insertBase, 0, ...incoming);
    if (options.next) {
      const insertAt = this.cursor >= 0 ? this.cursor + 1 : 0;
      this.order.splice(insertAt, 0, ...newIndices);
    } else {
      this.order.push(...newIndices);
    }
    if (this.cursor < 0) this.cursor = 0;
    this.refreshCueState({ reload: true, resetAttempt: true });
    this.emit();
    return true;
  }

  removeFromQueue(index: number): boolean {
    if (this.destroyed) return false;
    if (!Number.isInteger(index) || index < 0 || index >= this.queue.length) return false;
    return this.removeQueueIndices(new Set([index]));
  }

  removeTracks(ids: string[]): boolean {
    if (this.destroyed) return false;
    if (!Array.isArray(ids) || ids.length === 0) return false;
    const targets = new Set(
      ids.filter((id): id is string => typeof id === 'string' && id.length > 0),
    );
    if (targets.size === 0) return false;
    const removed = new Set<number>();
    this.queue.forEach((track, index) => {
      if (targets.has(track.id)) removed.add(index);
    });
    if (removed.size === 0) return false;
    return this.removeQueueIndices(removed);
  }

  private removeQueueIndices(removedIndices: Set<number>): boolean {
    if (this.destroyed || removedIndices.size === 0) return false;
    const removedBases = new Set<number>();
    for (const index of removedIndices) {
      if (Number.isInteger(index) && index >= 0 && index < this.queue.length) {
        removedBases.add(index);
      }
    }
    if (removedBases.size === 0) return false;
    const retainedOldBases: number[] = [];
    for (let index = 0; index < this.queue.length; index += 1) {
      if (!removedBases.has(index)) retainedOldBases.push(index);
    }
    if (retainedOldBases.length === 0) {
      this.clearQueue();
      return true;
    }
    const wasPlaying = this.playIntent;
    const previousBaseBefore = this.currentQueueIndex();
    this.abortTransitionsForQueueEdit();
    const orderBefore = this.order.slice();
    const previousBase =
      this.currentQueueIndex() >= 0 ? this.currentQueueIndex() : previousBaseBefore;
    const oldToNew = new Map<number, number>();
    retainedOldBases.forEach((oldBase, newBase) => oldToNew.set(oldBase, newBase));
    const newQueue = retainedOldBases.map((index) => this.queue[index]!);
    const newOrder = orderBefore
      .filter((base) => !removedBases.has(base) && oldToNew.has(base))
      .map((base) => oldToNew.get(base)!);
    const seenOrder = new Set(newOrder);
    for (let index = 0; index < newQueue.length; index += 1) {
      if (!seenOrder.has(index)) {
        newOrder.push(index);
        seenOrder.add(index);
      }
    }
    const currentRemoved = previousBase >= 0 && removedBases.has(previousBase);
    this.queue = newQueue;
    this.order = newOrder;
    if (!currentRemoved) {
      const mappedCurrent = previousBase >= 0 ? oldToNew.get(previousBase) : undefined;
      if (mappedCurrent !== undefined) {
        const position = this.order.indexOf(mappedCurrent);
        this.cursor = position >= 0 ? position : 0;
      } else if (this.cursor < 0 || this.cursor >= this.order.length) {
        this.cursor = 0;
      }
      this.refreshCueState({ reload: true, resetAttempt: true });
      this.emit();
      return true;
    }
    let replacementOldBase: number | undefined;
    const startPosition =
      previousBase >= 0 ? orderBefore.indexOf(previousBase) : -1;
    if (startPosition >= 0) {
      for (let position = startPosition + 1; position < orderBefore.length; position += 1) {
        const base = orderBefore[position]!;
        if (!removedBases.has(base) && oldToNew.has(base)) {
          replacementOldBase = base;
          break;
        }
      }
    }
    if (replacementOldBase === undefined) {
      replacementOldBase = retainedOldBases.find((base) => oldToNew.has(base));
    }
    if (replacementOldBase === undefined) {
      this.clearQueue();
      return true;
    }
    const replacementNewBase = oldToNew.get(replacementOldBase);
    if (replacementNewBase === undefined) {
      this.clearQueue();
      return true;
    }
    const replacementPosition = this.order.indexOf(replacementNewBase);
    this.cursor = replacementPosition >= 0 ? replacementPosition : 0;
    const baseIndex = this.order[this.cursor];
    const track = baseIndex === undefined ? undefined : this.queue[baseIndex];
    if (track && baseIndex !== undefined) {
      this.startTrack(track, baseIndex, { play: wasPlaying });
    } else {
      this.refreshCueState({ reload: true, resetAttempt: true });
      this.emit();
    }
    return true;
  }

  jumpTo(index: number): boolean {
    if (this.destroyed) return false;
    if (!Number.isInteger(index) || index < 0 || index >= this.queue.length) return false;
    const play = this.playIntent || this.isPlaying;
    this.cancelPendingForControl('jump', play);
    if (this.fade) {
      const fade = this.fade;
      this.fade = null;
      try {
        this.slotAt(fade.incomingSlot).deck.pause();
      } catch {
        // ignore
      }
      this.applyGainToSlot(fade.incomingSlot, 1);
    }
    this.setInteractionIdle();
    let position = this.order.indexOf(index);
    if (position < 0) {
      this.resetOrder(index);
      position = this.cursor;
    }
    this.cursor = position;
    const track = this.queue[index];
    if (!track) return false;
    this.startTrack(track, index, { play: true });
    return true;
  }

  clearQueue(): void {
    if (this.destroyed) return;
    this.clearPendingRuntime();
    this.clearCueTimer();
    this.cueTargetId = null;
    this.cueAttempt = 0;
    this.setCueUnavailable();
    this.fade = null;
    this.setInteractionIdle();
    this.stopTicker();
    for (const slot of this.slots) {
      try {
        slot.deck.pause();
      } catch {
        // ignore
      }
    }
    this.applyGainToSlot(0, 1);
    this.applyGainToSlot(1, 1);
    this.queue = [];
    this.order = [];
    this.cursor = -1;
    this.playbackTrack = null;
    this.position = 0;
    this.duration = 0;
    this.isPlaying = false;
    this.playIntent = false;
    this.buffering = false;
    this.loading = false;
    this.error = null;
    this.emit();
    this.syncMediaSession();
  }

  play(): boolean {
    if (this.destroyed) return false;
    let track = this.playbackTrack ?? this.currentQueueTrack();
    if (!track) {
      if (this.queue.length === 0) return false;
      if (this.order.length === 0) this.resetOrder(0);
      if (this.cursor < 0) this.cursor = 0;
      track = this.currentQueueTrack();
      if (!track) return false;
    }
    const runtime = this.slotAt(this.activeSlot);
    if (runtime.loadedTrackId !== track.id || runtime.failed) {
      const baseIndex = this.currentQueueIndex();
      this.startTrack(track, baseIndex >= 0 ? baseIndex : 0, { play: true, forceReload: runtime.failed });
      return true;
    }
    if (this.duration > 0 && this.position >= this.duration) {
      this.position = 0;
      try {
        runtime.deck.seek(0);
      } catch {
        // ignore
      }
    }
    this.playIntent = true;
    this.isPlaying = true;
    this.error = null;
    this.scheduleTick();
    this.playDeckSlot(this.activeSlot);
    this.emit();
    this.syncMediaSession();
    return true;
  }

  pause(): boolean {
    if (this.destroyed) return false;
    if (this.pending) this.cancelPendingForControl('pause', false);
    if (this.fade) {
      const blend = this.fade.kind === 'blend';
      this.pauseInternal(true);
      if (blend) {
        const track = this.currentQueueTrack();
        const index = this.currentQueueIndex();
        if (track && index >= 0) {
          const position = this.order.indexOf(index);
          if (position >= 0) this.cursor = position;
          this.startTrack(track, index, { play: false });
        }
      }
      this.emit();
      this.syncMediaSession();
      return true;
    }
    this.pauseInternal(false);
    this.emit();
    this.syncMediaSession();
    return true;
  }

  private pauseInternal(cancelFade: boolean): void {
    if (cancelFade && this.fade) {
      const fade = this.fade;
      this.fade = null;
      try {
        this.slotAt(fade.incomingSlot).deck.pause();
      } catch {
        // ignore
      }
      this.applyGainToSlot(fade.incomingSlot, 1);
      this.applyGainToSlot(fade.outgoingSlot, 1);
      this.activeSlot = fade.outgoingSlot;
      this.setInteractionIdle();
    }
    this.playIntent = false;
    this.isPlaying = false;
    this.buffering = false;
    this.stopTicker();
    this.setInteractionIdle();
    try {
      this.slotAt(this.activeSlot).deck.pause();
    } catch {
      // ignore
    }
  }

  toggle(): boolean {
    if (this.destroyed) return false;
    if (this.isPlaying || this.playIntent) {
      this.pause();
      return this.isPlaying;
    }
    this.play();
    return this.isPlaying;
  }

  seek(seconds: number): boolean {
    if (this.destroyed) return false;
    if (!this.playbackTrack && !this.currentQueueTrack()) return false;
    if (this.pending) this.cancelPendingForControl('seek', this.playIntent);
    if (this.fade) {
      const fade = this.fade;
      if (fade.kind === 'blend') {
        this.cancelFadeForControl();
      } else {
        this.fade = null;
        try {
          this.slotAt(fade.incomingSlot).deck.pause();
        } catch {
          // ignore
        }
        this.applyGainToSlot(fade.incomingSlot, 1);
        this.applyGainToSlot(fade.outgoingSlot, 1);
        this.activeSlot = fade.outgoingSlot;
        this.setInteractionIdle();
      }
    }
    const raw = Number.isFinite(seconds) ? seconds : 0;
    const max = this.duration > 0 ? this.duration : Number.POSITIVE_INFINITY;
    const target = Math.max(0, Math.min(raw, max));
    this.position = target;
    this.error = null;
    try {
      this.slotAt(this.activeSlot).deck.seek(target);
    } catch {
      // ignore
    }
    this.refreshCueState({ reload: true, resetAttempt: true });
    this.maybeStartAutoCrossfade();
    this.scheduleTick();
    this.emit();
    this.syncMediaSession();
    return true;
  }

  seekBy(deltaSeconds: number): boolean {
    if (!Number.isFinite(deltaSeconds)) return false;
    return this.seek(this.position + deltaSeconds);
  }

  next(): boolean {
    return this.runMixNow('MANUAL_MIX');
  }

  mixNextNow(): boolean {
    return this.runMixNow('MANUAL_MIX');
  }

  previous(): boolean {
    if (this.destroyed) return false;
    if (this.queue.length === 0 || this.cursor < 0) return false;
    if (this.pending) {
      this.cancelPendingForControl('previous', this.playIntent);
    }
    if (this.fade) {
      this.cancelFadeForControl();
    }
    if (this.position > PREVIOUS_RESTART_THRESHOLD_SECONDS) {
      return this.seek(0);
    }
    const previousPosition = this.previousQueuePosition();
    if (previousPosition === null) {
      return this.seek(0);
    }
    const play = this.playIntent;
    this.cursor = previousPosition;
    this.startTrackAtCursor(previousPosition, play);
    return true;
  }

  retryCue(): boolean {
    if (this.destroyed) return false;
    if (this.repeat === 'one' || this.fade || (this.pending && this.pending.forBlend)) return false;
    const next = this.nextQueueTrack();
    if (!next) return false;
    if (this.pending) return false;
    this.cueAttempt += 1;
    this.clearCueTimer();
    this.cueTargetId = next.id;
    this.cueState = this.buildCueState(this.cueMetadata(next), 'PREPARING', null, false);
    this.startCueStallTimer(next.id);
    this.loadTrackOnSlot(this.inactiveSlot, next);
    this.emit();
    return true;
  }

  canMixNow(): boolean {
    if (this.destroyed || this.fade || this.pending) return false;
    const current = this.playbackTrack ?? this.currentQueueTrack();
    if (!current || this.cursor < 0) return false;
    if (this.repeat === 'one' || !this.isPlaying || !this.playIntent) return false;
    const nextPosition = this.mixNextPosition();
    if (nextPosition === null) return false;
    this.syncActivePosition();
    return (
      manualMixFadeMs(
        this.crossfadeSeconds,
        this.duration * 1_000,
        this.position * 1_000,
        1,
      ) > 0
    );
  }

  setVolume(volume: number): void {
    if (this.destroyed) return;
    this.volume = clampVolume(volume);
    this.applyVolume();
    this.persistPreferences();
    this.emit();
  }

  setMuted(muted: boolean): void {
    if (this.destroyed) return;
    this.muted = muted === true;
    this.applyVolume();
    this.persistPreferences();
    this.emit();
  }

  toggleMuted(): void {
    this.setMuted(!this.muted);
  }

  setCrossfadeSeconds(seconds: number): void {
    if (this.destroyed) return;
    const normalized = allowedCrossfadeSeconds(seconds);
    const previous = this.crossfadeSeconds;
    this.crossfadeSeconds = normalized;
    this.persistPreferences();
    if (this.fade && this.fade.kind === 'auto' && previous !== normalized) {
      this.cancelFadeForControl();
      this.maybeStartAutoCrossfade();
    } else if (normalized > 0) {
      this.maybeStartAutoCrossfade();
    }
    this.emit();
  }

  setRepeatMode(mode: RepeatMode): void {
    if (this.destroyed) return;
    const normalized = normalizeRepeatMode(mode);
    if (normalized === this.repeat) return;
    this.repeat = normalized;
    this.cancelPendingForControl('repeat', this.playIntent);
    if (this.fade) this.cancelFadeForControl();
    this.persistPreferences();
    this.refreshCueState({ reload: true, resetAttempt: true });
    this.emit();
  }

  cycleRepeat(): RepeatMode {
    const next: RepeatMode = this.repeat === 'off' ? 'all' : this.repeat === 'all' ? 'one' : 'off';
    this.setRepeatMode(next);
    return this.repeat;
  }

  setShuffle(enabled: boolean): void {
    if (this.destroyed) return;
    const next = enabled === true;
    if (next === this.shuffle) return;
    const selected = this.currentQueueIndex();
    this.cancelPendingForControl('shuffle', this.playIntent);
    if (this.fade) this.cancelFadeForControl();
    this.shuffle = next;
    if (this.queue.length > 0) this.resetOrder(selected >= 0 ? selected : 0);
    this.persistPreferences();
    this.refreshCueState({ reload: true, resetAttempt: true });
    this.emit();
  }

  toggleShuffle(): boolean {
    this.setShuffle(!this.shuffle);
    return this.shuffle;
  }

  setQueueMixEnabled(enabled: boolean): void {
    if (this.destroyed) return;
    this.mixEnabled = enabled === true;
    if (this.fade && this.fade.kind === 'auto') {
      this.cancelFadeForControl();
      this.maybeStartAutoCrossfade();
    }
    this.emit();
  }

  setMixEnabled(enabled: boolean): void {
    this.setQueueMixEnabled(enabled);
  }

  setProfileId(profileId?: string | null): void {
    if (this.destroyed) return;
    this.profileId = profileId ?? null;
    const preferences = loadPlayerPreferences(this.profileId, this.storage);
    this.volume = preferences.volume;
    this.muted = preferences.muted;
    this.crossfadeSeconds = preferences.crossfadeSeconds;
    this.repeat = preferences.repeat;
    this.shuffle = preferences.shuffle;
    this.applyVolume();
    this.cancelPendingForControl('profile', this.playIntent);
    this.refreshCueState({ reload: true, resetAttempt: true });
    this.emit();
  }

  getPreferences(): PlayerPreferences {
    return {
      volume: this.volume,
      muted: this.muted,
      crossfadeSeconds: this.crossfadeSeconds,
      repeat: this.repeat,
      shuffle: this.shuffle,
    };
  }

  private resolveMediaSessionTarget(): MediaSessionLike | null {
    if (this.mediaSessionDisabled) return null;
    if (this.mediaSession !== null) return this.mediaSession;
    return resolveMediaSession();
  }

  private setupMediaSession(): void {
    const session = this.resolveMediaSessionTarget();
    if (!session || typeof session.setActionHandler !== 'function') return;
    this.mediaSession = session;
    this.mediaSessionCleaned = false;
    const register = (action: string, handler: (details?: any) => void) => {
      try {
        session.setActionHandler?.(action, handler);
        this.mediaSessionHandlers.push([action, handler]);
      } catch {
        // action may be unsupported
      }
    };
    register('play', () => {
      this.play();
    });
    register('pause', () => {
      this.pause();
    });
    register('nexttrack', () => {
      this.next();
    });
    register('previoustrack', () => {
      this.previous();
    });
    register('seekto', (details?: { seekTime?: number }) => {
      if (details && typeof details.seekTime === 'number') this.seek(details.seekTime);
    });
    register('seekforward', (details?: { seekOffset?: number }) => {
      const offset = details && typeof details.seekOffset === 'number' ? details.seekOffset : 10;
      this.seekBy(offset);
    });
    register('seekbackward', (details?: { seekOffset?: number }) => {
      const offset = details && typeof details.seekOffset === 'number' ? details.seekOffset : 10;
      this.seekBy(-offset);
    });
    this.syncMediaSession();
  }

  private syncMediaSession(): void {
    if (this.destroyed || this.mediaSessionCleaned) return;
    const session = this.resolveMediaSessionTarget();
    if (!session) return;
    const track = this.playbackTrack ?? this.currentQueueTrack();
    try {
      if (!track) {
        session.metadata = null;
      } else {
        const artworkUrl = resolveSafeArtwork(track.artworkUrl);
        const artwork = artworkUrl ? [{ src: artworkUrl }] : [];
        const metadataData = {
          title: track.title || '',
          artist: track.artist || '',
          album: track.album || '',
          artwork,
        };
        const MetadataCtor = (globalThis as unknown as { MediaMetadata?: new (init: unknown) => unknown })
          .MediaMetadata;
        if (typeof MetadataCtor === 'function') {
          session.metadata = new MetadataCtor(metadataData);
        } else {
          session.metadata = metadataData;
        }
      }
    } catch {
      // ignore metadata errors
    }
    try {
      if (!track) session.playbackState = 'none';
      else session.playbackState = this.isPlaying ? 'playing' : 'paused';
    } catch {
      // ignore playback state errors
    }
    try {
      if (typeof session.setPositionState === 'function') {
        if (track && this.duration > 0) {
          session.setPositionState({
            duration: this.duration,
            playbackRate: 1,
            position: Math.max(0, Math.min(this.position, this.duration)),
          });
        } else {
          session.setPositionState();
        }
      }
    } catch {
      // ignore position state errors
    }
  }

  private cleanupMediaSession(): void {
    if (this.mediaSessionCleaned) return;
    this.mediaSessionCleaned = true;
    const session = this.mediaSession ?? resolveMediaSession();
    if (!session) {
      this.mediaSessionHandlers = [];
      return;
    }
    for (const [action] of this.mediaSessionHandlers) {
      try {
        session.setActionHandler?.(action, null);
      } catch {
        // ignore
      }
    }
    this.mediaSessionHandlers = [];
    try {
      session.metadata = null;
      session.playbackState = 'none';
    } catch {
      // ignore
    }
    try {
      if (typeof session.setPositionState === 'function') session.setPositionState();
    } catch {
      // ignore
    }
  }

  destroy(): void {
    if (this.destroyed) return;
    this.destroyed = true;
    this.clearPendingRuntime();
    this.clearCueTimer();
    this.stopTicker();
    for (const slot of this.slots) {
      try {
        slot.deck.pause();
      } catch {
        // ignore
      }
    }
    for (const cleanup of this.deckCleanup.splice(0)) cleanup();
    for (const slot of this.slots) {
      try {
        slot.deck.destroy();
      } catch {
        // ignore
      }
    }
    try {
      this.deckFactory.dispose?.();
    } catch {
      // ignore
    }
    this.cleanupMediaSession();
    this.listeners.clear();
    this.queue = [];
    this.order = [];
    this.cursor = -1;
    this.playbackTrack = null;
    this.fade = null;
    this.pending = null;
    this.position = 0;
    this.duration = 0;
    this.isPlaying = false;
    this.playIntent = false;
    this.buffering = false;
    this.loading = false;
    this.error = null;
    this.cueState = emptyCue();
    this.cueTargetId = null;
    this.cueAttempt = 0;
    this.interaction = idleInteraction();
  }
}

function resolveMediaSession(): MediaSessionLike | null {
  try {
    if (typeof navigator !== 'undefined' && 'mediaSession' in navigator) {
      const session = (navigator as unknown as { mediaSession?: MediaSessionLike }).mediaSession;
      return session ?? null;
    }
  } catch {
    return null;
  }
  return null;
}

export function createPlayerEngine(options: PlayerEngineOptions = {}): PlayerEngine {
  return new PlayerEngine(options);
}
