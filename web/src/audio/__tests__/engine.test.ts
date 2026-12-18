import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { PlayerEngine, loadPlayerPreferences, playerPreferencesKey, savePlayerPreferences, sanitizePlayerPreferences } from '../engine';
import { streamUrl } from '../decks';
import { FakeDeckFactory, MemoryStorage, makeTrack } from './fakeDecks';

const engines: PlayerEngine[] = [];

function createEngine(options: {
  autoReady?: boolean;
  autoPlaying?: boolean;
  storage?: MemoryStorage | null;
  profileId?: string | null;
  tickMs?: number;
  mixReadyWaitMs?: number;
  cueStallTimeoutMs?: number;
} = {}) {
  const factory = new FakeDeckFactory(
    options.autoReady ?? true,
    options.autoPlaying ?? (options.autoReady === false ? false : true),
  );
  const storage = options.storage === undefined ? new MemoryStorage() : options.storage;
  const engine = new PlayerEngine({
    deckFactory: factory,
    storage,
    profileId: options.profileId ?? null,
    tickMs: options.tickMs ?? 50,
    mixReadyWaitMs: options.mixReadyWaitMs,
    cueStallTimeoutMs: options.cueStallTimeoutMs,
  });
  engines.push(engine);
  return { engine, factory, storage };
}

beforeEach(() => {
  vi.useFakeTimers();
  vi.setSystemTime(new Date('2026-01-01T00:00:00.000Z'));
});

afterEach(() => {
  for (const engine of engines.splice(0)) engine.destroy();
  vi.useRealTimers();
});

