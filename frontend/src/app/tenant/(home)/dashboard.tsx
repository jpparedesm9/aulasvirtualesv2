import { Globe, Palette, Users, type LucideIcon } from 'lucide-react';
import { getTranslations } from 'next-intl/server';
import { Card, CourseCard, Hero, Link, Widget } from '@/components/ui';
import type { MyCourse } from '@/lib/api/types';
import { coverFor } from '@/lib/courses/cover';
import { hasCapability, requireSession, serverApi } from '@/lib/auth/server';
import { FirstSteps } from './first-steps';

export async function Dashboard() {
  // «Mis cursos» se pide a la vez que /me; los dominios (solo administradores) los pide el navegador en FirstSteps: un viaje menos en serie.
  // Va antes que las traducciones: `getTranslations` espera a /me (zona horaria del perfil) y la carga saldría cuando /me ya volvió.
  const { me, data: mine } = await requireSession('/', (token) => serverApi<MyCourse[]>('/api/tenant/me/courses', token).catch(() => [] as MyCourse[]));
  const t = await getTranslations('home');
  const tn = await getTranslations('nav');
  // Los cursos de un periodo cerrado (solo lectura) van en «Anteriores», debajo de los demás.
  const current = mine.filter((m) => !m.course.readOnly);
  const previous = mine.filter((m) => m.course.readOnly);
  const isAdmin = hasCapability(me, 'tenant:domains:manage');
  const quick: { href: string; label: string; icon: LucideIcon }[] = [];
  if (hasCapability(me, 'users:view')) quick.push({ href: '/admin/users', label: tn('users'), icon: Users });
  if (isAdmin) quick.push({ href: '/admin/domains', label: tn('domains'), icon: Globe });
  if (hasCapability(me, 'tenant:theme:manage')) quick.push({ href: '/admin/theme', label: tn('theme'), icon: Palette });
  return (
    <div className="flex flex-col gap-7">
      <Hero title={t('greeting', { name: me.displayName.split(' ')[0] ?? me.displayName })} subtitle={t('subtitle')} />
      {current.length > 0 ? (
        <section aria-labelledby="my-courses">
          <div className="mb-5 flex items-center justify-between gap-4">
            <h2 id="my-courses" className="ds-overline">{t('myCourses')}</h2>
            <Link href="/courses">{t('myCoursesAll')}</Link>
          </div>
          <ul className="grid gap-6 sm:grid-cols-2 lg:grid-cols-3">
            {current.slice(0, 6).map((m) => (
              <li key={m.course.id}><CourseCard href={`/courses/${m.course.id}`} title={m.course.fullName} meta={m.course.shortName} tag={m.roles.join(' · ')} cover={coverFor(m.course.id)} /></li>
            ))}
          </ul>
        </section>
      ) : null}
      {previous.length > 0 ? (
        <section aria-labelledby="previous-courses">
          <div className="mb-5 flex items-center justify-between gap-4">
            <h2 id="previous-courses" className="ds-overline">{t('previous')}</h2>
            {current.length === 0 ? <Link href="/courses">{t('myCoursesAll')}</Link> : null}
          </div>
          <ul className="grid gap-6 sm:grid-cols-2 lg:grid-cols-3">
            {previous.slice(0, 6).map((m) => (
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
      {isAdmin ? <FirstSteps /> : null}
      <Widget title="Lumen"><p className="text-sm text-fg-muted">{t('aiTeaser')}</p></Widget>
    </div>
  );
}
