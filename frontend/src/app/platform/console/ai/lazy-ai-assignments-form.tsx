'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

/** Formulario de asignaciones en un chunk aparte (mismo criterio que lazy-ai-providers-form). */
export const LazyAiAssignmentsForm = dynamic(() => import('./ai-assignments-form').then((m) => m.AiAssignmentsForm), {
  loading: () => (
    <div className="grid gap-7 lg:grid-cols-3" aria-hidden>
      <Skeleton variant="rect" className="h-64" /><Skeleton variant="rect" className="h-64" /><Skeleton variant="rect" className="h-64" />
    </div>
  ),
});
