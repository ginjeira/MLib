import { defineConfig } from 'vitest/config';
import react from '@vitejs/plugin-react';
import { VitePWA } from 'vite-plugin-pwa';
import {
  SHELL_ONLY_NAVIGATE_FALLBACK,
  SHELL_ONLY_NAVIGATE_FALLBACK_DENYLIST,
  SHELL_ONLY_RUNTIME_CACHING,
} from './src/pwa/swPolicy.ts';

const apiTarget = 'http://127.0.0.1:8080';

export default defineConfig({
  plugins: [
    react(),
    VitePWA({
      registerType: 'autoUpdate',
      injectRegister: 'auto',
      includeAssets: ['icons/mlib-mark.svg', 'icons/apple-touch-icon.png'],
      manifest: {
        id: '/',
        name: 'MLib Web',
        short_name: 'MLib',
        description: 'Biblioteca de música independente MLib.',
        lang: 'pt-PT',
        dir: 'ltr',
        start_url: '/',
        scope: '/',
        display: 'standalone',
        orientation: 'any',
        theme_color: '#12163a',
        background_color: '#f5f7ff',
        icons: [
          {
            src: '/icons/icon-192.png',
            sizes: '192x192',
            type: 'image/png',
            purpose: 'any',
          },
          {
            src: '/icons/icon-512.png',
            sizes: '512x512',
            type: 'image/png',
            purpose: 'any',
          },
          {
            src: '/icons/icon-192-maskable.png',
            sizes: '192x192',
            type: 'image/png',
            purpose: 'maskable',
          },
          {
            src: '/icons/icon-512-maskable.png',
            sizes: '512x512',
            type: 'image/png',
            purpose: 'maskable',
          },
        ],
      },
      workbox: {
        globPatterns: ['**/*.{js,css,html,svg,png,ico,webmanifest}'],
        navigateFallback: SHELL_ONLY_NAVIGATE_FALLBACK,
        navigateFallbackDenylist: SHELL_ONLY_NAVIGATE_FALLBACK_DENYLIST,
        runtimeCaching: SHELL_ONLY_RUNTIME_CACHING,
        cleanupOutdatedCaches: true,
        clientsClaim: true,
        skipWaiting: true,
      },
      devOptions: {
        enabled: false,
      },
    }),
  ],
  server: {
    proxy: {
      '/api': {
        target: apiTarget,
        changeOrigin: false,
      },
      '/healthz': {
        target: apiTarget,
        changeOrigin: false,
      },
    },
  },
  test: {
    environment: 'jsdom',
    setupFiles: ['./src/test/setup.ts'],
    restoreMocks: true,
    clearMocks: true,
    unstubGlobals: true,
  },
});
