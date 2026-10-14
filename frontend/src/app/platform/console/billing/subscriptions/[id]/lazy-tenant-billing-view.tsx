'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

/** react-hook-form + zod del diálogo de asignación en un chunk aparte (mismo criterio que lazy-paypal-form). */
export const LazyTenantBillingView = dynamic(() => import('./tenant-billing-view').then((m) => m.TenantBillingView), {
  loading: () => (
    <div className="grid gap-7" aria-hidden>
      <Skeleton variant="text" className="w-1/3" /><Skeleton variant="rect" className="h-40" /><Skeleton variant="rect" className="h-40" />
    </div>
  ),
});
