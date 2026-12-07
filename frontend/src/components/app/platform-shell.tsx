'use client';
import { Accessibility, Banknote, Building2, CircleSlash, Clapperboard, Film, CreditCard, Gauge, HardDrive, Inbox, Layers, Mail, Palette, Receipt, ScrollText, Server, Shapes, Sparkles, Ticket, Video, KeyRound, ScanText } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { usePathname, useRouter } from 'next/navigation';
import type { ReactNode } from 'react';
import { NavigateProvider, useNavigate } from '@/lib/nav/use-navigate';
import { useWithdrawalCounts } from '@/lib/platform-withdrawals/hooks';
import { AppShell } from './app-shell';
import { group, type NavSection } from './nav-config';
import { useLocaleSeed } from './use-locale-seed';
import { SUPPORTED_LOCALES } from '@/lib/i18n/locale';
import { browserStorage, clearAllQuizStorage } from '@/lib/quiz/browser-storage';
import type { MeResponse } from '@/lib/tenant/types';

export interface PlatformShellProps {
  me: MeResponse;
  /** Administrator's language when there is no `av_locale` cookie yet (see `useLocaleSeed`). */
  initialLocale?: string;
  children: ReactNode;
}

/**
 * Platform console shell. Unlike `TenantShell` it does not mount `useSessionKeepAlive`: platform accounts have no
 * refresh token (the access token lasts 1 h) and the proxy sends expired sessions to /login.
 */
export function PlatformShell(props: PlatformShellProps) {
  return <NavigateProvider><PlatformShellContent {...props} /></NavigateProvider>;
}

function PlatformShellContent({ me, initialLocale, children }: PlatformShellProps) {
  const t = useTranslations('nav');
  const pathname = usePathname();
  const router = useRouter();
  const navigate = useNavigate();
  useLocaleSeed(initialLocale, me.id);
  // Portal counter (spec C §7, R14): requests to review; if the request fails there is no pill.
  const { data: counts } = useWithdrawalCounts();
  const pendingWithdrawals = counts?.requested ?? 0;

  const nav: NavSection[] = [{
    id: 'platform',
    label: t('platform'),
    items: [
      { href: '/console/tenants', label: t('tenants'), icon: Building2 },
      ...group('platform.appearance', t('groupAppearance'), Palette, [
        { href: '/console/themes', label: t('themes'), icon: Palette },
        { href: '/console/design', label: t('design'), icon: Shapes },
      ]),
      ...group('platform.services', t('groupServices'), Server, [
        { href: '/console/settings/storage', label: t('storage'), icon: HardDrive },
        { href: '/console/settings/bunny', label: t('bunny'), icon: Clapperboard },
        { href: '/console/settings/video-service', label: t('videoService'), icon: Film },
        { href: '/console/settings/ocr-test', label: t('ocrTest'), icon: ScanText },
        { href: '/console/settings/realtimekit', label: t('realtimekit'), icon: Video },
        { href: '/console/settings/nexora', label: t('nexora'), icon: Video },
        { href: '/console/settings/material', label: t('materialQuotas'), icon: Gauge },
        { href: '/console/settings/mail', label: t('mail'), icon: Mail },
        { href: '/console/settings/sso', label: t('sso'), icon: KeyRound },
        { href: '/console/settings/accessibility', label: t('accessibility'), icon: Accessibility },
        { href: '/console/settings/paypal', label: t('paypal'), icon: CreditCard },
        { href: '/console/settings/pagoplux', label: t('pagoplux'), icon: CreditCard },
        { href: '/console/ai', label: t('ai'), icon: Sparkles, also: ['/console/settings/ai'] },
      ]),
      ...group('platform.billing', t('groupBilling'), CreditCard, [
        { href: '/console/billing/plans', label: t('billingPlans'), icon: Layers },
        { href: '/console/billing/subscriptions', label: t('billingSubscriptions'), icon: Building2 },
        { href: '/console/billing/payments', label: t('billingPayments'), icon: Receipt },
        { href: '/console/billing/pagoplux', label: t('billingPagoPlux'), icon: Inbox },
        { href: '/console/billing/withdrawals', label: t('billingWithdrawals'), icon: Banknote, pill: pendingWithdrawals > 0 ? String(pendingWithdrawals) : undefined },
        { href: '/console/billing/pending-cancellations', label: t('billingPendingCancellations'), icon: CircleSlash },
        { href: '/console/billing/coupons', label: t('billingCoupons'), icon: Ticket },
      ]),
      { href: '/console/audit', label: t('audit'), icon: ScrollText },
    ],
  }];
  const logout = async () => {
    clearAllQuizStorage(browserStorage());   // same browser as the institution's: leaves no exam answers
    await fetch('/bff/auth/logout', { method: 'POST', credentials: 'same-origin' }).catch(() => undefined);
    navigate.replace('/login');
    router.refresh();
  };
  return (
    <AppShell nav={nav} user={{ name: me.displayName, email: me.email }} brand={{ name: 'Aulas Virtuales' }} navStyle="sidebar" currentPath={pathname}
      onLogout={logout} profileHref={null} supportedLocales={SUPPORTED_LOCALES}>
      {children}
    </AppShell>
  );
}
