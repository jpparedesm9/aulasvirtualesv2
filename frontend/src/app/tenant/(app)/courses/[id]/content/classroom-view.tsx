'use client';
import { ChevronLeft, ChevronRight, ListVideo } from 'lucide-react';
import { useSearchParams } from 'next/navigation';
import { useTranslations } from 'next-intl';
import { useEffect, useMemo, useRef, useState } from 'react';
import { Brand } from '@/components/app/brand';
import { DataSaverBadge } from '@/components/app/data-saver';
import { Alert, Button, EmptyState, Link, ProgressBar, Sheet, SheetContent, SheetTrigger, Skeleton } from '@/components/ui';
import { BLOCK_META, unitNumber, unitTitle } from '@/lib/material/blocks';
import { continueTarget, learnHref, unitHref } from '@/lib/material/classroom';
import { useCourseMaterial } from '@/lib/material/hooks';
import { flattenItems } from '@/lib/material/outline';
import { VideoPostersProvider } from '@/lib/material/posters';
import { useCourseProgress } from '@/lib/progress/hooks';
import { parseSecond } from '@/lib/video-comments/time';
import { ItemContent } from './item-content';
import { itemMeta, TranscribedBadge } from './item-meta';
import { OutlinePanel } from './outline-panel';

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;

/**
 * Aula del estudiante: cabecera mínima, contenido a la izquierda e índice a la derecha (panel inferior en móvil). La cabecera lleva la
 * marca de la institución (a la página principal), «Volver a la unidad» (la del ítem que se está viendo: se vuelve de donde se vino, no a la
 * portada del curso) y el título del curso, que lleva a la rejilla de unidades. En el índice cada unidad ofrece además un enlace a su página.
 */
