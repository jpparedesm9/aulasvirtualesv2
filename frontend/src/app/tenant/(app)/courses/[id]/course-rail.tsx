'use client';
import { useFormatter, useLocale, useTranslations } from 'next-intl';
import { lazy, Suspense, useMemo } from 'react';
import { Badge, Link, ProgressBar } from '@/components/ui';
import type { CourseDto } from '@/lib/api/types';
import { useUpcoming } from '@/lib/calendar/hooks';
import type { CalendarPage } from '@/lib/calendar/types';
import { COVER_CLASSES, coverFor } from '@/lib/courses/cover';
import { continueTarget, learnHref } from '@/lib/material/classroom';
import { useMyGroups } from '@/lib/groups/hooks';
import { useCourseMaterial } from '@/lib/material/hooks';
import { flattenItems } from '@/lib/material/outline';
import { useCourseProgress } from '@/lib/progress/hooks';
import { cn } from '@/lib/utils/cn';
import { dayHeading, formatTime } from './calendar/format';

/** «Tu certificado» se descarga aparte: solo lo pide quien pertenece al curso y la ficha no paga su código para los demás (presupuesto de `check-bundle`). */
const CertificateCard = lazy(() => import('./certificate-card').then((m) => ({ default: m.CertificateCard })));

/**
 * Columna derecha de la ficha (como la tarjeta del grupo en Skool): portada, nombre corto, categoría, resumen, fechas y el rol propio.
 * Quien pertenece al curso ve además los próximos eventos y entregas, su progreso y «Continuar en el aula» (el docente sin matrícula,
 * «Abrir el aula» en vista previa). Para quien no pertenece no se pide nada al servidor (material, progreso y calendario exigen acceso).
 * En pantallas menores que `xl` va encima de las pestañas, sin portada.
 */
export function CourseRail({ course, categoryName, myRoles, viewAsEditor, timezone, className }: { course: CourseDto; categoryName: string | null; myRoles: string[]; /** Ve el curso como editor (`CourseAccess.canViewAsEditor`: también con el periodo cerrado). */ viewAsEditor: boolean; /** Zona del usuario: los próximos eventos se pintan en ella. */ timezone: string; className?: string }) {
  const t = useTranslations('courses.rail');
  const tc = useTranslations('courses');
  const tg = useTranslations('groups');
  const f = useFormatter();
  const member = myRoles.length > 0 || viewAsEditor;
  const material = useCourseMaterial(course.id, 'student', member);
  const upcoming = useUpcoming(course.id, 3, member);
  // Los paralelos propios llegan por el cliente (la página del servidor no espera una petición más); solo si el curso los tiene se pinta algo.
  const mine = useMyGroups(course.id, { enabled: myRoles.length > 0 }).data;
  const progressQuery = useCourseProgress(course.id, member);
  const progress = progressQuery.data;
  const flat = useMemo(() => (material.data ? flattenItems(material.data.sections) : []), [material.data]);
  const target = useMemo(() => continueTarget(flat, progress), [flat, progress]);
  const date = (iso: string | null) => (iso ? f.dateTime(new Date(iso), { dateStyle: 'medium' }) : null);
  const preview = viewAsEditor && myRoles.length === 0;
  return (
    <aside aria-label={t('title')} className={cn('overflow-hidden rounded-xl bg-bg-surface shadow-xs ring-1 ring-inset ring-border-subtle', className)}>
      <div className={cn('hidden h-24 bg-gradient-to-br xl:block', COVER_CLASSES[coverFor(course.id)])} aria-hidden />
      <div className="grid gap-5 p-6">
        <div>
          <h2 className="text-base font-semibold tracking-tight text-fg-primary">{course.shortName}</h2>
          {categoryName ? <p className="mt-0.5 text-xs text-fg-muted">{categoryName}</p> : null}
        </div>
        {course.summary ? <p className="line-clamp-4 whitespace-pre-line text-sm text-fg-default">{course.summary}</p> : null}
        {course.startAt || course.endAt ? (
          <dl className="grid grid-cols-2 gap-4 text-xs">
            <div><dt className="text-fg-muted">{tc('startAt')}</dt><dd className="font-medium text-fg-primary">{date(course.startAt) ?? '—'}</dd></div>
            <div><dt className="text-fg-muted">{tc('endAt')}</dt><dd className="font-medium text-fg-primary">{date(course.endAt) ?? '—'}</dd></div>
          </dl>
        ) : null}
        {myRoles.length > 0 ? <p className="text-xs text-fg-muted">{tc('participantOf')} <Badge tone="accent">{myRoles.join(' · ')}</Badge></p> : null}
        {myRoles.length > 0 && mine?.length ? <p className="text-xs text-fg-muted">{tg('group')} <Badge>{mine.map((g) => g.name).join(' · ')}</Badge></p> : null}
        {upcoming.data ? <UpcomingList courseId={course.id} page={upcoming.data} timezone={timezone} /> : null}
        {member && progress?.tracked ? <ProgressBar value={progress.course.percent} label={t('progress')} showValue /> : null}
        {member ? <Suspense fallback={null}><CertificateCard courseId={course.id} /></Suspense> : null}
        {member && target ? (
          <Link variant="button" href={learnHref(course.id, { item: target.item.id, preview })} className="w-full">{preview ? t('open') : t('continue')}</Link>
        ) : null}
      </div>
    </aside>
  );
}