describe('PlayerEngine queue operations', () => {
  it('plays a queue from an index and reports current/next/previous', () => {
    const { engine, factory } = createEngine();
    const A = makeTrack('A');
    const B = makeTrack('B');
    const C = makeTrack('C');
    expect(engine.playQueue([A, B, C], 1)).toBe(true);
    const snapshot = engine.getSnapshot();
    expect(snapshot.queue.map((t) => t.id)).toEqual(['A', 'B', 'C']);
    expect(snapshot.currentIndex).toBe(1);
    expect(snapshot.currentTrack?.id).toBe('B');
    expect(snapshot.nextTrack?.id).toBe('C');
    expect(snapshot.previousTrack?.id).toBe('A');
    expect(snapshot.hasNext).toBe(true);
    expect(snapshot.hasPrevious).toBe(true);
    expect(snapshot.isPlaying).toBe(true);
    expect(factory.deckFor('B')?.url).toBe(streamUrl('B'));
    expect(engine.playQueue([], 0)).toBe(false);
    expect(engine.playQueue([A], 5)).toBe(false);
  });

  it('adds next/appended tracks, removes, jumps, and clears', () => {
    const { engine, factory } = createEngine();
    const A = makeTrack('A');
    const B = makeTrack('B');
    const C = makeTrack('C');
    const D = makeTrack('D');
    const E = makeTrack('E');
    engine.playQueue([A, B, C], 1);
    expect(engine.addToQueue(D)).toBe(true);
    expect(engine.getSnapshot().queue.map((t) => t.id)).toEqual(['A', 'B', 'C', 'D']);
    expect(engine.addToQueue(E, { next: true })).toBe(true);
    let snapshot = engine.getSnapshot();
    expect(snapshot.queue.map((t) => t.id)).toEqual(['A', 'B', 'E', 'C', 'D']);
    expect(snapshot.currentTrack?.id).toBe('B');
    expect(snapshot.nextTrack?.id).toBe('E');
    expect(engine.removeFromQueue(0)).toBe(true);
    snapshot = engine.getSnapshot();
    expect(snapshot.queue.map((t) => t.id)).toEqual(['B', 'E', 'C', 'D']);
    expect(snapshot.currentIndex).toBe(0);
    expect(snapshot.currentTrack?.id).toBe('B');
    expect(snapshot.nextTrack?.id).toBe('E');
    expect(engine.jumpTo(2)).toBe(true);
    expect(engine.getSnapshot().currentTrack?.id).toBe('C');
    expect(engine.getSnapshot().previousTrack?.id).toBe('E');
    expect(factory.deckFor('C')?.playCalls).toBeGreaterThan(0);
    expect(engine.removeFromQueue(99)).toBe(false);
    engine.clearQueue();
    snapshot = engine.getSnapshot();
    expect(snapshot.queue).toEqual([]);
    expect(snapshot.currentIndex).toBe(-1);
    expect(snapshot.currentTrack).toBeNull();
    expect(snapshot.isPlaying).toBe(false);
    expect(snapshot.cue.status).toBe('UNAVAILABLE');
  });

  it('playTrack creates a single-track queue and supports playlist queue context', () => {
    const { engine } = createEngine();
    const A = makeTrack('A');
    const B = makeTrack('B');
    expect(engine.playTrack(A)).toBe(true);
    expect(engine.getSnapshot().queue.map((t) => t.id)).toEqual(['A']);
    expect(engine.playTrack(B, { queue: [A, B] })).toBe(true);
    const snapshot = engine.getSnapshot();
    expect(snapshot.queue.map((t) => t.id)).toEqual(['A', 'B']);
    expect(snapshot.currentIndex).toBe(1);
    expect(snapshot.currentTrack?.id).toBe('B');
  });

  it('handles repeat all/one and shuffle ordering', () => {
    const { engine, factory } = createEngine();
    const A = makeTrack('A');
    const B = makeTrack('B');
    const C = makeTrack('C');
    engine.playQueue([A, B, C], 0);
    engine.setShuffle(true);
    let snapshot = engine.getSnapshot();
    expect(snapshot.shuffle).toBe(true);
    expect(snapshot.currentTrack?.id).toBe('A');
    expect(snapshot.currentIndex).toBe(0);
    expect(new Set(snapshot.playOrder.map((t) => t.id))).toEqual(new Set(['A', 'B', 'C']));
    expect(snapshot.playOrder.length).toBe(3);
    expect(engine.toggleShuffle()).toBe(false);
    snapshot = engine.getSnapshot();
    expect(snapshot.playOrder.map((t) => t.id)).toEqual(['A', 'B', 'C']);
    expect(snapshot.currentIndex).toBe(0);

    engine.setRepeatMode('all');
    engine.jumpTo(2);
    expect(engine.getSnapshot().currentTrack?.id).toBe('C');
    expect(engine.getSnapshot().nextTrack?.id).toBe('A');
    factory.deckFor('C')?.emitEnded();
    expect(engine.getSnapshot().currentTrack?.id).toBe('A');
    expect(engine.getSnapshot().isPlaying).toBe(true);
  });

  it('repeat one loops the same track on natural end and exposes UNAVAILABLE cue', () => {
    const { engine, factory } = createEngine();
    const A = makeTrack('A');
    const B = makeTrack('B');
    engine.playQueue([A, B], 0);
    engine.setRepeatMode('one');
    engine.jumpTo(0);
    expect(engine.getSnapshot().cue.status).toBe('UNAVAILABLE');
    const deck = factory.deckFor('A')!;
    deck.currentTime = 42;
    deck.emitEnded();
    const snapshot = engine.getSnapshot();
    expect(snapshot.currentTrack?.id).toBe('A');
    expect(snapshot.isPlaying).toBe(true);
    expect(snapshot.position).toBe(0);
    expect(deck.seeks).toContain(0);
  });
});

