'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

/** El editor (campos de tokens, selector de catálogo, subida de marca, iframe) va en un chunk aparte para respetar el presupuesto de JS inicial. */
export const LazyThemeEditor = dynamic(() => import('./theme-editor').then((m) => m.ThemeEditor), {
  loading: () => (
    <div className="flex flex-col gap-6 lg:flex-row" aria-hidden>
      <div className="grid gap-6 lg:w-[26rem]"><Skeleton variant="rect" className="h-control" /><Skeleton variant="rect" className="h-control" /><Skeleton variant="rect" className="h-control" /></div>
      <Skeleton variant="rect" className="h-[70vh] flex-1" />
    </div>
  ),
});
