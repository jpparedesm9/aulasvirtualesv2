'use client';
import { Globe, Home, Palette, Settings, Shapes, ShieldCheck, Users } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { usePathname, useRouter } from 'next/navigation';
import { useEffect, type ReactNode } from 'react';
import { AppShell } from './app-shell';
import type { NavSection } from './nav-config';
import { useToast } from '@/components/ui';
import { api } from '@/lib/api/client';
import { useSessionKeepAlive } from '@/lib/auth/client';
import type { MeResponse } from '@/lib/tenant/types';

const can = (me: MeResponse, c: string) => me.capabilities.includes(c);
const LOCALE_SYNCED = 'av_locale_synced';

export interface TenantShellProps {
  me: MeResponse;
  brand: { name: string; logoUrl?: string | null };
  navStyle: 'sidebar' | 'topbar';
  supportedLocales: readonly string[];
  /** Idioma del usuario cuando aún no hay cookie `av_locale`: se publica una vez por sesión del navegador y se refresca. */
  initialLocale?: string;
  children: ReactNode;
}

export function TenantShell({ me, brand, navStyle, supportedLocales, initialLocale, children }: TenantShellProps) {
  const t = useTranslations('nav');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const pathname = usePathname();
  const router = useRouter();
  useSessionKeepAlive();

  // `cookies().set` no es posible en un layout: la cookie de idioma se siembra desde el cliente, una vez por usuario y pestaña.
  useEffect(() => {
    if (!initialLocale) return;
    try { if (sessionStorage.getItem(LOCALE_SYNCED) === me.id) return; } catch { /* storage bloqueado: se reintenta en la siguiente carga */ }
    void fetch('/bff/locale', { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ locale: initialLocale }), credentials: 'same-origin' })
      .then((r) => {
        if (!r.ok) return;
        try { sessionStorage.setItem(LOCALE_SYNCED, me.id); } catch { /* idem */ }
        router.refresh();
      })
      .catch(() => undefined);
  }, [initialLocale, me.id, router]);

  const admin: NavSection['items'] = [];
  if (can(me, 'tenant:settings:manage')) admin.push({ href: '/admin/settings', label: t('settings'), icon: Settings });
  if (can(me, 'tenant:domains:manage')) admin.push({ href: '/admin/domains', label: t('domains'), icon: Globe });
  if (can(me, 'users:view')) admin.push({ href: '/admin/users', label: t('users'), icon: Users }, { href: '/admin/roles', label: t('roles'), icon: ShieldCheck });
  if (can(me, 'tenant:theme:manage')) admin.push({ href: '/admin/theme', label: t('theme'), icon: Palette }, { href: '/design', label: t('design'), icon: Shapes });
  const nav: NavSection[] = [{ label: t('workspace'), items: [{ href: '/', label: t('home'), icon: Home, exact: true }] }];
  if (admin.length) nav.push({ label: t('admin'), items: admin });

  const logout = async () => {
    await fetch('/bff/auth/logout', { method: 'POST', credentials: 'same-origin' }).catch(() => undefined);
    router.replace('/login');
    router.refresh();
  };
  // Sincroniza la preferencia de idioma del usuario cuando puede editarse (PATCH exige users:manage; ver spec §8).
  const onLocaleChange = can(me, 'users:manage')
    ? async (l: string) => {
      try { await api.patch(`tenant/users/${me.id}`, { locale: l }); } catch { toast({ title: te('generic'), tone: 'danger' }); }
    }
    : undefined;
  return (
    <AppShell nav={nav} user={{ name: me.displayName, email: me.email }} brand={brand} navStyle={navStyle} currentPath={pathname} onLogout={logout} supportedLocales={supportedLocales} onLocaleChange={onLocaleChange}>
      {children}
    </AppShell>
  );
}
