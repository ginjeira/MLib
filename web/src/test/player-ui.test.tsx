import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import { describe, expect, it, vi } from 'vitest';
import type { Playlist, Track } from '../api/types';
import { createPlayerEngine, type MediaSessionLike, type PlayerEngine } from '../audio/engine';
import type { AudioDeck, DeckFactory } from '../audio/decks';
import { MiniPlayer } from '../audio/MiniPlayer';
import { PlayerProvider } from '../audio/PlayerProvider';
import { FakeDeck, FakeDeckFactory, MemoryStorage, makeTrack } from '../audio/__tests__/fakeDecks';
import { TrackList } from '../components/library/TrackList';
import { I18nProvider } from '../i18n/I18nProvider';
import { translate } from '../i18n/translations';
import { jsonResponse, renderApp } from './testUtils';

class MixedDeckFactory implements DeckFactory {
  decks: FakeDeck[] = [];
  disposed = false;

  createDeck(slot = 0): AudioDeck {
    const deck = new FakeDeck(slot !== 0, true);
    this.decks.push(deck);
    return deck;
  }

  dispose(): void {
    this.disposed = true;
  }
}

function createEngine(
  options: {
    deckFactory?: DeckFactory;
    storage?: MemoryStorage;
    cueStallTimeoutMs?: number;
    mediaSession?: MediaSessionLike | null;
  } = {},
): PlayerEngine {
  return createPlayerEngine({
    profileId: 'profile-1',
    deckFactory: options.deckFactory ?? new FakeDeckFactory(true, true),
    storage: options.storage ?? new MemoryStorage(),
    mediaSession: options.mediaSession === undefined ? null : options.mediaSession,
    cueStallTimeoutMs: options.cueStallTimeoutMs,
    tickMs: 60_000,
  });
}

function renderMini(engine: PlayerEngine) {
  return render(
    <MemoryRouter>
      <I18nProvider>
        <PlayerProvider engine={engine}>
          <MiniPlayer />
        </PlayerProvider>
      </I18nProvider>
    </MemoryRouter>,
  );
}

const tracks = [
  makeTrack('t1', { title: 'Um', artist: 'Ana', album: 'Álbum Um', duration: 100, artworkUrl: '/api/library/artwork/t1' }),
  makeTrack('t2', { title: 'Dois', artist: 'Bruno', album: 'Álbum Dois', duration: 120 }),
  makeTrack('t3', { title: 'Três', artist: 'Carla', album: 'Álbum Três', duration: 140 }),
];

const trackZ: Track = {
  id: 't2',
  title: 'Zulu',
  artist: 'Ana',
  album: 'Primeiro',
  duration: 185,
  size: 10,
  source: 'Telegram',
  sourceId: 's1',
  liked: false,
  local: false,
  offline: false,
  available: true,
  year: '2024',
  genre: 'Fado',
  artworkUrl: '/api/library/artwork/t2',
};

const trackA: Track = {
  id: 't1',
  title: 'Alfa',
  artist: 'Bruno',
  album: 'Segundo',
  duration: 65,
  size: 10,
  source: 'Local',
  sourceId: null,
  liked: true,
  local: true,
  offline: false,
  available: true,
  year: '2023',
  genre: 'Pop',
  artworkUrl: null,
};

