import type { LucideIcon } from 'lucide-react';
import {
  Home,
  Library,
  ListChecks,
  Podcast,
  Radio,
  Search,
  Settings,
  Shield,
  Sparkles,
  UserRound,
} from 'lucide-react';
import type { TranslationKey } from '../i18n/translations';

export interface NavItem {
  to: string;
  labelKey: TranslationKey;
  icon: LucideIcon;
  end?: boolean;
  primaryMobile?: boolean;
}

export const navItems: NavItem[] = [
  { to: '/', labelKey: 'nav.home', icon: Home, end: true, primaryMobile: true },
  { to: '/library', labelKey: 'nav.library', icon: Library, primaryMobile: true },
  { to: '/search', labelKey: 'nav.search', icon: Search, primaryMobile: true },
  { to: '/smartmix', labelKey: 'nav.smartmix', icon: Sparkles, primaryMobile: true },
  { to: '/radio', labelKey: 'nav.radio', icon: Radio },
  { to: '/podcasts', labelKey: 'nav.podcasts', icon: Podcast },
  { to: '/onboarding', labelKey: 'nav.onboarding', icon: ListChecks },
  { to: '/account', labelKey: 'nav.account', icon: UserRound },
  { to: '/settings', labelKey: 'nav.settings', icon: Settings, primaryMobile: true },
];

export const adminNavItem: NavItem = {
  to: '/admin',
  labelKey: 'nav.admin',
  icon: Shield,
};

export const mobileNavItems = navItems.filter((item) => item.primaryMobile);
