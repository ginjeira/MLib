import {
  createContext,
  useContext,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from 'react';
import { useOptionalAuth } from '../auth/AuthProvider';
import type { Track } from '../api/types';
import {
  createPlayerEngine,
  type AddToQueueOptions,
  type PlayQueueOptions,
  type PlayerEngine,
  type PlayerSnapshot,
  type RepeatMode,
} from './engine';

export interface PlayerActions {
  playQueue: (tracks: Track[], startIndex?: number, options?: PlayQueueOptions) => boolean;
  playTrack: (
    track: Track,
    options?: PlayQueueOptions & { queue?: Track[] },
  ) => boolean;
  addToQueue: (tracks: Track | Track[], options?: AddToQueueOptions) => boolean;
  removeFromQueue: (index: number) => boolean;
  removeTracks: (ids: string[]) => boolean;
  jumpTo: (index: number) => boolean;
  clearQueue: () => void;
  play: () => boolean;
  pause: () => boolean;
  toggle: () => boolean;
  seek: (seconds: number) => boolean;
  seekBy: (deltaSeconds: number) => boolean;
  next: () => boolean;
  mixNextNow: () => boolean;
  previous: () => boolean;
  retryCue: () => boolean;
  canMixNow: () => boolean;
  setVolume: (volume: number) => void;
  setMuted: (muted: boolean) => void;
  toggleMuted: () => void;
  setCrossfadeSeconds: (seconds: number) => void;
  setRepeatMode: (mode: RepeatMode) => void;
  cycleRepeat: () => RepeatMode;
  setShuffle: (enabled: boolean) => void;
  toggleShuffle: () => boolean;
  setMixEnabled: (enabled: boolean) => void;
}

export interface PlayerContextValue {
  engine: PlayerEngine | null;
  snapshot: PlayerSnapshot;
  actions: PlayerActions;
}

export interface PlayerProviderProps {
  children: ReactNode;
  engine?: PlayerEngine;
  engineFactory?: (profileId: string | null) => PlayerEngine;
  profileId?: string | null;
}

export function createIdleSnapshot(): PlayerSnapshot {
  return {
    queue: [],
    playOrder: [],
    currentIndex: -1,
    currentTrack: null,
    nextTrack: null,
    previousTrack: null,
    hasNext: false,
    hasPrevious: false,
    repeat: 'off',
    shuffle: false,
    mixEnabled: false,
    isPlaying: false,
    isBuffering: false,
    isLoading: false,
    position: 0,
    duration: 0,
    volume: 1,
    muted: false,
    crossfadeSeconds: 0,
    cue: {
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
    },
    interaction: {
      status: 'IDLE',
      kind: null,
      outgoingId: null,
      incomingId: null,
      deadlineMs: null,
      reason: null,
      isPending: false,
      isRunning: false,
      isFailed: false,
    },
    crossfade: {
      active: false,
      kind: null,
      curve: null,
      outgoingId: null,
      incomingId: null,
      progress: 0,
      fadeMs: 0,
      startedAtMs: null,
    },
    error: null,
    playbackState: 'idle',
  };
}

const PlayerContext = createContext<PlayerContextValue | null>(null);

function destroyEngine(engine: PlayerEngine): void {
  try {
    engine.destroy();
  } catch {
    // teardown must never break unmount or logout
  }
}

export function PlayerProvider({
  children,
  engine: providedEngine,
  engineFactory,
  profileId: profileIdOverride,
}: PlayerProviderProps) {
  const auth = useOptionalAuth();
  const authInactive = auth !== null && auth.status !== 'authenticated';
  const resolvedProfileId =
    profileIdOverride !== undefined
      ? profileIdOverride
      : auth?.profile?.id ?? auth?.account?.id ?? null;
  const profileKey = resolvedProfileId ?? '__default__';
  const active = !authInactive;

  const engineRef = useRef<PlayerEngine | null>(null);
  const factoryRef = useRef(engineFactory);
  factoryRef.current = engineFactory;
  const profileIdRef = useRef(resolvedProfileId);
  profileIdRef.current = resolvedProfileId;
  const providedEngineRef = useRef(providedEngine);
  providedEngineRef.current = providedEngine;

  const [engine, setEngine] = useState<PlayerEngine | null>(null);
  const [snapshot, setSnapshot] = useState<PlayerSnapshot>(() => createIdleSnapshot());

  useEffect(() => {
    if (!active) {
      const existing = engineRef.current;
      engineRef.current = null;
      if (existing) destroyEngine(existing);
      setEngine(null);
      return;
    }
    const created =
      providedEngineRef.current ??
      factoryRef.current?.(profileIdRef.current) ??
      createPlayerEngine({ profileId: profileIdRef.current });
    engineRef.current = created;
    setEngine(created);
    return () => {
      if (engineRef.current === created) {
        engineRef.current = null;
        destroyEngine(created);
      }
    };
  }, [active, profileKey, providedEngine]);

  useEffect(() => {
    if (typeof window === 'undefined') return;
    const handleLogout = () => {
      const existing = engineRef.current;
      engineRef.current = null;
      if (existing) destroyEngine(existing);
      setEngine(null);
      setSnapshot(createIdleSnapshot());
    };
    window.addEventListener('mlib:logout', handleLogout);
    return () => window.removeEventListener('mlib:logout', handleLogout);
  }, []);

  useEffect(() => {
    if (!engine) {
      setSnapshot((previous) =>
        previous.currentTrack === null && previous.playbackState === 'idle'
          ? previous
          : createIdleSnapshot(),
      );
      return;
    }
    setSnapshot(engine.getSnapshot());
    return engine.subscribe((next) => setSnapshot(next));
  }, [engine]);

  const actions = useMemo<PlayerActions>(() => {
    const withEngine = <T,>(fallback: T, run: (current: PlayerEngine) => T): T => {
      const current = engineRef.current;
      if (!current) return fallback;
      return run(current);
    };
    return {
      playQueue: (tracks, startIndex, options) =>
        withEngine(false, (current) => current.playQueue(tracks, startIndex, options)),
      playTrack: (track, options) =>
        withEngine(false, (current) => current.playTrack(track, options)),
      addToQueue: (tracks, options) =>
        withEngine(false, (current) => current.addToQueue(tracks, options)),
      removeFromQueue: (index) =>
        withEngine(false, (current) => current.removeFromQueue(index)),
      removeTracks: (ids) =>
        withEngine(false, (current) => current.removeTracks(ids)),
      jumpTo: (index) => withEngine(false, (current) => current.jumpTo(index)),
      clearQueue: () => withEngine(undefined, (current) => current.clearQueue()),
      play: () => withEngine(false, (current) => current.play()),
      pause: () => withEngine(false, (current) => current.pause()),
      toggle: () => withEngine(false, (current) => current.toggle()),
      seek: (seconds) => withEngine(false, (current) => current.seek(seconds)),
      seekBy: (deltaSeconds) => withEngine(false, (current) => current.seekBy(deltaSeconds)),
      next: () => withEngine(false, (current) => current.next()),
      mixNextNow: () => withEngine(false, (current) => current.mixNextNow()),
      previous: () => withEngine(false, (current) => current.previous()),
      retryCue: () => withEngine(false, (current) => current.retryCue()),
      canMixNow: () => withEngine(false, (current) => current.canMixNow()),
      setVolume: (volume) => withEngine(undefined, (current) => current.setVolume(volume)),
      setMuted: (muted) => withEngine(undefined, (current) => current.setMuted(muted)),
      toggleMuted: () => withEngine(undefined, (current) => current.toggleMuted()),
      setCrossfadeSeconds: (seconds) =>
        withEngine(undefined, (current) => current.setCrossfadeSeconds(seconds)),
      setRepeatMode: (mode) => withEngine(undefined, (current) => current.setRepeatMode(mode)),
      cycleRepeat: () => withEngine('off', (current) => current.cycleRepeat()),
      setShuffle: (enabled) => withEngine(undefined, (current) => current.setShuffle(enabled)),
      toggleShuffle: () => withEngine(false, (current) => current.toggleShuffle()),
      setMixEnabled: (enabled) => withEngine(undefined, (current) => current.setMixEnabled(enabled)),
    };
  }, []);

  const value = useMemo<PlayerContextValue>(
    () => ({ engine, snapshot, actions }),
    [engine, snapshot, actions],
  );

  return <PlayerContext.Provider value={value}>{children}</PlayerContext.Provider>;
}

export function usePlayer(): PlayerContextValue {
  const value = useContext(PlayerContext);
  if (!value) throw new Error('usePlayer must be used within PlayerProvider');
  return value;
}

export function usePlayerActions(): PlayerActions {
  return usePlayer().actions;
}
