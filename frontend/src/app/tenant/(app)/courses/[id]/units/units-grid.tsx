'use client';
import { Pencil } from 'lucide-react';
import { useLocale, useTranslations } from 'next-intl';
import { useState } from 'react';
import { Alert, Button, EmptyState, ProgressBar, Skeleton } from '@/components/ui';
import type { MaterialSectionDto } from '@/lib/api/types';
import { useCalendarRange } from '@/lib/calendar/hooks';
import { isoToZonedLocal } from '@/lib/calendar/zoned';
import { coverForUnit } from '@/lib/courses/cover';
import { unitHref } from '@/lib/material/classroom';
import { useCourseMaterial } from '@/lib/material/hooks';
import { useCourseProgress } from '@/lib/progress/hooks';
import { AHEAD_DAYS, addDays, startOfDay } from '../calendar/format';
import { ContentSearch } from './content-search';
import { UnitCard } from './unit-card';
import { unitContext, unitState } from './unit-state';

export interface UnitsGridProps {
  courseId: string;
  /** `student`: lo publicado y los marcadores bloqueados; `editor`: todas las unidades, con su insignia de borrador o programada. */
  view: 'student' | 'editor';
  /** Zona del usuario: fechas de las líneas de contexto y de apertura. */
  timezone: string;
  canEdit: boolean;
  /** «Editar contenido» (solo en la vista de editor). */
  onEdit?: () => void;
  /** Vista previa del editor («Ver como estudiante»): las tarjetas abren la unidad con `?preview=1`. */
  preview?: boolean;
}

const badgeOf = (s: MaterialSectionDto) => (s.status === 'DRAFT' || s.status === 'SCHEDULED' ? s.status : undefined);

/**
 * Portada de la pestaña Unidades: una tarjeta por unidad con su progreso y estado, la barra de «Avance del curso» (solo con
 * seguimiento) y, debajo, la búsqueda plegada. Quien edita ve la misma rejilla con «Editar contenido».
 */
export function UnitsGrid({ courseId, view, timezone, canEdit, onEdit, preview = false }: UnitsGridProps) {
  const t = useTranslations('units');
  const tm = useTranslations('material');
  const tc = useTranslations('common');
  const locale = useLocale();
  const { data, isPending, refetch } = useCourseMaterial(courseId, view);
  const progress = useCourseProgress(courseId).data;
  // «Ahora» fijo durante la vida de la rejilla: basta para elegir la próxima clase o entrega.
  const [now] = useState(() => Date.now());
  const today = isoToZonedLocal(new Date(now).toISOString(), timezone).slice(0, 10);
  const { data: page } = useCalendarRange(startOfDay(today, timezone), startOfDay(addDays(today, AHEAD_DAYS), timezone), courseId);
  const editor = view === 'editor';

  const header = (
    <div className="flex flex-wrap items-center justify-between gap-4">
      <h2 className="text-lg font-semibold tracking-tight text-fg-primary">{t('gridTitle')}</h2>
      <div className="flex flex-wrap items-center gap-5">
        {progress?.tracked ? (
          // Rótulo visible (spec §5.1); el lector de pantalla ya lo oye como nombre de la barra, así que el texto va `aria-hidden`.
          <div className="flex items-center gap-3">
            <span aria-hidden className="text-sm text-fg-muted">{t('courseProgress')}</span>
            <ProgressBar className="w-56 max-w-full" value={progress.course.percent} label={t('courseProgress')} showValue />
          </div>
        ) : null}
        {editor && canEdit && onEdit ? <Button onClick={onEdit} leading={<Pencil className="size-icon" aria-hidden strokeWidth={1.75} />}>{t('editContent')}</Button> : null}
      </div>
    </div>
  );

  let body;
  if (isPending) body = <div className="grid gap-6 sm:grid-cols-2 xl:grid-cols-3" aria-busy="true"><Skeleton className="h-44" /><Skeleton className="h-44" /><Skeleton className="h-44" /></div>;
  else if (!data) body = <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => void refetch()}>{tc('retry')}</Button>}>{tm('loadError')}</Alert>;
  else if (data.sections.length === 0) body = <EmptyState title={tm('emptyStudentTitle')} description={tm('emptyStudent')} />;
  else body = (
    <>
      <ul role="list" className="grid gap-6 sm:grid-cols-2 xl:grid-cols-3">
        {data.sections.map((s) => {
          // Quien edita abre cualquier unidad (también borradores y programadas) y no tiene progreso propio que mostrar.
          const { state, percent } = editor ? { state: 'untracked' as const, percent: null } : unitState(s, progress);
          return (
            <UnitCard key={s.id} section={s} state={state} percent={percent} cover={coverForUnit(s.position)} timezone={timezone}
              context={unitContext(s, page, { now, timezone, locale, t })}
              href={state === 'locked' ? null : unitHref(courseId, s.id, { preview })}
              badge={editor ? badgeOf(s) : undefined} />
          );
        })}
      </ul>
      {/* Quien edita (en su rejilla o en la vista previa) abre el aula con `preview=1`. */}
      <ContentSearch courseId={courseId} progress={progress} preview={canEdit} />
    </>
  );
  return <div className="grid gap-6">{header}{body}</div>;
}
