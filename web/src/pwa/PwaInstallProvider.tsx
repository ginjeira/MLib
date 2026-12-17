import {
  createContext,
  useCallback,
  useContext,
  useMemo,
  useState,
  type ReactNode,
} from 'react';
import { usePwaInstall } from './usePwaInstall';
import { PwaGuidanceDialog } from './PwaGuidanceDialog';
import type { InstallMode } from './install';

interface PwaInstallContextValue {
  mode: InstallMode;
  promptInstall: () => Promise<'accepted' | 'dismissed' | 'unavailable'>;
  openGuidance: () => void;
}

const PwaInstallContext = createContext<PwaInstallContextValue | null>(null);

export function PwaInstallProvider({ children }: { children: ReactNode }) {
  const { mode, promptInstall } = usePwaInstall();
  const [guidanceOpen, setGuidanceOpen] = useState(false);
  const openGuidance = useCallback(() => setGuidanceOpen(true), []);
  const closeGuidance = useCallback(() => setGuidanceOpen(false), []);

  const value = useMemo(
    () => ({ mode, promptInstall, openGuidance }),
    [mode, promptInstall, openGuidance],
  );

  return (
    <PwaInstallContext.Provider value={value}>
      {children}
      <PwaGuidanceDialog open={guidanceOpen} mode={mode} onClose={closeGuidance} />
    </PwaInstallContext.Provider>
  );
}

export function usePwaInstallContext(): PwaInstallContextValue {
  const value = useContext(PwaInstallContext);
  if (!value) throw new Error('usePwaInstallContext must be used within PwaInstallProvider');
  return value;
}
