import { act, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { I18nProvider, LOCALE_STORAGE_KEY } from '../i18n/I18nProvider';
import { LanguageSwitcher } from '../components/LanguageSwitcher';
import { THEME_STORAGE_KEY, ThemeProvider } from '../theme/ThemeProvider';
import { ThemeSwitcher } from '../components/ThemeSwitcher';
import { installMatchMedia } from './testUtils';

function renderLanguage() {
  return render(
    <ThemeProvider>
      <I18nProvider>
        <LanguageSwitcher />
      </I18nProvider>
    </ThemeProvider>,
  );
}

function renderTheme() {
  return render(
    <ThemeProvider>
      <I18nProvider>
        <ThemeSwitcher />
      </I18nProvider>
    </ThemeProvider>,
  );
}

describe('i18n', () => {
  it('defaults to PT-PT and persists an English selection across mounts', async () => {
    const user = userEvent.setup();
    const first = renderLanguage();
    const ptButton = screen.getByRole('button', { name: 'Português (Portugal)' });
    expect(ptButton).toHaveAttribute('aria-pressed', 'true');
    expect(document.documentElement.lang).toBe('pt-PT');

    await user.click(screen.getByRole('button', { name: 'English' }));
    expect(screen.getByRole('button', { name: 'English' })).toHaveAttribute('aria-pressed', 'true');
    expect(window.localStorage.getItem(LOCALE_STORAGE_KEY)).toBe('en');
    expect(document.documentElement.lang).toBe('en');

    first.unmount();
    renderLanguage();
    expect(screen.getByRole('button', { name: 'English' })).toHaveAttribute('aria-pressed', 'true');
    expect(document.documentElement.lang).toBe('en');
  });

  it('falls back to PT-PT for unsupported stored values', () => {
    window.localStorage.setItem(LOCALE_STORAGE_KEY, 'fr-FR');
    renderLanguage();
    expect(screen.getByRole('button', { name: 'Português (Portugal)' })).toHaveAttribute(
      'aria-pressed',
      'true',
    );
  });
});

describe('theme', () => {
  it('persists explicit light and dark themes across mounts', async () => {
    const user = userEvent.setup();
    installMatchMedia(false);
    const first = renderTheme();

    await user.click(screen.getByRole('button', { name: 'Escuro' }));
    expect(document.documentElement.dataset.theme).toBe('dark');
    expect(window.localStorage.getItem(THEME_STORAGE_KEY)).toBe('dark');

    first.unmount();
    installMatchMedia(false);
    renderTheme();
    expect(document.documentElement.dataset.theme).toBe('dark');
    expect(screen.getByRole('button', { name: 'Escuro' })).toHaveAttribute('aria-pressed', 'true');

    await user.click(screen.getByRole('button', { name: 'Claro' }));
    expect(document.documentElement.dataset.theme).toBe('light');
    expect(window.localStorage.getItem(THEME_STORAGE_KEY)).toBe('light');
  });

  it('resolves and persists system theme, following preference changes', async () => {
    const user = userEvent.setup();
    const media = installMatchMedia(true);
    renderTheme();

    expect(document.documentElement.dataset.theme).toBe('dark');
    expect(screen.getByRole('button', { name: 'Sistema' })).toHaveAttribute(
      'aria-pressed',
      'true',
    );

    act(() => {
      media.setPrefersDark(false);
    });
    expect(document.documentElement.dataset.theme).toBe('light');

    await user.click(screen.getByRole('button', { name: 'Claro' }));
    expect(window.localStorage.getItem(THEME_STORAGE_KEY)).toBe('light');
    expect(document.documentElement.dataset.theme).toBe('light');
  });
});
