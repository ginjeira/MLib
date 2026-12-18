import { fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { Artwork } from '../components/library/Artwork';
import { artworkUrl, editableCoverUrl } from '../utils/artwork';
import { formatDuration, libraryErrorKey, validateCoverUrl } from '../utils/library';
import { jsonResponse, renderApp } from './testUtils';

describe('artwork and presentation helpers', () => {
  it('renders lazy img with alt and falls back on error or unsafe URL', () => {
    const { rerender } = render(
      <Artwork src="/api/library/artwork/t1" alt="Capa da faixa" size="sm" />,
    );
    const img = screen.getByRole('img', { name: 'Capa da faixa' });
    expect(img.tagName).toBe('IMG');
    expect(img).toHaveAttribute('src', '/api/library/artwork/t1');
    expect(img).toHaveAttribute('loading', 'lazy');
    expect(img).toHaveAttribute('decoding', 'async');
    expect(img.getAttribute('src')).not.toContain('token');

    fireEvent.error(img);
    expect(screen.queryByRole('img', { name: 'Capa da faixa' })?.tagName).not.toBe('IMG');
    expect(screen.getByRole('img', { name: 'Capa da faixa' })).toHaveClass('artwork-fallback');

    rerender(<Artwork src="https://example.com/cover.jpg" alt="Remota" />);
    expect(screen.getByRole('img', { name: 'Remota' }).tagName).toBe('IMG');

    rerender(<Artwork src="javascript:alert(1)" alt="Insegura" />);
    expect(screen.queryByRole('img', { name: 'Insegura' })?.tagName).not.toBe('IMG');
    expect(screen.getByRole('img', { name: 'Insegura' })).toHaveClass('artwork-fallback');
  });

  it('normalizes artwork URLs and cover validation', () => {
    expect(artworkUrl('/api/library/artwork/abc')).toBe('/api/library/artwork/abc');
    expect(artworkUrl('https://cdn.example/a.jpg')).toBe('https://cdn.example/a.jpg');
    expect(artworkUrl('http://insecure.example/a.jpg')).toBeNull();
    expect(artworkUrl('data:image/png;base64,AAAA')).toBe('data:image/png;base64,AAAA');
    expect(artworkUrl('')).toBeNull();
    expect(editableCoverUrl('/api/library/artwork/abc')).toBe('');
    expect(editableCoverUrl('https://cdn.example/a.jpg')).toBe('https://cdn.example/a.jpg');

    expect(validateCoverUrl('')).toEqual({ ok: true, value: '' });
    expect(validateCoverUrl('https://example.com/a.jpg')).toEqual({
      ok: true,
      value: 'https://example.com/a.jpg',
    });
    expect(validateCoverUrl('http://example.com/a.jpg')).toEqual({
      ok: false,
      key: 'library.cover.error.invalid',
    });
    expect(validateCoverUrl('data:text/plain;base64,AAAA')).toEqual({
      ok: false,
      key: 'library.cover.error.invalid',
    });
    expect(validateCoverUrl('data:image/png;base64,AAAA')).toEqual({
      ok: true,
      value: 'data:image/png;base64,AAAA',
    });
    expect(validateCoverUrl(`data:image/png;base64,${'A'.repeat(41000)}`)).toEqual({
      ok: false,
      key: 'library.cover.error.tooLarge',
    });
  });

  it('formats durations and maps error statuses', () => {
    expect(formatDuration(0)).toBe('0:00');
    expect(formatDuration(65)).toBe('1:05');
    expect(formatDuration(3661)).toBe('1:01:01');
    expect(formatDuration(Number.NaN)).toBe('0:00');
    expect(libraryErrorKey({ code: 'unauthenticated', status: 401 } as never)).toBe(
      'library.error.sessionExpired',
    );
    expect(libraryErrorKey({ code: 'not_found', status: 404 } as never)).toBe(
      'library.error.notFound',
    );
    expect(libraryErrorKey({ code: 'network_error' } as never)).toBe('library.error.network');
  });

  it('renders detail error strings in English', async () => {
    window.localStorage.setItem('mlib.locale', 'en');
    vi.stubGlobal(
      'fetch',
      vi.fn(async () =>
        jsonResponse({ error: { code: 'not_found', message: 'Missing' } }, { status: 404 }),
      ),
    );
    renderApp('/library/albums/missing');
    expect(await screen.findByRole('alert')).toHaveTextContent('Item not found.');
    expect(screen.getByRole('link', { name: 'Back to albums' })).toBeInTheDocument();
  });
});
