import { useTranslations } from 'next-intl';
import { cn } from '@/lib/utils/cn';

/**
 * File: steps-bar.tsx
 *
 * Progress bar of the class designer: the five steps of the flow, with the current one marked.
 */

/** Constant: STEPS - The five steps of the designer, in order. */
const STEPS = ['describe', 'plan', 'generate', 'edit', 'publish'] as const;

/** Type: DesignerStep - A step of the designer's flow. */
export type DesignerStep = (typeof STEPS)[number];

/**
 * Function: StepsBar
 *
 * Ordered list of the five steps. The current one carries `aria-current="step"`; the others are plain labels (a step is
 * reached by working through the previous ones, never by clicking its label).
 *
 * Parameters:
 *
 *    current - The step being shown.
 */
export function StepsBar({ current }: { current: DesignerStep }) {
  const t = useTranslations('designer');
  const at = STEPS.indexOf(current);
  return (
    <ol aria-label={t('stepsLabel')} className="flex flex-wrap items-center gap-x-2 gap-y-2 text-xs text-fg-muted">
      {STEPS.map((step, i) => (
        <li key={step} aria-current={i === at ? 'step' : undefined} className={cn('inline-flex items-center gap-2', i === at && 'font-semibold text-fg-primary')}>
          <span aria-hidden className={cn('grid size-5 place-items-center rounded-full text-2xs font-semibold', i < at ? 'bg-status-success-soft text-status-success-fg' : i === at ? 'bg-accent text-fg-on-brand' : 'bg-fill-subtle text-fg-muted')}>{i + 1}</span>
          {t(`steps.${step}`)}
          {i < STEPS.length - 1 ? <span aria-hidden className="ml-1 h-px w-4 bg-border-default" /> : null}
        </li>
      ))}
    </ol>
  );
}
