'use client';
import { useRouter } from 'next/navigation';
import { useTranslations } from 'next-intl';
import { useMemo } from 'react';
import { Alert, Button, EmptyState, ProgressBar, Skeleton } from '@/components/ui';
import { continueTarget, learnHref } from '@/lib/material/classroom';
import { useCourseMaterial } from '@/lib/material/hooks';
import { flattenItems } from '@/lib/material/outline';
import { useCourseProgress } from '@/lib/progress/hooks';
import { OutlinePanel } from './outline-panel';

/** Portada de Contenido para el estudiante: progreso, «Continuar» y la lista de secciones; cada ítem abre el aula. */
export function CourseHome({ courseId, preview = false }: { courseId: string; preview?: boolean }) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const router = useRouter();
  const { data, isPending, refetch } = useCourseMaterial(courseId, 'student');
  const progress = useCourseProgress(courseId).data;
  const flat = useMemo(() => (data ? flattenItems(data.sections) : []), [data]);
  const target = useMemo(() => continueTarget(flat, progress), [flat, progress]);
  const open = (id: string) => router.push(learnHref(courseId, { item: id, preview }));

  if (isPending) return <div className="grid gap-5" aria-busy="true"><Skeleton className="h-control" /><Skeleton className="h-16" /><Skeleton className="h-16" /></div>;
  if (!data) return <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => void refetch()}>{tc('retry')}</Button>}>{t('loadError')}</Alert>;
  if (data.sections.length === 0) return <EmptyState title={t('emptyStudentTitle')} description={t('emptyStudent')} />;
  return (
    <div className="grid gap-6">
      <div className="flex flex-wrap items-center gap-4 rounded-xl border border-border-subtle bg-bg-surface p-4">
        {progress?.tracked ? <ProgressBar className="min-w-40 flex-1" value={progress.course.percent} label={t('classroomProgress')} showValue /> : <span className="flex-1" />}
        {target ? <Button onClick={() => open(target.item.id)}>{t('classroomContinue')}</Button> : null}
      </div>
      <OutlinePanel sections={data.sections} progress={progress} currentId={null} onSelect={open} />
    </div>
  );
}
