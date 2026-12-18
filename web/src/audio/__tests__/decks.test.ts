import { describe, expect, it, vi } from 'vitest';
import { BrowserDeckFactory, streamUrl } from '../decks';

describe('decks', () => {
  it('builds cookie-authenticated stream URLs with encoded track ids', () => {
    expect(streamUrl('abc')).toBe('/api/stream/abc');
    expect(streamUrl('a b/c?d')).toBe('/api/stream/a%20b%2Fc%3Fd');
    expect(streamUrl('abc')).not.toContain('token');
  });

  it('creates browser decks without an AudioContext and tears down cleanly', () => {
    const pause = vi.spyOn(window.HTMLMediaElement.prototype, 'pause').mockImplementation(() => undefined);
    const load = vi.spyOn(window.HTMLMediaElement.prototype, 'load').mockImplementation(() => undefined);
    const factory = new BrowserDeckFactory();
    const deck = factory.createDeck();
    expect(factory.audioContext).toBeNull();
    deck.setGain(0.5);
    deck.seek(0);
    deck.pause();
    expect(() => factory.setMasterGain(0.4)).not.toThrow();
    factory.dispose();
    expect(() => deck.destroy()).not.toThrow();
    expect(() => factory.dispose()).not.toThrow();
    expect(pause).toHaveBeenCalled();
    expect(load).toHaveBeenCalled();
  });
});
