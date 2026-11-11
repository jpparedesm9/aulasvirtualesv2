'use client';
import { ChevronLeft, ChevronRight, Pencil } from 'lucide-react';
import { usePathname } from 'next/navigation';
import { useLocale, useTranslations } from 'next-intl';
import { useEffect, useRef, useState } from 'react';
import { Badge, Breadcrumbs, Link } from '@/components/ui';
import type { CourseDto, CourseMaterialDto, MaterialSectionDto } from '@/lib/api/types';
import { useCalendarRange } from '@/lib/calendar/hooks';
import type { CalendarPage } from '@/lib/calendar/types';
import { isoToZonedLocal } from '@/lib/calendar/zoned';
import { groupByBlock, isLockedSection, unitTitle } from '@/lib/material/blocks';
import { unitHref } from '@/lib/material/classroom';
import { useCourseMaterial, type MaterialView } from '@/lib/material/hooks';
import { isPlainClick } from '@/lib/nav/plain-click';
import { useCourseProgress } from '@/lib/progress/hooks';
import { AHEAD_DAYS, TICK_MS, addDays, startOfDay } from '../../calendar/format';
import { BlockCard } from './block-card';
import { LiveBlock } from './live-block';
import { UnitsRail } from './units-rail';

export interface UnitViewProps {
  courseId: string;
  course: CourseDto;
  /** La unidad con la que se abrió la página; al cambiar de unidad desde la lista manda la ruta del navegador (`usePathname`). */
  sectionId: string;
  /** `editor`: el material de quien edita; `student`: el del estudiante (también la vista previa de quien edita). */
  view: MaterialView;
  /** Puede editar el curso (aunque esté en la vista previa). */
  canEdit: boolean;
  /** Ve el curso como editor (vista previa del aula); con el periodo cerrado, sin poder editarlo. Por defecto, `canEdit`. */
  viewAsEditor?: boolean;
  timezone: string;
  /** Material leído en el servidor: siembra la caché con la misma clave que `useCourseMaterial`. */
  initialMaterial: CourseMaterialDto;
  /** Solo pruebas: «ahora» fijo (sin reloj). */
  now?: number;
}

/** Los cuatro apartados de ítems, en el orden de la rejilla; «Clases síncronas» cierra la segunda fila con su propia tarjeta. */
const ITEM_BLOCKS = ['RESOURCES', 'ACTIVITIES', 'ASSESSMENT', 'PROJECT'] as const;

/** La unidad de una ruta `/courses/{curso}/units/{unidad}`; cualquier otra ruta no es una unidad de este curso. */
function unitIdFromPath(pathname: string | null, courseId: string): string | null {
  const prefix = `/courses/${encodeURIComponent(courseId)}/units/`;
  if (!pathname?.startsWith(prefix)) return null;
  try { return decodeURIComponent(pathname.slice(prefix.length).split('/')[0] ?? '') || null; } catch { return null; }
}

/** Lo más cercano de la unidad: la próxima clase (o la que está en curso) o la próxima entrega de uno de sus ítems. */
function nextUp(section: MaterialSectionDto, page: CalendarPage | undefined, now: number): { kind: 'class' | 'due'; at: string } | null {
  const ids = new Set(section.items.map((i) => i.id));
  const candidates = [
    // Una clase cuenta hasta que termina (la que está en curso sigue siendo «la próxima»); una entrega, hasta su fecha.
    ...(page?.events ?? []).filter((e) => e.section?.id === section.id && Date.parse(e.endsAt) >= now).map((e) => ({ kind: 'class' as const, at: e.startsAt })),
    ...(page?.deadlines ?? []).filter((d) => ids.has(d.itemId) && Date.parse(d.at) >= now).map((d) => ({ kind: 'due' as const, at: d.at })),
  ];
  return candidates.sort((a, b) => Date.parse(a.at) - Date.parse(b.at))[0] ?? null;
}

