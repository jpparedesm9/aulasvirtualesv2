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

// Only mounted when signing out leaves unsent quiz answers: in its own chunk, outside every route's budget.
const LogoutPendingAnswersDialog = lazy(() => import('./logout-pending-answers-dialog').then((m) => ({ default: m.LogoutPendingAnswersDialog })));

export interface TenantShellProps {
  me: MeResponse;
  brand: { name: string; logoUrl?: string | null };
  navStyle: 'sidebar' | 'topbar';
  supportedLocales: readonly string[];
  /** The user's language while there is no `av_locale` cookie yet: it is published once per browser session and refreshed. */
  initialLocale?: string;
  /** Strip above the shell (maintenance notice for administrators). */
  banner?: ReactNode;
  children: ReactNode;
}

/** The navigation provider wraps the whole shell: it outlives the dialogs, the palette and sign-out, which navigate and unmount. */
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

  // Student classroom and SCORM player: full screen, no AppShell. The session (keep-alive) and the language (locale seed) are kept because
  // they live here. Accepted trade-off: there is NO notification bell, maintenance notice, NavigationFeedback, "skip to content" link or
  // command palette there (all of that lives in AppShell); the classroom offers its own header with "Back to course" and the player,
  // "Back to classroom".
  if (/^\/courses\/[^/]+\/(learn(\/|$)|scorm\/[^/]+\/?$)/.test(pathname)) return <>{children}</>;

  const institution: NavItemDef[] = [];
  if (can(me, 'tenant:settings:manage')) institution.push({ href: '/admin/settings', label: t('settings'), icon: Settings });
  if (can(me, 'tenant:settings:manage')) institution.push({ href: '/admin/sign-in', label: t('signIn'), icon: LogIn });
  if (can(me, 'tenant:domains:manage')) institution.push({ href: '/admin/domains', label: t('domains'), icon: Globe });
  if (can(me, 'billing:manage')) institution.push({ href: '/admin/billing', label: t('billing'), icon: CreditCard });
  if (can(me, 'membership:manage')) institution.push({ href: '/admin/membership', label: t('membership'), icon: UserPlus }, { href: '/admin/income', label: t('income'), icon: Wallet });
  // "Withdrawals": only the main administrator (capability `withdrawal:manage`), not the custom MANAGER roles.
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
  // The institution's grading scheme and template.
  if (can(me, 'tenant:settings:manage')) courses.push({ href: '/admin/grading', label: t('grading'), icon: GraduationCap });
  const appearance: NavItemDef[] = [];
  if (can(me, 'tenant:theme:manage')) appearance.push({ href: '/admin/theme', label: t('theme'), icon: Palette });
  if (can(me, 'tenant:site:manage')) appearance.push({ href: '/admin/site', label: t('site'), icon: LayoutTemplate });
  if (can(me, 'tenant:theme:manage')) appearance.push({ href: '/design', label: t('design'), icon: Shapes });
  // Administration as in Moodle: a collapsible section with collapsible groups (Institution, People, Courses, Appearance).
  const admin: NavEntry[] = [
    ...group('admin.institution', t('groupInstitution'), Building2, institution),
    ...group('admin.people', t('groupPeople'), Users, people),
    ...group('admin.courses', t('courses'), BookOpen, courses),
    ...group('admin.appearance', t('groupAppearance'), Palette, appearance),
  ];
  const workspace: NavItemDef[] = [{ href: '/', label: t('home'), icon: Home, exact: true }];
  // Course managers administer from «Gestión de cursos»; here they only see the courses they are enrolled in.
  if (can(me, 'course:browse')) workspace.push({ href: '/courses', label: can(me, 'course:update') ? t('myCourses') : t('courses'), icon: BookOpen });
  workspace.push({ href: '/calendar', label: t('calendar'), icon: CalendarDays });   // for everyone: each sees their courses and the institution
  const nav: NavSection[] = [{ id: 'workspace', label: t('workspace'), items: workspace }];
  if (admin.length) nav.push({ id: 'admin', label: t('admin'), items: admin, collapsible: true });

  const signOut = async () => {
    clearUploads();                                    // video uploads do not outlive the session
    clearAllQuizStorage(browserStorage());             // nor do unconfirmed quiz answers (shared computers)
    clearAllScormStorage(browserStorage());            // nor does unconfirmed SCORM progress
    await fetch('/bff/auth/logout', { method: 'POST', credentials: 'same-origin' }).catch(() => undefined);
    navigate.replace('/login');
    router.refresh();
  };
  // Signing out deletes unsent quiz answers (shared computers): if any are left, confirmation is asked first.
  const logout = async () => {
    if (hasPendingQuizAnswers(browserStorage())) { setConfirmLogout(true); return; }
    await signOut();
  };
  // Syncs the user's language preference when it can be edited (PATCH requires users:manage; see spec §8).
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
