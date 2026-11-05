'use client';
import { ChevronDown, Search } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { Suspense, lazy, useId, useState } from 'react';
import { Button, Skeleton } from '@/components/ui';
import type { CourseProgress } from '@/lib/progress/types';
import { cn } from '@/lib/utils/cn';

/** `preview`: quien edita abre el aula con `preview=1`. El material buscado es siempre el de la vista de estudiante. */
export interface ContentSearchProps { courseId: string; progress: CourseProgress | undefined; preview: boolean }

/**
 * El cuerpo (campo, búsqueda en vídeos, índice) se descarga al desplegarlo. Va con `React.lazy` y no con `next/dynamic`: nunca se monta
 * al cargar la ficha, así que según la REGLA de `scripts/check-bundle.mjs` queda fuera del presupuesto de `/tenant/courses/[id]`.
 */
const ContentSearchBody = lazy(() => import('./content-search-body').then((m) => ({ default: m.ContentSearchBody })));

/** Búsqueda por título y en los vídeos, plegada bajo la rejilla de unidades: un botón la despliega. */
export function ContentSearch(props: ContentSearchProps) {
  const t = useTranslations('units');
  const [open, setOpen] = useState(false);
  const bodyId = useId();
  return (
    <section aria-label={t('search')} className="grid gap-5">
      <div>
        <Button variant="secondary" aria-expanded={open} aria-controls={open ? bodyId : undefined} onClick={() => setOpen((v) => !v)}
          leading={<Search className="size-icon" aria-hidden strokeWidth={1.75} />}
          trailing={<ChevronDown className={cn('size-icon-sm transition-transform duration-150 motion-reduce:transition-none', open && 'rotate-180')} aria-hidden strokeWidth={1.75} />}>
          {t('search')}
        </Button>
      </div>
      {open ? (
        <Suspense fallback={<Skeleton className="h-control" />}>
          <ContentSearchBody id={bodyId} {...props} />
        </Suspense>
      ) : null}
    </section>
  );
}
