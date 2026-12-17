import { Route, Routes } from 'react-router-dom';
import { AppShell } from './components/AppShell';
import { HomePage } from './routes/HomePage';
import { LibraryPage } from './routes/LibraryPage';
import { SearchPage } from './routes/SearchPage';
import { SmartMixPage } from './routes/SmartMixPage';
import { RadioPage } from './routes/RadioPage';
import { PodcastsPage } from './routes/PodcastsPage';
import { SettingsPage } from './routes/SettingsPage';
import { NotFoundPage } from './routes/NotFoundPage';

export function App() {
  return (
    <Routes>
      <Route element={<AppShell />}>
        <Route index element={<HomePage />} />
        <Route path="library" element={<LibraryPage />} />
        <Route path="search" element={<SearchPage />} />
        <Route path="smartmix" element={<SmartMixPage />} />
        <Route path="radio" element={<RadioPage />} />
        <Route path="podcasts" element={<PodcastsPage />} />
        <Route path="settings" element={<SettingsPage />} />
        <Route path="*" element={<NotFoundPage />} />
      </Route>
    </Routes>
  );
}
