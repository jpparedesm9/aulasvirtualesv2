'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

/** Tablas y diálogos de la bandeja en un chunk aparte (mismo criterio que las demás vistas del portal de cobros). */
export const LazyInboxView = dynamic(() => import('./inbox-view').then((m) => m.InboxView), {
  loading: () => (
    <div className="grid gap-7" aria-hidden>
      <Skeleton variant="text" className="w-1/3" /><Skeleton variant="rect" className="h-28" /><Skeleton variant="text" className="w-1/3" /><Skeleton variant="rect" className="h-28" />
    </div>
  ),
});
