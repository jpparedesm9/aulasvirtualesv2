'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

/** El editor (lienzo con el renderizador de bloques, lista reordenable, diálogos) va en un chunk aparte para respetar el presupuesto de JS inicial. */
export const LazySiteEditor = dynamic(() => import('./site-editor').then((m) => m.SiteEditor), {
  loading: () => (
    <div className="grid gap-6 lg:grid-cols-[17rem_minmax(0,1fr)_18rem]" aria-hidden>
      <div className="grid gap-4"><Skeleton variant="rect" className="h-control" /><Skeleton variant="rect" className="h-control" /><Skeleton variant="rect" className="h-control" /></div>
      <Skeleton variant="rect" className="h-[70vh]" />
      <Skeleton variant="rect" className="h-control" />
    </div>
  ),
});
