'use client';
import { Search } from 'lucide-react';
import { useRouter } from 'next/navigation';
import { useTranslations } from 'next-intl';
import { useMemo, useState } from 'react';
import { Alert, Button, EmptyState, Input, ProgressBar, Skeleton } from '@/components/ui';
import { continueTarget, learnHref } from '@/lib/material/classroom';
import { useCourseMaterial } from '@/lib/material/hooks';
import { filterByTitle, flattenItems } from '@/lib/material/outline';
import { VideoPostersProvider } from '@/lib/material/posters';
import { useCourseProgress } from '@/lib/progress/hooks';
import { LazyVideoSearch } from './lazy-video-knowledge-panel';
import { OutlinePanel } from './outline-panel';

/** Portada de Contenido para el estudiante: progreso, «Continuar», búsqueda por título y la lista de secciones; cada ítem abre el aula. */
export function CourseHome({ courseId, preview = false }: { courseId: string; preview?: boolean }) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const router = useRouter();
  const { data, isPending, refetch } = useCourseMaterial(courseId, 'student');
  const progressQuery = useCourseProgress(courseId);
  const progress = progressQuery.data;
  const [query, setQuery] = useState('');
  const flat = useMemo(() => (data ? flattenItems(data.sections) : []), [data]);
  const target = useMemo(() => continueTarget(flat, progress), [flat, progress]);
  const sections = useMemo(() => (data ? filterByTitle(data.sections, query) : []), [data, query]);
  // La búsqueda en los vídeos solo tiene sentido si algún vídeo visible está transcrito (si no, el servidor responde siempre 503).
  const transcribed = useMemo(() => flat.some((f) => f.item.video?.hasKnowledge === true), [flat]);
  const open = (id: string) => router.push(learnHref(courseId, { item: id, preview }));
  // Sin progreso resuelto aún no se sabe cuál es el pendiente: el aula lo decide al abrir (no se apunta al primer ítem).
  const resume = () => router.push(learnHref(courseId, progressQuery.isPending || !target ? { preview } : { item: target.item.id, preview }));

  if (isPending) return <div className="grid gap-5" aria-busy="true"><Skeleton className="h-control" /><Skeleton className="h-16" /><Skeleton className="h-16" /></div>;
  if (!data) return <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => void refetch()}>{tc('retry')}</Button>}>{t('loadError')}</Alert>;
  if (data.sections.length === 0) return <EmptyState title={t('emptyStudentTitle')} description={t('emptyStudent')} />;
  return (
    <VideoPostersProvider courseId={courseId} material={data}>
    <div className="grid gap-6">
      <div className="flex flex-wrap items-center gap-4 rounded-xl border border-border-subtle bg-bg-surface p-4">
        {progress?.tracked ? <ProgressBar className="min-w-40 flex-1" value={progress.course.percent} label={t('classroomProgress')} showValue /> : <span className="flex-1" />}
        {target ? <Button onClick={resume}>{t('classroomContinue')}</Button> : null}
      </div>
      <Input type="search" aria-label={t('search')} placeholder={t('search')} value={query} onChange={(e) => setQuery(e.target.value)}
        leadingIcon={<Search aria-hidden strokeWidth={1.75} />} />
      {transcribed ? <LazyVideoSearch courseId={courseId} preview={preview} /> : null}
      {sections.length === 0
        ? <EmptyState illustration="search" title={t('searchEmpty', { query: query.trim() })} />
        : <OutlinePanel sections={sections} progress={progress} currentId={null} onSelect={open} forceOpen={query.trim() !== ''} />}
    </div>
    </VideoPostersProvider>
  );
}
