'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

/** The form in a chunk of its own (same criterion as lazy-realtimekit-form). */
export const LazyNexoraForm = dynamic(() => import('./nexora-form').then((m) => m.NexoraForm), {
  loading: () => (
    <div className="grid max-w-2xl gap-7" aria-hidden>
      <Skeleton variant="text" className="w-1/3" /><Skeleton variant="rect" className="h-control" /><Skeleton variant="rect" className="h-control" />
    </div>
  ),
});
