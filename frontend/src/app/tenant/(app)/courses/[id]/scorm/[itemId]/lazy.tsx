'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui';

const loading = () => (
  <div className="flex min-h-dvh flex-col bg-bg-app" aria-hidden>
    <div className="border-b border-border-subtle bg-bg-surface px-4 py-3 sm:px-6"><Skeleton className="h-6 w-64 max-w-full" /></div>
    <div className="flex-1 p-4 sm:p-6"><Skeleton className="h-full min-h-[60dvh] w-full" /></div>
  </div>
);

/** El reproductor va en su propio chunk, fuera del aula (spec frente E entrega 3 §6: «ruta propia cargada aparte»). */
export const LazyPlayerView = dynamic(() => import('./player-view').then((m) => m.PlayerView), { loading });
