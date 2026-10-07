'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

/** react-hook-form + zod + Select + Checkbox pesan ≈ 45 KB gzip: la ficha se carga en un chunk aparte (mismo criterio que `profile/lazy-forms.tsx`). */
export const LazyUserDetail = dynamic(() => import('./user-detail').then((m) => m.UserDetail), {
  loading: () => (
    <div className="flex flex-col gap-7" aria-hidden>
      <Skeleton variant="rect" className="h-control-lg" /><Skeleton variant="rect" className="h-control-lg" /><Skeleton variant="rect" className="h-control" />
    </div>
  ),
});
