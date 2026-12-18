export type DeckEventType =
  | 'canplay'
  | 'playing'
  | 'waiting'
  | 'ended'
  | 'error'
  | 'loadedmetadata'
  | 'pause';

export type DeckEventListener = (event?: unknown) => void;

export interface AudioDeck {
  load(url: string): void;
  play(): Promise<void> | void;
  pause(): void;
  seek(seconds: number): void;
  setGain(gain: number): void;
  readonly currentTime: number;
  readonly duration: number;
  readonly readyState: number;
  addEventListener(type: DeckEventType, listener: DeckEventListener): void;
  removeEventListener(type: DeckEventType, listener: DeckEventListener): void;
  destroy(): void;
}

export interface DeckFactory {
  createDeck(slot?: number): AudioDeck;
  dispose?(): void;
  setMasterGain?(gain: number): void;
}

export function streamUrl(trackId: string): string {
  return `/api/stream/${encodeURIComponent(trackId)}`;
}

function clampGain(value: number): number {
  if (!Number.isFinite(value)) return 0;
  return value < 0 ? 0 : value > 1 ? 1 : value;
}

type AudioContextCtor = new () => AudioContext;

function audioContextCtor(): AudioContextCtor | null {
  const scope = globalThis as unknown as {
    AudioContext?: AudioContextCtor;
    webkitAudioContext?: AudioContextCtor;
  };
  const ctor = scope.AudioContext ?? scope.webkitAudioContext;
  return typeof ctor === 'function' ? ctor : null;
}

class BrowserDeck implements AudioDeck {
  private readonly audio: HTMLAudioElement;
  private readonly listeners = new Map<DeckEventType, Set<DeckEventListener>>();
  private readonly factory: BrowserDeckFactory;
  private sourceNode: MediaElementAudioSourceNode | null = null;
  private gainNode: GainNode | null = null;
  private connected = false;
  private graphAttempted = false;
  private targetGain = 1;
  private destroyed = false;
  private readonly boundEvents = new Map<DeckEventType, EventListener>();

  constructor(factory: BrowserDeckFactory) {
    this.factory = factory;
    this.audio = BrowserDeck.createElement('audio');
    this.audio.preload = 'auto';
    BrowserDeck.mediaElements.add(this.audio);
    const events: DeckEventType[] = [
      'canplay',
      'playing',
      'waiting',
      'ended',
      'error',
      'loadedmetadata',
      'pause',
    ];
    for (const type of events) {
      const bound = (event: Event) => {
        this.emit(type, event);
      };
      this.boundEvents.set(type, bound);
      this.audio.addEventListener(type, bound);
    }
    this.applyElementVolume();
  }

  private static createElement(tag: 'audio'): HTMLAudioElement {
    if (typeof document !== 'undefined' && typeof document.createElement === 'function') {
      return document.createElement(tag);
    }
    const Ctor = (globalThis as unknown as { Audio?: new () => HTMLAudioElement }).Audio;
    if (typeof Ctor === 'function') return new Ctor();
    throw new Error('audio_unavailable');
  }

  private static mediaElements = new WeakSet<HTMLAudioElement>();

  private emit(type: DeckEventType, event?: unknown): void {
    const set = this.listeners.get(type);
    if (!set || set.size === 0) return;
    for (const listener of Array.from(set)) {
      try {
        listener(event);
      } catch {
        // listener failures must never break deck events
      }
    }
  }

  private applyElementVolume(): void {
    if (this.connected) {
      this.audio.volume = 1;
      return;
    }
    this.audio.volume = clampGain(this.targetGain * this.factory.getMasterGain());
  }

  ensureGraph(): AudioContext | null {
    if (this.destroyed) return null;
    const context = this.factory.ensureContext();
    if (!context) return null;
    if (this.connected) {
      this.applyGainNode();
      return context;
    }
    if (this.graphAttempted && !this.gainNode) return null;
    this.graphAttempted = true;
    try {
      if (!this.sourceNode) {
        this.sourceNode = context.createMediaElementSource(this.audio);
      }
      if (!this.gainNode) {
        this.gainNode = context.createGain();
      }
      this.sourceNode.connect(this.gainNode);
      this.gainNode.connect(this.factory.getMasterNode());
      this.gainNode.gain.value = this.targetGain;
      this.connected = true;
      this.audio.volume = 1;
      return context;
    } catch {
      this.graphAttempted = false;
      this.connected = false;
      this.applyElementVolume();
      return null;
    }
  }

  private applyGainNode(): void {
    if (this.gainNode) this.gainNode.gain.value = this.targetGain;
  }