describe('PlayerEngine playback controls', () => {
  it('plays, pauses, toggles, and resumes', () => {
    const { engine, factory } = createEngine();
    const A = makeTrack('A');
    engine.playQueue([A], 0);
    const deck = factory.deckFor('A')!;
    expect(engine.getSnapshot().isPlaying).toBe(true);
    expect(deck.playCalls).toBe(1);
    engine.pause();
    expect(engine.getSnapshot().isPlaying).toBe(false);
    expect(deck.pauseCalls).toBeGreaterThan(0);
    expect(engine.toggle()).toBe(true);
    expect(engine.getSnapshot().isPlaying).toBe(true);
    expect(deck.playCalls).toBe(2);
    expect(engine.toggle()).toBe(false);
    expect(engine.getSnapshot().isPlaying).toBe(false);
  });

  it('seeks with clamping and updates position', () => {
    const { engine, factory } = createEngine();
    const A = makeTrack('A', { duration: 100 });
    engine.playQueue([A], 0);
    const deck = factory.deckFor('A')!;
    expect(engine.seek(30)).toBe(true);
    expect(engine.getSnapshot().position).toBe(30);
    expect(deck.seeks).toContain(30);
    engine.seek(-5);
    expect(engine.getSnapshot().position).toBe(0);
    engine.seek(250);
    expect(engine.getSnapshot().position).toBe(100);
    expect(engine.seekBy(-10)).toBe(true);
    expect(engine.getSnapshot().position).toBe(90);
  });

  it('previous restarts when over 3s, otherwise goes to the previous track', () => {
    const { engine, factory } = createEngine();
    const A = makeTrack('A', { duration: 100 });
    const B = makeTrack('B', { duration: 100 });
    engine.playQueue([A, B], 1);
    expect(engine.getSnapshot().currentTrack?.id).toBe('B');
    engine.seek(5);
    expect(engine.previous()).toBe(true);
    expect(engine.getSnapshot().currentTrack?.id).toBe('B');
    expect(engine.getSnapshot().position).toBe(0);
    engine.seek(1);
    expect(engine.previous()).toBe(true);
    expect(engine.getSnapshot().currentTrack?.id).toBe('A');
    expect(factory.deckFor('A')?.playCalls).toBeGreaterThan(0);
    engine.jumpTo(0);
    engine.seek(1);
    expect(engine.previous()).toBe(true);
    expect(engine.getSnapshot().currentTrack?.id).toBe('A');
    expect(engine.getSnapshot().position).toBe(0);
  });

  it('advances on natural ended and stops at the end with repeat off', () => {
    const { engine, factory } = createEngine();
    const A = makeTrack('A', { duration: 100 });
    const B = makeTrack('B', { duration: 100 });
    engine.playQueue([A, B], 0);
    factory.deckFor('A')?.emitEnded();
    expect(engine.getSnapshot().currentTrack?.id).toBe('B');
    expect(engine.getSnapshot().isPlaying).toBe(true);
    factory.deckFor('B')?.emitEnded();
    const snapshot = engine.getSnapshot();
    expect(snapshot.isPlaying).toBe(false);
    expect(snapshot.position).toBe(100);
    expect(snapshot.playbackState).toBe('ended');
  });

  it('tracks buffering/loading and active errors', () => {
    const { engine, factory } = createEngine({ autoReady: false });
    const A = makeTrack('A');
    const B = makeTrack('B');
    engine.playQueue([A, B], 0);
    let snapshot = engine.getSnapshot();
    expect(snapshot.isLoading).toBe(true);
    expect(snapshot.playbackState).toBe('loading');
    const deck = factory.deckFor('A')!;
    deck.emitWaiting();
    expect(engine.getSnapshot().isBuffering).toBe(true);
    deck.canPlay();
    snapshot = engine.getSnapshot();
    expect(snapshot.isLoading).toBe(false);
    expect(snapshot.isBuffering).toBe(false);
    deck.emitError();
    snapshot = engine.getSnapshot();
    expect(snapshot.error).toBe('playback_error');
    expect(snapshot.isPlaying).toBe(false);
    expect(snapshot.playbackState).toBe('error');
  });

  it('reports autoplay rejection without throwing', async () => {
    const { engine, factory } = createEngine();
    const A = makeTrack('A');
    engine.playQueue([A], 0);
    const deck = factory.deckFor('A')!;
    engine.pause();
    const error = new Error('blocked');
    error.name = 'NotAllowedError';
    deck.playError = error;
    expect(engine.play()).toBe(true);
    await Promise.resolve();
    await Promise.resolve();
    const snapshot = engine.getSnapshot();
    expect(snapshot.error).toBe('autoplay_blocked');
    expect(snapshot.isPlaying).toBe(false);
  });
});

