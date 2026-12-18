import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { PlayerEngine } from '../engine';
import { streamUrl } from '../decks';
import { FakeDeckFactory, MemoryStorage, makeTrack } from './fakeDecks';

const engines: PlayerEngine[] = [];

function createEngine(options: {
  autoReady?: boolean;
  autoPlaying?: boolean;
  tickMs?: number;
  mixReadyWaitMs?: number;
  blendReadyWaitMs?: number;
  mediaSession?: any;
} = {}) {
  const factory = new FakeDeckFactory(
    options.autoReady ?? true,
    options.autoPlaying ?? (options.autoReady === false ? false : true),
  );
  const storage = new MemoryStorage();
  const engine = new PlayerEngine({
    deckFactory: factory,
    storage,
    tickMs: options.tickMs ?? 50,
    mixReadyWaitMs: options.mixReadyWaitMs,
    blendReadyWaitMs: options.blendReadyWaitMs,
    mediaSession: options.mediaSession,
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

describe('PlayerEngine unified MIX-01/02 explicit next', () => {
  it('mixes first immediately with an 8s fallback fade and MIX gains', () => {
    const { engine, factory } = createEngine();
    const A = makeTrack('A', { duration: 100 });
    const B = makeTrack('B', { duration: 100 });
    engine.playQueue([A, B], 0);
    const aDeck = factory.deckFor('A')!;
    const bDeck = factory.deckFor('B')!;
    bDeck.playCalls = 0;
    expect(engine.canMixNow()).toBe(true);
    expect(engine.next()).toBe(true);
    let snapshot = engine.getSnapshot();
    expect(snapshot.interaction.status).toBe('RUNNING');
    expect(snapshot.interaction.kind).toBe('MANUAL_MIX');
    expect(snapshot.interaction.isRunning).toBe(true);
    expect(snapshot.crossfade.active).toBe(true);
    expect(snapshot.crossfade.kind).toBe('manual');
    expect(snapshot.crossfade.curve).toBe('MIX');
    expect(snapshot.crossfade.fadeMs).toBe(8_000);
    expect(snapshot.crossfade.outgoingId).toBe('A');
    expect(snapshot.crossfade.incomingId).toBe('B');
    expect(bDeck.playCalls).toBe(1);
    expect(aDeck.gain).toBe(1);
    expect(bDeck.gain).toBe(0);
    vi.advanceTimersByTime(4_000);
    snapshot = engine.getSnapshot();
    expect(snapshot.crossfade.progress).toBeCloseTo(0.5, 3);
    expect(aDeck.gain).toBeCloseTo(0.85, 5);
    expect(bDeck.gain).toBeCloseTo(0.85, 5);
    vi.advanceTimersByTime(4_100);
    snapshot = engine.getSnapshot();
    expect(snapshot.currentTrack?.id).toBe('B');
    expect(snapshot.currentIndex).toBe(1);
    expect(snapshot.crossfade.active).toBe(false);
    expect(snapshot.interaction.status).toBe('IDLE');
    expect(aDeck.pauseCalls).toBeGreaterThan(0);
  });

  it('uses mixNextNow through the same mix-first path and caps the manual fade at 12s', () => {
    const { engine, factory } = createEngine();
    engine.setCrossfadeSeconds(60);
    engine.playQueue([makeTrack('A', { duration: 100 }), makeTrack('B', { duration: 100 })], 0);
    expect(engine.mixNextNow()).toBe(true);
    const snapshot = engine.getSnapshot();
    expect(snapshot.crossfade.active).toBe(true);
    expect(snapshot.crossfade.fadeMs).toBe(12_000);
    expect(snapshot.interaction.status).toBe('RUNNING');
    expect(factory.deckFor('B')?.playCalls).toBe(1);
  });

  it('clamps the manual fade to remaining duration', () => {
    const { engine, factory } = createEngine();
    engine.setCrossfadeSeconds(30);
    engine.playQueue([makeTrack('A', { duration: 100 }), makeTrack('B', { duration: 100 })], 0);
    factory.deckFor('A')!.currentTime = 97;
    expect(engine.next()).toBe(true);
    expect(engine.getSnapshot().crossfade.active).toBe(true);
    expect(engine.getSnapshot().crossfade.fadeMs).toBe(3_000);
  });

  it('waits up to 8s for the next deck and then starts the timed MIX blend', () => {
    const { engine, factory } = createEngine({ autoReady: false, autoPlaying: false });
    const A = makeTrack('A', { duration: 100 });
    const B = makeTrack('B', { duration: 100 });
    engine.playQueue([A, B], 0);
    expect(engine.next()).toBe(true);
    let snapshot = engine.getSnapshot();
    expect(snapshot.interaction.status).toBe('PENDING');
    expect(snapshot.interaction.isPending).toBe(true);
    expect(snapshot.interaction.deadlineMs).toBe(Date.now() + 8_000);
    expect(snapshot.crossfade.active).toBe(false);
    expect(snapshot.currentTrack?.id).toBe('A');
    const bDeck = factory.decks.find((deck) => deck.url === streamUrl('B'))!;
    vi.advanceTimersByTime(4_000);
    expect(engine.getSnapshot().interaction.status).toBe('PENDING');
    bDeck.canPlay();
    snapshot = engine.getSnapshot();
    expect(snapshot.interaction.status).toBe('RUNNING');
    expect(snapshot.crossfade.active).toBe(true);
    expect(snapshot.crossfade.kind).toBe('manual');
    expect(snapshot.crossfade.curve).toBe('MIX');
    expect(snapshot.crossfade.fadeMs).toBe(8_000);
    vi.advanceTimersByTime(8_100);
    expect(engine.getSnapshot().currentTrack?.id).toBe('B');
    expect(engine.getSnapshot().interaction.status).toBe('IDLE');
  });

  it('falls back to a normal hard next when the 8s wait times out', () => {
    const { engine, factory } = createEngine({ autoReady: false, autoPlaying: false });
    engine.playQueue([makeTrack('A', { duration: 100 }), makeTrack('B', { duration: 100 })], 0);
    expect(engine.next()).toBe(true);
    expect(engine.getSnapshot().interaction.status).toBe('PENDING');
    vi.advanceTimersByTime(7_999);
    expect(engine.getSnapshot().interaction.status).toBe('PENDING');
    vi.advanceTimersByTime(1);
    const snapshot = engine.getSnapshot();
    expect(snapshot.currentTrack?.id).toBe('B');
    expect(snapshot.crossfade.active).toBe(false);
    expect(snapshot.interaction.status).toBe('FAILED');
    expect(snapshot.interaction.reason).toBe('timeout');
    expect(factory.deckFor('B')?.playCalls).toBeGreaterThan(0);
  });

  it('falls back to hard next when the pending cue errors', () => {
    const { engine, factory } = createEngine({ autoReady: false, autoPlaying: false });
    engine.playQueue([makeTrack('A'), makeTrack('B')], 0);
    expect(engine.next()).toBe(true);
    const bDeck = factory.decks.find((deck) => deck.url === streamUrl('B'))!;
    bDeck.emitError();
    const snapshot = engine.getSnapshot();
    expect(snapshot.currentTrack?.id).toBe('B');
    expect(snapshot.interaction.status).toBe('FAILED');
    expect(snapshot.interaction.reason).toBe('error');
  });

  it('second tap during pending is a hard skip', () => {
    const { engine, factory } = createEngine({ autoReady: false, autoPlaying: false });
    engine.playQueue([makeTrack('A'), makeTrack('B')], 0);
    expect(engine.next()).toBe(true);
    expect(engine.getSnapshot().interaction.status).toBe('PENDING');
    expect(engine.next()).toBe(true);
    const snapshot = engine.getSnapshot();
    expect(snapshot.currentTrack?.id).toBe('B');
    expect(snapshot.interaction.status).toBe('IDLE');
    expect(snapshot.crossfade.active).toBe(false);
    expect(factory.deckFor('B')?.playCalls).toBeGreaterThan(0);
    vi.advanceTimersByTime(10_000);
    expect(engine.getSnapshot().currentTrack?.id).toBe('B');
  });

  it('second tap during an active fade finishes the handoff immediately', () => {
    const { engine } = createEngine();
    engine.playQueue([makeTrack('A'), makeTrack('B')], 0);
    engine.next();
    expect(engine.getSnapshot().crossfade.active).toBe(true);
    expect(engine.next()).toBe(true);
    const snapshot = engine.getSnapshot();
    expect(snapshot.currentTrack?.id).toBe('B');
    expect(snapshot.interaction.status).toBe('IDLE');
    expect(snapshot.crossfade.active).toBe(false);
  });

  it('pause cancels the pending wait without skipping', () => {
    const { engine, factory } = createEngine({ autoReady: false, autoPlaying: false });
    engine.playQueue([makeTrack('A'), makeTrack('B')], 0);
    engine.next();
    vi.advanceTimersByTime(2_000);
    engine.pause();
    let snapshot = engine.getSnapshot();
    expect(snapshot.currentTrack?.id).toBe('A');
    expect(snapshot.isPlaying).toBe(false);
    expect(snapshot.interaction.status).toBe('IDLE');
    const bLoads = factory.decks.reduce((sum, deck) => sum + deck.loadCalls, 0);
    vi.advanceTimersByTime(10_000);
    snapshot = engine.getSnapshot();
    expect(snapshot.currentTrack?.id).toBe('A');
    expect(snapshot.interaction.status).toBe('IDLE');
    expect(factory.decks.reduce((sum, deck) => sum + deck.loadCalls, 0)).toBe(bLoads);
  });

  it('seek cancels the pending wait and keeps the current track', () => {
    const { engine } = createEngine({ autoReady: false, autoPlaying: false });
    engine.playQueue([makeTrack('A', { duration: 100 }), makeTrack('B')], 0);
    engine.next();
    expect(engine.seek(12)).toBe(true);
    const snapshot = engine.getSnapshot();
    expect(snapshot.currentTrack?.id).toBe('A');
    expect(snapshot.position).toBe(12);
    expect(snapshot.interaction.status).toBe('IDLE');
    vi.advanceTimersByTime(10_000);
    expect(engine.getSnapshot().currentTrack?.id).toBe('A');
  });

  it('uses normal skip when repeat-one or no next exists', () => {
    const { engine } = createEngine();
    engine.playQueue([makeTrack('A'), makeTrack('B')], 0);
    engine.setRepeatMode('one');
    expect(engine.next()).toBe(true);
    expect(engine.getSnapshot().currentTrack?.id).toBe('B');
    expect(engine.getSnapshot().interaction.status).toBe('IDLE');
    expect(engine.getSnapshot().crossfade.active).toBe(false);

    const other = createEngine();
    other.engine.playQueue([makeTrack('Solo')], 0);
    expect(other.engine.next()).toBe(false);
    expect(other.engine.getSnapshot().currentTrack?.id).toBe('Solo');
  });
});

describe('PlayerEngine automatic crossfade', () => {
  it('does not crossfade when crossfadeSeconds is 0 and advances hard at ended', () => {
    const { engine, factory } = createEngine();
    engine.playQueue([makeTrack('A', { duration: 100 }), makeTrack('B', { duration: 100 })], 0);
    const aDeck = factory.deckFor('A')!;
    aDeck.currentTime = 95;
    vi.advanceTimersByTime(500);
    expect(engine.getSnapshot().crossfade.active).toBe(false);
    expect(engine.getSnapshot().currentTrack?.id).toBe('A');
    aDeck.currentTime = 100;
    aDeck.emitEnded();
    expect(engine.getSnapshot().currentTrack?.id).toBe('B');
    expect(engine.getSnapshot().interaction.status).toBe('IDLE');
  });

  it('starts an automatic EQUAL_POWER crossfade near the end', () => {
    const { engine, factory } = createEngine();
    engine.setCrossfadeSeconds(10);
    engine.playQueue([makeTrack('A', { duration: 100 }), makeTrack('B', { duration: 100 })], 0);
    const aDeck = factory.deckFor('A')!;
    const bDeck = factory.deckFor('B')!;
    aDeck.currentTime = 93;
    vi.advanceTimersByTime(50);
    let snapshot = engine.getSnapshot();
    expect(snapshot.crossfade.active).toBe(true);
    expect(snapshot.crossfade.kind).toBe('auto');
    expect(snapshot.crossfade.curve).toBe('EQUAL_POWER');
    expect(snapshot.crossfade.fadeMs).toBe(7_000);
    expect(snapshot.crossfade.progress).toBe(0);
    vi.advanceTimersByTime(3_500);
    snapshot = engine.getSnapshot();
    expect(snapshot.crossfade.progress).toBeCloseTo(0.5, 2);
    expect(aDeck.gain).toBeCloseTo(0.70710677, 4);
    expect(bDeck.gain).toBeCloseTo(0.70710677, 4);
    vi.advanceTimersByTime(3_700);
    snapshot = engine.getSnapshot();
    expect(snapshot.currentTrack?.id).toBe('B');
    expect(snapshot.crossfade.active).toBe(false);
  });

  it('uses MIX curve for automatic crossfade when queue mixEnabled is true', () => {
    const { engine, factory } = createEngine();
    engine.playQueue([makeTrack('A', { duration: 100 }), makeTrack('B', { duration: 100 })], 0, {
      mixEnabled: true,
    });
    engine.setCrossfadeSeconds(10);
    const aDeck = factory.deckFor('A')!;
    const bDeck = factory.deckFor('B')!;
    aDeck.currentTime = 93;
    vi.advanceTimersByTime(50);
    expect(engine.getSnapshot().crossfade.curve).toBe('MIX');
    vi.advanceTimersByTime(3_500);
    expect(aDeck.gain).toBeCloseTo(0.85, 5);
    expect(bDeck.gain).toBeCloseTo(0.85, 5);
    vi.advanceTimersByTime(3_700);
    expect(engine.getSnapshot().currentTrack?.id).toBe('B');
  });

  it('never crossfades on repeat-one', () => {
    const { engine, factory } = createEngine();
    engine.setCrossfadeSeconds(10);
    engine.playQueue([makeTrack('A', { duration: 100 }), makeTrack('B', { duration: 100 })], 0);
    engine.setRepeatMode('one');
    const aDeck = factory.deckFor('A')!;
    aDeck.currentTime = 95;
    vi.advanceTimersByTime(1_000);
    expect(engine.getSnapshot().crossfade.active).toBe(false);
    expect(engine.getSnapshot().currentTrack?.id).toBe('A');
    aDeck.currentTime = 100;
    aDeck.emitEnded();
    expect(engine.getSnapshot().currentTrack?.id).toBe('A');
    expect(engine.getSnapshot().isPlaying).toBe(true);
  });

  it('uses elapsed wall time so background timer gaps still complete the handoff', () => {
    const { engine, factory } = createEngine({ tickMs: 1_000 });
    engine.setCrossfadeSeconds(10);
    engine.playQueue([makeTrack('A', { duration: 100 }), makeTrack('B', { duration: 100 })], 0);
    const aDeck = factory.deckFor('A')!;
    aDeck.currentTime = 93;
    vi.advanceTimersByTime(1_000);
    expect(engine.getSnapshot().crossfade.active).toBe(true);
    expect(engine.getSnapshot().crossfade.fadeMs).toBe(7_000);
    vi.setSystemTime(Date.now() + 20_000);
    vi.advanceTimersByTime(1_000);
    expect(engine.getSnapshot().currentTrack?.id).toBe('B');
    expect(engine.getSnapshot().crossfade.active).toBe(false);
  });
});

describe('PlayerEngine MIX-04 queue blend', () => {
  it('atomically replaces the queue and blends current into the new first track', () => {
    const { engine, factory } = createEngine();
    const A = makeTrack('A', { duration: 100 });
    const B = makeTrack('B', { duration: 100 });
    const C = makeTrack('C', { duration: 100 });
    engine.playQueue([A], 0);
    const aDeck = factory.deckFor('A')!;
    expect(engine.playQueue([B, C], 0, { mixEnabled: true, blendFromCurrent: true })).toBe(true);
    let snapshot = engine.getSnapshot();
    expect(snapshot.queue.map((track) => track.id)).toEqual(['B', 'C']);
    expect(snapshot.interaction.status).toBe('RUNNING');
    expect(snapshot.interaction.kind).toBe('QUEUE_BLEND');
    expect(snapshot.crossfade.active).toBe(true);
    expect(snapshot.crossfade.kind).toBe('blend');
    expect(snapshot.crossfade.curve).toBe('MIX');
    expect(snapshot.crossfade.outgoingId).toBe('A');
    expect(snapshot.crossfade.incomingId).toBe('B');
    expect(snapshot.crossfade.fadeMs).toBe(8_000);
    expect(snapshot.currentTrack?.id).toBe('A');
    const bDeck = factory.deckFor('B')!;
    vi.advanceTimersByTime(4_000);
    expect(aDeck.gain).toBeCloseTo(0.85, 5);
    expect(bDeck.gain).toBeCloseTo(0.85, 5);
    vi.advanceTimersByTime(4_100);
    snapshot = engine.getSnapshot();
    expect(snapshot.currentTrack?.id).toBe('B');
    expect(snapshot.currentIndex).toBe(0);
    expect(snapshot.queue.map((track) => track.id)).toEqual(['B', 'C']);
    expect(snapshot.interaction.status).toBe('IDLE');
    expect(snapshot.crossfade.active).toBe(false);
    expect(snapshot.isPlaying).toBe(true);
  });

  it('waits for the incoming deck then starts the blend, or falls back hard at timeout', () => {
    const { engine, factory } = createEngine({ autoReady: false, autoPlaying: false });
    const A = makeTrack('A', { duration: 100 });
    const B = makeTrack('B', { duration: 100 });
    const C = makeTrack('C', { duration: 100 });
    engine.playQueue([A], 0);
    engine.playQueue([B, C], 0, { mixEnabled: true, blendFromCurrent: true });
    let snapshot = engine.getSnapshot();
    expect(snapshot.queue.map((track) => track.id)).toEqual(['B', 'C']);
    expect(snapshot.interaction.status).toBe('PENDING');
    expect(snapshot.interaction.kind).toBe('QUEUE_BLEND');
    const bDeck = factory.decks.find((deck) => deck.url === streamUrl('B'))!;
    bDeck.canPlay();
    snapshot = engine.getSnapshot();
    expect(snapshot.interaction.status).toBe('RUNNING');
    expect(snapshot.crossfade.active).toBe(true);
    expect(snapshot.crossfade.kind).toBe('blend');

    const second = createEngine({ autoReady: false, autoPlaying: false });
    second.engine.playQueue([A], 0);
    second.engine.playQueue([B, C], 0, { mixEnabled: true, blendFromCurrent: true });
    expect(second.engine.getSnapshot().interaction.status).toBe('PENDING');
    vi.advanceTimersByTime(750);
    snapshot = second.engine.getSnapshot();
    expect(snapshot.currentTrack?.id).toBe('B');
    expect(snapshot.queue.map((track) => track.id)).toEqual(['B', 'C']);
    expect(snapshot.interaction.status).toBe('FAILED');
    expect(snapshot.interaction.reason).toBe('timeout');
    expect(snapshot.crossfade.active).toBe(false);
  });

  it('handles same-track, outgoing-in-queue, and non-playing fallbacks as hard starts', () => {
    const { engine } = createEngine();
    const A = makeTrack('A');
    const B = makeTrack('B');
    const C = makeTrack('C');
    engine.playQueue([A], 0);
    expect(engine.playQueue([A, B], 0, { mixEnabled: true, blendFromCurrent: true })).toBe(true);
    let snapshot = engine.getSnapshot();
    expect(snapshot.queue.map((track) => track.id)).toEqual(['A', 'B']);
    expect(snapshot.currentTrack?.id).toBe('A');
    expect(snapshot.crossfade.active).toBe(false);
    expect(snapshot.interaction.status).toBe('IDLE');

    engine.playQueue([B, A], 0, { mixEnabled: true, blendFromCurrent: true });
    snapshot = engine.getSnapshot();
    expect(snapshot.queue.map((track) => track.id)).toEqual(['B', 'A']);
    expect(snapshot.currentTrack?.id).toBe('B');
    expect(snapshot.crossfade.active).toBe(false);

    engine.pause();
    engine.playQueue([C, B], 0, { mixEnabled: true, blendFromCurrent: true });
    snapshot = engine.getSnapshot();
    expect(snapshot.queue.map((track) => track.id)).toEqual(['C', 'B']);
    expect(snapshot.currentTrack?.id).toBe('C');
    expect(snapshot.isPlaying).toBe(true);
    expect(snapshot.crossfade.active).toBe(false);
  });

  it('cancels an active queue blend cleanly when removing upcoming or current tracks', () => {
    const first = createEngine();
    const A = makeTrack('A', { duration: 100 });
    const B = makeTrack('B', { duration: 100 });
    const C = makeTrack('C', { duration: 100 });
    first.engine.playQueue([A], 0);
    expect(
      first.engine.playQueue([B, C], 0, { mixEnabled: true, blendFromCurrent: true }),
    ).toBe(true);
    expect(first.engine.getSnapshot().crossfade.kind).toBe('blend');
    expect(first.engine.removeFromQueue(1)).toBe(true);
    let snapshot = first.engine.getSnapshot();
    expect(snapshot.queue.map((track) => track.id)).toEqual(['B']);
    expect(snapshot.currentTrack?.id).toBe('B');
    expect(snapshot.currentIndex).toBe(0);
    expect(snapshot.isPlaying).toBe(true);
    expect(snapshot.crossfade.active).toBe(false);
    expect(snapshot.interaction.status).toBe('IDLE');
    expect(snapshot.cue.status).toBe('UNAVAILABLE');
    expect(first.factory.deckFor('B')?.gain).toBe(1);

    const second = createEngine();
    second.engine.playQueue([A], 0);
    second.engine.playQueue([B, C], 0, { mixEnabled: true, blendFromCurrent: true });
    expect(second.engine.removeTracks(['B'])).toBe(true);
    snapshot = second.engine.getSnapshot();
    expect(snapshot.queue.map((track) => track.id)).toEqual(['C']);
    expect(snapshot.currentTrack?.id).toBe('C');
    expect(snapshot.isPlaying).toBe(true);
    expect(snapshot.crossfade.active).toBe(false);
    expect(snapshot.interaction.status).toBe('IDLE');
    expect(second.factory.deckFor('C')?.playCalls).toBeGreaterThan(0);
  });

  it('cancels a pending queue blend when removing the pending incoming track', () => {
    const { engine, factory } = createEngine({ autoReady: false, autoPlaying: false });
    const A = makeTrack('A', { duration: 100 });
    const B = makeTrack('B', { duration: 100 });
    const C = makeTrack('C', { duration: 100 });
    engine.playQueue([A], 0);
    engine.playQueue([B, C], 0, { mixEnabled: true, blendFromCurrent: true });
    expect(engine.getSnapshot().interaction.status).toBe('PENDING');
    expect(engine.getSnapshot().interaction.kind).toBe('QUEUE_BLEND');
    expect(engine.removeTracks(['B'])).toBe(true);
    const snapshot = engine.getSnapshot();
    expect(snapshot.queue.map((track) => track.id)).toEqual(['C']);
    expect(snapshot.currentTrack?.id).toBe('C');
    expect(snapshot.interaction.status).toBe('IDLE');
    expect(snapshot.crossfade.active).toBe(false);
    expect(factory.decks.some((deck) => deck.url === streamUrl('C'))).toBe(true);
    vi.advanceTimersByTime(2_000);
    expect(engine.getSnapshot().currentTrack?.id).toBe('C');
  });

  it('falls back to a hard start when blending is requested without mixEnabled', () => {
    const { engine } = createEngine();
    const A = makeTrack('A');
    const B = makeTrack('B');
    engine.playQueue([A], 0);
    engine.playQueue([B], 0, { blendFromCurrent: true });
    const snapshot = engine.getSnapshot();
    expect(snapshot.currentTrack?.id).toBe('B');
    expect(snapshot.queue.map((track) => track.id)).toEqual(['B']);
    expect(snapshot.crossfade.active).toBe(false);
  });
});

describe('PlayerEngine Media Session', () => {
  function mediaSessionMock() {
    const handlers = new Map<string, ((details?: any) => void) | null>();
    const positionStates: Array<Record<string, unknown> | undefined> = [];
    const session = {
      metadata: null as unknown,
      playbackState: 'none',
      setActionHandler: vi.fn((action: string, handler: ((details?: any) => void) | null) => {
        handlers.set(action, handler);
      }),
      setPositionState: vi.fn((state?: Record<string, unknown>) => {
        positionStates.push(state);
      }),
    };
    return { session, handlers, positionStates };
  }

  it('publishes metadata, position state, handlers, and cleans up', () => {
    const mock = mediaSessionMock();
    const { engine, factory } = createEngine({ mediaSession: mock.session });
    const A = makeTrack('A', {
      title: 'Alpha',
      artist: 'Artist A',
      album: 'Album A',
      artworkUrl: 'https://cdn.example/a.jpg',
      duration: 100,
    });
    const B = makeTrack('B', {
      title: 'Beta',
      artist: 'Artist B',
      album: 'Album B',
      artworkUrl: '/api/art/b',
      duration: 100,
    });
    engine.playQueue([A, B], 0);
    expect(mock.handlers.get('play')).toBeTypeOf('function');
    expect(mock.handlers.get('pause')).toBeTypeOf('function');
    expect(mock.handlers.get('nexttrack')).toBeTypeOf('function');
    expect(mock.handlers.get('previoustrack')).toBeTypeOf('function');
    expect(mock.handlers.get('seekto')).toBeTypeOf('function');
    expect(mock.handlers.get('seekforward')).toBeTypeOf('function');
    expect(mock.handlers.get('seekbackward')).toBeTypeOf('function');
    const metadata = mock.session.metadata as {
      title?: string;
      artist?: string;
      album?: string;
      artwork?: Array<{ src: string }>;
    };
    expect(metadata.title).toBe('Alpha');
    expect(metadata.artist).toBe('Artist A');
    expect(metadata.album).toBe('Album A');
    expect(metadata.artwork?.[0]?.src).toBe('https://cdn.example/a.jpg');
    expect(mock.session.playbackState).toBe('playing');
    const lastPosition = mock.positionStates[mock.positionStates.length - 1];
    expect(lastPosition).toMatchObject({ duration: 100, playbackRate: 1, position: 0 });

    mock.handlers.get('pause')?.();
    expect(engine.getSnapshot().isPlaying).toBe(false);
    expect(mock.session.playbackState).toBe('paused');
    mock.handlers.get('play')?.();
    expect(engine.getSnapshot().isPlaying).toBe(true);
    expect(mock.session.playbackState).toBe('playing');
    mock.handlers.get('seekto')?.({ seekTime: 25 });
    expect(engine.getSnapshot().position).toBe(25);
    mock.handlers.get('seekforward')?.({ seekOffset: 5 });
    expect(engine.getSnapshot().position).toBe(30);
    mock.handlers.get('seekbackward')?.({ seekOffset: 10 });
    expect(engine.getSnapshot().position).toBe(20);

    mock.handlers.get('nexttrack')?.();
    expect(engine.getSnapshot().crossfade.active).toBe(true);
    mock.handlers.get('nexttrack')?.();
    expect(engine.getSnapshot().currentTrack?.id).toBe('B');
    const metadataB = mock.session.metadata as {
      title?: string;
      artwork?: Array<{ src: string }>;
    };
    expect(metadataB.title).toBe('Beta');
    expect(metadataB.artwork?.[0]?.src).toBe(`${window.location.origin}/api/art/b`);
    mock.handlers.get('previoustrack')?.();
    expect(engine.getSnapshot().currentTrack?.id).toBe('A');
    expect(factory.deckFor('A')?.playCalls).toBeGreaterThan(0);

    engine.destroy();
    for (const handler of mock.handlers.values()) {
      expect(handler).toBeNull();
    }
    expect(mock.session.metadata).toBeNull();
    expect(mock.session.playbackState).toBe('none');
    expect(mock.positionStates[mock.positionStates.length - 1]).toBeUndefined();
  });

  it('works safely when Media Session is unsupported', () => {
    const { engine } = createEngine({ mediaSession: null });
    expect(() => {
      engine.playQueue([makeTrack('A'), makeTrack('B')], 0);
      engine.next();
      engine.pause();
      engine.play();
      engine.seek(5);
      engine.destroy();
    }).not.toThrow();
  });
});
