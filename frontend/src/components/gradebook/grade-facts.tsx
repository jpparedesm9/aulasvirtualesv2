'use client';
import { useTranslations } from 'next-intl';
import { Badge } from '@/components/ui';
import type { Grade } from '@/lib/gradebook/types';

/**
 * Lo que dice una nota del curso: al día o definitiva (`showKind`), si alcanza la mínima y la equivalencia (solo con nota; la etiqueta solo
 * si el servidor la manda: un curso con escala propia no tiene bandas) y lo pendiente. La usan «Mis notas» de un curso y la lista de todos
 * los cursos (`/profile/grades`), que así no se lleva la vista entera del curso.
 */
export function GradeFacts({ grade, ungraded = 0, showKind = true }: { grade: Grade; ungraded?: number; showKind?: boolean }) {
  const t = useTranslations('gradebook.mine');
  const graded = grade.value !== null;
  return (
    <div className="flex flex-wrap items-center gap-3">
      {showKind ? <Badge tone={grade.definitive ? 'neutral' : 'info'}>{grade.definitive ? t('final') : t('current')}</Badge> : null}
      {graded && grade.passed !== null ? <Badge tone={grade.passed ? 'success' : 'warning'}>{grade.passed ? t('passed') : t('notPassed')}</Badge> : null}
      {/* La etiqueta llega a 40 caracteres: la insignia parte líneas para caber en 320 px. */}
      {graded && grade.label ? <Badge tone="accent" className="h-auto min-h-8 whitespace-normal py-1">{t('equivalence', { label: grade.label })}</Badge> : null}
      {grade.pending > 0 ? <span className="text-sm text-fg-muted">{t('pending', { count: grade.pending })}</span> : null}
      {ungraded > 0 ? <span className="text-sm text-fg-muted">{t('ungraded', { count: ungraded })}</span> : null}
    </div>
  );
}
