'use client';
import { useRouter } from 'next/navigation';
import { useTranslations } from 'next-intl';
import { Button, EmptyState } from '@/components/ui';

/**
 * File: plan-step.tsx
 *
 * The "Plan" step of the class designer. Provisional: until the plan arrives (next stage) it only confirms the saved
 * description and lets the teacher go back to it.
 */

/**
 * Function: PlanStep
 *
 * Empty state of the "Plan" step.
 *
 * Parameters:
 *
 *    backHref - Route of the design page without a `step` parameter (the "Describe" step).
 */
export function PlanStep({ backHref }: { backHref: string }) {
  const t = useTranslations('designer');
  const router = useRouter();
  return (
    <EmptyState illustration="success" title={t('plan.saved')} action={<Button variant="secondary" onClick={() => router.push(backHref)}>{t('plan.back')}</Button>} />
  );
}
