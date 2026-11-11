'use client';
import dynamic from 'next/dynamic';
import { DialogLoading } from '@/components/ui/dialog-loading';

export const LazyPeriodDialog = dynamic(() => import('./period-dialog').then((m) => m.PeriodDialog), { loading: () => <DialogLoading /> });
export const LazyClosePeriodDialog = dynamic(() => import('./close-period-dialog').then((m) => m.ClosePeriodDialog), { loading: () => <DialogLoading /> });
