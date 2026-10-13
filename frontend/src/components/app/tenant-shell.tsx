'use client';
import { BookOpen, FolderTree, DatabaseBackup, Globe, Home, LayoutTemplate, Palette, Settings, Shapes, ShieldCheck, Users, UsersRound, Wrench } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { usePathname, useRouter } from 'next/navigation';
import type { ReactNode } from 'react';
import { NavigateProvider, useNavigate } from '@/lib/nav/use-navigate';
import { NotificationBell } from '@/components/notifications/notification-bell';
import { AppShell } from './app-shell';
import { useLocaleSeed } from './use-locale-seed';
import type { NavSection } from './nav-config';
import { useToast } from '@/components/ui';
import { api } from '@/lib/api/client';
import { useSessionKeepAlive } from '@/lib/auth/client';
import { clearUploads } from '@/lib/material/video-uploads';
import type { MeResponse } from '@/lib/tenant/types';

const can = (me: MeResponse, c: string) => me.capabilities.includes(c);

export interface TenantShellProps {
  me: MeResponse;
  brand: { name: string; logoUrl?: string | null };
  navStyle: 'sidebar' | 'topbar';
  supportedLocales: readonly string[];
  /** Idioma del usuario cuando aún no hay cookie `av_locale`: se publica una vez por sesión del navegador y se refresca. */
  initialLocale?: string;
  /** Franja sobre el shell (aviso de mantenimiento para administradores). */
  banner?: ReactNode;
  children: ReactNode;
}

/** El proveedor de navegación envuelve todo el shell: sobrevive a los diálogos, a la paleta y al cierre de sesión, que navegan y se desmontan. */
export function TenantShell(props: TenantShellProps) {
  return <NavigateProvider><TenantShellContent {...props} /></NavigateProvider>;
}

function TenantShellContent({ me, brand, navStyle, supportedLocales, initialLocale, banner, children }: TenantShellProps) {
  const t = useTranslations('nav');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const pathname = usePathname();
  const router = useRouter();
  const navigate = useNavigate();
  useSessionKeepAlive();

  useLocaleSeed(initialLocale, me.id);

  // Aula del estudiante: pantalla completa, sin AppShell. Se conservan la sesión (keep-alive) y el idioma (semilla de locale) porque viven aquí.
  // Compromiso asumido: en el aula NO hay campana de notificaciones, aviso de mantenimiento, NavigationFeedback, enlace «saltar al contenido»
  // ni paleta de comandos (todo eso vive en AppShell); el aula ofrece su propia cabecera con «Volver al curso».
  if (/^\/courses\/[^/]+\/learn(\/|$)/.test(pathname)) return <>{children}</>;

  const admin: NavSection['items'] = [];
  if (can(me, 'tenant:settings:manage')) admin.push({ href: '/admin/settings', label: t('settings'), icon: Settings });
  if (can(me, 'tenant:domains:manage')) admin.push({ href: '/admin/domains', label: t('domains'), icon: Globe });
  if (can(me, 'users:view')) admin.push({ href: '/admin/users', label: t('users'), icon: Users }, { href: '/admin/roles', label: t('roles'), icon: ShieldCheck });
  if (can(me, 'tenant:theme:manage')) admin.push({ href: '/admin/theme', label: t('theme'), icon: Palette }, { href: '/design', label: t('design'), icon: Shapes });
  if (can(me, 'tenant:site:manage')) admin.push({ href: '/admin/site', label: t('site'), icon: LayoutTemplate });
  if (can(me, 'tenant:maintenance:manage')) admin.push({ href: '/admin/maintenance', label: t('maintenance'), icon: Wrench });
  if (can(me, 'category:manage')) admin.push({ href: '/admin/categories', label: t('categories'), icon: FolderTree });
  if (can(me, 'cohort:view')) admin.push({ href: '/admin/cohorts', label: t('cohorts'), icon: UsersRound });
  if (can(me, 'backup:manage')) admin.push({ href: '/admin/backups', label: t('backups'), icon: DatabaseBackup });
  const workspace: NavSection['items'] = [{ href: '/', label: t('home'), icon: Home, exact: true }];
  if (can(me, 'course:browse')) workspace.push({ href: '/courses', label: t('courses'), icon: BookOpen });
  const nav: NavSection[] = [{ label: t('workspace'), items: workspace }];
  if (admin.length) nav.push({ label: t('admin'), items: admin });

  const logout = async () => {
    clearUploads();                                    // las subidas de vídeo no sobreviven a la sesión
    await fetch('/bff/auth/logout', { method: 'POST', credentials: 'same-origin' }).catch(() => undefined);
    navigate.replace('/login');
    router.refresh();
  };
  // Sincroniza la preferencia de idioma del usuario cuando puede editarse (PATCH exige users:manage; ver spec §8).
  const onLocaleChange = can(me, 'users:manage')
    ? async (l: string) => {
      try { await api.patch(`tenant/users/${me.id}`, { locale: l }); } catch { toast({ title: te('generic'), tone: 'danger' }); }
    }
    : undefined;
  return (
    <AppShell nav={nav} user={{ name: me.displayName, email: me.email }} brand={brand} navStyle={navStyle} currentPath={pathname} banner={banner} notifications={<NotificationBell />} onLogout={logout} supportedLocales={supportedLocales} onLocaleChange={onLocaleChange}>
      {children}
    </AppShell>
  );
}