describe('MiniPlayer', () => {
  it('keeps the idle state and transitions to active playback', () => {
    const engine = createEngine();
    renderMini(engine);
    expect(screen.getByText('Nada em reprodução')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Reproduzir' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Faixa anterior' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Faixa seguinte' })).toBeDisabled();

    act(() => {
      engine.playQueue(tracks.slice(0, 2), 0);
    });

    expect(screen.getByRole('link', { name: 'Um' })).toHaveAttribute(
      'href',
      '/library?tab=albums&q=%C3%81lbum%20Um',
    );
    expect(screen.getByRole('link', { name: 'Artista: Ana' })).toHaveAttribute(
      'href',
      '/library?tab=artists&q=Ana',
    );
    expect(screen.getByRole('img', { name: 'Capa de Um' })).toHaveAttribute(
      'src',
      '/api/library/artwork/t1',
    );
    expect(screen.getByRole('slider', { name: 'Posição da reprodução' })).toBeInTheDocument();
    expect(screen.getByRole('slider', { name: 'Volume' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Abrir fila' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Abrir leitor completo' })).toBeInTheDocument();
    expect(screen.getByText('A seguir: Pronta')).toBeInTheDocument();
  });

  it('calls play/pause, next, previous, seek, volume, mute, repeat and shuffle actions', async () => {
    const user = userEvent.setup();
    const engine = createEngine();
    engine.playQueue(tracks.slice(0, 3), 0);
    renderMini(engine);

    const pauseSpy = vi.spyOn(engine, 'pause');
    const playSpy = vi.spyOn(engine, 'play');
    const nextSpy = vi.spyOn(engine, 'next').mockReturnValue(true);
    const previousSpy = vi.spyOn(engine, 'previous').mockReturnValue(true);
    const seekSpy = vi.spyOn(engine, 'seek');
    const setVolumeSpy = vi.spyOn(engine, 'setVolume');
    const toggleMutedSpy = vi.spyOn(engine, 'toggleMuted');

    await user.click(screen.getByRole('button', { name: 'Pausar' }));
    expect(pauseSpy).toHaveBeenCalled();
    expect(engine.getSnapshot().isPlaying).toBe(false);
    expect(screen.getByRole('button', { name: 'Reproduzir' })).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Reproduzir' }));
    expect(playSpy).toHaveBeenCalled();
    expect(engine.getSnapshot().isPlaying).toBe(true);

    await user.click(screen.getByRole('button', { name: 'Faixa seguinte' }));
    expect(nextSpy).toHaveBeenCalled();
    await user.click(screen.getByRole('button', { name: 'Faixa anterior' }));
    expect(previousSpy).toHaveBeenCalled();

    fireEvent.change(screen.getByRole('slider', { name: 'Posição da reprodução' }), {
      target: { value: '25' },
    });
    expect(seekSpy).toHaveBeenCalledWith(25);
    expect(engine.getSnapshot().position).toBe(25);

    fireEvent.change(screen.getByRole('slider', { name: 'Volume' }), {
      target: { value: '0.4' },
    });
    expect(setVolumeSpy).toHaveBeenCalledWith(0.4);
    expect(engine.getSnapshot().volume).toBeCloseTo(0.4);

    const mute = screen.getByRole('button', { name: 'Silenciar' });
    expect(mute).toHaveAttribute('aria-pressed', 'false');
    await user.click(mute);
    expect(toggleMutedSpy).toHaveBeenCalled();
    expect(engine.getSnapshot().muted).toBe(true);
    expect(screen.getByRole('button', { name: 'Ativar som' })).toHaveAttribute(
      'aria-pressed',
      'true',
    );

    await user.click(screen.getByRole('button', { name: 'Repetir: Desligado' }));
    expect(engine.getSnapshot().repeat).toBe('all');
    expect(screen.getByRole('button', { name: 'Repetir: Todas' })).toHaveAttribute(
      'aria-pressed',
      'true',
    );
    const shuffle = screen.getByRole('button', { name: 'Aleatório' });
    await user.click(shuffle);
    expect(engine.getSnapshot().shuffle).toBe(true);
    expect(shuffle).toHaveAttribute('aria-pressed', 'true');
  });

  it('mixes on first tap, then hard-skips on second tap while pending', async () => {
    const user = userEvent.setup();
    const factory = new MixedDeckFactory();
    const engine = createEngine({ deckFactory: factory });
    engine.playQueue(tracks.slice(0, 2), 0);
    expect(engine.getSnapshot().cue.status).toBe('PREPARING');
    renderMini(engine);

    await user.click(screen.getByRole('button', { name: 'Misturar agora' }));
    expect(engine.getSnapshot().interaction.status).toBe('PENDING');
    const pending = screen.getByRole('button', { name: 'A preparar mistura…' });
    expect(pending).toHaveAttribute('aria-busy', 'true');
    expect(pending).toHaveAttribute(
      'title',
      'A preparar mistura — toca novamente para avançar',
    );

    await user.click(pending);
    expect(engine.getSnapshot().currentTrack?.id).toBe('t2');
    expect(engine.getSnapshot().interaction.status).toBe('IDLE');
    expect(screen.getByRole('link', { name: 'Dois' })).toBeInTheDocument();
  });

  it('finishes an active transition when the mix control is pressed again', async () => {
    const user = userEvent.setup();
    const engine = createEngine();
    engine.playQueue(tracks.slice(0, 2), 0);
    renderMini(engine);

    await user.click(screen.getByRole('button', { name: 'Misturar agora' }));
    expect(engine.getSnapshot().crossfade.active).toBe(true);
    await user.click(screen.getByRole('button', { name: 'Concluir transição' }));
    expect(engine.getSnapshot().currentTrack?.id).toBe('t2');
    expect(engine.getSnapshot().crossfade.active).toBe(false);
  });

  it('shows cue failure and retries from the full player panel', async () => {
    const user = userEvent.setup();
    const factory = new MixedDeckFactory();
    const engine = createEngine({ deckFactory: factory });
    engine.playQueue(tracks.slice(0, 2), 0);
    renderMini(engine);

    await user.click(screen.getByRole('button', { name: 'Abrir leitor completo' }));
    const dialog = screen.getByRole('dialog', { name: 'Leitor' });
    expect(within(dialog).getByText('Dois')).toBeInTheDocument();
    expect(within(dialog).getAllByText('A preparar').length).toBeGreaterThan(0);

    const cueDeck = factory.decks.find((deck) => deck.url?.endsWith('/t2'));
    expect(cueDeck).toBeTruthy();
    act(() => {
      cueDeck?.emitError();
    });

    expect(engine.getSnapshot().cue.status).toBe('FAILED');
    expect(within(dialog).getAllByText('Falhou').length).toBeGreaterThan(0);
    const retrySpy = vi.spyOn(engine, 'retryCue');
    await user.click(
      within(dialog).getByRole('button', {
        name: 'Tentar preparar novamente a próxima faixa',
      }),
    );
    expect(retrySpy).toHaveBeenCalled();
    expect(engine.getSnapshot().cue.status).toBe('PREPARING');
    expect(engine.getSnapshot().cue.attempt).toBe(1);
    expect(within(dialog).getAllByText('A preparar').length).toBeGreaterThan(0);
  });

  it('shows a stalled cue state with a retry action', async () => {
    const user = userEvent.setup();
    const engine = createEngine({
      deckFactory: new MixedDeckFactory(),
      cueStallTimeoutMs: 10,
    });
    engine.playQueue(tracks.slice(0, 2), 0);
    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, 25));
    });
    expect(engine.getSnapshot().cue.status).toBe('STALLED');

    renderMini(engine);
    expect(screen.getByText('A seguir: Bloqueada')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Abrir leitor completo' }));
    const dialog = screen.getByRole('dialog', { name: 'Leitor' });
    expect(within(dialog).getAllByText('Bloqueada').length).toBeGreaterThan(0);
    expect(
      within(dialog).getByRole('button', {
        name: 'Tentar preparar novamente a próxima faixa',
      }),
    ).toBeInTheDocument();
  });

  it('disables the mix control and shows unavailable cue state without a next track', async () => {
    const user = userEvent.setup();
    const engine = createEngine();
    engine.playQueue([tracks[0]!], 0);
    renderMini(engine);

    expect(screen.getByRole('button', { name: 'Mistura indisponível' })).toBeDisabled();
    expect(screen.getByText('A seguir: Indisponível')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Abrir leitor completo' }));
    const dialog = screen.getByRole('dialog', { name: 'Leitor' });
    expect(within(dialog).getByText('Sem próxima faixa disponível.')).toBeInTheDocument();
    expect(within(dialog).getAllByText('Indisponível').length).toBeGreaterThan(0);
  });

  it('shows stream errors as an alert', () => {
    const factory = new FakeDeckFactory(true, true);
    const engine = createEngine({ deckFactory: factory });
    engine.playQueue(tracks.slice(0, 2), 0);
    renderMini(engine);
    expect(engine.snapshot.currentTrack?.id).toBe('t1');
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();

    const activeDeck = factory.deckFor('t1');
    expect(activeDeck).toBeTruthy();
    act(() => {
      activeDeck?.emitError();
    });
    expect(engine.getSnapshot().error).toBe('playback_error');
    const alert = screen.getByRole('alert');
    expect(alert).toHaveTextContent('Erro de reprodução');
    expect(alert).toHaveTextContent('Não foi possível reproduzir esta faixa.');
  });

  it('shows loading/buffering state on the play control', () => {
    const factory = new FakeDeckFactory(true, true);
    const engine = createEngine({ deckFactory: factory });
    engine.playQueue(tracks.slice(0, 2), 0);
    renderMini(engine);
    const activeDeck = factory.deckFor('t1');
    expect(activeDeck).toBeTruthy();
    act(() => {
      activeDeck?.emitWaiting();
    });
    expect(engine.getSnapshot().isBuffering).toBe(true);
    expect(screen.getByRole('button', { name: 'Pausar' })).toHaveAttribute('aria-busy', 'true');
  });
});

