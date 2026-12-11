'use client';
import { ChevronLeft, ChevronRight, Pencil, Sparkles } from 'lucide-react';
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
  /** The unit the page was opened with; once the unit changes from the list, the browser route (`usePathname`) takes over. */
  sectionId: string;
  /** `editor`: the editor's material; `student`: the student's (also the editor's preview). */
  view: MaterialView;
  /** Can edit the course (even while in the preview). */
  canEdit: boolean;
  /** Sees the course as an editor (classroom preview); with the period closed, without being able to edit it. Defaults to `canEdit`. */
  viewAsEditor?: boolean;
  /** The class designer is on for this institution; together with `canEdit` it shows the «Diseñar con IA» entry. Defaults to `false`. */
  designerEnabled?: boolean;
  timezone: string;
  /** Material read on the server: seeds the cache under the same key as `useCourseMaterial`. */
  initialMaterial: CourseMaterialDto;
  /** Tests only: a fixed «now» (no clock). */
  now?: number;
}

/** The four item blocks, in grid order; «Clases síncronas» closes the second row with its own card. */
const ITEM_BLOCKS = ['RESOURCES', 'ACTIVITIES', 'ASSESSMENT', 'PROJECT'] as const;

/** The unit of a `/courses/{course}/units/{unit}` route; any other route is not a unit of this course. */
function unitIdFromPath(pathname: string | null, courseId: string): string | null {
  const prefix = `/courses/${encodeURIComponent(courseId)}/units/`;
  if (!pathname?.startsWith(prefix)) return null;
  try { return decodeURIComponent(pathname.slice(prefix.length).split('/')[0] ?? '') || null; } catch { return null; }
}

/** The nearest thing in the unit: the next class (or the one in progress) or the next deadline of one of its items. */
function nextUp(section: MaterialSectionDto, page: CalendarPage | undefined, now: number): { kind: 'class' | 'due'; at: string } | null {
  const ids = new Set(section.items.map((i) => i.id));
  const candidates = [
    // A class counts until it ends (the one in progress is still «the next»); a deadline, until its date.
    ...(page?.events ?? []).filter((e) => e.section?.id === section.id && Date.parse(e.endsAt) >= now).map((e) => ({ kind: 'class' as const, at: e.startsAt })),
    ...(page?.deadlines ?? []).filter((d) => ids.has(d.itemId) && Date.parse(d.at) >= now).map((d) => ({ kind: 'due' as const, at: d.at })),
  ];
  return candidates.sort((a, b) => Date.parse(a.at) - Date.parse(b.at))[0] ?? null;
}

/**
 * Function: UnitView
 *
 * Unit page: the units list on the left and, on the right, the header (course · Unit n, title, summary, progress and what is next) and the
 * five cards: Resources · Activities · Assessment on the first row; Project (two columns) and Live classes on the second.
 */
export function UnitView({ courseId, course, sectionId: openedId, view, canEdit, viewAsEditor = canEdit, designerEnabled = false, timezone, initialMaterial, now: fixedNow }: UnitViewProps) {
  const t = useTranslations('units');
  const tn = useTranslations('nav');
  const tc = useTranslations('common');
  const td = useTranslations('designer');
  const locale = useLocale();
  const material = useCourseMaterial(courseId, view, true, initialMaterial).data ?? initialMaterial;
  const progress = useCourseProgress(courseId).data;
  // The clock ticks every minute, like the Calendar tab: «Unirse» appears when its window opens and a finished class stops being the next one.
  const [tick, setTick] = useState(() => Date.now());
  useEffect(() => {
    if (fixedNow !== undefined) return;
    const id = window.setInterval(() => setTick(Date.now()), TICK_MS);
    return () => window.clearInterval(id);
  }, [fixedNow]);
  const now = fixedNow ?? tick;
  // The range is the calendar agenda's at page open (same cache key; it does not change every minute).
  const [opened] = useState(() => fixedNow ?? Date.now());
  const today = isoToZonedLocal(new Date(opened).toISOString(), timezone).slice(0, 10);
  const { data: page } = useCalendarRange(startOfDay(today, timezone), startOfDay(addDays(today, AHEAD_DAYS), timezone), courseId);
  const editor = view === 'editor';
  // The open unit comes from the route: the list switches units with `history.pushState` (Next reflects it in `usePathname`, and so does the Back
  // button), without a server round trip per click. A route that is not a unit this user can open falls back to the one loaded with the page.
  const pathname = usePathname();
  const fromPath = unitIdFromPath(pathname, courseId);
  const sectionId = fromPath && material.sections.some((s) => s.id === fromPath && (editor || !isLockedSection(s))) ? fromPath : openedId;
  // If a refetch no longer brings the unit (it was deleted), the one read on the server keeps showing.
  const section = material.sections.find((s) => s.id === sectionId) ?? initialMaterial.sections.find((s) => s.id === openedId)!;
  // Whoever edits opens the classroom in preview also from «Ver como estudiante».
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
  // When the unit changes, focus moves to the title (the page does not reload: without this a screen reader would not notice).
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
              <div className="flex flex-wrap items-center gap-3">
                {designerEnabled ? (
                  <Link variant="button" buttonVariant="ai" href={`/courses/${enc(courseId)}/units/${enc(sectionId)}/design`}>
                    <Sparkles className="size-icon" aria-hidden strokeWidth={1.75} />{td('entry')}
                  </Link>
                ) : null}
                <Link variant="button" buttonVariant="secondary" href={`/courses/${enc(courseId)}?tab=content&edit=1&unit=${enc(sectionId)}`}>
                  <Pencil className="size-icon" aria-hidden strokeWidth={1.75} />{t('editUnit')}
                </Link>
              </div>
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
