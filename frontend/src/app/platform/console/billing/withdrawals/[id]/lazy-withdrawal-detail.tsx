'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

export const LazyWithdrawalDetail = dynamic(() => import('./withdrawal-detail').then((m) => m.WithdrawalDetail), {
  loading: () => (
    <div className="grid gap-7" aria-hidden>
      <Skeleton variant="rect" className="h-28" /><Skeleton variant="rect" className="h-56" /><Skeleton variant="rect" className="h-32" />
    </div>
  ),
});