describe('QueuePanel', () => {
  it('jumps, removes upcoming tracks, toggles repeat/shuffle, shows crossfade and clears', async () => {
    const user = userEvent.setup();
    const engine = createEngine();
    engine.playQueue(tracks, 0);
    renderMini(engine);

    await user.click(screen.getByRole('button', { name: 'Abrir fila' }));
    const dialog = screen.getByRole('dialog', { name: 'Fila de reprodução' });
    const list = within(dialog).getByRole('list', { name: 'Fila de reprodução' });
    expect(within(list).getAllByRole('listitem')).toHaveLength(3);
    const currentItem = within(list).getByText('Um').closest('li');
    expect(currentItem).toHaveAttribute('aria-current', 'true');
    expect(within(currentItem as HTMLElement).getByText('A reproduzir')).toBeInTheDocument();
    expect(within(dialog).getByText('A seguir')).toBeInTheDocument();
    expect(within(dialog).getByText(/Crossfade automático: Desativado \(0 s\)/)).toBeInTheDocument();

    await user.click(within(dialog).getByRole('button', { name: 'Remover Três da fila' }));
    expect(engine.getSnapshot().queue).toHaveLength(2);
    expect(within(dialog).queryByText('Três')).not.toBeInTheDocument();

    await user.click(within(dialog).getByRole('button', { name: 'Tocar Dois' }));
    expect(engine.getSnapshot().currentTrack?.id).toBe('t2');
    expect(within(dialog).getByText('Dois').closest('li')).toHaveAttribute('aria-current', 'true');

    const repeatButton = within(dialog).getByRole('button', { name: 'Repetir: Desligado' });
    await user.click(repeatButton);
    expect(engine.getSnapshot().repeat).toBe('all');
    expect(within(dialog).getByRole('button', { name: 'Repetir: Todas' })).toHaveAttribute(
      'aria-pressed',
      'true',
    );
    await user.click(within(dialog).getByRole('button', { name: 'Repetir: Todas' }));
    expect(engine.getSnapshot().repeat).toBe('one');

    const shuffle = within(dialog).getByRole('button', { name: 'Aleatório' });
    await user.click(shuffle);
    expect(engine.getSnapshot().shuffle).toBe(true);
    expect(shuffle).toHaveAttribute('aria-pressed', 'true');

    act(() => {
      engine.setCrossfadeSeconds(8);
    });
    expect(within(dialog).getByText(/Crossfade automático: 8 s/)).toBeInTheDocument();

    await user.click(within(dialog).getByRole('button', { name: 'Limpar fila' }));
    expect(engine.getSnapshot().queue).toHaveLength(0);
    await waitFor(() => {
      expect(screen.queryByRole('dialog', { name: 'Fila de reprodução' })).not.toBeInTheDocument();
    });
    expect(screen.getByText('Nada em reprodução')).toBeInTheDocument();
  });

  it('allows removing the current track and keeps the queue list focusable for scrolling', async () => {
    const user = userEvent.setup();
    const engine = createEngine();
    engine.playQueue(tracks, 0);
    renderMini(engine);

    await user.click(screen.getByRole('button', { name: 'Abrir fila' }));
    const dialog = screen.getByRole('dialog', { name: 'Fila de reprodução' });
    const list = within(dialog).getByRole('list', { name: 'Fila de reprodução' });
    expect(list).toHaveAttribute('tabindex', '0');
    const currentItem = within(list).getByText('Um').closest('li') as HTMLElement;
    await user.click(within(currentItem).getByRole('button', { name: 'Remover Um da fila' }));

    expect(engine.getSnapshot().queue.map((track) => track.id)).toEqual(['t2', 't3']);
    expect(engine.getSnapshot().currentTrack?.id).toBe('t2');
    expect(within(list).getByText('Dois').closest('li')).toHaveAttribute('aria-current', 'true');
    expect(within(list).queryByText('Um')).not.toBeInTheDocument();
  });

  it('closes with Escape and restores focus to the opener', async () => {
    const user = userEvent.setup();
    const engine = createEngine();
    engine.playQueue(tracks.slice(0, 2), 0);
    renderMini(engine);

    const queueButton = screen.getByRole('button', { name: 'Abrir fila' });
    await user.click(queueButton);
    const dialog = screen.getByRole('dialog', { name: 'Fila de reprodução' });
    expect(within(dialog).getByRole('button', { name: 'Fechar fila' })).toHaveFocus();

    await user.keyboard('{Escape}');
    expect(screen.queryByRole('dialog', { name: 'Fila de reprodução' })).not.toBeInTheDocument();
    expect(queueButton).toHaveFocus();
  });
});

