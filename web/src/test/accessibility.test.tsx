import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { renderApp } from './testUtils';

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
