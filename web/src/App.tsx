import { Route, Routes } from 'react-router-dom';
import { AdminRoute, ProtectedLayout } from './auth/guards';
import { HomePage } from './routes/HomePage';
import { LibraryPage } from './routes/LibraryPage';
import { PlaylistDetailPage } from './routes/PlaylistDetailPage';
import { AlbumDetailPage } from './routes/AlbumDetailPage';
import { ArtistDetailPage } from './routes/ArtistDetailPage';
import { SearchPage } from './routes/SearchPage';
import { SmartMixPage } from './routes/SmartMixPage';
import { RadioPage } from './routes/RadioPage';
import { PodcastsPage } from './routes/PodcastsPage';
import { SettingsPage } from './routes/SettingsPage';
import { NotFoundPage } from './routes/NotFoundPage';
import { LoginPage } from './routes/LoginPage';
import { BootstrapPage } from './routes/BootstrapPage';
import { InvitePage } from './routes/InvitePage';
import { OnboardingPage } from './routes/OnboardingPage';
import { AdminPage } from './routes/AdminPage';
import { AccountPage } from './routes/AccountPage';
import type { PlayerEngine } from './audio/engine';

export interface AppProps {
  playerEngine?: PlayerEngine;
  playerEngineFactory?: (profileId: string | null) => PlayerEngine;
}

export function App({ playerEngine, playerEngineFactory }: AppProps = {}) {
  return (
    <Routes>
      <Route path="login" element={<LoginPage />} />
      <Route path="bootstrap" element={<BootstrapPage />} />
      <Route path="invite" element={<InvitePage />} />
      <Route element={<ProtectedLayout playerEngine={playerEngine} playerEngineFactory={playerEngineFactory} />}>
        <Route index element={<HomePage />} />
        <Route path="library" element={<LibraryPage />} />
        <Route path="library/playlists/:playlistId" element={<PlaylistDetailPage />} />
        <Route path="library/albums/:albumId" element={<AlbumDetailPage />} />
        <Route path="library/artists/:artistId" element={<ArtistDetailPage />} />
        <Route path="search" element={<SearchPage />} />
        <Route path="smartmix" element={<SmartMixPage />} />
        <Route path="radio" element={<RadioPage />} />
        <Route path="podcasts" element={<PodcastsPage />} />
        <Route path="settings" element={<SettingsPage />} />
        <Route path="onboarding" element={<OnboardingPage />} />
        <Route path="account" element={<AccountPage />} />
        <Route
          path="admin"
          element={
            <AdminRoute>
              <AdminPage />
            </AdminRoute>
          }
        />
        <Route path="*" element={<NotFoundPage />} />
      </Route>
    </Routes>
  );
}
