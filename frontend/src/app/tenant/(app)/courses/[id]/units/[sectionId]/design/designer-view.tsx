'use client';
import { useRouter } from 'next/navigation';
import { useTranslations } from 'next-intl';
import { Badge, Breadcrumbs } from '@/components/ui';
import type { CourseDto } from '@/lib/api/types';
import { useDesign } from '@/lib/designer/hooks';
import type { DesignDraft } from '@/lib/designer/types';
import { unitNumber } from '@/lib/material/blocks';
import { DescribeStep } from './describe-step';
import { PlanStep } from './plan-step';
import { StepsBar } from './steps-bar';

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
 * Function: DesignerView
 *
 * Shell of the class designer: breadcrumbs, steps bar, title, context line (course · unit, with the "taken from the course"
 * chip) and the current step.
 */
export function DesignerView({ courseId, course, unit, draft, step }: DesignerViewProps) {
  const t = useTranslations('designer');
  const tu = useTranslations('units');
  const tn = useTranslations('nav');
  const tc = useTranslations('common');
  const router = useRouter();
  const current = useDesign(unit.id, draft);
  const enc = encodeURIComponent;
  const courseHref = `/courses/${enc(courseId)}`;
  const unitHref = `${courseHref}/units/${enc(unit.id)}`;
  const designHref = `${unitHref}/design`;
  return (
    <div className="mx-auto w-full max-w-4xl px-5 py-8">
      <div className="mb-6 flex flex-wrap items-center justify-between gap-4">
        <Breadcrumbs ariaLabel={tc('breadcrumbs')} items={[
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
        : <DescribeStep sectionId={unit.id} draft={current} courseHref={courseHref} onProposed={() => router.push(`${designHref}?step=plan`)} />}
    </div>
  );
}
