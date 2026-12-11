'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

/** react-hook-form + zod in a separate chunk. */
export const LazyVideoServiceForm = dynamic(() => import('./video-service-form').then((m) => m.VideoServiceForm), {
  loading: () => (
    <div className="grid max-w-2xl gap-7" aria-hidden>
      <Skeleton variant="text" className="w-1/3" /><Skeleton variant="rect" className="h-control" /><Skeleton variant="rect" className="h-control" />
    </div>
  ),
});