/**
 * Página de una unidad: la lista de unidades a la izquierda y, a la derecha, la cabecera (curso · Unidad n, título, resumen, avance y lo
 * próximo) y las cinco tarjetas: Recursos · Actividades · Evaluación en la primera fila; Proyecto (dos columnas) y Clases síncronas en la segunda.
 */
export function UnitView({ courseId, course, sectionId: openedId, view, canEdit, viewAsEditor = canEdit, timezone, initialMaterial, now: fixedNow }: UnitViewProps) {
  const t = useTranslations('units');
  const tn = useTranslations('nav');
  const tc = useTranslations('common');
  const locale = useLocale();
  const material = useCourseMaterial(courseId, view, true, initialMaterial).data ?? initialMaterial;
  const progress = useCourseProgress(courseId).data;
  // El reloj avanza cada minuto, como la pestaña Calendario: «Unirse» aparece al abrirse su ventana y una clase terminada deja de ser la próxima.
  const [tick, setTick] = useState(() => Date.now());
  useEffect(() => {
    if (fixedNow !== undefined) return;
    const id = window.setInterval(() => setTick(Date.now()), TICK_MS);
    return () => window.clearInterval(id);
  }, [fixedNow]);
  const now = fixedNow ?? tick;
  // El rango es el de la agenda del calendario al abrir la página (misma clave de caché; no cambia con cada minuto).
  const [opened] = useState(() => fixedNow ?? Date.now());
  const today = isoToZonedLocal(new Date(opened).toISOString(), timezone).slice(0, 10);
  const { data: page } = useCalendarRange(startOfDay(today, timezone), startOfDay(addDays(today, AHEAD_DAYS), timezone), courseId);
  const editor = view === 'editor';
  // La unidad abierta sale de la ruta: la lista cambia de unidad con `history.pushState` (Next lo refleja en `usePathname`, y el botón Atrás
  // también), sin una vuelta al servidor por cada clic. Una ruta que no es una unidad que este usuario pueda abrir vuelve a la de la carga.
  const pathname = usePathname();
  const fromPath = unitIdFromPath(pathname, courseId);
  const sectionId = fromPath && material.sections.some((s) => s.id === fromPath && (editor || !isLockedSection(s))) ? fromPath : openedId;
  // Si una recarga ya no trae la unidad (la borraron), se sigue mostrando la leída en el servidor.
  const section = material.sections.find((s) => s.id === sectionId) ?? initialMaterial.sections.find((s) => s.id === openedId)!;
  // Quien edita abre el aula en vista previa también desde «Ver como estudiante».
  const preview = viewAsEditor;
  const tracked = !editor && progress?.tracked ? progress : undefined;

  const { heading, overline } = unitTitle(section, t);
  const groups = groupByBlock(section.items);
  const percent = tracked ? (tracked.sections.find((s) => s.sectionId === sectionId)?.counts.percent ?? 0) : null;
  const next = nextUp(section, page, now);
  const nextLabel = next
    ? next.kind === 'class'
      ? t('nextClass', { date: new Intl.DateTimeFormat(locale, { timeZone: timezone, weekday: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit' }).format(new Date(next.at)) })
      : t('nextDue', { date: new Intl.DateTimeFormat(locale, { timeZone: timezone, day: 'numeric', month: 'short' }).format(new Date(next.at)) })
    : null;
  const enc = encodeURIComponent;
  const previewLinks = viewAsEditor && !editor;
  const navigable = material.sections.filter((s) => editor || !isLockedSection(s));
  const at = navigable.findIndex((s) => s.id === sectionId);
  const prev = at > 0 ? navigable[at - 1] : undefined;
  const following = at >= 0 ? navigable[at + 1] : undefined;
  const go = (id: string) => {
    window.history.pushState(null, '', unitHref(courseId, id, { preview: previewLinks }));
    window.scrollTo({ top: 0 });
  };
  // Al cambiar de unidad el foco pasa al título (la página no se recarga: sin esto un lector de pantalla no se entera).
  const title = useRef<HTMLHeadingElement>(null);
  const shown = useRef(sectionId);
  useEffect(() => {
    if (shown.current !== sectionId) { shown.current = sectionId; title.current?.focus(); }
  }, [sectionId]);
  const pagerLink = (target: MaterialSectionDto, dir: 'prev' | 'next') => (
    <Link variant="button" buttonVariant="secondary" href={unitHref(courseId, target.id, { preview: previewLinks })} prefetch={false}
      aria-label={`${t(dir === 'prev' ? 'prevUnit' : 'nextUnit')}: ${unitTitle(target, t).heading}`}
      onClick={(e) => { if (isPlainClick(e)) { e.preventDefault(); go(target.id); } }}>
      {dir === 'prev' ? <ChevronLeft className="size-icon" aria-hidden strokeWidth={1.75} /> : null}
      <span className="max-w-48 truncate">{unitTitle(target, t).heading}</span>
      {dir === 'next' ? <ChevronRight className="size-icon" aria-hidden strokeWidth={1.75} /> : null}
    </Link>
  );

  return (
    <div className="mx-auto w-full max-w-7xl px-5 py-8">
      <div className="mb-6">
        <Breadcrumbs ariaLabel={tc('breadcrumbs')} items={[{ label: tn('courses'), href: '/courses' }, { label: course.shortName, href: `/courses/${enc(courseId)}` }, { label: heading }]} />
      </div>
      <div className="grid gap-7 lg:grid-cols-[16rem_minmax(0,1fr)]">
        <div className="min-w-0 lg:sticky lg:top-6 lg:self-start">
          <UnitsRail courseId={courseId} sections={material.sections} progress={tracked} currentId={sectionId} view={view} preview={previewLinks} timezone={timezone} onSelect={go} />
        </div>
        <div className="grid min-w-0 content-start gap-7">
          <header className="flex flex-wrap items-start justify-between gap-5">
            <div className="grid min-w-0 gap-2">
              <p className="text-2xs font-semibold uppercase tracking-wide text-fg-muted">{overline ? `${course.shortName} · ${overline}` : course.shortName}</p>
              <h1 ref={title} tabIndex={-1} className="text-2xl font-semibold tracking-tight text-fg-primary focus:outline-none">{heading}</h1>
              {section.summary.trim() ? <p className="max-w-prose text-sm text-fg-muted">{section.summary}</p> : null}
              {percent !== null || nextLabel ? (
                <div className="flex flex-wrap gap-2 pt-1">
                  {percent !== null ? <Badge tone={percent >= 100 ? 'success' : 'accent'}>{t('percentDone', { percent })}</Badge> : null}
                  {nextLabel ? <Badge tone="info">{nextLabel}</Badge> : null}
                </div>
              ) : null}
            </div>
            {canEdit ? (
              <Link variant="button" buttonVariant="secondary" href={`/courses/${enc(courseId)}?tab=content&edit=1&unit=${enc(sectionId)}`}>
                <Pencil className="size-icon" aria-hidden strokeWidth={1.75} />{t('editUnit')}
              </Link>
            ) : null}
          </header>
          <div className="grid gap-6 md:grid-cols-2 xl:grid-cols-3">
            {ITEM_BLOCKS.map((block) => (
              <BlockCard key={block} block={block} items={groups[block]} courseId={courseId} progress={tracked} deadlines={page?.deadlines ?? []}
                preview={preview} canEdit={editor} timezone={timezone} className={block === 'PROJECT' ? 'xl:col-span-2' : undefined} />
            ))}
            <LiveBlock courseId={courseId} sectionId={sectionId} events={page?.events ?? []} recordings={groups.LIVE.filter((i) => i.kind === 'VIDEO')}
              now={now} timezone={timezone} canEdit={editor && canEdit} meetingsEnabled={page?.meetingsEnabled ?? false} preview={preview} />
          </div>
          {prev || following ? (
            <nav aria-label={t('pagerLabel')} className="flex items-center justify-between gap-4 border-t border-border-subtle pt-5">
              <div>{prev ? pagerLink(prev, 'prev') : null}</div>
              <div>{following ? pagerLink(following, 'next') : null}</div>
            </nav>
          ) : null}
        </div>
      </div>
    </div>
  );
}
