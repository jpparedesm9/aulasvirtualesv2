'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

/** react-hook-form + zod + Select pesan ≈ 45 KB gzip: el formulario va en un chunk aparte (mismo criterio que `profile/lazy-forms.tsx`). */
export const LazySettingsForm = dynamic(() => import('./settings-form').then((m) => m.SettingsForm), {
  loading: () => (
    <div className="grid max-w-xl gap-7" aria-hidden>
      <Skeleton variant="text" className="w-1/3" /><Skeleton variant="rect" className="h-control" /><Skeleton variant="rect" className="h-control" />
    </div>
  ),
});
