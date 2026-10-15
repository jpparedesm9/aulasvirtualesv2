'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

export const LazyIncomeView = dynamic(() => import('./income-view').then((m) => m.IncomeView), {
  loading: () => <div aria-hidden className="grid gap-8"><Skeleton variant="rect" className="h-28" /><Skeleton variant="rect" className="h-56" /><Skeleton variant="rect" className="h-64" /></div>,
});