describe('TrackList playback and queue actions', () => {
  it('adds play, queue and current indicators without breaking existing actions', async () => {
    const user = userEvent.setup();
    const playSpy = vi.fn();
    const queueSpy = vi.fn();
    const nextSpy = vi.fn();
    const favoriteSpy = vi.fn();
    render(
      <MemoryRouter>
        <I18nProvider>
          <TrackList
            label="Lista de faixas"
            tracks={tracks.slice(0, 2)}
            currentTrackId="t2"
            isPlaying
            onPlay={playSpy}
            onAddToQueue={queueSpy}
            onPlayNext={nextSpy}
            onToggleFavorite={favoriteSpy}
          />
        </I18nProvider>
      </MemoryRouter>,
    );

    const table = screen.getByRole('table', { name: 'Lista de faixas' });
    const rows = within(table).getAllByRole('row');
    expect(rows[2]).toHaveAttribute('aria-current', 'true');
    expect(within(rows[2] as HTMLElement).getByText('A reproduzir: Dois')).toBeInTheDocument();

    await user.click(within(table).getByRole('button', { name: 'Reproduzir faixa: Um' }));
    expect(playSpy).toHaveBeenCalledWith(tracks[0], 0);
    await user.click(within(table).getByRole('button', { name: 'Adicionar à fila: Um' }));
    expect(queueSpy).toHaveBeenCalledWith(tracks[0]);
    await user.click(within(table).getByRole('button', { name: 'Tocar a seguir: Um' }));
    expect(nextSpy).toHaveBeenCalledWith(tracks[0]);
    await user.click(within(table).getByRole('button', { name: 'Adicionar aos favoritos: Um' }));
    expect(favoriteSpy).toHaveBeenCalledWith(tracks[0]);
  });

  it('supports select-all indeterminate state, selected rows and distinct library delete action', async () => {
    const user = userEvent.setup();
    const onToggleSelectAll = vi.fn();
    const onToggleSelect = vi.fn();
    const onDeleteTrack = vi.fn();
    const onRemoveTrack = vi.fn();
    render(
      <MemoryRouter>
        <I18nProvider>
          <TrackList
            label="Lista de faixas"
            tracks={tracks.slice(0, 2)}
            selectable
            selectedIds={new Set(['t2'])}
            showSelectAll
            allSelected={false}
            someSelected
            onToggleSelectAll={onToggleSelectAll}
            onToggleSelect={onToggleSelect}
            onDeleteTrack={onDeleteTrack}
            onRemoveTrack={onRemoveTrack}
          />
        </I18nProvider>
      </MemoryRouter>,
    );

    const table = screen.getByRole('table', { name: 'Lista de faixas' });
    const selectAll = within(table).getByRole('checkbox', {
      name: 'Selecionar todas as faixas da página',
    }) as HTMLInputElement;
    expect(selectAll.indeterminate).toBe(true);
    expect(selectAll.closest('label')).toHaveClass('row-select-target');
    await user.click(selectAll);
    expect(onToggleSelectAll).toHaveBeenCalledWith(true);

    const selectedRow = within(table).getByText('Dois').closest('tr') as HTMLElement;
    expect(selectedRow).toHaveClass('track-selected');
    const rowCheckbox = within(selectedRow).getByRole('checkbox', {
      name: 'Selecionar faixa Dois',
    });
    expect(rowCheckbox).toBeChecked();
    expect(rowCheckbox.closest('label')).toHaveClass('row-select-target');
    await user.click(rowCheckbox);
    expect(onToggleSelect).toHaveBeenCalledWith(tracks[1]);

    await user.click(
      within(selectedRow).getByRole('button', { name: 'Eliminar da biblioteca: Dois' }),
    );
    expect(onDeleteTrack).toHaveBeenCalledWith(tracks[1]);
    expect(
      within(selectedRow).getByRole('button', { name: 'Remover faixa Dois' }),
    ).toBeInTheDocument();
  });
});

