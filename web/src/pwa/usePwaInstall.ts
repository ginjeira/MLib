import { useCallback, useEffect, useState } from 'react';
import {
  detectIosFromBrowser,
  isStandaloneMode,
  resolveInstallMode,
  type BeforeInstallPromptEvent,
  type InstallMode,
} from './install';

interface PwaInstallState {
  mode: InstallMode;
  isStandalone: boolean;
  isIos: boolean;
  promptAvailable: boolean;
  promptInstall: () => Promise<'accepted' | 'dismissed' | 'unavailable'>;
}

export function usePwaInstall(): PwaInstallState {
  const [promptEvent, setPromptEvent] = useState<BeforeInstallPromptEvent | null>(null);
  const [isStandalone, setIsStandalone] = useState<boolean>(() => isStandaloneMode());
  const [isIos] = useState<boolean>(() => detectIosFromBrowser());

  useEffect(() => {
    const handleBeforeInstallPrompt = (event: Event) => {
      event.preventDefault();
      setPromptEvent(event as BeforeInstallPromptEvent);
    };
    const handleInstalled = () => {
      setIsStandalone(true);
      setPromptEvent(null);
    };
    window.addEventListener('beforeinstallprompt', handleBeforeInstallPrompt);
    window.addEventListener('appinstalled', handleInstalled);
    return () => {
      window.removeEventListener('beforeinstallprompt', handleBeforeInstallPrompt);
      window.removeEventListener('appinstalled', handleInstalled);
    };
  }, []);

  const promptInstall = useCallback(async (): Promise<'accepted' | 'dismissed' | 'unavailable'> => {
    if (!promptEvent) return 'unavailable';
    const event = promptEvent;
    setPromptEvent(null);
    try {
      await event.prompt();
      const choice = await event.userChoice;
      if (choice.outcome === 'accepted') setIsStandalone(true);
      return choice.outcome;
    } catch {
      return 'dismissed';
    }
  }, [promptEvent]);

  return {
    mode: resolveInstallMode({
      standalone: isStandalone,
      ios: isIos,
      promptAvailable: promptEvent !== null,
    }),
    isStandalone,
    isIos,
    promptAvailable: promptEvent !== null,
    promptInstall,
  };
}
