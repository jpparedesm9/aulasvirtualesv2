'use client';
import { Award, BookOpen, Banknote, Building2, CalendarDays, CreditCard, FolderTree, DatabaseBackup, Globe, GraduationCap, Home, LayoutTemplate, ListChecks, LogIn, Palette, Settings, Shapes, ShieldCheck, UserPlus, Users, UsersRound, Wallet, Wrench } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { usePathname, useRouter } from 'next/navigation';
import { lazy, Suspense, useState, type ReactNode } from 'react';
import { NavigateProvider, useNavigate } from '@/lib/nav/use-navigate';
import { NotificationBell } from '@/components/notifications/notification-bell';
import { AppShell } from './app-shell';
import { useLocaleSeed } from './use-locale-seed';
import { group, type NavEntry, type NavItemDef, type NavSection } from './nav-config';
import { useToast } from '@/components/ui';
import { api } from '@/lib/api/client';
import { useSessionKeepAlive } from '@/lib/auth/client';
import { clearUploads } from '@/lib/material/video-uploads';
import { browserStorage, clearAllQuizStorage, hasPendingQuizAnswers } from '@/lib/quiz/browser-storage';
import { clearAllScormStorage } from '@/lib/scorm/browser-storage';
import type { MeResponse } from '@/lib/tenant/types';

const can = (me: MeResponse, c: string) => me.capabilities.includes(c);

// Solo se monta si al cerrar sesión quedan respuestas de examen sin enviar: en su propio chunk, fuera del presupuesto de cada ruta.
const LogoutPendingAnswersDialog = lazy(() => import('./logout-pending-answers-dialog').then((m) => ({ default: m.LogoutPendingAnswersDialog })));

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
  const [confirmLogout, setConfirmLogout] = useState(false);

  // Aula del estudiante y reproductor SCORM: pantalla completa, sin AppShell. Se conservan la sesión (keep-alive) y el idioma (semilla de
  // locale) porque viven aquí. Compromiso asumido: ahí NO hay campana de notificaciones, aviso de mantenimiento, NavigationFeedback, enlace
  // «saltar al contenido» ni paleta de comandos (todo eso vive en AppShell); el aula ofrece su propia cabecera con «Volver al curso» y el
  // reproductor, «Volver al aula».
  if (/^\/courses\/[^/]+\/(learn(\/|$)|scorm\/[^/]+\/?$)/.test(pathname)) return <>{children}</>;

  const institution: NavItemDef[] = [];
  if (can(me, 'tenant:settings:manage')) institution.push({ href: '/admin/settings', label: t('settings'), icon: Settings });
  if (can(me, 'tenant:settings:manage')) institution.push({ href: '/admin/sign-in', label: t('signIn'), icon: LogIn });
  if (can(me, 'tenant:domains:manage')) institution.push({ href: '/admin/domains', label: t('domains'), icon: Globe });
  if (can(me, 'billing:manage')) institution.push({ href: '/admin/billing', label: t('billing'), icon: CreditCard });
  if (can(me, 'membership:manage')) institution.push({ href: '/admin/membership', label: t('membership'), icon: UserPlus }, { href: '/admin/income', label: t('income'), icon: Wallet });
  // «Retiros»: solo el administrador principal (capability `withdrawal:manage`), no los roles MANAGER personalizados.
  if (can(me, 'withdrawal:manage')) institution.push({ href: '/admin/withdrawals', label: t('withdrawals'), icon: Banknote });
  if (can(me, 'tenant:maintenance:manage')) institution.push({ href: '/admin/maintenance', label: t('maintenance'), icon: Wrench });
  if (can(me, 'backup:manage')) institution.push({ href: '/admin/backups', label: t('backups'), icon: DatabaseBackup });
  const people: NavItemDef[] = [];
  if (can(me, 'users:view')) people.push({ href: '/admin/users', label: t('users'), icon: Users }, { href: '/admin/roles', label: t('roles'), icon: ShieldCheck });
  if (can(me, 'cohort:view')) people.push({ href: '/admin/cohorts', label: t('cohorts'), icon: UsersRound });
  const courses: NavItemDef[] = [];
  // Course table for managing courses in bulk (filters, edit sheet, delete); first so it leads the group.
  if (can(me, 'course:update')) courses.push({ href: '/admin/courses', label: t('courseManagement'), icon: ListChecks });
  if (can(me, 'category:manage')) courses.push({ href: '/admin/categories', label: t('categories'), icon: FolderTree });
  if (can(me, 'period:manage')) courses.push({ href: '/admin/periods', label: t('periods'), icon: CalendarDays });
  if (can(me, 'certificate:manage')) courses.push({ href: '/admin/certificates', label: t('certificates'), icon: Award });
  // Esquema y plantilla de calificación de la institución.
  if (can(me, 'tenant:settings:manage')) courses.push({ href: '/admin/grading', label: t('grading'), icon: GraduationCap });
  const appearance: NavItemDef[] = [];
  if (can(me, 'tenant:theme:manage')) appearance.push({ href: '/admin/theme', label: t('theme'), icon: Palette });
  if (can(me, 'tenant:site:manage')) appearance.push({ href: '/admin/site', label: t('site'), icon: LayoutTemplate });
  if (can(me, 'tenant:theme:manage')) appearance.push({ href: '/design', label: t('design'), icon: Shapes });
  // Administración como en Moodle: una sección plegable con agrupadores plegables (Institución, Personas, Cursos, Apariencia).
  const admin: NavEntry[] = [
    ...group('admin.institution', t('groupInstitution'), Building2, institution),
    ...group('admin.people', t('groupPeople'), Users, people),
    ...group('admin.courses', t('courses'), BookOpen, courses),
    ...group('admin.appearance', t('groupAppearance'), Palette, appearance),
  ];
  const workspace: NavItemDef[] = [{ href: '/', label: t('home'), icon: Home, exact: true }];
  if (can(me, 'course:browse')) workspace.push({ href: '/courses', label: t('courses'), icon: BookOpen });
  workspace.push({ href: '/calendar', label: t('calendar'), icon: CalendarDays });   // para todos: cada uno ve sus cursos y la institución
  const nav: NavSection[] = [{ id: 'workspace', label: t('workspace'), items: workspace }];
  if (admin.length) nav.push({ id: 'admin', label: t('admin'), items: admin, collapsible: true });

  const signOut = async () => {
    clearUploads();                                    // las subidas de vídeo no sobreviven a la sesión
    clearAllQuizStorage(browserStorage());             // ni las respuestas de examen sin confirmar (equipos compartidos)
    clearAllScormStorage(browserStorage());            // ni el avance SCORM sin confirmar
    await fetch('/bff/auth/logout', { method: 'POST', credentials: 'same-origin' }).catch(() => undefined);
    navigate.replace('/login');
    router.refresh();
  };
  // Cerrar sesión borra las respuestas de examen sin enviar (equipos compartidos): si quedan, se pide confirmación antes.
  const logout = async () => {
    if (hasPendingQuizAnswers(browserStorage())) { setConfirmLogout(true); return; }
    await signOut();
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
      {confirmLogout ? (
        <Suspense fallback={null}>
          <LogoutPendingAnswersDialog onCancel={() => setConfirmLogout(false)} onConfirm={signOut} />
        </Suspense>
      ) : null}
    </AppShell>
  );
}
