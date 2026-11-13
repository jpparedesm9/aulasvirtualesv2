'use client';
import dynamic from 'next/dynamic';
import { DialogLoading } from '@/components/ui/dialog-loading';

export const LazyPeriodDialog = dynamic(() => import('./period-dialog').then((m) => m.PeriodDialog), { loading: () => <DialogLoading /> });
export const LazyClosePeriodDialog = dynamic(() => import('./close-period-dialog').then((m) => m.ClosePeriodDialog), { loading: () => <DialogLoading /> });
export const LazyDeletePeriodDialog = dynamic(() => import('./delete-period-dialog').then((m) => m.DeletePeriodDialog), { loading: () => <DialogLoading /> });
export const LazyCloseBlockInPeriodDialog = dynamic(() => import('./close-block-in-period-dialog').then((m) => m.CloseBlockInPeriodDialog), { loading: () => <DialogLoading /> });