/** `deadline`: nulo en un evento; en una fecha límite, si cierra (cuestionario, paquete SCORM) o se entrega. */
type UpcomingEntry = { key: string; at: string; title: string; deadline: 'close' | 'due' | null };

/** Hasta tres eventos y entregas mezclados por fecha, con la caja del día y la hora en la zona del usuario; nada si no hay ninguno. */
function UpcomingList({ courseId, page, timezone }: { courseId: string; page: CalendarPage; timezone: string }) {
  const t = useTranslations('calendar.rail');
  const locale = useLocale();
  const entries = useMemo<UpcomingEntry[]>(() => [
    ...page.events.map((e): UpcomingEntry => ({ key: `e-${e.id}`, at: e.startsAt, title: e.title, deadline: null })),
    ...page.deadlines.map((d): UpcomingEntry => ({ key: `d-${d.kind}-${d.itemId}`, at: d.at, title: d.title, deadline: d.kind === 'QUIZ' || d.kind === 'SCORM' ? 'close' : 'due' })),
  ].sort((a, b) => Date.parse(a.at) - Date.parse(b.at)).slice(0, 3), [page]);
  if (entries.length === 0) return null;
  const month = new Intl.DateTimeFormat(locale, { timeZone: timezone, month: 'short' });
  const day = new Intl.DateTimeFormat(locale, { timeZone: timezone, day: 'numeric' });
  return (
    <section aria-labelledby="rail-upcoming" className="grid gap-3">
      <h2 id="rail-upcoming" className="text-sm font-semibold text-fg-primary">{t('title')}</h2>
      <ul className="grid gap-3">
        {entries.map((e) => (
          <li key={e.key} className="flex items-center gap-3">
            <time dateTime={e.at} className="flex size-10 shrink-0 flex-col items-center justify-center rounded-lg bg-bg-sunken leading-none">
              <span aria-hidden className="text-[0.625rem] font-medium uppercase text-fg-muted">{month.format(new Date(e.at))}</span>
              <span aria-hidden className="mt-0.5 text-sm font-semibold tabular-nums text-fg-primary">{day.format(new Date(e.at))}</span>
              <span className="sr-only">{dayHeading(e.at, locale, timezone)}</span>
            </time>
            <div className="min-w-0">
              <p className="truncate text-sm font-medium text-fg-primary">{e.title}</p>
              <p className="text-xs tabular-nums text-fg-muted">{e.deadline === 'close' ? t('deadlineClose') : e.deadline === 'due' ? t('deadline') : formatTime(e.at, locale, timezone)}</p>
            </div>
          </li>
        ))}
      </ul>
      <Link href={`/courses/${courseId}?tab=calendar`} className="text-sm">{t('viewAll')}</Link>
    </section>
  );
}
