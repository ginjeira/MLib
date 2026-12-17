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

## Current scope (W5.0 foundation + W5.1a auth/access UI + W5.1b onboarding wizard)

- React 19, Vite, TypeScript strict, React Router, lucide-react, `qrcode` (MIT, QR SVG/data URL rendering) and `vite-plugin-pwa`.
- Responsive MLib shell: desktop sidebar, mobile bottom navigation and mobile drawer, MLib mark and wordmark, top-bar search form, idle mini-player dock.
- Routes: Home, Library, Search, SmartMix, Radio, Podcasts, Settings and NotFound, with honest placeholder states and no fake library data.
- PT-PT (default) and EN translations for all visible strings, persisted in `localStorage` under `mlib.locale`.
- Light, dark and system themes persisted under `mlib.theme`, with `data-theme` and `color-scheme` applied to the document.
- Accessible basics: skip link, landmarks, visible focus styles, ARIA labels/state, keyboard-dismissable drawer/dialog and 48 px minimum target tokens.
- CSS design tokens, system font stack and responsive layout; no external font or image requests.
- Typed fetch API client (`src/api/`) with same-origin default, timeout/abort handling, error-envelope parsing, `getVersion` (`GET /api/version`), `getHealth` (`GET /healthz`), W5.1 auth/admin methods and the full W5.1b onboarding contract with in-memory CSRF support.
- Settings → About checks `/api/version` and `/healthz` with loading, error, retry and success states.
- PWA manifest and original MLib icons (192/512 any and maskable, 180 apple-touch-icon, SVG mark), iOS meta tags and install guidance. Service worker uses `autoUpdate` and is shell-only: it never caches `/api/*`, `/healthz` or streams.
- Vitest + jsdom + Testing Library tests covering routes/navigation, i18n/theme persistence, API client success/error/timeout/abort, PWA/iOS logic, shell-only SW policy, accessibility basics and Settings server status states.
- W5.1a auth/access UI: login with TOTP challenge, first-run bootstrap with one-time TOTP secret/otpauth URI display, invite acceptance, admin account management, account/settings summary, logout, route guards and PT-PT/EN strings for every new flow.
- W5.1b onboarding wizard: state-driven Telegram linking (start, phone, code with resend countdown, 2FA password, QR mode with QR SVG/data URL and link fallback, QR polling, cancel, reset), bot check/start panel, destination chat search/selection with `canPost` blocking, optional CloudSync restore/skip with recovery code, source search/multi-select persisted from server state, indexing progressbar polling with backoff/retry, completion summary and continue-to-app, plus legacy status-shape fallback.
- Extended API client/types for the auth and onboarding contracts: `credentials: 'include'`, timeout/abort, `ApiError` with status/code/message/retryAfter, in-memory CSRF token, and typed methods for every onboarding status/mutation/chat endpoint.

Web Audio, Media Session, real library data, offline IndexedDB and SmartMix/radio/podcasts integration belong to later W5 slices. The idle mini-player is intentionally disabled until the playback phase.

## Authentication and access contract

The Web client is same-origin with the server API (`/api/*`). Session cookies are set and cleared by the server as `HttpOnly; Secure; SameSite=Lax`; browser code never reads or writes session cookies, session tokens, CSRF tokens, passwords, bootstrap tokens, invite tokens or TOTP secrets to `localStorage` or `sessionStorage`. Only non-sensitive UI preferences (`mlib.locale`, `mlib.theme`) are persisted.

### Endpoints used

| Method and path | Purpose |
| --- | --- |
| `GET /api/auth/session` | Restores the session: `{authenticated:false, bootstrapRequired}` or `{authenticated:true, bootstrapRequired:false, account, profile, csrfToken, setupRequired}` |
| `POST /api/auth/bootstrap` | Creates the first administrator from `{token, username, displayName, password}`; returns account/profile/CSRF plus one-time `totp:{secret, otpauthUri}` |
| `POST /api/auth/login` | `{username, password, totp?}`; handles `totp_required`, `invalid_totp`, `invalid_credentials` and `429 rate_limited` with `Retry-After` |
| `POST /api/auth/logout` | Authenticated write with CSRF; clears the server cookie and local auth state |
| `POST /api/auth/invite/accept` | `{token, password, displayName?}`; auto-login on success, `invalid_invite` on failure |
| `GET /api/admin/accounts` | Lists accounts with role, status, setup state and profile metadata (admin only) |
| `POST /api/admin/accounts` | Creates an account and one-time invite `{token, expiresAt, acceptPath}` (admin only) |
| `POST /api/admin/accounts/{id}/disable`, `/enable`, `/revoke-sessions` | Admin mutations with CSRF and confirmation for session revocation |
| `GET /api/onboarding/status` | Authenticated onboarding state (`pending_telegram → pending_destination → pending_sources → ready`) with Telegram/bot/destination/source/CloudSync/indexing rich state and legacy-shape fallback |
| `POST /api/onboarding/telegram/start`, `/phone`, `/code`, `/code/resend`, `/password`, `/qr`, `/qr/cancel`, `/logout` | Telegram linking mutations (`{}`, `{phone}`, `{code}`, `{}`, `{password}`, `{}`, `{}`, `{}`), returning the updated status |
| `POST /api/onboarding/bot/check`, `/bot/start` | Bot presence check and explicit `/start` request, returning the updated status |
| `POST /api/onboarding/destination` | Saves `{chatId}` destination and advances to `pending_sources` |
| `POST /api/onboarding/cloud-sync` | `{mode, recoveryCode?}` with `mode` `"skip"` or `"restore"` (optional backup skip/restore) |
| `POST /api/onboarding/sources` | Saves `{sourceIds}` and starts indexing |
| `POST /api/onboarding/complete` | Completes setup and returns status `ready` |
| `GET /api/onboarding/chats?role=destination&#124;source&query=` | Searches Telegram chats for destination/source pickers |

