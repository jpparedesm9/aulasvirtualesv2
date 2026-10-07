'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

/** react-hook-form + zod pesan ≈ 45 KB gzip: el formulario va en un chunk aparte (mismo criterio que `admin/settings/lazy-settings-form.tsx`). */
export const LazyStorageForm = dynamic(() => import('./storage-form').then((m) => m.StorageForm), {
  loading: () => (
    <div className="grid max-w-2xl gap-7" aria-hidden>
      <Skeleton variant="text" className="w-1/3" /><Skeleton variant="rect" className="h-control" /><Skeleton variant="rect" className="h-control" />
    </div>
  ),
});