  refreshMasterVolume(): void {
    if (!this.connected) this.applyElementVolume();
  }

  load(url: string): void {
    if (this.destroyed) return;
    this.audio.src = url;
    try {
      if (typeof this.audio.load === 'function') this.audio.load();
    } catch {
      // ignore load errors; media element error event reports failure
    }
  }

  play(): Promise<void> | void {
    if (this.destroyed) return Promise.reject(new Error('deck_destroyed'));
    const context = this.ensureGraph();
    if (context) {
      try {
        if (context.state === 'suspended' && typeof context.resume === 'function') {
          const resumed = context.resume();
          if (resumed && typeof resumed.catch === 'function') resumed.catch(() => undefined);
        }
      } catch {
        // ignore resume failures; media element playback may still work
      }
    }
    try {
      const result = this.audio.play();
      if (result && typeof result.then === 'function') {
        return result.then(() => undefined);
      }
      return undefined;
    } catch (error) {
      return Promise.reject(error);
    }
  }

  pause(): void {
    if (this.destroyed) return;
    try {
      this.audio.pause();
    } catch {
      // ignore pause errors
    }
  }

  seek(seconds: number): void {
    if (this.destroyed) return;
    const safe = Number.isFinite(seconds) && seconds > 0 ? seconds : 0;
    try {
      this.audio.currentTime = safe;
    } catch {
      // ignore unseekable stream states
    }
  }

  setGain(gain: number): void {
    if (this.destroyed) return;
    this.targetGain = clampGain(gain);
    if (this.connected) {
      this.applyGainNode();
    } else {
      this.applyElementVolume();
    }
  }

  get currentTime(): number {
    const value = this.audio.currentTime;
    return Number.isFinite(value) ? value : 0;
  }

  get duration(): number {
    const value = this.audio.duration;
    return Number.isFinite(value) ? value : 0;
  }

  get readyState(): number {
    return this.audio.readyState;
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

  destroy(): void {
    if (this.destroyed) return;
    this.destroyed = true;
    this.pause();
    for (const [type, bound] of this.boundEvents) {
      this.audio.removeEventListener(type, bound);
    }
    this.boundEvents.clear();
    this.listeners.clear();
    try {
      this.audio.removeAttribute('src');
      if (typeof this.audio.load === 'function') this.audio.load();
    } catch {
      // ignore teardown errors
    }
    try {
      this.sourceNode?.disconnect();
      this.gainNode?.disconnect();
    } catch {
      // ignore graph teardown errors
    }
    this.sourceNode = null;
    this.gainNode = null;
    this.connected = false;
    BrowserDeck.mediaElements.delete(this.audio);
    this.factory.forgetDeck(this);
  }
}

export class BrowserDeckFactory implements DeckFactory {
  private context: AudioContext | null = null;
  private masterNode: GainNode | null = null;
  private masterGain = 1;
  private readonly decks = new Set<BrowserDeck>();
  private contextFailed = false;

  createDeck(): AudioDeck {
    const deck = new BrowserDeck(this);
    this.decks.add(deck);
    return deck;
  }

  getMasterGain(): number {
    return this.masterGain;
  }

  getMasterNode(): GainNode {
    if (!this.masterNode) throw new Error('audio_master_unavailable');
    return this.masterNode;
  }

  get audioContext(): AudioContext | null {
    return this.context;
  }

  setMasterGain(gain: number): void {
    this.masterGain = clampGain(gain);
    if (this.masterNode) {
      this.masterNode.gain.value = this.masterGain;
    }
    for (const deck of this.decks) deck.refreshMasterVolume();
  }

  ensureContext(): AudioContext | null {
    if (this.context) return this.context;
    if (this.contextFailed) return null;
    const Ctor = audioContextCtor();
    if (!Ctor) {
      this.contextFailed = true;
      return null;
    }
    try {
      const context = new Ctor();
      const master = context.createGain();
      master.gain.value = this.masterGain;
      master.connect(context.destination);
      this.context = context;
      this.masterNode = master;
      return context;
    } catch {
      this.contextFailed = true;
      return null;
    }
  }

  forgetDeck(deck: BrowserDeck): void {
    this.decks.delete(deck);
  }

  dispose(): void {
    for (const deck of Array.from(this.decks)) {
      deck.destroy();
    }
    this.decks.clear();
    try {
      this.masterNode?.disconnect();
      if (this.context && typeof this.context.close === 'function') {
        const closing = this.context.close();
        if (closing && typeof closing.catch === 'function') closing.catch(() => undefined);
      }
    } catch {
      // ignore context close errors
    }
    this.masterNode = null;
    this.context = null;
  }
}
