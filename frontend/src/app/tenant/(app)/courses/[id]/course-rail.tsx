'use client';
import { useFormatter, useTranslations } from 'next-intl';
import { useMemo } from 'react';
import { Badge, Link, ProgressBar } from '@/components/ui';
import type { CourseDto } from '@/lib/api/types';
import { COVER_CLASSES, coverFor } from '@/lib/courses/cover';
import { continueTarget, learnHref } from '@/lib/material/classroom';
import { useCourseMaterial } from '@/lib/material/hooks';
import { flattenItems } from '@/lib/material/outline';
import { useCourseProgress } from '@/lib/progress/hooks';
import { cn } from '@/lib/utils/cn';

/**
 * Columna derecha de la ficha (como la tarjeta del grupo en Skool): portada, nombre corto, categoría, resumen, fechas y el rol propio.
 * Quien pertenece al curso ve además su progreso y «Continuar en el aula» (el docente sin matrícula, «Abrir el aula» en vista previa).
 * Para quien no pertenece no se pide nada al servidor (material y progreso exigen acceso). En pantallas menores que `xl` va encima de las
 * pestañas, sin portada.
 */
export function CourseRail({ course, categoryName, myRoles, canUpdate, className }: { course: CourseDto; categoryName: string | null; myRoles: string[]; canUpdate: boolean; className?: string }) {
  const t = useTranslations('courses.rail');
  const tc = useTranslations('courses');
  const f = useFormatter();
  const member = myRoles.length > 0 || canUpdate;
  const material = useCourseMaterial(course.id, 'student', member);
  const progressQuery = useCourseProgress(course.id, member);
  const progress = progressQuery.data;
  const flat = useMemo(() => (material.data ? flattenItems(material.data.sections) : []), [material.data]);
  const target = useMemo(() => continueTarget(flat, progress), [flat, progress]);
  const date = (iso: string | null) => (iso ? f.dateTime(new Date(iso), { dateStyle: 'medium' }) : null);
  const preview = canUpdate && myRoles.length === 0;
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
        {member && progress?.tracked ? <ProgressBar value={progress.course.percent} label={t('progress')} showValue /> : null}
        {member && target ? (
          <Link variant="button" href={learnHref(course.id, { item: target.item.id, preview })} className="w-full">{preview ? t('open') : t('continue')}</Link>
        ) : null}
      </div>
    </aside>
  );
}