describe('PlayerEngine cue preload state', () => {
  it('reports READY with safe metadata when the next deck can play', () => {
    const { engine } = createEngine();
    const A = makeTrack('A');
    const B = makeTrack('B', {
      title: 'Next Song',
      artist: 'Next Artist',
      album: 'Next Album',
      artworkUrl: 'https://cdn.example/art.jpg',
    });
    engine.playQueue([A, B], 0);
    const cue = engine.getSnapshot().cue;
    expect(cue.status).toBe('READY');
    expect(cue.isReady).toBe(true);
    expect(cue.isAvailable).toBe(true);
    expect(cue.nextTrackId).toBe('B');
    expect(cue.title).toBe('Next Song');
    expect(cue.artist).toBe('Next Artist');
    expect(cue.album).toBe('Next Album');
    expect(cue.artwork).toBe('https://cdn.example/art.jpg');
    expect(cue.trueMixPlanAvailable).toBe(false);
  });

  it('is UNAVAILABLE without a next track', () => {
    const { engine } = createEngine();
    engine.playQueue([makeTrack('A')], 0);
    expect(engine.getSnapshot().cue.status).toBe('UNAVAILABLE');
    expect(engine.getSnapshot().cue.isAvailable).toBe(false);
  });

  it('moves PREPARING to STALLED after the timeout and retries', () => {
    const { engine, factory } = createEngine({ autoReady: false });
    const A = makeTrack('A');
    const B = makeTrack('B');
    engine.playQueue([A, B], 0);
    expect(engine.getSnapshot().cue.status).toBe('PREPARING');
    vi.advanceTimersByTime(9_999);
    expect(engine.getSnapshot().cue.status).toBe('PREPARING');
    vi.advanceTimersByTime(1);
    let cue = engine.getSnapshot().cue;
    expect(cue.status).toBe('STALLED');
    expect(cue.isStalled).toBe(true);
    expect(cue.retryable).toBe(true);
    expect(cue.reason).toBe('timeout');
    expect(engine.retryCue()).toBe(true);
    cue = engine.getSnapshot().cue;
    expect(cue.status).toBe('PREPARING');
    expect(cue.attempt).toBe(1);
    const bDeck = factory.decks.find((deck) => deck.url === streamUrl('B'))!;
    bDeck.canPlay();
    cue = engine.getSnapshot().cue;
    expect(cue.status).toBe('READY');
    expect(cue.attempt).toBe(1);
  });

  it('reports FAILED when the preload deck errors', () => {
    const { engine, factory } = createEngine({ autoReady: false });
    engine.playQueue([makeTrack('A'), makeTrack('B')], 0);
    const bDeck = factory.decks.find((deck) => deck.url === streamUrl('B'))!;
    bDeck.emitError();
    const cue = engine.getSnapshot().cue;
    expect(cue.status).toBe('FAILED');
    expect(cue.isFailed).toBe(true);
    expect(cue.retryable).toBe(true);
    expect(cue.reason).toBe('error');
  });

  it('invalidates cue state on seek and restarts the stall window', () => {
    const { engine, factory } = createEngine({ autoReady: false });
    const A = makeTrack('A');
    const B = makeTrack('B');
    engine.playQueue([A, B], 0);
    const bDeck = factory.decks.find((deck) => deck.url === streamUrl('B'))!;
    expect(bDeck.loadCalls).toBe(1);
    vi.advanceTimersByTime(5_000);
    expect(engine.seek(10)).toBe(true);
    expect(bDeck.loadCalls).toBe(2);
    vi.advanceTimersByTime(5_000);
    expect(engine.getSnapshot().cue.status).toBe('PREPARING');
    vi.advanceTimersByTime(5_000);
    expect(engine.getSnapshot().cue.status).toBe('STALLED');
  });
});

