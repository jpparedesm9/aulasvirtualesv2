'use client';
import dynamic from 'next/dynamic';
import { DialogLoading } from '@/components/ui/dialog-loading';

export const LazyCohortDialog = dynamic(() => import('./cohort-dialog').then((m) => m.CohortDialog), { loading: () => <DialogLoading /> });
export const LazyAddMembersDialog = dynamic(() => import('./add-members-dialog').then((m) => m.AddMembersDialog), { loading: () => <DialogLoading /> });