export function ClassroomView({ courseId, courseTitle, brand }: { courseId: string; courseTitle: string; brand?: { name: string; logoUrl?: string | null } }) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const tu = useTranslations('units');
  const params = useSearchParams();
  const preview = params.get('preview') === '1';
  const linkedItem = params.get('item');
  const linkedTime = parseSecond(params.get('t')) ?? undefined;
  const material = useCourseMaterial(courseId, 'student');
  const progressQuery = useCourseProgress(courseId);
  const progress = progressQuery.data;
  const flat = useMemo(() => (material.data ? flattenItems(material.data.sections) : []), [material.data]);
  const target = useMemo(() => continueTarget(flat, progress), [flat, progress]);
  const [chosen, setChosen] = useState<string | null>(null);
  const [initial, setInitial] = useState<string | null>(null);
  const [indexOpen, setIndexOpen] = useState(false);
  const heading = useRef<HTMLHeadingElement>(null);
  const pickedFromSheet = useRef(false);
  const shownBefore = useRef<string | null>(null);

  const has = (id: string | null): id is string => id !== null && flat.some((f) => f.item.id === id);
  // «Resuelto» se fija una vez: un progreso fallido vuelve a «pending» al reintentarse al montar el contenido y no debe desmontarlo.
  const [settledOnce, setSettledOnce] = useState(false);
  const settled = settledOnce || (!material.isPending && !progressQuery.isPending);
  if (settled && !settledOnce) setSettledOnce(true);
  // El ítem inicial se fija cuando material y progreso resolvieron y solo se vuelve a fijar si ni lo elegido ni él siguen en el material
  // (p. ej. el docente lo oculta): así el aula no salta sola al avanzar el progreso ni encadena finalizaciones tras un refetch.
  if (settled && flat.length > 0 && !has(chosen) && !has(initial)) setInitial(has(linkedItem) ? linkedItem : (target?.item.id ?? flat[0]!.item.id));
  const shownId = has(chosen) ? chosen : has(initial) ? initial : (target?.item.id ?? null);
  const index = flat.findIndex((f) => f.item.id === shownId);
  const entry = index >= 0 ? flat[index]! : undefined;

  const select = (id: string) => {
    setChosen(id);
    pickedFromSheet.current = indexOpen;
    setIndexOpen(false);
    window.history.replaceState(null, '', learnHref(courseId, { item: id, preview }));
  };
  const entryId = entry?.item.id ?? null;
  useEffect(() => {
    if (shownBefore.current !== null && entryId !== null && shownBefore.current !== entryId) heading.current?.focus();
    shownBefore.current = entryId;
  }, [entryId]);

  if (!settled) return <div className="grid gap-5 p-6" aria-busy="true"><Skeleton className="h-control" /><Skeleton className="aspect-video w-full" /></div>;
  if (!material.data) {
    return <div className="p-6"><Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => void material.refetch()}>{tc('retry')}</Button>}>{t('loadError')}</Alert></div>;
  }

  const outline = <OutlinePanel sections={material.data.sections} progress={progress} currentId={entry?.item.id ?? null} onSelect={select} unitHref={(sectionId) => unitHref(courseId, sectionId, { preview })} />;
  const courseHref = `/courses/${encodeURIComponent(courseId)}`;
  // Quien vino de una unidad vuelve a ella; sin ítem que mostrar (curso vacío) no hay unidad y se vuelve a la ficha.
  const back = entry ? { href: unitHref(courseId, entry.section.id, { preview }), label: t('classroomBackUnit', { unit: unitTitle(entry.section, tu).heading }) } : { href: courseHref, label: t('classroomBack') };
  return (
    <VideoPostersProvider courseId={courseId} material={material.data}>
    <div className="flex min-h-dvh flex-col bg-bg-app">
      {entry ? <a href="#main" className="sr-only focus:not-sr-only focus:absolute focus:left-6 focus:top-6 focus:z-50 focus:rounded-md focus:bg-bg-surface focus:px-6 focus:py-4 focus:text-sm focus:focus-ring">{tc('skipToContent')}</a> : null}
      <header className="flex flex-wrap items-center gap-4 border-b border-border-subtle bg-bg-surface px-4 py-3 sm:px-6">
        {brand ? <><Brand name={brand.name} logoUrl={brand.logoUrl} size={24} href="/" title={tc('goHome')} compact /><span aria-hidden className="h-5 w-px bg-border-subtle" /></> : null}
        <Link href={back.href} className="inline-flex min-w-0 items-center gap-2 text-sm text-fg-link hover:underline focus-visible:focus-ring">
          <ChevronLeft {...ICON} className="size-icon shrink-0" /><span className="truncate">{back.label}</span>
        </Link>
        {/* El enlace es un bloque que recorta él mismo (no el h1): un título largo no se sale de su caja ni tapa al botón «Continuar» a 320 px, y mide ≥ 24 px de alto (WCAG 2.5.8). */}
        <h1 className="min-w-0 flex-1 text-base font-semibold tracking-tight text-fg-primary">
          <Link href={courseHref} title={t('classroomCourseTitle', { course: courseTitle })} className="block truncate py-1 font-semibold text-fg-primary hover:text-fg-primary hover:underline">{courseTitle}</Link>
        </h1>
        <DataSaverBadge />
        {progress?.tracked ? <ProgressBar className="hidden w-48 sm:flex" value={progress.course.percent} label={t('classroomProgress')} showValue /> : null}
        {progress?.tracked && target && entry?.item.id !== target.item.id ? <Button size="sm" onClick={() => select(target.item.id)}>{t('classroomContinue')}</Button> : null}
      </header>
      {preview && !progress?.tracked ? <p role="status" className="bg-status-warning-soft px-4 py-2 text-sm text-fg-primary sm:px-6">{t('classroomPreview')}</p> : null}
      {flat.length === 0 || !entry ? (
        <div className="p-6"><EmptyState title={t('emptyStudentTitle')} description={t('emptyStudent')} /></div>
      ) : (
        <div className="grid min-h-0 flex-1 lg:grid-cols-[minmax(0,2fr)_minmax(18rem,1fr)]">
          <main id="main" tabIndex={-1} className="grid min-w-0 content-start gap-6 p-4 pb-24 outline-none sm:p-6 lg:pb-6">
            <article key={entry.item.id} aria-labelledby="classroom-title" className="grid gap-6">
              <header className="grid gap-1">
                <p className="ds-overline">{`${tu('unitN', { n: unitNumber(entry.section) })} · ${tu(BLOCK_META[entry.item.block].labelKey)}`}</p>
                <h2 id="classroom-title" ref={heading} tabIndex={-1} className="text-xl font-semibold tracking-tight text-fg-primary focus:outline-none">{entry.item.title}</h2>
                <p className="flex flex-wrap items-center gap-x-3 gap-y-1 text-sm text-fg-muted"><span>{itemMeta(entry.item)}</span><TranscribedBadge item={entry.item} /></p>
              </header>
              <ItemContent courseId={courseId} item={entry.item} canEdit={material.data.canEdit} initialTime={entry.item.id === linkedItem ? linkedTime : undefined} />
              {entry.section.summary ? (
                <section aria-label={t('classroomSummary')} className="grid gap-1 border-t border-border-subtle pt-4">
                  <h3 className="text-sm font-semibold text-fg-primary">{entry.section.title}</h3>
                  <p className="whitespace-pre-line text-sm text-fg-muted">{entry.section.summary}</p>
                </section>
              ) : null}
              <nav aria-label={t('viewerNav')} className="flex items-center justify-between gap-4 border-t border-border-subtle pt-4">
                <Button variant="secondary" onClick={() => select(flat[index - 1]!.item.id)} disabled={index <= 0} leading={<ChevronLeft {...ICON} />}>{tc('previous')}</Button>
                <span className="text-sm tabular-nums text-fg-muted">{t('viewerPosition', { position: index + 1, total: flat.length })}</span>
                <Button variant="secondary" onClick={() => select(flat[index + 1]!.item.id)} disabled={index >= flat.length - 1} trailing={<ChevronRight {...ICON} />}>{tc('next')}</Button>
              </nav>
            </article>
          </main>
          <nav aria-label={t('classroomIndex')} className="hidden border-l border-border-subtle bg-bg-surface p-4 lg:sticky lg:top-0 lg:block lg:max-h-[calc(100dvh-3.5rem)] lg:self-start lg:overflow-y-auto">{outline}</nav>
          <div className="fixed inset-x-0 bottom-0 border-t border-border-subtle bg-bg-surface p-3 pb-[max(0.75rem,env(safe-area-inset-bottom))] lg:hidden">
            <Sheet open={indexOpen} onOpenChange={setIndexOpen}>
              <SheetTrigger asChild><Button variant="secondary" className="w-full" leading={<ListVideo {...ICON} />}>{t('classroomIndex')}</Button></SheetTrigger>
              <SheetContent side="bottom" title={t('classroomIndex')} closeLabel={tc('close')}
                onCloseAutoFocus={(e) => {
                  // Al elegir un ítem el foco va al título; al cerrar sin elegir (Escape, cerrar) Radix lo devuelve al botón del índice.
                  if (!pickedFromSheet.current) return;
                  pickedFromSheet.current = false;
                  e.preventDefault();
                  heading.current?.focus();
                }}><div className="p-4">{outline}</div></SheetContent>
            </Sheet>
          </div>
        </div>
      )}
    </div>
    </VideoPostersProvider>
  );
}