describe('PlayerEngine preferences', () => {
  it('persists sanitized per-profile preferences without extras or secrets', () => {
    const storage = new MemoryStorage();
    const { engine } = createEngine({ profileId: 'p1', storage });
    engine.setVolume(0.4);
    engine.setMuted(true);
    engine.setCrossfadeSeconds(13);
    engine.setRepeatMode('all');
    engine.setShuffle(true);
    const raw = storage.getItem(playerPreferencesKey('p1'));
    expect(raw).toBeTruthy();
    const parsed = JSON.parse(raw!) as Record<string, unknown>;
    expect(parsed).toEqual({
      volume: 0.4,
      muted: true,
      crossfadeSeconds: 12,
      repeat: 'all',
      shuffle: true,
    });
    expect(Object.keys(parsed)).not.toContain('token');
    expect(raw).not.toContain('secret');

    const restored = createEngine({ profileId: 'p1', storage });
    const prefs = restored.engine.getPreferences();
    expect(prefs).toEqual({
      volume: 0.4,
      muted: true,
      crossfadeSeconds: 12,
      repeat: 'all',
      shuffle: true,
    });
    const other = createEngine({ profileId: 'p2', storage });
    expect(other.engine.getPreferences().volume).toBe(1);
    expect(other.engine.getPreferences().repeat).toBe('off');

    restored.engine.setProfileId('p2');
    expect(restored.engine.getPreferences().volume).toBe(1);
  });

  it('sanitizes hostile stored JSON and strips unknown fields on save', () => {
    const storage = new MemoryStorage();
    storage.setItem(
      'mlib.player.default',
      JSON.stringify({
        volume: 9,
        muted: 'yes',
        crossfadeSeconds: 11,
        repeat: 'bogus',
        shuffle: 1,
        token: 'secret-token',
        url: 'https://example/a?token=secret',
      }),
    );
    const loaded = loadPlayerPreferences(null, storage);
    expect(loaded).toEqual({
      volume: 1,
      muted: false,
      crossfadeSeconds: 12,
      repeat: 'off',
      shuffle: false,
    });
    expect('token' in loaded).toBe(false);
    expect(playerPreferencesKey(undefined)).toBe('mlib.player.default');
    savePlayerPreferences('default', { ...loaded, extra: 'nope' } as never, storage);
    const raw = storage.getItem('mlib.player.default')!;
    expect(raw).not.toContain('secret');
    expect(raw).not.toContain('extra');
    expect(sanitizePlayerPreferences(null).volume).toBe(1);
  });
});

describe('PlayerEngine destroy', () => {
  it('cancels timers, pauses/destroys decks, unsubscribes, and clears state', () => {
    const { engine, factory } = createEngine({ autoReady: false });
    engine.playQueue([makeTrack('A'), makeTrack('B')], 0);
    engine.next();
    expect(engine.getSnapshot().interaction.status).toBe('PENDING');
    const listener = vi.fn();
    engine.subscribe(listener);
    listener.mockClear();
    const loadsBefore = factory.decks.reduce((sum, deck) => sum + deck.loadCalls, 0);
    engine.destroy();
    const snapshot = engine.getSnapshot();
    expect(snapshot.queue).toEqual([]);
    expect(snapshot.currentTrack).toBeNull();
    expect(snapshot.isPlaying).toBe(false);
    expect(snapshot.cue.status).toBe('UNAVAILABLE');
    expect(snapshot.interaction.status).toBe('IDLE');
    expect(snapshot.crossfade.active).toBe(false);
    expect(snapshot.error).toBeNull();
    expect(factory.disposed).toBe(true);
    expect(factory.decks.every((deck) => deck.destroyed)).toBe(true);
    expect(factory.decks.every((deck) => deck.pauseCalls > 0)).toBe(true);
    expect(factory.decks.every((deck) => deck.listenerCount() === 0)).toBe(true);
    vi.advanceTimersByTime(20_000);
    expect(factory.decks.reduce((sum, deck) => sum + deck.loadCalls, 0)).toBe(loadsBefore);
    expect(listener).not.toHaveBeenCalled();
    expect(engine.playQueue([makeTrack('C')], 0)).toBe(false);
  });

  it('unsubscribe stops notifications before destroy', () => {
    const { engine } = createEngine();
    const listener = vi.fn();
    const unsubscribe = engine.subscribe(listener);
    engine.setVolume(0.5);
    expect(listener).toHaveBeenCalledTimes(1);
    unsubscribe();
    engine.setVolume(0.7);
    expect(listener).toHaveBeenCalledTimes(1);
  });
});
