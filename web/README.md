# MLib Web

MLib Web is the installable web/PWA foundation for the MLib music library. It is an independent, clean-room React implementation with its own MLib identity and assets. It lives in `web/` outside Gradle and does not modify the Android, desktop, shared or server Gradle modules.

## Requirements

- Node.js 24 (pinned in `.nvmrc` and CI)
- npm with the committed `package-lock.json`

## Scripts

Run from `web/`:

| Command | Purpose |
| --- | --- |
| `npm ci` | Reproducible install from `package-lock.json` |
| `npm run dev` | Vite dev server with `/api` and `/healthz` proxied to `http://127.0.0.1:8080` |
| `npm run build` | Production build to `dist/` plus manifest and service worker |
| `npm run preview` | Preview the production build |
| `npm run typecheck` | TypeScript strict check (`tsc --noEmit`) |
| `npm test -- --run` | Vitest + jsdom + Testing Library suite |
| `npm run test:watch` | Vitest watch mode |

The dev proxy is same-origin from the browser's perspective, so no CORS is needed. `VITE_API_BASE` defaults to an empty same-origin base; set it only when the API is mounted under another same-origin prefix.

## Current scope (W5.0 foundation)

- React 19, Vite, TypeScript strict, React Router, lucide-react and `vite-plugin-pwa`.
- Responsive MLib shell: desktop sidebar, mobile bottom navigation and mobile drawer, MLib mark and wordmark, top-bar search form, idle mini-player dock.
- Routes: Home, Library, Search, SmartMix, Radio, Podcasts, Settings and NotFound, with honest placeholder states and no fake library data.
- PT-PT (default) and EN translations for all visible strings, persisted in `localStorage` under `mlib.locale`.
- Light, dark and system themes persisted under `mlib.theme`, with `data-theme` and `color-scheme` applied to the document.
- Accessible basics: skip link, landmarks, visible focus styles, ARIA labels/state, keyboard-dismissable drawer/dialog and 48 px minimum target tokens.
- CSS design tokens, system font stack and responsive layout; no external font or image requests.
- Typed fetch API client (`src/api/`) with same-origin default, timeout/abort handling, error-envelope parsing, `getVersion` (`GET /api/version`), `getHealth` (`GET /healthz`) and TODO seams for W5.1 auth/CSRF.
- Settings → About checks `/api/version` and `/healthz` with loading, error, retry and success states.
- PWA manifest and original MLib icons (192/512 any and maskable, 180 apple-touch-icon, SVG mark), iOS meta tags and install guidance. Service worker uses `autoUpdate` and is shell-only: it never caches `/api/*`, `/healthz` or streams.
- Vitest + jsdom + Testing Library tests covering routes/navigation, i18n/theme persistence, API client success/error/timeout/abort, PWA/iOS logic, shell-only SW policy, accessibility basics and Settings server status states.

Web Audio, Media Session, real library data, auth/onboarding, offline IndexedDB and SmartMix/radio/podcasts integration belong to later W5 slices (W5.1–W5.5). The idle mini-player is intentionally disabled until the playback phase.

## Structure

```text
web/
  public/icons/        original MLib SVG and PNG app icons
  src/api/             typed fetch client, error envelope and contract types
  src/audio/           idle mini-player dock
  src/components/      shell, navigation, accessibility and shared UI
  src/i18n/            PT-PT/EN translations and provider
  src/pwa/             install prompt/iOS guidance logic and SW policy
  src/routes/          route screens
  src/styles/          design tokens and responsive global styles
  src/test/            Vitest setup and tests
  src/theme/           light/dark/system theme provider
  NOTICE               third-party notices and clean-room statement
```

## PWA and offline boundaries

- The manifest declares `standalone` display, `start_url`/`scope` `/`, theme/background colours and MLib icons (`any` and `maskable`).
- `src/pwa/swPolicy.ts` is shared by `vite.config.ts` and tests: runtime caching is empty and navigation fallback is denied for `/api/*` and `/healthz`. Only the app shell is precached.
- The install button uses a captured `beforeinstallprompt` event on supporting browsers. On iPhone/iPad it shows Share → Add to Home Screen guidance; other browsers get a generic browser-menu guide. Standalone/installed state is detected from display mode and `navigator.standalone`.
- No native in-car integration is included or promised. The browser stores only UI preferences; it never stores Telegram credentials, session strings or stream tokens.

## Testing

```sh
npm ci
npm run typecheck
npm test -- --run
npm run build
```

The CI job in `.github/workflows/mlib-baseline.yml` runs the same Node 24 commands with `npm ci`. `web/**` is included in the baseline workflow path filters.

## Clean-room and third-party notices

The UI, layout and icons in `web/` are original MLib clean-room work; no third-party music-player code or assets are copied. The MLib project is MIT-licensed (see root `LICENSE`). Direct dependency versions and licenses are listed in `NOTICE` and locked in `package-lock.json`. Third-party libraries retain their own licenses; generated PWA assets include Workbox runtime code under its MIT license.
