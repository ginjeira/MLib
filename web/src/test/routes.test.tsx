import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { renderApp } from './testUtils';

describe('routes and navigation', () => {
  it('renders the home route inside the app shell with primary navigation', () => {
    renderApp('/');
    expect(screen.getByRole('heading', { level: 1, name: 'Bem-vindo ao MLib Web' })).toBeInTheDocument();
    const nav = screen.getByRole('navigation', { name: 'Navegação principal' });
    const expectedLinks = [
      'Início',
      'Biblioteca',
      'Procurar',
      'SmartMix',
      'Rádio',
      'Podcasts',
      'Definições',
    ];
    for (const label of expectedLinks) {
      expect(within(nav).getByRole('link', { name: label })).toHaveAttribute('href');
    }
  });

  it.each([
    ['/library', 'Biblioteca'],
    ['/search', 'Procurar'],
    ['/smartmix', 'SmartMix'],
    ['/radio', 'Rádio'],
    ['/podcasts', 'Podcasts'],
  ])('renders the %s placeholder route', (path, title) => {
    renderApp(path);
    expect(screen.getByRole('heading', { level: 1, name: title })).toBeInTheDocument();
    expect(screen.getByText('Em preparação')).toBeInTheDocument();
  });

  it('navigates between routes from the sidebar', async () => {
    const user = userEvent.setup();
    renderApp('/');
    const nav = screen.getByRole('navigation', { name: 'Navegação principal' });
    await user.click(within(nav).getByRole('link', { name: 'Biblioteca' }));
    expect(screen.getByRole('heading', { level: 1, name: 'Biblioteca' })).toBeInTheDocument();
    expect(within(nav).getByRole('link', { name: 'Biblioteca' })).toHaveAttribute(
      'aria-current',
      'page',
    );
  });

  it('shows the search term passed by the top-bar search form', async () => {
    const user = userEvent.setup();
    renderApp('/');
    const input = screen.getByRole('searchbox', { name: 'Procurar na biblioteca' });
    await user.type(input, 'fado{enter}');
    expect(screen.getByRole('heading', { level: 1, name: 'Procurar' })).toBeInTheDocument();
    expect(screen.getByText(/fado/)).toBeInTheDocument();
  });

  it('renders the not-found route for unknown addresses', () => {
    renderApp('/does-not-exist');
    expect(screen.getByRole('heading', { level: 1, name: 'Página não encontrada' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Voltar ao início' })).toHaveAttribute('href', '/');
  });
});