Existing `/api/version` and `/healthz` remain unchanged. Errors use the envelope `{"error":{"code":"...","message":"..."}}` and are mapped to `ApiError` (`status`, `code`, `message`, optional `retryAfter` seconds).

### CSRF and security notes

- Every fetch uses `credentials: 'include'` so the HttpOnly cookie is sent on same-origin requests.
- The CSRF token from session/auth responses is held only in memory by the API client. Authenticated POST writes send it as `X-CSRF-Token`; public bootstrap/login/invite requests do not send it. The client clears the token on logout and when the session resolves as anonymous.
- `AuthProvider` exposes `loading` / `anonymous` / `authenticated` states and `account`, `profile`, `csrfToken`, `setupRequired`, `bootstrapRequired`, `refresh`, `login`, `bootstrap`, `acceptInvite` and `logout`. Logout clears auth state, tokens and in-memory caches, dispatches `mlib:logout` for future cache hooks, and navigates to `/login`.
- Route guards: bootstrap-required installs are sent to `/bootstrap`; anonymous protected routes are sent to `/login` while preserving the requested path/search for post-login return; setup-required profiles are sent to `/onboarding` except `/settings`, `/account`, `/admin` and `/onboarding`; `/admin` renders a forbidden state for non-admin roles. `/login`, `/bootstrap` and `/invite` are public, with `/invite` always reachable by invited users.
- Admin invite links are built as absolute URLs from `window.location.origin` + `acceptPath`, displayed with a copy button, and tokens are kept only in component state (shown once; not persisted).
- The onboarding wizard treats the server status as the source of truth. The browser never handles Telegram apiId/apiHash/session strings or stream tokens; only public bot usernames, masked phone numbers and QR invite links returned by the server are displayed.
- Phone, verification code, 2FA password, recovery code and QR link/data URL are held in component state only, cleared after submit/unmount/step changes and never written to `localStorage`/`sessionStorage`. Only UI preferences (`mlib.locale`, `mlib.theme`) are persisted.
- QR codes are rendered client-side from `telegram.qr.link` as an SVG data URL with a text/link fallback using the MIT-licensed `qrcode` package. QR polling runs every ~1.5s while `waiting_qr`; indexing polling runs while `indexing.active`, both with backoff on errors, abort/cleanup on unmount and state transitions.
- Onboarding errors map `invalid_phone`, `invalid_code`, `invalid_password`, `flood_wait`, `rate_limited` (with `Retry-After` countdown), `telegram_busy`, `expired`, `bot_not_checked`, `invalid_state`, `setup_required`, network/session errors and generic failures to PT-PT/EN messages. `401` refreshes the session through `AuthProvider` (anonymous sessions redirect to `/login`).
- When onboarding completes or status polling transitions to `ready`, the wizard calls `useAuth().refresh()` so the route guard releases setup-required profiles; the completion summary links to `/`.

### Remaining integration TODOs

- End-to-end browser smoke against a running server backend for the onboarding/Telegram/bot/CloudSync/indexing flows (session cookie attributes, CSRF, Retry-After and polling behavior); component tests mock `fetch`.
- Live Telegram/bot/CloudSync/indexing integration validation remains owned by the server runtime and the owner environment; the web wizard is implemented against the agreed Wave 3 contract.

## Auth/access UI routes

- `/login`: username/password, TOTP challenge when `totp_required`, generic credential errors, rate-limit retry message, bootstrap link, friendly session-check error/retry; no self-registration.
- `/bootstrap`: token/username/displayName/password + confirmation, 12-character minimum validation, `bootstrap_already_completed` handling, one-time TOTP secret/otpauth URI with copy controls and warning, then continue into onboarding.
- `/invite?token=...`: optional display name, password + confirmation with new-password autocomplete, missing/invalid/expired states, auto-login into onboarding/app.
- `/onboarding`: state-driven wizard for Telegram linking (phone/code/2FA/QR with polling), bot check/start, destination picker, optional CloudSync restore/skip, source multi-select, indexing progress, completion summary and continue-to-app; step list with text statuses/ARIA current step, refresh, logout and PT-PT/EN/accessibility coverage.
- `/admin`: admin-only account table, listener invite creation with absolute link/copy/dismiss, disable/enable, revoke sessions confirmation, load/create/action errors including self/last-admin server errors.
- `/settings` and `/account`: account name/username/role/profile/setup state, onboarding link and logout; shell/topbar/nav show account identity, admin link for admins, onboarding link/status and logout.

## Structure

```text
web/
  public/icons/        original MLib SVG and PNG app icons
  src/api/             typed fetch client, error envelope/auth contract types, CSRF handling
  src/audio/           idle mini-player dock
  src/auth/            AuthProvider/context, route guards and auth loading screen
  src/components/      shell, navigation, forms, dialogs, copy controls, accessibility and shared UI
  src/components/onboarding/  state-driven onboarding wizard panels
  src/i18n/            PT-PT/EN translations and provider
  src/pwa/             install prompt/iOS guidance logic and SW policy
  src/routes/          shell routes, login/bootstrap/invite/onboarding/admin/account/forbidden screens
  src/styles/          design tokens and responsive global styles
  src/test/            Vitest setup, mocks and auth/admin/API/PWA/accessibility/onboarding tests
  src/utils/           clipboard, labels, setup-state, invite URL, onboarding normalization/errors and QR helpers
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
