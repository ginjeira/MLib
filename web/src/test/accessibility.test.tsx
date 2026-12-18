import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { makeTrack } from '../audio/__tests__/fakeDecks';
import { jsonResponse, renderApp, stubFetchRoutes } from './testUtils';

describe('accessibility basics', () => {
  it('provides skip link, landmarks, one h1 and labelled controls', () => {
    renderApp('/');
    const skip = screen.getByRole('link', { name: 'Saltar para o conteúdo' });
    expect(skip).toHaveAttribute('href', '#main-content');

    const main = screen.getByRole('main');
    expect(main).toHaveAttribute('id', 'main-content');
    expect(main).toHaveAttribute('tabindex', '-1');
    expect(screen.getAllByRole('heading', { level: 1 })).toHaveLength(1);

    expect(screen.getByRole('navigation', { name: 'Navegação principal' })).toBeInTheDocument();
    expect(screen.getByRole('navigation', { name: 'Navegação móvel' })).toBeInTheDocument();
    expect(screen.getByRole('searchbox', { name: 'Procurar na biblioteca' })).toHaveAttribute(
      'placeholder',
      'Procurar na biblioteca…',
    );

    for (const button of screen.getAllByRole('button')) {
      expect(button).toHaveAccessibleName();
    }
  });

  it('opens and closes the mobile navigation drawer with keyboard support', async () => {
    const user = userEvent.setup();
    renderApp('/');
    const menuButton = screen.getByRole('button', { name: 'Abrir menu' });
    expect(menuButton).toHaveAttribute('aria-expanded', 'false');

    await user.click(menuButton);
    expect(menuButton).toHaveAttribute('aria-expanded', 'true');
    const drawer = screen.getByRole('dialog', { name: 'Todas as secções' });
    expect(within(drawer).getByRole('link', { name: 'Podcasts' })).toHaveAttribute(
      'href',
      '/podcasts',
    );

    await user.keyboard('{Escape}');
    expect(screen.queryByRole('dialog', { name: 'Todas as secções' })).not.toBeInTheDocument();
    expect(menuButton).toHaveAttribute('aria-expanded', 'false');
  });

  it('opens an accessible PWA guidance dialog when installation cannot prompt', async () => {
    const user = userEvent.setup();
    renderApp('/');
    await user.click(screen.getByRole('button', { name: 'Instalar aplicação' }));
    const dialog = screen.getByRole('dialog', { name: 'Instalar o MLib' });
    expect(dialog).toHaveAttribute('aria-modal', 'true');
    expect(within(dialog).getByText('Usa o menu do teu navegador para instalar o MLib como aplicação.')).toBeInTheDocument();

    await user.keyboard('{Escape}');
    expect(screen.queryByRole('dialog', { name: 'Instalar o MLib' })).not.toBeInTheDocument();
  });
});


describe('library selection and removal accessibility', () => {
  it('exposes labelled selection controls and an accessible removal confirmation dialog', async () => {
    const user = userEvent.setup();
    const track = makeTrack('t1', { title: 'Canção' });
    stubFetchRoutes({
      'GET /api/library/sources': () => jsonResponse({ items: [], total: 0 }),
      'GET /api/library/tracks?limit=20&offset=0&sort=date&order=desc': () =>
        jsonResponse({ items: [track], total: 1, limit: 20, offset: 0, nextCursor: null }),
    });
    renderApp('/library');
    const table = await screen.findByRole('table', { name: 'Faixas' });

    expect(screen.queryByRole('button', { name: 'Selecionar' })).not.toBeInTheDocument();
    const selectAll = within(table).getByRole('checkbox', {
      name: 'Selecionar todas as faixas da página',
    });
    expect(selectAll).toBeEnabled();
    expect(selectAll.closest('label')).toHaveClass('row-select-target');
    const rowCheckbox = within(table).getByRole('checkbox', {
      name: 'Selecionar faixa Canção',
    });
    expect(rowCheckbox.closest('label')).toHaveClass('row-select-target');
    await user.click(rowCheckbox);
    expect(within(table).getByText('Canção').closest('tr')).toHaveClass('track-selected');
    const count = screen.getByText('1 selecionada(s)');
    expect(count).toHaveAttribute('role', 'status');
    expect(count).toHaveAttribute('aria-live', 'polite');

    const deleteButton = screen.getByRole('button', { name: 'Eliminar selecionadas (1)' });
    await user.click(deleteButton);
    const dialog = await screen.findByRole('dialog', {
      name: 'Eliminar faixas da biblioteca',
    });
    expect(dialog).toHaveAttribute('aria-modal', 'true');
    const telegram = within(dialog).getByRole('checkbox', {
      name: 'Eliminar também do Telegram',
    });
    expect(telegram).toHaveAccessibleDescription(/Desmarcado:/);
    expect(within(dialog).getByRole('button', { name: 'Eliminar' })).toBeEnabled();
    expect(within(dialog).getAllByRole('button', { name: 'Cancelar' })).toHaveLength(2);
    await user.keyboard('{Escape}');
    expect(
      screen.queryByRole('dialog', { name: 'Eliminar faixas da biblioteca' }),
    ).not.toBeInTheDocument();
  });
});
