'use client';
import { type ComponentProps, Suspense, lazy } from 'react';
import { Skeleton } from '@/components/ui/skeleton';

const ForumMarkdown = lazy(() => import('./forum-markdown').then((m) => ({ default: m.ForumMarkdown })));

/**
 * `ForumMarkdown` en su propio chunk, para quien solo lo pinta al abrir un diálogo (el detalle de un evento del calendario). Va con
 * `React.lazy` según la REGLA de `scripts/check-bundle.mjs`: no se monta al cargar la ficha, así que no se cuenta en su presupuesto; antes
 * viajaba duplicado (con `lib/site/markdown` y `safe-url`) dentro del chunk de la pestaña Calendario.
 */
export function LazyForumMarkdown(props: ComponentProps<typeof ForumMarkdown>) {
  return <Suspense fallback={<Skeleton variant="text" className="w-2/3" />}><ForumMarkdown {...props} /></Suspense>;
}