describe('library play wiring', () => {
  it('plays the current server-ordered page from the library tracks page', async () => {
    const user = userEvent.setup();
    const engine = createEngine();
    const playSpy = vi.spyOn(engine, 'playQueue');
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: RequestInfo | URL) => {
        const url = String(input);
        if (url.startsWith('/api/library/tracks?')) {
          return jsonResponse({
            items: [trackZ, trackA],
            total: 40,
            limit: 20,
            offset: 20,
            nextCursor: null,
          });
        }
        if (url === '/api/library/sources') return jsonResponse({ items: [], total: 0 });
        throw new Error(`Unexpected request ${url}`);
      }),
    );

    renderApp('/library?tab=tracks&offset=20', { playerEngine: engine });
    const table = await screen.findByRole('table', { name: 'Faixas' });
    await user.click(within(table).getByRole('button', { name: 'Reproduzir faixa: Alfa' }));

    expect(playSpy).toHaveBeenCalledTimes(1);
    expect(playSpy.mock.calls[0]?.[0]).toEqual([trackZ, trackA]);
    expect(playSpy.mock.calls[0]?.[1]).toBe(1);
    expect(playSpy.mock.calls[0]?.[2]).toBeUndefined();
    expect(engine.getSnapshot().queue.map((track) => track.id)).toEqual(['t2', 't1']);
    expect(engine.getSnapshot().currentTrack?.id).toBe('t1');
    await waitFor(() => {
      expect(within(table).getByRole('row', { name: /Alfa/ })).toHaveAttribute(
        'aria-current',
        'true',
      );
    });
  });

  it('passes mix and blend options when starting a mix-enabled playlist', async () => {
    const user = userEvent.setup();
    const playlist: Playlist = {
      id: 'p1',
      name: 'Playlist Mix',
      description: '',
      artworkUrl: null,
      mixEnabled: true,
      trackCount: 2,
      createdAt: '2026-01-01T10:00:00Z',
      updatedAt: '2026-01-01T10:00:00Z',
    };
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: RequestInfo | URL) => {
        const url = String(input);
        if (url.startsWith('/api/library/playlists/p1?')) {
          return jsonResponse({
            playlist,
            tracks: { items: [trackZ, trackA], total: 2, limit: 20, offset: 0, nextCursor: null },
          });
        }
        if (url === '/api/library/playlists/p1') return jsonResponse({ playlist });
        if (url === '/api/library/sources') return jsonResponse({ items: [], total: 0 });
        if (url.startsWith('/api/library/playlists?')) {
          return jsonResponse({ items: [playlist], total: 1, limit: 100, offset: 0, nextCursor: null });
        }
        if (url.startsWith('/api/library/tracks?')) {
          return jsonResponse({ items: [], total: 0, limit: 10, offset: 0, nextCursor: null });
        }
        throw new Error(`Unexpected request ${url}`);
      }),
    );
    const engine = createEngine();
    const playSpy = vi.spyOn(engine, 'playQueue').mockReturnValue(true);
    renderApp('/library/playlists/p1', { playerEngine: engine });
    await screen.findByRole('heading', { level: 1, name: 'Playlist Mix' });

    await user.click(screen.getByRole('button', { name: 'Reproduzir playlist' }));
    expect(playSpy).toHaveBeenCalledWith([trackZ, trackA], 0, {
      mixEnabled: true,
      blendFromCurrent: true,
    });

    playSpy.mockClear();
    const table = screen.getByRole('table', { name: 'Faixas da playlist' });
    await user.click(within(table).getByRole('button', { name: 'Reproduzir faixa: Alfa' }));
    expect(playSpy).toHaveBeenCalledWith([trackZ, trackA], 1, {
      mixEnabled: true,
      blendFromCurrent: true,
    });
  });

  it('hard-starts a normal playlist without blend options', async () => {
    const user = userEvent.setup();
    const playlist: Playlist = {
      id: 'p2',
      name: 'Playlist Normal',
      description: '',
      artworkUrl: null,
      mixEnabled: false,
      trackCount: 2,
      createdAt: '2026-01-01T10:00:00Z',
      updatedAt: '2026-01-01T10:00:00Z',
    };
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: RequestInfo | URL) => {
        const url = String(input);
        if (url.startsWith('/api/library/playlists/p2?')) {
          return jsonResponse({
            playlist,
            tracks: { items: [trackZ, trackA], total: 2, limit: 20, offset: 0, nextCursor: null },
          });
        }
        if (url === '/api/library/sources') return jsonResponse({ items: [], total: 0 });
        if (url.startsWith('/api/library/playlists?')) {
          return jsonResponse({ items: [playlist], total: 1, limit: 100, offset: 0, nextCursor: null });
        }
        if (url.startsWith('/api/library/tracks?')) {
          return jsonResponse({ items: [], total: 0, limit: 10, offset: 0, nextCursor: null });
        }
        throw new Error(`Unexpected request ${url}`);
      }),
    );
    const engine = createEngine();
    const playSpy = vi.spyOn(engine, 'playQueue').mockReturnValue(true);
    renderApp('/library/playlists/p2', { playerEngine: engine });
    await screen.findByRole('heading', { level: 1, name: 'Playlist Normal' });
    await user.click(screen.getByRole('button', { name: 'Reproduzir playlist' }));
    expect(playSpy).toHaveBeenCalledWith([trackZ, trackA], 0, { mixEnabled: false });
  });
});

