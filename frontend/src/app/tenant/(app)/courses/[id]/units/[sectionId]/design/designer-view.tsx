'use client';
import { ChevronRight } from 'lucide-react';
import { useRouter } from 'next/navigation';
import { useTranslations } from 'next-intl';
import { Fragment, useState, type MouseEvent } from 'react';
import { AppLink } from '@/components/ui/app-link';
import { Badge } from '@/components/ui';
import type { CourseDto } from '@/lib/api/types';
import { useDesign } from '@/lib/designer/hooks';
import type { DesignDraft } from '@/lib/designer/types';
import { unitNumber } from '@/lib/material/blocks';
import { DescribeStep } from './describe-step';
import { PlanStep } from './plan-step';
import { StepsBar } from './steps-bar';
import { useUnsavedGuard } from './use-unsaved-guard';

/** Interface: DesignerViewProps - What the server page hands over once access has been checked. */
export interface DesignerViewProps {
  courseId: string;
  course: CourseDto;
  unit: { id: string; title: string; position: number };
  /** Draft read by the server page; it seeds the cache. */
  draft: DesignDraft;
  step: 'describe' | 'plan';
}

/**
 * Function: GuardedBreadcrumbs
 *
 * Same markup as the kit's `Breadcrumbs`, but every link goes through `confirmLeave` so unsaved changes are not lost. A click
 * with a modifier (new tab or window) keeps the browser's behaviour: the page stays open.
 *
 * Parameters:
 *
 *    items        - Ancestors with `href`, and the current page last without it.
 *    ariaLabel    - Name of the navigation landmark.
 *    confirmLeave - Navigates, asking first when there are unsaved changes.
 */
function GuardedBreadcrumbs({ items, ariaLabel, confirmLeave }: { items: { label: string; href?: string }[]; ariaLabel: string; confirmLeave: (href: string) => void }) {
  const go = (href: string) => (e: MouseEvent<HTMLAnchorElement>) => {
    if (e.button !== 0 || e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) return;
    e.preventDefault();
    confirmLeave(href);
  };
  return (
    <nav aria-label={ariaLabel}>
      <ol className="flex flex-wrap items-center gap-2 text-sm text-fg-muted">
        {items.map((item, i) => {
          const last = i === items.length - 1;
          return (
            <Fragment key={`${item.label}-${i}`}>
              <li>{item.href ? <AppLink href={item.href} onClick={go(item.href)} className="rounded-sm hover:text-fg-primary focus-visible:focus-ring">{item.label}</AppLink> : <span aria-current={last ? 'page' : undefined} className={last ? 'font-medium text-fg-primary' : undefined}>{item.label}</span>}</li>
              {!last ? <li aria-hidden><ChevronRight className="size-icon-sm" strokeWidth={1.75} /></li> : null}
            </Fragment>
          );
        })}
      </ol>
    </nav>
  );
}

/**
 * Function: DesignerView
 *
 * Shell of the class designer: breadcrumbs, steps bar, title, context line (course · unit, with the "taken from the course"
 * chip) and the current step. It owns the unsaved-changes guard: the "Describe" step reports whether its form is dirty.
 */
export function DesignerView({ courseId, course, unit, draft, step }: DesignerViewProps) {
  const t = useTranslations('designer');
  const tu = useTranslations('units');
  const tn = useTranslations('nav');
  const tc = useTranslations('common');
  const router = useRouter();
  const current = useDesign(unit.id, draft);
  const [dirty, setDirty] = useState(false);
  const { confirmLeave, dialog } = useUnsavedGuard(step === 'describe' && dirty);
  const enc = encodeURIComponent;
  const courseHref = `/courses/${enc(courseId)}`;
  const unitHref = `${courseHref}/units/${enc(unit.id)}`;
  const designHref = `${unitHref}/design`;
  return (
    <div className="mx-auto w-full max-w-4xl px-5 py-8">
      <div className="mb-6 flex flex-wrap items-center justify-between gap-4">
        <GuardedBreadcrumbs ariaLabel={tc('breadcrumbs')} confirmLeave={confirmLeave} items={[
          { label: tn('courses'), href: '/courses' },
          { label: course.shortName, href: courseHref },
          { label: tu('unitN', { n: unitNumber(unit) }), href: unitHref },
          { label: t('entry') },
        ]} />
        <StepsBar current={step} />
      </div>
      <header className="mb-7 grid gap-2">
        <h1 className="text-2xl font-semibold tracking-tight text-fg-primary">{t('title')}</h1>
        <p className="flex flex-wrap items-center gap-2 text-sm text-fg-muted">
          <span>{t('contextLine', { course: course.fullName, n: unitNumber(unit), title: unit.title })}</span>
          <Badge tone="accent" size="sm">{t('fromCourse')}</Badge>
        </p>
      </header>
      {step === 'plan'
        ? <PlanStep backHref={designHref} />
        : <DescribeStep sectionId={unit.id} draft={current} courseHref={courseHref} onDirtyChange={setDirty} onProposed={() => router.push(`${designHref}?step=plan`)} />}
      {dialog}
    </div>
  );
}
