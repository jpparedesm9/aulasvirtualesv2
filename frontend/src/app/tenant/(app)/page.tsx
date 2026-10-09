import { Globe, Palette, Users, type LucideIcon } from 'lucide-react';
import { getTranslations } from 'next-intl/server';
import { Card, CardContent, CardHeader, CardTitle, CourseCard, Hero, Link, Widget } from '@/components/ui';
import type { MyCourse } from '@/lib/api/types';
import { coverFor } from '@/lib/courses/cover';
import { hasCapability, requireSession, serverApi } from '@/lib/auth/server';

interface DomainView { id: string; kind: string; verificationStatus: string }

export default async function HomePage() {
  const t = await getTranslations('home');
  const tn = await getTranslations('nav');
  // «Mis cursos» se pide a la vez que /me; los dominios solo si es administrador (hay que conocer sus permisos).
  const { me, access, data: mine } = await requireSession('/', (token) => serverApi<MyCourse[]>('/api/tenant/me/courses', token).catch(() => [] as MyCourse[]));
  const isAdmin = hasCapability(me, 'tenant:domains:manage');
  const domains = isAdmin ? await serverApi<DomainView[]>('/api/tenant/domains', access).catch(() => []) : [];
  const customPending = domains.some((d) => d.kind === 'CUSTOM' && d.verificationStatus !== 'VERIFIED');
  const quick: { href: string; label: string; icon: LucideIcon }[] = [];
  if (hasCapability(me, 'users:view')) quick.push({ href: '/admin/users', label: tn('users'), icon: Users });
  if (isAdmin) quick.push({ href: '/admin/domains', label: tn('domains'), icon: Globe });
  if (hasCapability(me, 'tenant:theme:manage')) quick.push({ href: '/admin/theme', label: tn('theme'), icon: Palette });
  return (
    <div className="flex flex-col gap-7">
      <Hero title={t('greeting', { name: me.displayName.split(' ')[0] ?? me.displayName })} subtitle={t('subtitle')} />
      {mine.length > 0 ? (
        <section aria-labelledby="my-courses">
          <div className="mb-5 flex items-center justify-between gap-4">
            <h2 id="my-courses" className="ds-overline">{t('myCourses')}</h2>
            <Link href="/courses">{t('myCoursesAll')}</Link>
          </div>
          <ul className="grid gap-6 sm:grid-cols-2 lg:grid-cols-3">
            {mine.slice(0, 6).map((m) => (
              <li key={m.course.id}><CourseCard href={`/courses/${m.course.id}`} title={m.course.fullName} meta={m.course.shortName} tag={m.roles.join(' · ')} cover={coverFor(m.course.id)} /></li>
            ))}
          </ul>
        </section>
      ) : null}
      {quick.length ? (
        <section aria-labelledby="quick">
          <h2 id="quick" className="ds-overline mb-5">{t('quickActions')}</h2>
          <div className="grid gap-6 sm:grid-cols-3">
            {quick.map(({ href, label, icon: Icon }) => (
              <Link key={href} href={href} className="no-underline hover:no-underline">
                <Card interactive className="flex items-center gap-5"><Icon className="size-icon-lg text-accent" strokeWidth={1.75} aria-hidden /><span className="text-sm font-medium text-fg-primary">{label}</span></Card>
              </Link>
            ))}
          </div>
        </section>
      ) : null}
      {isAdmin && customPending ? (
        <Card>
          <CardHeader><CardTitle>{t('firstSteps')}</CardTitle></CardHeader>
          <CardContent>
            <p className="text-fg-muted">{t('firstStepsDescription')}</p>
            <ul className="mt-6 grid gap-4 text-sm">
              <li><Link href="/admin/domains">{t('stepDomain')}</Link></li>
              <li><Link href="/admin/users">{t('stepUsers')}</Link></li>
              <li><Link href="/admin/theme">{t('stepTheme')}</Link></li>
            </ul>
          </CardContent>
        </Card>
      ) : null}
      <Widget title="Lumen"><p className="text-sm text-fg-muted">{t('aiTeaser')}</p></Widget>
    </div>
  );
}