describe('Settings playback preferences', () => {
  it('updates crossfade and volume/mute on the engine and persists them', async () => {
    const user = userEvent.setup();
    const storage = new MemoryStorage();
    const engine = createEngine({ storage });
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: RequestInfo | URL) =>
        String(input).endsWith('/api/version')
          ? jsonResponse({ version: '0.2.9', format: 1 })
          : jsonResponse({ status: 'ok' }),
      ),
    );
    renderApp('/settings', { playerEngine: engine });

    const select = screen.getByLabelText('Crossfade automático');
    expect(select).toHaveValue('0');
    expect(screen.getByText(/8 s por omissão/)).toBeInTheDocument();
    expect(screen.getByText(/nunca excede 12 s/)).toBeInTheDocument();

    await user.selectOptions(select, '8');
    expect(engine.getSnapshot().crossfadeSeconds).toBe(8);
    expect(JSON.parse(storage.getItem('mlib.player.profile-1') ?? '{}')).toMatchObject({
      crossfadeSeconds: 8,
    });

    fireEvent.change(screen.getByRole('slider', { name: 'Volume' }), {
      target: { value: '0.5' },
    });
    expect(engine.getSnapshot().volume).toBeCloseTo(0.5);
    await user.click(screen.getByRole('button', { name: 'Silenciar' }));
    expect(engine.getSnapshot().muted).toBe(true);
    expect(screen.getByText('Sem som')).toBeInTheDocument();
  });

  it('renders playback preferences in English and PT-PT', async () => {
    window.localStorage.setItem('mlib.locale', 'en');
    const engine = createEngine();
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: RequestInfo | URL) =>
        String(input).endsWith('/api/version')
          ? jsonResponse({ version: '0.2.9', format: 1 })
          : jsonResponse({ status: 'ok' }),
      ),
    );
    renderApp('/settings', { playerEngine: engine });
    expect(screen.getByRole('heading', { level: 2, name: 'Playback' })).toBeInTheDocument();
    expect(screen.getByLabelText('Automatic crossfade')).toHaveValue('0');
    expect(screen.getByText(/Manual mixing defaults to 8 s/)).toBeInTheDocument();
    expect(translate('pt-PT', 'settings.playback.crossfadeOff')).toBe('Desativado (0 s)');
    expect(translate('en', 'settings.playback.crossfadeOff')).toBe('Off (0 s)');
    expect(translate('pt-PT', 'player.mixPending')).toBe('A preparar mistura…');
    expect(translate('en', 'player.mixPending')).toBe('Preparing mix…');
  });
});

