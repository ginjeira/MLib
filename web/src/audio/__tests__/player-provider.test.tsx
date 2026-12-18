import { StrictMode } from 'react';
import { act, fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { describe, expect, it, vi } from 'vitest';
import { AuthProvider } from '../../auth/AuthProvider';
import { defaultSession } from '../../test/testUtils';
import { createPlayerEngine, type PlayerEngine } from '../engine';
import { PlayerProvider, usePlayer } from '../PlayerProvider';
import { FakeDeckFactory, MemoryStorage, makeTrack } from './fakeDecks';

function Probe() {
  const { engine, snapshot } = usePlayer();
  return (
    <div data-testid="probe">
      {engine ? 'ready' : 'none'}:{snapshot.playbackState}
    </div>
  );
}

function QueueProbe() {
  const { snapshot, actions } = usePlayer();
  return (
    <div>
      <span data-testid="queue">{snapshot.queue.map((track) => track.id).join(',')}</span>
      <button type="button" onClick={() => actions.removeTracks(['B'])}>
        remove B
      </button>
    </div>
  );
}

function makeEngine(profileId: string | null): PlayerEngine {
  return createPlayerEngine({
    profileId,
    deckFactory: new FakeDeckFactory(),
    storage: new MemoryStorage(),
    mediaSession: null,
    tickMs: 60_000,
  });
}

describe('PlayerProvider lifecycle', () => {
  it('creates the engine with the authenticated profile id and destroys on unmount', () => {
    const engines: PlayerEngine[] = [];
    const destroySpies: Array<ReturnType<typeof vi.spyOn>> = [];
    const factory = vi.fn((profileId: string | null) => {
      const engine = makeEngine(profileId);
      engines.push(engine);
      destroySpies.push(vi.spyOn(engine, 'destroy'));
      return engine;
    });

    const { unmount } = render(
      <MemoryRouter>
        <AuthProvider initialSession={defaultSession}>
          <PlayerProvider engineFactory={factory}>
            <Probe />
          </PlayerProvider>
        </AuthProvider>
      </MemoryRouter>,
    );

    expect(factory).toHaveBeenCalledWith('profile-1');
    expect(screen.getByTestId('probe')).toHaveTextContent('ready:idle');
    expect(destroySpies[0]).not.toHaveBeenCalled();

    unmount();
    expect(destroySpies[0]).toHaveBeenCalledTimes(1);
  });

  it('is StrictMode-safe and leaves only the final engine alive', () => {
    const engines: PlayerEngine[] = [];
    const destroySpies: Array<ReturnType<typeof vi.spyOn>> = [];
    const factory = vi.fn((profileId: string | null) => {
      const engine = makeEngine(profileId);
      engines.push(engine);
      destroySpies.push(vi.spyOn(engine, 'destroy'));
      return engine;
    });

    const { unmount } = render(
      <StrictMode>
        <MemoryRouter>
          <AuthProvider initialSession={defaultSession}>
            <PlayerProvider engineFactory={factory}>
              <Probe />
            </PlayerProvider>
          </AuthProvider>
        </MemoryRouter>
      </StrictMode>,
    );

    expect(engines.length).toBeGreaterThanOrEqual(2);
    expect(screen.getByTestId('probe')).toHaveTextContent('ready:idle');
    for (const spy of destroySpies.slice(0, -1)) {
      expect(spy).toHaveBeenCalled();
    }
    expect(destroySpies[destroySpies.length - 1]).not.toHaveBeenCalled();

    unmount();
    expect(destroySpies[destroySpies.length - 1]).toHaveBeenCalled();
  });

  it('exposes removeTracks through provider actions', () => {
    const engine = makeEngine('profile-1');
    engine.playQueue([makeTrack('A'), makeTrack('B'), makeTrack('C')], 0);
    render(
      <MemoryRouter>
        <AuthProvider initialSession={defaultSession}>
          <PlayerProvider engine={engine}>
            <QueueProbe />
          </PlayerProvider>
        </AuthProvider>
      </MemoryRouter>,
    );
    expect(screen.getByTestId('queue')).toHaveTextContent('A,B,C');
    fireEvent.click(screen.getByRole('button', { name: 'remove B' }));
    expect(screen.getByTestId('queue')).toHaveTextContent('A,C');
    expect(engine.getSnapshot().queue.map((track) => track.id)).toEqual(['A', 'C']);
    expect(engine.getSnapshot().currentTrack?.id).toBe('A');
  });

  it('accepts an injected engine and destroys it on logout event', () => {
    const engine = makeEngine('profile-1');
    const destroySpy = vi.spyOn(engine, 'destroy');
    const { unmount } = render(
      <MemoryRouter>
        <AuthProvider initialSession={defaultSession}>
          <PlayerProvider engine={engine}>
            <Probe />
          </PlayerProvider>
        </AuthProvider>
      </MemoryRouter>,
    );

    expect(screen.getByTestId('probe')).toHaveTextContent('ready:idle');
    act(() => {
      window.dispatchEvent(new Event('mlib:logout'));
    });
    expect(destroySpy).toHaveBeenCalledTimes(1);
    expect(screen.getByTestId('probe')).toHaveTextContent('none:idle');

    unmount();
    expect(destroySpy).toHaveBeenCalledTimes(1);
  });
});
