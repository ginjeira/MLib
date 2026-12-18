import type { Track } from '../../api/types';
import type { AudioDeck, DeckEventType, DeckEventListener, DeckFactory } from '../decks';

export class FakeDeck implements AudioDeck {
  currentTime = 0;
  duration = 0;
  readyState = 0;
  url: string | null = null;
  loadCalls = 0;
  playCalls = 0;
  pauseCalls = 0;
  seeks: number[] = [];
  gain = 1;
  gains: number[] = [];
  destroyed = false;
  paused = false;
  autoReady: boolean;
  autoPlaying = true;
  playError: unknown = null;
  private listeners = new Map<DeckEventType, Set<DeckEventListener>>();

  constructor(autoReady = true, autoPlaying = true) {
    this.autoReady = autoReady;
    this.autoPlaying = autoPlaying;
  }

  load(url: string): void {
    this.loadCalls += 1;
    this.url = url;
    this.currentTime = 0;
    this.readyState = 0;
    this.paused = false;
    if (this.autoReady) {
      this.readyState = 4;
      this.emit('canplay');
    }
  }

  play(): Promise<void> | void {
    this.playCalls += 1;
    this.paused = false;
    if (this.playError !== null) {
      const error = this.playError;
      this.playError = null;
      return Promise.reject(error);
    }
    if (this.autoPlaying) this.emit('playing');
    return Promise.resolve();
  }

  pause(): void {
    this.pauseCalls += 1;
    this.paused = true;
  }

  seek(seconds: number): void {
    this.seeks.push(seconds);
    this.currentTime = seconds;
  }

  setGain(gain: number): void {
    this.gain = gain;
    this.gains.push(gain);
  }

  addEventListener(type: DeckEventType, listener: DeckEventListener): void {
    let set = this.listeners.get(type);
    if (!set) {
      set = new Set();
      this.listeners.set(type, set);
    }
    set.add(listener);
  }

  removeEventListener(type: DeckEventType, listener: DeckEventListener): void {
    const set = this.listeners.get(type);
    if (!set) return;
    set.delete(listener);
    if (set.size === 0) this.listeners.delete(type);
  }

  listenerCount(type?: DeckEventType): number {
    if (type) return this.listeners.get(type)?.size ?? 0;
    let total = 0;
    for (const set of this.listeners.values()) total += set.size;
    return total;
  }

  emit(type: DeckEventType, event?: unknown): void {
    const set = this.listeners.get(type);
    if (!set) return;
    for (const listener of Array.from(set)) listener(event);
  }

  canPlay(): void {
    this.readyState = 4;
    this.emit('canplay');
  }

  emitWaiting(): void {
    this.emit('waiting');
  }

  emitEnded(): void {
    this.emit('ended');
  }

  emitError(): void {
    this.emit('error');
  }

  emitMetadata(duration: number): void {
    this.duration = duration;
    this.emit('loadedmetadata');
  }

  destroy(): void {
    this.destroyed = true;
    this.listeners.clear();
  }
}

export class FakeDeckFactory implements DeckFactory {
  decks: FakeDeck[] = [];
  autoReady: boolean;
  autoPlaying: boolean;
  disposed = false;

  constructor(autoReady = true, autoPlaying = true) {
    this.autoReady = autoReady;
    this.autoPlaying = autoPlaying;
  }

  createDeck(_slot?: number): AudioDeck {
    const deck = new FakeDeck(this.autoReady, this.autoPlaying);
    this.decks.push(deck);
    return deck;
  }

  dispose(): void {
    this.disposed = true;
  }

  deckFor(trackId: string): FakeDeck | undefined {
    const url = `/api/stream/${encodeURIComponent(trackId)}`;
    return this.decks.find((deck) => deck.url === url);
  }
}

export function makeTrack(
  id: string,
  overrides: Partial<Track> = {},
): Track {
  return {
    id,
    title: overrides.title ?? `Title ${id}`,
    artist: overrides.artist ?? `Artist ${id}`,
    album: overrides.album ?? `Album ${id}`,
    duration: overrides.duration ?? 100,
    size: overrides.size ?? 1_000,
    source: overrides.source ?? 'telegram',
    sourceId: overrides.sourceId ?? null,
    liked: overrides.liked ?? false,
    local: overrides.local ?? false,
    offline: overrides.offline ?? false,
    available: overrides.available ?? true,
    year: overrides.year ?? '2026',
    genre: overrides.genre ?? 'Pop',
    artworkUrl: overrides.artworkUrl ?? null,
  };
}

export class MemoryStorage {
  readonly data = new Map<string, string>();

  getItem(key: string): string | null {
    return this.data.get(key) ?? null;
  }

  setItem(key: string, value: string): void {
    this.data.set(key, value);
  }
}