describe('player i18n, media session and accessibility', () => {
  it('renders active controls in English', () => {
    window.localStorage.setItem('mlib.locale', 'en');
    const engine = createEngine();
    engine.playQueue(tracks.slice(0, 2), 0);
    renderMini(engine);

    expect(screen.getByRole('button', { name: 'Pause' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Previous track' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Next track' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Mix now' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Mute' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Open queue' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Open full player' })).toBeInTheDocument();
    expect(screen.getByRole('slider', { name: 'Playback position' })).toBeInTheDocument();
    expect(screen.getByText('Next: Ready')).toBeInTheDocument();
  });

  it('reflects play/pause in the UI and Media Session', async () => {
    const user = userEvent.setup();
    const mediaSession: MediaSessionLike = {
      metadata: null,
      playbackState: 'none',
      setActionHandler: vi.fn(),
      setPositionState: vi.fn(),
    };
    const engine = createEngine({ mediaSession });
    engine.playQueue(tracks.slice(0, 2), 0);
    renderMini(engine);
    expect(mediaSession.playbackState).toBe('playing');
    expect((mediaSession.metadata as { title?: string }).title).toBe('Um');

    await user.click(screen.getByRole('button', { name: 'Pausar' }));
    expect(mediaSession.playbackState).toBe('paused');
    expect(screen.getByRole('button', { name: 'Reproduzir' })).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Reproduzir' }));
    expect(mediaSession.playbackState).toBe('playing');
  });

  it('provides accessible names for all player buttons and keyboard-closable dialogs', async () => {
    const user = userEvent.setup();
    const engine = createEngine();
    engine.playQueue(tracks.slice(0, 2), 0);
    renderMini(engine);

    for (const button of screen.getAllByRole('button')) {
      expect(button).toHaveAccessibleName();
    }

    const expand = screen.getByRole('button', { name: 'Abrir leitor completo' });
    await user.click(expand);
    const dialog = screen.getByRole('dialog', { name: 'Leitor' });
    expect(within(dialog).getByRole('button', { name: 'Fechar leitor' })).toHaveFocus();
    await user.keyboard('{Escape}');
    expect(screen.queryByRole('dialog', { name: 'Leitor' })).not.toBeInTheDocument();
    expect(expand).toHaveFocus();
  });
});
