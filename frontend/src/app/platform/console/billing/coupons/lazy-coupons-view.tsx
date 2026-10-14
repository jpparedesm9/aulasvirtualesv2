'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

/** react-hook-form + zod en un chunk aparte (mismo criterio que lazy-paypal-form). */
export const LazyCouponsView = dynamic(() => import('./coupons-view').then((m) => m.CouponsView), {
  loading: () => (
    <div className="grid gap-7" aria-hidden>
      <Skeleton variant="text" className="w-1/4" /><Skeleton variant="rect" className="h-64" /><Skeleton variant="rect" className="h-40" />
    </div>
  ),
});
