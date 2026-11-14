'use client';
import { useTranslations } from 'next-intl';

/** Pestaña «Resultados» del cuestionario. Marcador: el informe, calificar, recalificar y el CSV llegan en la tarea siguiente. */
export function QuizResults() {
  const t = useTranslations('quiz.results');
  return <p className="text-sm text-fg-muted">{t('empty')}</p>;
}
