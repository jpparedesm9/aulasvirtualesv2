'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

/** react-hook-form + zod en un chunk aparte (mismo criterio que lazy-storage-form). */
export const LazyBunnyForm = dynamic(() => import('./bunny-form').then((m) => m.BunnyForm), {
  loading: () => (
    <div className="grid max-w-2xl gap-7" aria-hidden>
      <Skeleton variant="text" className="w-1/3" /><Skeleton variant="rect" className="h-control" /><Skeleton variant="rect" className="h-control" />
    </div>
  ),
});
